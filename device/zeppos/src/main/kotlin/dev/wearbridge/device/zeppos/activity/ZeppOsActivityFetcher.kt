package dev.wearbridge.device.zeppos.activity

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceStateStore
import dev.wearbridge.core.model.ActivitySyncProgress
import dev.wearbridge.core.model.ActivitySyncResult
import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.time.ZoneId

/** What the fetch needs from the connection. */
interface ZeppOsFetchIo {
    suspend fun setNotifications(control: Boolean, data: Boolean)

    suspend fun writeControl(value: ByteArray, description: String)

    /** Fetch-control and activity-data notifications, in arrival order. */
    val events: ReceiveChannel<FetchEvent>
}

sealed interface FetchEvent {
    class Control(val value: ByteArray) : FetchEvent

    class Data(val value: ByteArray) : FetchEvent
}

/**
 * One "Sync activity" for a Zepp OS watch: for each [ZeppOsHistoryType] in [types], in GB's order,
 * up to [MAX_ROUNDS] fetches, each starting where the previous one ended, as GB's repeating fetch does
 * (ARFO:68-119). See [ZeppOsFetch] for the messages and [ZeppOsHistoryParser] for the data.
 *
 * Where a fetch starts: the minute after the last record stored (the type's cursor in the device
 * state store, [ZeppOsHistoryType.cursorKey]), or 100 days ago the first time (AFO:361-371). The
 * cursor moves only after a round's data was handed to `onFile` without error, and before the
 * acknowledgement (ARFO:68-96). Stored data is keyed by time, so a round fetched twice is stored once.
 *
 * The acknowledgement (AFO:285-337, Zepp OS branch): after a round whose data was stored, "drop"
 * ([ZeppOsFetch.ACK_DROP]); after a round that could not be read or stored, "keep"
 * ([ZeppOsFetch.ACK_KEEP]), so the watch offers the data again. An empty answer is acknowledged
 * with "keep" too (AFO:259-264). A round that cannot be read (a packet out of order, as GB's
 * `operationValid`, AFO:185-193; data its parser rejects, ARFO:79-82; or a wrong CRC-32 for the
 * kinds whose CRC GB checks, AFO:298-307) counts as failed and kept. A refused start or fetch, or a
 * malformed answer, ends that kind as a failed round without an acknowledgement, as GB ends the
 * operation there; then the next kind is fetched, as GB runs the next queued operation
 * (AFO:137-153).
 *
 * Deviations from GB (INFERRED, for robustness):
 *  - every wait has a timeout ([responseTimeoutMs]); GB waits for ever. A watch that stops answering
 *    fails the sync with [ConnectionError.Timeout], without an acknowledgement;
 *  - GB does not verify the CRC-32 of activity data ("Checksum not implemented for activity data,
 *    assuming it's valid", FAO:133-138), so neither does WearBridge for activity; it logs whether the
 *    CRC matches, as evidence for a hardware test;
 *  - a size different from the announced length is logged, not enforced (GB does not check it).
 *  - a round that announced data but delivered none is acknowledged with "keep"; GB treats the
 *    empty buffer as a success and acknowledges with "drop" (ARFO:71-73, AFO:310-316).
 */
