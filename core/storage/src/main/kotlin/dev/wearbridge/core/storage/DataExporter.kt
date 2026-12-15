package dev.wearbridge.core.storage

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import androidx.room.withTransaction
import dev.wearbridge.core.model.HealthMeasurement
import dev.wearbridge.core.model.MeasurementKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

data class ExportSummary(
    val devices: Int,
    val heartRate: Int,
    val dailySteps: Int,
    val activity: Int,
    val sleep: Int,
    val measurements: Int = 0,
)

/**
 * Human-readable JSON backup of everything in the database. Streams in pages so large histories do
 * not need to fit in memory.
 *
 * Authentication keys are intentionally NOT exported: they are device credentials, and a backup file
 * may end up in places the user does not control. After restoring, keys must be re-entered.
 */
class DataExporter(private val db: WearBridgeDatabase) {

    suspend fun export(out: OutputStream, nowEpochMs: Long): ExportSummary = withContext(Dispatchers.IO) {
        var hr = 0
        var activity = 0
        var measurements = 0
        val devices = db.devices().all()
        val steps = db.health().allDailySteps()
        val sleep = db.health().allSleep()
        val apps = db.notificationApps().all()
        JsonWriter(OutputStreamWriter(out, Charsets.UTF_8)).use { w ->
            w.setIndent(" ")
            w.beginObject()
            w.name("format").value(FORMAT)
            w.name("version").value(VERSION.toLong())
            w.name("exportedAtEpochMs").value(nowEpochMs)
            w.name("note").value("Authentication keys are not included in exports.")

            w.name("devices").beginArray()
            devices.forEach { d ->
                w.beginObject()
                w.name("address").value(d.address)
                w.name("modelId").value(d.modelId)
                w.name("alias").value(d.alias)
                w.name("addedAtEpochMs").value(d.addedAtEpochMs)
                w.name("lastConnectedAtEpochMs").nullableLong(d.lastConnectedAtEpochMs)
                w.name("lastSyncAtEpochMs").nullableLong(d.lastSyncAtEpochMs)
                w.name("autoConnect").value(d.autoConnect)
                w.name("firmwareVersion").value(d.firmwareVersion)
                w.name("lastBatteryPercent").nullableLong(d.lastBatteryPercent?.toLong())
                w.endObject()
            }
            w.endArray()

            w.name("heartRate").beginArray()
            var afterAddress = ""
            var afterTime = Long.MIN_VALUE
            while (true) {
                val page = db.health().heartRatePage(afterAddress, afterTime, PAGE)
                page.forEach { s ->
                    w.beginObject()
                    w.name("address").value(s.address)
                    w.name("t").value(s.timestampEpochSec)
                    w.name("bpm").value(s.bpm.toLong())
                    w.endObject()
                }
                hr += page.size
                if (page.size < PAGE) break
                afterAddress = page.last().address
                afterTime = page.last().timestampEpochSec
            }
            w.endArray()

            w.name("dailySteps").beginArray()
            steps.forEach { s ->
                w.beginObject()
                w.name("address").value(s.address)
                w.name("epochDay").value(s.epochDay)
                w.name("steps").value(s.steps.toLong())
                w.name("updatedAtEpochMs").value(s.updatedAtEpochMs)
                w.endObject()
            }
            w.endArray()

            w.name("activity").beginArray()
            afterAddress = ""
            afterTime = Long.MIN_VALUE
            while (true) {
                val page = db.health().activityPage(afterAddress, afterTime, PAGE)
                page.forEach { s ->
                    w.beginObject()
                    w.name("address").value(s.address)
                    w.name("t").value(s.timestampEpochSec)
                    w.name("steps").nullableLong(s.steps?.toLong())
                    w.name("hr").nullableLong(s.heartRateBpm?.toLong())
                    w.name("kcal").nullableLong(s.caloriesKcal?.toLong())
                    w.name("intensity").nullableLong(s.intensity?.toLong())
                    w.endObject()
                }
                activity += page.size
                if (page.size < PAGE) break
                afterAddress = page.last().address
                afterTime = page.last().timestampEpochSec
            }
            w.endArray()

            w.name("sleep").beginArray()
            sleep.forEach { s ->
                w.beginObject()
                w.name("address").value(s.address)
                w.name("start").value(s.startEpochSec)
                w.name("end").value(s.endEpochSec)
                w.name("stage").value(s.stage)
                w.endObject()
            }
            w.endArray()

            // SpO2 and stress (database version 2). Older WearBridge versions skip this array on import.
            w.name("measurements").beginArray()
            var afterKind = ""
            afterAddress = ""
            afterTime = Long.MIN_VALUE
            while (true) {
                val page = db.health().measurementPage(afterAddress, afterKind, afterTime, PAGE)
                page.forEach { m ->
                    w.beginObject()
                    w.name("address").value(m.address)
                    w.name("kind").value(m.kind)
                    w.name("t").value(m.timestampEpochSec)
                    w.name("value").value(m.value.toLong())
                    if (m.automatic == null) w.name("auto").nullValue() else w.name("auto").value(m.automatic)
                    w.endObject()
                }
                measurements += page.size
                if (page.size < PAGE) break
                afterAddress = page.last().address
                afterKind = page.last().kind
                afterTime = page.last().timestampEpochSec
            }
            w.endArray()

            w.name("notificationApps").beginArray()
            apps.forEach { a ->
                w.beginObject()
                w.name("package").value(a.packageName)
                w.name("enabled").value(a.enabled)
                w.endObject()
            }
            w.endArray()
            w.endObject()
        }
        ExportSummary(devices.size, hr, steps.size, activity, sleep.size, measurements)
    }

