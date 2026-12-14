package dev.wearbridge.core.storage

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

data class ExportSummary(val devices: Int, val heartRate: Int, val dailySteps: Int, val activity: Int, val sleep: Int)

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
            var offset = 0
            while (true) {
                val page = db.health().heartRatePage(PAGE, offset)
                page.forEach { s ->
                    w.beginObject()
                    w.name("address").value(s.address)
                    w.name("t").value(s.timestampEpochSec)
                    w.name("bpm").value(s.bpm.toLong())
                    w.endObject()
                }
                hr += page.size
                if (page.size < PAGE) break
                offset += PAGE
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
            offset = 0
            while (true) {
                val page = db.health().activityPage(PAGE, offset)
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
                offset += PAGE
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
        ExportSummary(devices.size, hr, steps.size, activity, sleep.size)
    }

    /** Restores an export produced by [export]. Existing rows with the same keys are replaced. */
    suspend fun import(input: InputStream): ExportSummary = withContext(Dispatchers.IO) {
        val devices = mutableListOf<DeviceEntity>()
        val hr = mutableListOf<HeartRateEntity>()
        val steps = mutableListOf<DailyStepsEntity>()
        val activity = mutableListOf<ActivitySampleEntity>()
        val sleep = mutableListOf<SleepSpanEntity>()
        val apps = mutableListOf<NotificationAppEntity>()
        var format: String? = null
        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "format" -> format = r.nextString()
                    "version" -> require(r.nextInt() <= VERSION) { "Export was made by a newer WearBridge version" }
                    "devices" -> r.array { devices += r.obj { m ->
                        DeviceEntity(
                            address = m.str("address"), modelId = m.str("modelId"), alias = m.str("alias"),
                            addedAtEpochMs = m.long("addedAtEpochMs"),
                            lastConnectedAtEpochMs = m.longOrNull("lastConnectedAtEpochMs"),
                            lastSyncAtEpochMs = m.longOrNull("lastSyncAtEpochMs"),
                            autoConnect = m["autoConnect"] as? Boolean ?: true,
                            firmwareVersion = m["firmwareVersion"] as? String,
                            lastBatteryPercent = m.longOrNull("lastBatteryPercent")?.toInt(),
                        )
                    } }
                    "heartRate" -> r.array { hr += r.obj { m -> HeartRateEntity(m.str("address"), m.long("t"), m.long("bpm").toInt()) } }
                    "dailySteps" -> r.array { steps += r.obj { m ->
                        DailyStepsEntity(m.str("address"), m.long("epochDay"), m.long("steps").toInt(), m.long("updatedAtEpochMs"))
                    } }
                    "activity" -> r.array { activity += r.obj { m ->
                        ActivitySampleEntity(m.str("address"), m.long("t"), m.longOrNull("steps")?.toInt(), m.longOrNull("hr")?.toInt(),
                            m.longOrNull("kcal")?.toInt(), m.longOrNull("intensity")?.toInt())
                    } }
                    "sleep" -> r.array { sleep += r.obj { m -> SleepSpanEntity(m.str("address"), m.long("start"), m.long("end"), m.str("stage")) } }
                    "notificationApps" -> r.array { apps += r.obj { m -> NotificationAppEntity(m.str("package"), m["enabled"] as? Boolean ?: false) } }
                    else -> r.skipValue()
                }
            }
            r.endObject()
        }
        require(format == FORMAT) { "Not a WearBridge export" }
        db.withTransaction {
            devices.forEach { db.devices().upsert(it) }
            hr.chunked(PAGE).forEach { db.health().insertHeartRate(it) }
            steps.forEach { db.health().putDailySteps(it) }
            activity.chunked(PAGE).forEach { db.health().insertActivity(it) }
            sleep.chunked(PAGE).forEach { db.health().insertSleep(it) }
            apps.forEach { db.notificationApps().upsert(it) }
        }
        ExportSummary(devices.size, hr.size, steps.size, activity.size, sleep.size)
    }

    private fun JsonWriter.nullableLong(v: Long?): JsonWriter = if (v == null) nullValue() else value(v)

    private inline fun JsonReader.array(each: () -> Unit) {
        beginArray()
        while (hasNext()) each()
        endArray()
    }

    /** Reads a flat object of primitives into a map, then builds a value from it. */
    private inline fun <T> JsonReader.obj(build: (Map<String, Any?>) -> T): T {
        val m = HashMap<String, Any?>()
        beginObject()
        while (hasNext()) {
            val name = nextName()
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

    private fun Map<String, Any?>.str(k: String): String = this[k] as? String ?: error("Missing field $k")
    private fun Map<String, Any?>.long(k: String): Long = this[k] as? Long ?: error("Missing field $k")
    private fun Map<String, Any?>.longOrNull(k: String): Long? = this[k] as? Long

    companion object {
        const val FORMAT = "wearbridge-export"
        const val VERSION = 1
        private const val PAGE = 1000
    }
}
