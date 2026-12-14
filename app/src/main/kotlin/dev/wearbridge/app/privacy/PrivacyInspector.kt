package dev.wearbridge.app.privacy

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import dev.wearbridge.app.service.BootReceiver
import dev.wearbridge.core.security.KeystoreSecretStore
import dev.wearbridge.core.storage.WearBridgeDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class DeclaredPermission(val name: String, val granted: Boolean)

data class StorageUsage(
    val databaseBytes: Long,
    val settingsBytes: Long,
    val secretsBytes: Long,
    val heartRateSamples: Int,
    val dailyStepRows: Int,
    val activitySamples: Int,
    val sleepSpans: Int,
)

data class PrivacyReport(
    /** Exactly what this installed build declares (merged manifest, including libraries). */
    val declared: List<DeclaredPermission>,
    /** False for every WearBridge build: verified from the installed package, not assumed. */
    val declaresInternet: Boolean,
    val notificationAccess: Boolean,
    val bootReceiverEnabled: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val storage: StorageUsage,
)

/** Reads the facts shown in the privacy dashboard from the system, so they cannot drift from reality. */
class PrivacyInspector(private val context: Context, private val db: WearBridgeDatabase) {

    suspend fun report(): PrivacyReport = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val info: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        }
        val names = info.requestedPermissions.orEmpty()
        val flags = info.requestedPermissionsFlags ?: IntArray(names.size)
        val declared = names.mapIndexed { i, name ->
            DeclaredPermission(name, flags.getOrElse(i) { 0 } and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0)
        }.sortedBy { it.name }

        val power = context.getSystemService(PowerManager::class.java)
        val boot = pm.getComponentEnabledSetting(ComponentName(context, BootReceiver::class.java)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        PrivacyReport(
            declared = declared,
            declaresInternet = names.contains("android.permission.INTERNET"),
            notificationAccess = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
            bootReceiverEnabled = boot,
            ignoringBatteryOptimizations = power?.isIgnoringBatteryOptimizations(context.packageName) == true,
            storage = storage(),
        )
    }

    private suspend fun storage(): StorageUsage {
        val dbFile = context.getDatabasePath(WearBridgeDatabase.FILE_NAME)
        val dbBytes = listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm")).sumOf { it.length() }
        val settingsBytes = File(context.filesDir, "datastore").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val secretsBytes = File(prefsDir, KeystoreSecretStore.PREFS_FILE + ".xml").length()
        val h = db.health()
        return StorageUsage(dbBytes, settingsBytes, secretsBytes, h.heartRateCount(), h.dailyStepsCount(), h.activityCount(), h.sleepCount())
    }
}