class ZeppOsActivityFetcher(
    private val address: String,
    private val io: ZeppOsFetchIo,
    private val state: DeviceStateStore,
    private val clock: () -> Long,
    private val zone: () -> ZoneId,
    private val log: (summary: String, error: Boolean) -> Unit,
    private val responseTimeoutMs: Long = RESPONSE_TIMEOUT_MS,
    private val types: List<ZeppOsHistoryType> = ZeppOsHistoryType.entries,
) {
    /** A round that went wrong and ended its kind; [kept] when the watch was asked to keep it. */
    private class Stop(val kept: Boolean) : Exception(null, null, false, false)

    /** A round's data as received: the bytes without counters, and the first record's time from the start answer. */
    private class Fetched(val bytes: ByteArray, val startEpochSec: Long, val crcMatches: Boolean?)

    private class Tally {
        var data = ActivityData()
        var listed = 0
        var imported = 0
        var failed = 0
        var kept = 0
    }

    suspend fun run(
        onProgress: (ActivitySyncProgress) -> Unit,
        onFile: suspend (ActivityData) -> Unit,
    ): ActivitySyncResult {
        val tally = Tally()
        val steps = types.size * MAX_ROUNDS
        onProgress(ActivitySyncProgress(0, steps))
        types.forEachIndexed { index, type ->
            fetchKind(type, tally, onFile) { round -> onProgress(ActivitySyncProgress(index * MAX_ROUNDS + round, steps)) }
            onProgress(ActivitySyncProgress((index + 1) * MAX_ROUNDS, steps))
        }
        log("Activity sync done: ${tally.imported} round(s) imported, ${tally.failed} failed, ${tally.kept} kept on the watch", tally.failed > 0)
        // No round is "unsupported": every kind fetched has a parser.
        return ActivitySyncResult(tally.data, tally.listed, tally.imported, filesUnsupported = 0, filesFailed = tally.failed, filesKept = tally.kept)
    }

    /** Up to [MAX_ROUNDS] rounds of one kind. A [Stop] ends this kind only; timeouts and storage failures end the sync. */
    private suspend fun fetchKind(type: ZeppOsHistoryType, tally: Tally, onFile: suspend (ActivityData) -> Unit, onRound: (Int) -> Unit) {
        var rounds = 0
        var counted = false
        try {
            while (rounds < MAX_ROUNDS) {
                val since = state.getLong(address, type.cursorKey) ?: (clock() / 1000 - FIRST_SYNC_DAYS * 86_400L)
                val round = rounds + 1
                counted = false
                val fetched = fetchRound(type, round, since) ?: break // no data
                rounds = round
                tally.listed++
                counted = true
                if (fetched.bytes.isEmpty()) {
                    // GB acknowledges an empty buffer as a success ("drop", ARFO:71-73 and AFO:310-316).
                    // Data was announced but none arrived, so WearBridge asks the watch to keep it.
                    log("${type.label} round $round: data announced but none received; kept on the watch", true)
                    sendAck(type, keep = true)
                    throw Stop(kept = true)
                }
                if (fetched.crcMatches == false && type.checksCrc) {
                    log("${type.label} round $round: CRC-32 does not match; kept on the watch", true)
                    sendAck(type, keep = true) // AFO:298-304
                    throw Stop(kept = true)
                }
                val parsed = ZeppOsHistoryParser.parse(type, fetched.bytes, fetched.startEpochSec)
                if (parsed == null) {
                    log("${type.label} round $round could not be read (${fetched.bytes.size} bytes); kept on the watch", true)
                    sendAck(type, keep = true) // ARFO:79-82, then AFO:310-314 with success false
                    throw Stop(kept = true)
                }
                try {
                    onFile(parsed.data)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Storage failed: ask the watch to keep the data, then report the failure.
                    sendAck(type, keep = true)
                    throw e
                }
                // GB stores the data and moves its cursor before it acknowledges (ARFO:81-88, then AFO:310-314):
                // if the acknowledgement is lost, the next sync starts after data that is already stored.
                val next = parsed.lastEpochSec + 60 // ARFO:87-88
                state.putLong(address, type.cursorKey, next)
                tally.data += parsed.data
                tally.imported++
                sendAck(type, keep = false)
                log("${type.label} round $round imported: ${parsed.records} records", false)
                onRound(round)
                // ARFO:98-118: stop when the round covered no time or reached the present.
                if (next - fetched.startEpochSec < 1 || next * 1000 >= clock()) break
            }
        } catch (s: Stop) {
            // A round refused at the start is still a round the sync could not import: count it, so a
            // failure is never reported as "nothing new".
            if (!counted) tally.listed++
            tally.failed++
            if (s.kept) tally.kept++
        }
    }

    /**
     * One fetch. Returns the data received (empty for a round that announced data but delivered
     * none), or null when the watch has nothing since [since]. Throws [Stop] when the round ends the
     * kind.
     */
    private suspend fun fetchRound(type: ZeppOsHistoryType, round: Int, since: Long): Fetched? {
        drainStaleEvents()
        io.setNotifications(control = true, data = false) // AFO:101-104
        val sinceMinute = since - Math.floorMod(since, 60L)
        io.writeControl(ZeppOsFetch.startDateCommand(type.code, sinceMinute, zone()), "${type.label} fetch start")
        val start = awaitControl(type, "start answer") as? ZeppOsFetch.Control.StartDate ?: unexpected(type, "start answer")
        if (start.status != ZeppOsFetch.SUCCESS) {
            log("${type.label} fetch refused by the watch (status ${start.status})", true)
            throw Stop(kept = false)
        }
        if (start.expectedBytes == 0L) {
            log("${type.label} round $round: nothing new on the watch", false)
            sendAck(type, keep = true) // AFO:259-264
            return null
        }
        log("${type.label} round $round: ${start.expectedBytes} bytes announced", false)
        io.setNotifications(control = true, data = true) // AFO:274-276
        io.writeControl(ZeppOsFetch.fetchDataCommand(), "${type.label} fetch data")

        val buffer = ByteArrayOutputStream()
        var expectedCounter = 0
        var inOrder = true
        val done: ZeppOsFetch.Control.FetchDone
        while (true) {
            when (val event = receive(type, "data")) {
                is FetchEvent.Data -> {
                    if (event.value.isEmpty()) continue
                    // AFO:185-193: a packet whose counter is not the next one spoils the round.
                    if ((event.value[0].toInt() and 0xFF) == (expectedCounter and 0xFF)) {
                        expectedCounter++
                        buffer.write(event.value, 1, event.value.size - 1)
                    } else {
                        inOrder = false
                    }
                }
                is FetchEvent.Control -> {
                    done = parse(type, event.value) as? ZeppOsFetch.Control.FetchDone ?: unexpected(type, "end of data")
                    break
                }
            }
        }
        if (done.status != ZeppOsFetch.SUCCESS) {
            log("${type.label} fetch ended with status ${done.status}", true)
            throw Stop(kept = false)
        }
        val bytes = buffer.toByteArray()
        val crcMatches = done.crc32?.let { it == Crc.crc32(bytes) }
        if (!type.checksCrc && crcMatches != null) {
            log("${type.label} round $round: CRC-32 ${if (crcMatches) "matches" else "does not match (not enforced, as in GB)"}", false)
        }
        if (bytes.size.toLong() != start.expectedBytes) log("${type.label} round $round: received ${bytes.size} bytes", false)
        if (!inOrder) {
            log("${type.label} round $round could not be read (packet order); kept on the watch", true)
            sendAck(type, keep = true)
            throw Stop(kept = true)
        }
        return Fetched(bytes, start.startEpochSec, crcMatches)
    }

    private suspend fun sendAck(type: ZeppOsHistoryType, keep: Boolean) {
        io.writeControl(ZeppOsFetch.ackCommand(keep), if (keep) "${type.label} ack (keep)" else "${type.label} ack")
        if (awaitControl(type, "ack answer") !is ZeppOsFetch.Control.AckDone) unexpected(type, "ack answer")
    }

    /** Waits for the next control answer; data packets that arrive meanwhile are not expected and are dropped. */
    private suspend fun awaitControl(type: ZeppOsHistoryType, what: String): ZeppOsFetch.Control {
        while (true) {
            when (val event = receive(type, what)) {
                is FetchEvent.Control -> return parse(type, event.value)
                is FetchEvent.Data -> log("${type.label} data outside a fetch dropped (${event.value.size} bytes)", false)
            }
        }
    }

    /** The watch stopped answering: the sync fails (the contract of `syncActivity`); rounds already stored stay stored. */
    private suspend fun receive(type: ZeppOsHistoryType, what: String): FetchEvent =
        withTimeoutOrNull(responseTimeoutMs) { io.events.receive() } ?: run {
            log("${type.label} fetch: no $what within $responseTimeoutMs ms", true)
            throw DeviceException(ConnectionError.Timeout("${type.label.lowercase()} fetch ($what)"))
        }

    private fun parse(type: ZeppOsHistoryType, value: ByteArray): ZeppOsFetch.Control = try {
        ZeppOsFetch.parseControl(value)
    } catch (e: ProtocolFormatException) {
        log("${type.label} fetch: malformed control answer (${value.size} bytes)", true)
        throw Stop(kept = false)
    }

    private fun unexpected(type: ZeppOsHistoryType, what: String): Nothing {
        log("${type.label} fetch: unexpected $what", true)
        throw Stop(kept = false)
    }

    private fun drainStaleEvents() {
        while (io.events.tryReceive().isSuccess) Unit
    }

    companion object {
        /** The activity cursor ([ZeppOsHistoryType.ACTIVITY]). */
        val CURSOR_KEY = ZeppOsHistoryType.ACTIVITY.cursorKey

        /** ARFO:106-109: no further round once 6 were made (per kind: each GB operation counts its own rounds). */
        const val MAX_ROUNDS = 6

        /** AFO:368-370. */
        const val FIRST_SYNC_DAYS = 100L

        /** WearBridge choice; GB has no timeout. */
        const val RESPONSE_TIMEOUT_MS = 15_000L
    }
}
