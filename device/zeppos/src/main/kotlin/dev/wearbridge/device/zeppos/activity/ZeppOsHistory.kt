package dev.wearbridge.device.zeppos.activity

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import dev.wearbridge.core.protocol.bytes.ByteReader

/**
 * The kinds of history WearBridge fetches from a Zepp OS watch, in the order GB queues them
 * (GB: service/devices/huami/HuamiSupport.java:1690-1712, `onFetchRecordedData`). Each kind has its
 * own cursor, as GB keeps one per operation (`getLastSyncTimeKey`). Codes:
 * GB: service/devices/huami/operations/fetch/HuamiFetchDataType.java:20-28 (CONFIRMED-SOURCE).
 *
 * GB fetches sports summaries, debug logs, PAI and statistics as well, and heart-rate statistics,
 * sleep respiratory rate and temperature behind its "experimental features" switch (:1715-1729).
 * WearBridge does not fetch those yet (KNOWN_LIMITATIONS ZEPP-13).
 */
enum class ZeppOsHistoryType(
    val code: Int,
    /** Used in the protocol log. */
    val label: String,
    /** Device state key of the cursor: where the next fetch of this kind starts. */
    val cursorKey: String,
    /**
     * Whether a CRC-32 at the end of the data is checked. GB checks it for every kind except
     * activity (AbstractFetchOperation.java:170-172 and 298-307; FetchActivityOperation.java:133-138
     * overrides the check with "Checksum not implemented for activity data, assuming it's valid").
     */
    val checksCrc: Boolean,
) {
    /** HuamiFetchDataType.java:20; FetchActivityOperation.java. */
    ACTIVITY(0x01, "Activity", "zeppos_activity_cursor", checksCrc = false),

    /** HuamiFetchDataType.java:27; FetchStressAutoOperation.java. */
    STRESS_AUTOMATIC(0x13, "Stress (automatic)", "zeppos_stress_auto_cursor", checksCrc = true),

    /** HuamiFetchDataType.java:26; FetchStressManualOperation.java. */
    STRESS_MANUAL(0x12, "Stress (manual)", "zeppos_stress_manual_cursor", checksCrc = true),

    /** HuamiFetchDataType.java:28 (SPO2_NORMAL); FetchSpo2NormalOperation.java. */
    SPO2(0x25, "SpO2", "zeppos_spo2_cursor", checksCrc = true),
}

/**
 * What one fetch round of a [ZeppOsHistoryType] contained. [lastEpochSec] is the time GB's
 * `handleActivityData` leaves in its timestamp (the last record, or the start when there is none); the
 * next round starts a minute later (AbstractRepeatingFetchOperation.java:87-88).
 */
class ZeppOsRound(val data: ActivityData, val lastEpochSec: Long, val records: Int)

/**
 * Parsers for the data of each [ZeppOsHistoryType]. Each returns null where GB's `handleActivityData`
 * returns false (the round failed and is kept on the watch). Health data: never log values.
 */
object ZeppOsHistoryParser {
    fun parse(type: ZeppOsHistoryType, bytes: ByteArray, startEpochSec: Long): ZeppOsRound? = when (type) {
        ZeppOsHistoryType.ACTIVITY -> activity(bytes, startEpochSec)
        ZeppOsHistoryType.STRESS_AUTOMATIC -> stressAutomatic(bytes, startEpochSec)
        ZeppOsHistoryType.STRESS_MANUAL -> stressManual(bytes, startEpochSec)
        ZeppOsHistoryType.SPO2 -> spo2(bytes, startEpochSec)
    }

    private fun activity(bytes: ByteArray, startEpochSec: Long): ZeppOsRound? {
        val minutes = ZeppOsActivityParser.minutes(bytes, startEpochSec) ?: return null
        val data = ActivityData(ZeppOsActivityParser.samples(minutes), ZeppOsActivityParser.sleep(minutes))
        return ZeppOsRound(data, minutes.lastOrNull()?.epochSec ?: startEpochSec, minutes.size)
    }

    /** "No reading" in the automatic stress data (FetchStressAutoOperation.java:63-66, `b == -1`). */
    const val STRESS_NONE = 0xFF