    /**
     * Restores an export produced by [export]. Existing rows with the same keys are replaced.
     *
     * The file is untrusted input. It is streamed into the database in pages inside one
     * transaction, so memory use is bounded and a bad file changes nothing. The format marker
     * must come first, as [export] writes it. Field values are range-checked and the total
     * number of rows and the file size are capped. Throws [ImportException] for invalid files.
     */
    suspend fun import(input: InputStream): ExportSummary = withContext(Dispatchers.IO) {
        val counts = IntArray(6)
        try {
            db.withTransaction {
                JsonReader(InputStreamReader(LimitedInputStream(input, MAX_IMPORT_BYTES), Charsets.UTF_8)).use { r ->
                    r.beginObject()
                    if (!r.hasNext() || r.nextName() != "format" || r.peek() != JsonToken.STRING || r.nextString() != FORMAT) {
                        throw ImportException("Not a WearBridge export")
                    }
                    var rows = 0L
                    fun count() { if (++rows > MAX_IMPORT_ROWS) throw ImportException("Export is too large") }
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "version" -> if (r.nextLong() > VERSION) throw ImportException("Export was made by a newer WearBridge version")
                            "devices" -> r.pagedArray(PAGE, { count(); r.obj(::device) }) { page ->
                                page.forEach { db.devices().upsert(it) }; counts[0] += page.size
                            }
                            "heartRate" -> r.pagedArray(PAGE, { count(); r.obj(::heartRate) }) { page ->
                                db.health().insertHeartRate(page); counts[1] += page.size
                            }
                            "dailySteps" -> r.pagedArray(PAGE, { count(); r.obj(::dailySteps) }) { page ->
                                page.forEach { db.health().putDailySteps(it) }; counts[2] += page.size
                            }
                            "activity" -> r.pagedArray(PAGE, { count(); r.obj(::activitySample) }) { page ->
                                db.health().insertActivity(page); counts[3] += page.size
                            }
                            "sleep" -> r.pagedArray(PAGE, { count(); r.obj(::sleepSpan) }) { page ->
                                db.health().insertSleep(page); counts[4] += page.size
                            }
                            "measurements" -> r.pagedArray(PAGE, { count(); r.obj(::measurement) }) { page ->
                                db.health().insertMeasurements(page); counts[5] += page.size
                            }
                            "notificationApps" -> r.pagedArray(PAGE, { count(); r.obj(::notificationApp) }) { page ->
                                page.forEach { db.notificationApps().upsert(it) }
                            }
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                }
            }
        } catch (e: ImportException) {
            throw e
        } catch (e: java.io.IOException) {
            throw ImportException("The file could not be read as a WearBridge export", e)
        } catch (e: IllegalStateException) {
            // JsonReader reports structural errors (wrong token type) as IllegalStateException.
            throw ImportException("The file is not a valid WearBridge export", e)
        } catch (e: NumberFormatException) {
            throw ImportException("The file contains an invalid number", e)
        }
        ExportSummary(counts[0], counts[1], counts[2], counts[3], counts[4], counts[5])
    }

    // --- Row decoding with validation ---------------------------------------------------------

    private fun device(m: Map<String, Any?>) = DeviceEntity(
        address = m.address(), modelId = m.text("modelId"), alias = m.text("alias"),
        addedAtEpochMs = m.time("addedAtEpochMs"),
        lastConnectedAtEpochMs = m.timeOrNull("lastConnectedAtEpochMs"),
        lastSyncAtEpochMs = m.timeOrNull("lastSyncAtEpochMs"),
        autoConnect = m["autoConnect"] as? Boolean ?: true,
        firmwareVersion = (m["firmwareVersion"] as? String)?.also { checkText(it, "firmwareVersion") },
        lastBatteryPercent = m.intOrNull("lastBatteryPercent", 0..100),
    )

    private fun heartRate(m: Map<String, Any?>) = HeartRateEntity(m.address(), m.time("t"), m.int("bpm", 1..300))

    private fun dailySteps(m: Map<String, Any?>) = DailyStepsEntity(
        m.address(), m.long("epochDay", 0L..EPOCH_DAY_MAX), m.int("steps", 0..MAX_STEPS), m.time("updatedAtEpochMs"),
    )

