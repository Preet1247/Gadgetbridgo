package dev.wearbridge.device.zeppos.activity

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceStateStore
import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.ActivitySyncProgress
import dev.wearbridge.core.model.ActivitySyncResult
import dev.wearbridge.core.model.SleepSession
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
 * One "Sync activity" for a Zepp OS watch: up to [MAX_ROUNDS] fetches of activity minutes, each
 * starting where the previous one ended, as GB's repeating fetch does (ARFO:68-119). See
 * [ZeppOsFetch] for the messages.
 *
 * Where the fetch starts: the minute after the last one stored ([CURSOR_KEY] in the device state
 * store), or 100 days ago the first time (AFO:361-371). The cursor moves only after a round's minutes
 * were handed to `onFile` without error, and before the acknowledgement (ARFO:68-96). Stored minutes
 * are keyed by time, so a round fetched twice is stored once.
 *
 * The acknowledgement (AFO:285-337, Zepp OS branch): after a round whose minutes were stored,
 * "drop" ([ZeppOsFetch.ACK_DROP]); after a round that could not be read or stored, "keep"
 * ([ZeppOsFetch.ACK_KEEP]), so the watch offers the data again. An empty answer is acknowledged
 * with "keep" too (AFO:259-264). A round that cannot be read (a packet out of order, as GB's
 * `operationValid`, AFO:185-193, or a size that is not whole minutes) counts as failed and kept. A refused start or fetch, or a malformed answer, ends the sync as a failed round without
 * an acknowledgement, as GB ends the operation there.
 *
 * Deviations from GB (INFERRED, for robustness):
 *  - every wait has a timeout ([responseTimeoutMs]); GB waits for ever. A watch that stops answering
 *    fails the sync with [ConnectionError.Timeout], without an acknowledgement;
 *  - GB does not verify the CRC-32 of activity data ("Checksum not implemented for activity data,
 *    assuming it's valid", FAO:133-138), so neither does WearBridge; it logs whether the CRC
 *    matches, as evidence for a hardware test;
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
) {
    /** A round that went wrong and ended the sync; [kept] when the watch was asked to keep it. */
    private class Stop(val kept: Boolean) : Exception(null, null, false, false)

    suspend fun run(
        onProgress: (ActivitySyncProgress) -> Unit,
        onFile: suspend (ActivityData) -> Unit,
    ): ActivitySyncResult {
        val samples = mutableListOf<ActivitySample>()
        val sleep = mutableListOf<SleepSession>()
        var rounds = 0
        var imported = 0
        var failed = 0
        var kept = 0
        onProgress(ActivitySyncProgress(0, MAX_ROUNDS))
        try {
            while (rounds < MAX_ROUNDS) {
                val since = state.getLong(address, CURSOR_KEY) ?: (clock() / 1000 - FIRST_SYNC_DAYS * 86_400L)
                val round = rounds + 1
                val minutes = fetchRound(round, since) ?: break // no data
                rounds = round
                if (minutes.isEmpty()) {
                    // GB acknowledges an empty buffer as a success ("drop", ARFO:71-73 and AFO:310-316).
                    // Data was announced but none arrived, so WearBridge asks the watch to keep it.
                    log("Activity round $round: data announced but none received; kept on the watch", true)
                    sendAck(keep = true)
                    failed++
                    kept++
                    break
                }
                val data = ActivityData(ZeppOsActivityParser.samples(minutes), ZeppOsActivityParser.sleep(minutes))
                try {
                    onFile(data)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Storage failed: ask the watch to keep the data, then report the failure.
                    sendAck(keep = true)
                    throw e
                }
                // GB stores the minutes and moves its cursor before it acknowledges (ARFO:81-88, then AFO:310-314):
                // if the acknowledgement is lost, the next sync starts after data that is already stored.
                val next = minutes.last().epochSec + 60 // ARFO:87-88
                state.putLong(address, CURSOR_KEY, next)
                samples += data.samples
                sleep += data.sleep
                imported++
                sendAck(keep = false)
                log("Activity round $round imported: ${minutes.size} minutes", false)
                onProgress(ActivitySyncProgress(round, MAX_ROUNDS))
                // ARFO:98-118: stop when the round covered no time or reached the present.
                if (next - minutes.first().epochSec < 1 || next * 1000 >= clock()) break
            }
        } catch (s: Stop) {
            failed++
            if (s.kept) kept++
        }
        onProgress(ActivitySyncProgress(MAX_ROUNDS, MAX_ROUNDS))
        log("Activity sync done: $imported round(s) imported, $failed failed, $kept kept on the watch", failed > 0)
        // No round is "unsupported": the fetch has no types or versions WearBridge could not read.
        return ActivitySyncResult(ActivityData(samples, sleep), rounds, imported, filesUnsupported = 0, filesFailed = failed, filesKept = kept)
    }

    /**
     * One fetch. Returns the minutes received, an empty list for a round that announced data but
     * delivered none, or null when the watch has nothing since [since]. Throws [Stop] when the
     * round ends the sync.
     */
    private suspend fun fetchRound(round: Int, since: Long): List<ZeppOsMinute>? {
        drainStaleEvents()
        io.setNotifications(control = true, data = false) // AFO:101-104
        val sinceMinute = since - Math.floorMod(since, 60L)
        io.writeControl(ZeppOsFetch.startDateCommand(ZeppOsFetch.TYPE_ACTIVITY, sinceMinute, zone()), "activity fetch start")
        val start = awaitControl("start answer") as? ZeppOsFetch.Control.StartDate ?: unexpected("start answer")
        if (start.status != ZeppOsFetch.SUCCESS) {
            log("Activity fetch refused by the watch (status ${start.status})", true)
            throw Stop(kept = false)
        }
        if (start.expectedBytes == 0L) {
            log("Activity round $round: nothing new on the watch", false)
            sendAck(keep = true) // AFO:259-264
            return null
        }
        log("Activity round $round: ${start.expectedBytes} bytes announced", false)
        io.setNotifications(control = true, data = true) // AFO:274-276
        io.writeControl(ZeppOsFetch.fetchDataCommand(), "activity fetch data")

        val buffer = ByteArrayOutputStream()
        var expectedCounter = 0
        var inOrder = true
        val done: ZeppOsFetch.Control.FetchDone
        while (true) {
            when (val event = receive("activity data")) {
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
                    done = parse(event.value) as? ZeppOsFetch.Control.FetchDone ?: unexpected("end of data")
                    break
                }
            }
        }
        if (done.status != ZeppOsFetch.SUCCESS) {
            log("Activity fetch ended with status ${done.status}", true)
            throw Stop(kept = false)
        }
        val bytes = buffer.toByteArray()
        done.crc32?.let { log("Activity round $round: CRC-32 ${if (it == Crc.crc32(bytes)) "matches" else "does not match (not enforced, as in GB)"}", false) }
        if (bytes.size.toLong() != start.expectedBytes) log("Activity round $round: received ${bytes.size} bytes", false)
        val minutes = if (inOrder) ZeppOsActivityParser.minutes(bytes, start.startEpochSec) else null
        if (minutes == null) {
            log("Activity round $round could not be read (${if (inOrder) "size" else "packet order"}); kept on the watch", true)
            sendAck(keep = true)
            throw Stop(kept = true)
        }
        return minutes
    }

    private suspend fun sendAck(keep: Boolean) {
        io.writeControl(ZeppOsFetch.ackCommand(keep), if (keep) "activity ack (keep)" else "activity ack")
        if (awaitControl("ack answer") !is ZeppOsFetch.Control.AckDone) unexpected("ack answer")
    }

    /** Waits for the next control answer; data packets that arrive meanwhile are not expected and are dropped. */
    private suspend fun awaitControl(what: String): ZeppOsFetch.Control {
        while (true) {
            when (val event = receive(what)) {
                is FetchEvent.Control -> return parse(event.value)
                is FetchEvent.Data -> log("Activity data outside a fetch dropped (${event.value.size} bytes)", false)
            }
        }
    }

    /** The watch stopped answering: the sync fails (the contract of `syncActivity`); rounds already stored stay stored. */
    private suspend fun receive(what: String): FetchEvent =
        withTimeoutOrNull(responseTimeoutMs) { io.events.receive() } ?: run {
            log("Activity fetch: no $what within $responseTimeoutMs ms", true)
            throw DeviceException(ConnectionError.Timeout("activity fetch ($what)"))
        }

    private fun parse(value: ByteArray): ZeppOsFetch.Control = try {
        ZeppOsFetch.parseControl(value)
    } catch (e: ProtocolFormatException) {
        log("Activity fetch: malformed control answer (${value.size} bytes)", true)
        throw Stop(kept = false)
    }

    private fun unexpected(what: String): Nothing {
        log("Activity fetch: unexpected $what", true)
        throw Stop(kept = false)
    }

    private fun drainStaleEvents() {
        while (io.events.tryReceive().isSuccess) Unit
    }

    companion object {
        const val CURSOR_KEY = "zeppos_activity_cursor"

        /** ARFO:106-109: no further round once 6 were made. */
        const val MAX_ROUNDS = 6

        /** AFO:368-370. */
        const val FIRST_SYNC_DAYS = 100L

        /** WearBridge choice; GB has no timeout. */
        const val RESPONSE_TIMEOUT_MS = 15_000L
    }
}
