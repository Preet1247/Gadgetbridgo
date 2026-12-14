package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.ActivitySample
import dev.wearbridge.core.model.ActivitySyncProgress
import dev.wearbridge.core.model.ActivitySyncResult
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.SleepSession
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import dev.wearbridge.device.xiaomi.proto.XiaomiMessages.Health
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Phone side of the activity file fetch, following Gadgetbridge
 * (GB: service/devices/xiaomi/services/XiaomiHealthService.java:788-864 and
 * service/devices/xiaomi/activity/XiaomiActivityFileFetcher.java):
 *
 *  1. (8,1) "today": the watch answers (8,1) with `activityRequestFileIds`; then (8,2) "past",
 *     answered by (8,2). GB sends (8,2) once the (8,1) answer arrived (:860-863).
 *  2. Ids with timestamp 0 and version 0 are dropped (:852-855); duplicates are dropped; the rest is
 *     fetched in GB's priority order ([XiaomiActivityFileId.compareTo]).
 *  3. Per file: (8,3) with the id; the file arrives in parts on the activity channel
 *     ([ActivityFileAssembler]). 5 s without a part skips the file (XiaomiActivityFileFetcher.java:67-73).
 *  4. A file shorter than 13 bytes or with a bad CRC-32 is skipped and NOT acknowledged
 *     (:98-117). Every other file is acknowledged with (8,5) and the id found in the file, including
 *     files without a parser and files whose parsing fails (:126-152; GB's default keeps
 *     `keep_activity_data_on_device` off, XiaomiPreferences.java:90-93). With [run]'s
 *     `keepUnimported`, WearBridge skips the acknowledgement for the files it did not import only.
 *
 * Deliberate differences, none visible as a different message order on the wire:
 *  - WearBridge waits for the (8,2) answer before fetching; GB starts fetching today's files and
 *    sends (8,2) right after its first (8,3). Fetch order is GB's priority order in both cases.
 *  - GB acknowledges before parsing; WearBridge parses and hands the data to [run]'s `onFile`
 *    first, so an acknowledged file has been stored. Wire order is the same: ack, then next request.
 *  - GB has no timeout for the id lists. WearBridge fails the sync if (8,1) is not answered within
 *    the request timeout, and continues with today's ids if (8,2) is not.
 *  - GB's duplicate check (`PriorityQueue.contains`) relies on `equals`, which its file id class does
 *    not override, so in GB only identical objects are deduplicated. WearBridge deduplicates by value,
 *    as GB's comment intends ("#4305 - ensure unique files").
 *
 * Logs contain sizes, counts and id types only (no timestamps, no values).
 */
