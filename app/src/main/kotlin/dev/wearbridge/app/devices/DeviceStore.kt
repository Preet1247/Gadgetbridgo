package dev.wearbridge.app.devices

import dev.wearbridge.core.model.ActivityData
import dev.wearbridge.core.storage.DeviceEntity
import dev.wearbridge.core.storage.HeartRateEntity
import dev.wearbridge.core.storage.WearBridgeDatabase
import kotlinx.coroutines.flow.Flow
import java.time.ZoneId

/** The persistence [DeviceManager] needs; narrow so the manager can be tested without Android. */
interface DeviceStore {
    fun observeDevices(): Flow<List<DeviceEntity>>
    suspend fun upsert(device: DeviceEntity)
    suspend fun setLastConnected(address: String, epochMs: Long)
    suspend fun setLastSync(address: String, epochMs: Long)
    suspend fun setBattery(address: String, percent: Int)
    suspend fun setFirmware(address: String, firmware: String)
    suspend fun setAutoConnect(address: String, enabled: Boolean)
    suspend fun setAlias(address: String, alias: String)
    suspend fun recordHeartRate(address: String, epochSec: Long, bpm: Int)
    suspend fun recordDailySteps(address: String, epochDay: Long, steps: Int, nowEpochMs: Long)

    /**
     * Stores activity history synced from the wearable, all or nothing: per-minute samples (and their
     * heart-rate readings), the step totals of the local days in [zone] they touch, sleep sessions, and
     * SpO2 and stress readings.
     */
    suspend fun saveActivity(address: String, data: ActivityData, zone: ZoneId, nowEpochMs: Long)
    suspend fun forget(address: String)
}

class RoomDeviceStore(private val db: WearBridgeDatabase) : DeviceStore {
    override fun observeDevices() = db.devices().observeAll()
    override suspend fun upsert(device: DeviceEntity) = db.devices().upsert(device)
    override suspend fun setLastConnected(address: String, epochMs: Long) = db.devices().setLastConnected(address, epochMs)
    override suspend fun setLastSync(address: String, epochMs: Long) = db.devices().setLastSync(address, epochMs)
    override suspend fun setBattery(address: String, percent: Int) = db.devices().setBattery(address, percent)
    override suspend fun setFirmware(address: String, firmware: String) = db.devices().setFirmware(address, firmware)
    override suspend fun setAutoConnect(address: String, enabled: Boolean) = db.devices().setAutoConnect(address, enabled)
    override suspend fun setAlias(address: String, alias: String) = db.devices().setAlias(address, alias)
    override suspend fun recordHeartRate(address: String, epochSec: Long, bpm: Int) =
        db.health().insertHeartRate(listOf(HeartRateEntity(address, epochSec, bpm)))
    override suspend fun recordDailySteps(address: String, epochDay: Long, steps: Int, nowEpochMs: Long) =
        db.health().recordDailySteps(address, epochDay, steps, nowEpochMs)

    override suspend fun saveActivity(address: String, data: ActivityData, zone: ZoneId, nowEpochMs: Long) {
        if (data.isEmpty) return
        db.inTransaction {
            val health = db.health()
            if (data.samples.isNotEmpty()) {
                health.insertActivity(ActivityRows.samples(address, data.samples))
                val heartRates = ActivityRows.heartRates(address, data.samples)
                if (heartRates.isNotEmpty()) health.insertHeartRate(heartRates)
                // A day's total is the sum of its stored minutes; recordDailySteps keeps the higher of
                // that and the live running total the device reported.
                for (day in ActivityRows.stepDays(data.samples, zone)) {
                    val steps = health.activityStepsBetween(address, day.fromEpochSec, day.toEpochSec)
                    health.recordDailySteps(address, day.epochDay, steps, nowEpochMs)
                }
            }
            for (session in data.sleep) {
                val spans = ActivityRows.sleepSpans(address, session)
                if (spans.isNotEmpty()) health.replaceSleepSession(address, session.startEpochSec, session.endEpochSec, spans)
            }
            if (data.measurements.isNotEmpty()) health.insertMeasurements(ActivityRows.measurements(address, data.measurements))
        }
    }

    override suspend fun forget(address: String) = db.forgetDevice(address)
}
