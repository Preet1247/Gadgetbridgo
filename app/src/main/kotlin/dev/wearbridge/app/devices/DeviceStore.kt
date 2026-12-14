package dev.wearbridge.app.devices

import dev.wearbridge.core.storage.DeviceEntity
import dev.wearbridge.core.storage.HeartRateEntity
import dev.wearbridge.core.storage.WearBridgeDatabase
import kotlinx.coroutines.flow.Flow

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
    override suspend fun forget(address: String) = db.forgetDevice(address)
}