internal class XiaomiActivityFetcher(
    private val request: suspend (XiaomiCommand, String) -> XiaomiCommand,
    private val send: suspend (XiaomiCommand, String) -> Unit,
    /** Next message from the activity channel; throws when the link goes away. */
    private val nextMessage: suspend () -> ByteArray,
    private val log: (summary: String, error: Boolean) -> Unit,
    private val fileTimeoutMs: Long = FILE_TIMEOUT_MS,
) {
    private sealed interface Received {
        class Complete(val bytes: ByteArray) : Received
        class Failed(val reason: String) : Received
    }

    /**
     * @param keepUnimported leave files that are intact but not imported (no parser, or parsing
     *   failed) unacknowledged, as GB's `keep_activity_data_on_device` does for every file
     *   (`XiaomiActivityFileFetcher.java:131-135`). Imported files are still acknowledged.
     */
    suspend fun run(
        onProgress: (ActivitySyncProgress) -> Unit,
        onFile: suspend (ActivityData) -> Unit,
        keepUnimported: Boolean = false,
    ): ActivitySyncResult {
        onProgress(ActivitySyncProgress(0, 0))
        val queue = listFiles()
        log("Activity sync: ${queue.size} file(s) to fetch", false)

        val samples = mutableListOf<ActivitySample>()
        val sleep = mutableListOf<SleepSession>()
        var imported = 0
        var unsupported = 0
        var failed = 0
        var kept = 0
        for ((index, id) in queue.withIndex()) {
            onProgress(ActivitySyncProgress(index, queue.size))
            val label = "file ${index + 1}/${queue.size} (${id.describe()})"
            send(Health.activityFetchRequest(id.encode()), "activity file request")
            val bytes = when (val received = receiveFile()) {
                is Received.Failed -> {
                    failed++
                    log("Activity $label skipped, not acknowledged: ${received.reason}", true)
                    continue
                }
                is Received.Complete -> received.bytes
            }
            val check = ActivityFileContainer.check(bytes)
            if (check !is ActivityFileContainer.Check.Valid) {
                failed++
                log("Activity $label skipped, not acknowledged: ${(check as ActivityFileContainer.Check.Invalid).reason}", true)
                continue
            }
            val fileId = check.fileId
            if (fileId != id) log("Activity $label: the watch sent ${fileId.describe()}; handled as sent, as GB does", true)
            if (check.padByte != 0) log("Activity $label: unexpected pad byte; parsing may fail", true)

            val parsed = try {
                XiaomiActivityParsers.parse(fileId, bytes)
            } catch (e: Exception) {
                null.also { log("Activity $label (${bytes.size} bytes) could not be parsed: ${e.javaClass.simpleName}", true) }
            }
            when (parsed) {
                is ParsedActivityFile.Imported -> {
                    onFile(parsed.data) // throws: the file stays unacknowledged on the watch
                    samples += parsed.data.samples
                    sleep += parsed.data.sleep
                    imported++
                    log("Activity $label imported (${bytes.size} bytes): ${parsed.data.samples.size} samples, " +
                        "${parsed.data.sleep.size} sleep session(s)", false)
                }
                is ParsedActivityFile.Unsupported -> {
                    unsupported++
                    log("Activity $label (${bytes.size} bytes) not imported: ${parsed.reason}", false)
                }
                null -> failed++
            }
            if (parsed !is ParsedActivityFile.Imported && keepUnimported) {
                kept++
                log("Activity $label kept on the watch (not acknowledged)", false)
                continue
            }
            send(Health.activityFetchAck(bytes.copyOf(XiaomiActivityFileId.SIZE)), "activity file ack")
        }
        onProgress(ActivitySyncProgress(queue.size, queue.size))
        log("Activity sync done: $imported imported, $unsupported unsupported, $failed failed, $kept kept on the watch", failed > 0)
        return ActivitySyncResult(ActivityData(samples, sleep), queue.size, imported, unsupported, failed, kept)
    }

    private suspend fun listFiles(): List<XiaomiActivityFileId> {
        val today = request(Health.activityFetchToday(), "activity ids today")
        val todayIds = XiaomiActivityFileId.decodeList(Health.parseActivityFileIds(today))
            ?: throw DeviceException(ConnectionError.ProtocolError("Activity file list is not a multiple of 7 bytes"))
        val pastIds = try {
            val past = request(Health.activityFetchPast(), "activity ids past")
            XiaomiActivityFileId.decodeList(Health.parseActivityFileIds(past))
                ?: emptyList<XiaomiActivityFileId>().also { log("Past activity file list is not a multiple of 7 bytes; ignored", true) }
        } catch (e: OperationTimeoutException) {
            log("No answer to the past activity file list request; fetching today's files only", true)
            emptyList()
        }
        val all = todayIds + pastIds
        val valid = all.filter { it.isValid }
        val queue = valid.distinct().sorted()
        if (valid.size != all.size) log("Ignored ${all.size - valid.size} activity file id(s) without timestamp and version", false)
        if (queue.size != valid.size) log("Ignored ${valid.size - queue.size} duplicated activity file id(s)", false)
        return queue
    }

    private suspend fun receiveFile(): Received {
        val assembler = ActivityFileAssembler()
        var rejection: String? = null
        while (true) {
            val chunk = withTimeoutOrNull(fileTimeoutMs) { nextChunk() }
                ?: return Received.Failed(rejection ?: "no part for $fileTimeoutMs ms (${assembler.bufferedBytes} bytes buffered)")
            when (val result = assembler.add(chunk)) {
                ActivityFileAssembler.Result.Incomplete -> Unit
                is ActivityFileAssembler.Result.Complete -> return Received.Complete(result.bytes)
                is ActivityFileAssembler.Result.Rejected -> {
                    if (rejection == null) rejection = result.reason
                    if (!assembler.isDiscarding) return Received.Failed(rejection)
                }
            }
        }
    }

    /** Next well-formed part; messages too short for a part header are ignored. */
    private suspend fun nextChunk(): ActivityChunk {
        while (true) {
            val raw = nextMessage()
            ActivityChunk.parse(raw)?.let { return it }
            log("Ignored a ${raw.size}-byte activity message without part header", true)
        }
    }

    companion object {
        /** GB: activity/XiaomiActivityFileFetcher.java:67-73 (5000 ms). */
        const val FILE_TIMEOUT_MS = 5_000L
    }
}