    private fun activitySample(m: Map<String, Any?>) = ActivitySampleEntity(
        m.address(), m.time("t"), m.intOrNull("steps", 0..MAX_STEPS), m.intOrNull("hr", 0..300),
        m.intOrNull("kcal", 0..100_000), m.intOrNull("intensity", 0..10_000),
    )

    private fun sleepSpan(m: Map<String, Any?>): SleepSpanEntity {
        val start = m.time("start")
        val end = m.time("end")
        if (end < start) throw ImportException("Sleep span ends before it starts")
        return SleepSpanEntity(m.address(), start, end, m.text("stage"))
    }

    /** Kind must be a [MeasurementKind] name and the value within that kind's scale. */
    private fun measurement(m: Map<String, Any?>): MeasurementEntity {
        val kind = MeasurementKind.entries.firstOrNull { it.name == m["kind"] } ?: throw ImportException("Unknown measurement kind")
        val auto = m["auto"]
        if (auto != null && auto !is Boolean) throw ImportException("Field auto is not true, false or null")
        return MeasurementEntity(m.address(), kind.name, m.time("t"), m.int("value", HealthMeasurement.rangeOf(kind)), auto as Boolean?)
    }

    private fun notificationApp(m: Map<String, Any?>) =
        NotificationAppEntity(m.text("package"), m["enabled"] as? Boolean ?: false)

    private fun checkText(v: String, k: String): String {
        if (v.length > MAX_TEXT) throw ImportException("Field $k is too long")
        return v
    }

    private fun Map<String, Any?>.text(k: String): String =
        checkText(this[k] as? String ?: throw ImportException("Missing field $k"), k)

    private fun Map<String, Any?>.address(): String {
        val a = text("address")
        if (a.isBlank() || a.length > 64) throw ImportException("Invalid device address")
        return a
    }

    private fun Map<String, Any?>.long(k: String, range: LongRange): Long {
        val v = this[k] as? Long ?: throw ImportException("Missing field $k")
        if (v !in range) throw ImportException("Field $k is out of range")
        return v
    }

    private fun Map<String, Any?>.int(k: String, range: IntRange): Int =
        long(k, range.first.toLong()..range.last.toLong()).toInt()

    private fun Map<String, Any?>.intOrNull(k: String, range: IntRange): Int? =
        if (this[k] == null) null else int(k, range)

    private fun Map<String, Any?>.time(k: String): Long = long(k, 0L..TIME_MAX)

    private fun Map<String, Any?>.timeOrNull(k: String): Long? = if (this[k] == null) null else time(k)

    private fun JsonWriter.nullableLong(v: Long?): JsonWriter = if (v == null) nullValue() else value(v)

    /** Reads a JSON array, handing decoded rows to [flush] in pages of at most [size]. */
    private suspend inline fun <T> JsonReader.pagedArray(size: Int, read: () -> T, flush: (List<T>) -> Unit) {
        val page = ArrayList<T>(size)
        beginArray()
        while (hasNext()) {
            page += read()
            if (page.size == size) { flush(page.toList()); page.clear() }
        }
        endArray()
        if (page.isNotEmpty()) flush(page.toList())
    }

    /** Reads a flat object of primitives into a map, then builds a value from it. */
    private inline fun <T> JsonReader.obj(build: (Map<String, Any?>) -> T): T {
        val m = HashMap<String, Any?>()
        beginObject()
        while (hasNext()) {
            val name = nextName()
            if (m.size >= MAX_FIELDS) throw ImportException("Too many fields in one row")
            m[name] = when (peek()) {
                JsonToken.NULL -> { nextNull(); null }
                JsonToken.BOOLEAN -> nextBoolean()
                JsonToken.NUMBER -> nextLong()
                JsonToken.STRING -> nextString()
                else -> { skipValue(); null }
            }
        }
        endObject()
        return build(m)
    }

    companion object {
        const val FORMAT = "wearbridge-export"
        const val VERSION = 1
        private const val PAGE = 1000

        // Safety limits for untrusted import files (WearBridge choices, generous for real data:
        // ten years of per-minute samples are about 5 million rows).
        private const val MAX_IMPORT_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_IMPORT_ROWS = 20_000_000L
        private const val MAX_TEXT = 512
        private const val MAX_FIELDS = 32
        private const val MAX_STEPS = 1_000_000
        /** 2100-01-01, in ms / days: rejects nonsense timestamps without assuming a clock. */
        private const val TIME_MAX = 4_102_444_800_000L
        private const val EPOCH_DAY_MAX = 47_482L
    }
}

/** An import file that is not a valid WearBridge export. Nothing was changed. */
class ImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Fails reading once more than [limit] bytes were read. */
private class LimitedInputStream(input: InputStream, private val limit: Long) : java.io.FilterInputStream(input) {
    private var count = 0L

    private fun add(n: Int): Int {
        if (n > 0) {
            count += n
            if (count > limit) throw ImportException("Export is too large")
        }
        return n
    }

    override fun read(): Int = super.read().also { if (it >= 0) add(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = add(super.read(b, off, len))
}