    /**
     * One byte per minute from the start, 0xFF for none (FetchStressAutoOperation.java:59-88).
     * Deviation: GB stores any other value; WearBridge drops values above the 0..100 scale GB's
     * comment gives (:68-71). Every byte is a minute, so the cursor moves past all of them: GB's
     * timestamp ends on the last byte's minute (:82, :85).
     */
    private fun stressAutomatic(bytes: ByteArray, startEpochSec: Long): ZeppOsRound {
        val readings = bytes.indices.mapNotNull { i ->
            val v = bytes[i].toInt() and 0xFF
            if (v == STRESS_NONE || v !in HealthMeasurement.rangeOf(MeasurementKind.STRESS)) null
            else HealthMeasurement(MeasurementKind.STRESS, startEpochSec + 60L * i, v, automatic = true)
        }
        val last = if (bytes.isEmpty()) startEpochSec else startEpochSec + 60L * (bytes.size - 1)
        return ZeppOsRound(ActivityData(measurements = readings), last, bytes.size)
    }

    /** Bytes per manual stress record: `u32 LE time (s) | u8 stress` (FetchStressManualOperation.java:72-80). */
    const val STRESS_MANUAL_RECORD = 5

    /** Records of [STRESS_MANUAL_RECORD] bytes; any other size fails the round (:62-65). */
    private fun stressManual(bytes: ByteArray, startEpochSec: Long): ZeppOsRound? {
        if (bytes.size % STRESS_MANUAL_RECORD != 0) return null
        val r = ByteReader(bytes)
        val readings = mutableListOf<HealthMeasurement>()
        var last = startEpochSec
        while (r.hasRemaining()) {
            val time = r.u32le()
            val v = r.u8()
            last = time // GB moves its timestamp to every record, the last one wins (:80).
            if (v in HealthMeasurement.rangeOf(MeasurementKind.STRESS)) {
                readings += HealthMeasurement(MeasurementKind.STRESS, time, v, automatic = false)
            }
        }
        return ZeppOsRound(ActivityData(measurements = readings), last, bytes.size / STRESS_MANUAL_RECORD)
    }

    /** The only SpO2 data version GB reads (FetchSpo2NormalOperation.java:68-72). */
    const val SPO2_VERSION = 2

    /**
     * Bytes per SpO2 record: `u32 LE time (s) | u8 value | 60 bytes GB does not read`
     * (FetchSpo2NormalOperation.java:76-85).
     */
    const val SPO2_RECORD = 65

    /**
     * `u8 version | record...` (FetchSpo2NormalOperation.java:60-97). The top bit of the value byte
     * marks an automatic reading, the low seven bits are the percentage (:78-80). A size that is not
     * 1 + 65 n (:61-64), or a version other than 2, fails the round. Deviations: GB stores any value;
     * WearBridge drops values outside 1..100 (0 is what GB's Xiaomi SpO2 reader treats as "no
     * reading", devices/xiaomi/XiaomiSpo2SampleProvider.java:32-34). GB reads the time as a signed
     * 32-bit number (:77), WearBridge as unsigned; they differ only after 2038.
     */
    private fun spo2(bytes: ByteArray, startEpochSec: Long): ZeppOsRound? {
        if (bytes.isEmpty() || (bytes.size - 1) % SPO2_RECORD != 0) return null
        val r = ByteReader(bytes)
        if (r.u8() != SPO2_VERSION) return null
        val readings = mutableListOf<HealthMeasurement>()
        var last = startEpochSec
        while (r.hasRemaining()) {
            val time = r.u32le()
            val raw = r.u8()
            r.skip(SPO2_RECORD - 5)
            last = time
            val value = raw and 0x7F
            if (value in HealthMeasurement.rangeOf(MeasurementKind.SPO2)) {
                readings += HealthMeasurement(MeasurementKind.SPO2, time, value, automatic = raw and 0x80 != 0)
            }
        }
        return ZeppOsRound(ActivityData(measurements = readings), last, (bytes.size - 1) / SPO2_RECORD)
    }
}
