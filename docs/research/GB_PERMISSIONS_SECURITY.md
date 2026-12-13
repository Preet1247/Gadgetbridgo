# Gadgetbridge permissions, network and security audit (input for WearBridge)

Reference: `/home/user/freeyourgadget/gadgetbridge`, HEAD `a0948ee` (v0.83.0, 2024-12-22), AGPL-3.0. Read-only analysis.
All paths below are relative to `app/src/` unless stated. `J/` = `main/java/nodomain/freeyourgadget/gadgetbridge/`.
Build facts: `minSdk 21`, `compileSdk 34`, `targetSdk 34` (`app/build.gradle:77-79`, banglejs flavor `:117`). `allowBackup="false"` (`main/AndroidManifest.xml:112`).

Manifests present: only two: `main/AndroidManifest.xml` and `banglejs/AndroidManifest.xml`. The flavors `mainline`, `nightly`, `nopebble`, `banglejsNightly` contain only `res/`. There is no debug-specific manifest.

---------------------------------------------------------------------------

## 1. Manifest inventory

### 1.1 `<uses-permission>` (main manifest, all flavors)

Line numbers refer to `main/AndroidManifest.xml`.

| Line | Permission | Flags |
|---|---|---|
| 11-12 | `BLUETOOTH` | `maxSdkVersion=30` |
| 13-14 | `BLUETOOTH_ADMIN` | `maxSdkVersion=30` |
| 16 | `BLUETOOTH_SCAN` | NO `usesPermissionFlags="neverForLocation"` |
| 18 | `BLUETOOTH_CONNECT` | - |
| 19 | `ACCESS_COARSE_LOCATION` | no maxSdk |
| 22 | `ACCESS_FINE_LOCATION` | no maxSdk |
| 23 | `ACCESS_BACKGROUND_LOCATION` | - |
| 25 | `READ_CALL_LOG` | - |
| 26 | `READ_PHONE_STATE` | - |
| 27 | `PROCESS_OUTGOING_CALLS` | deprecated since API 29 |
| 28 | `ACCESS_NOTIFICATION_POLICY` | special (DND access) |
| 29 | `CALL_PHONE` | - |
| 30 | `ANSWER_PHONE_CALLS` | - |
| 31 | `RECEIVE_SMS` | - |
| 32 | `SEND_SMS` | - |
| 33 | `READ_CONTACTS` | - |
| 36 | `SCHEDULE_EXACT_ALARM` | - |
| 39 | `WAKE_LOCK` | - |
| 42-43 | `me.hackerchick.catima.READ_CARDS`, `me.hackerchick.catima.debug.READ_CARDS` | third-party (Catima loyalty card app) |
| 45-46 | `READ_EXTERNAL_STORAGE` | `maxSdkVersion=32` |
| 47 | `READ_CALENDAR` | - |
| 48-50 | `MEDIA_CONTENT_CONTROL` | `tools:ignore="ProtectedPermissions"` (signature/system only) |
| 57 | `com.termux.permission.RUN_COMMAND` | third-party, manual grant |
| 60 | `RECEIVE_BOOT_COMPLETED` | - |
| 61 | `FOREGROUND_SERVICE` | - |
| 62 | `FOREGROUND_SERVICE_CONNECTED_DEVICE` | API 34+ |
| 63 | `FOREGROUND_SERVICE_SPECIAL_USE` | API 34+ |
| 64 | `REQUEST_COMPANION_RUN_IN_BACKGROUND` | - |
| 67 | `VIBRATE` | - |
| 70-74 | `cyanogenmod.permission.ACCESS_WEATHER_MANAGER`, `cyanogenmod.permission.READ_WEATHER`, `lineageos.permission.ACCESS_WEATHER_MANAGER`, `lineageos.permission.READ_WEATHER`, `org.omnirom.omnijaws.READ_WEATHER` | third-party (ROM weather providers) |
| 77 | `SYSTEM_ALERT_WINDOW` | special ("display over other apps") |
| 79 | `CAMERA` | - |
| 88-89 | `QUERY_ALL_PACKAGES` | `tools:ignore="QueryAllPackagesPermission"` |
| 92 | `POST_NOTIFICATIONS` | API 33+ |

Not declared in the main manifest: `INTERNET` (only present as a comment at lines 5-7, "Comment in for testing Pebble Emulator"), `ACCESS_NETWORK_STATE`, `BLUETOOTH_ADVERTISE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_*`, `MANAGE_EXTERNAL_STORAGE`, `USE_EXACT_ALARM`.

`banglejs/AndroidManifest.xml` (merged only into the `banglejs` flavor, applicationId suffix `.banglejs`): adds `INTERNET` and `ACCESS_NETWORK_STATE`.
`BuildConfig.INTERNET_ACCESS` is `false` by default (`app/build.gradle:86`) and `true` for banglejs (`:116`).

### 1.2 `<uses-feature>` (`main/AndroidManifest.xml:94-108`)

| Feature | required |
|---|---|
| `android.hardware.bluetooth` | **true** |
| `android.hardware.bluetooth_le` | false |
| `android.hardware.telephony` | false |
| `android.software.companion_device_setup` | false |
| `android.hardware.camera` | false |

### 1.3 Custom permissions defined by GB

None. No `<permission>` element exists. The manifest only *uses* foreign custom permissions (Catima, Termux, CM/Lineage/OmniJaws weather). No `<queries>` element is used; instead `QUERY_ALL_PACKAGES` is declared.

### 1.4 Exported components

Only components with `android:exported="true"` or an intent-filter are listed. All other activities have no filter and (targetSdk 34) are non-exported.

| Component | Type | Intent filter | Protection / note |
|---|---|---|---|
| `ControlCenterv2` (L139-152) | activity | MAIN/LAUNCHER | launcher, normal |
| `FwAppInstallerActivity` (L230-~300) | activity | VIEW (`*/*`, `application/octet-stream`, `application/zip`, `application/x-zip-compressed`, `file` scheme) and SEND (`*/*`) | exported, no permission. Takes files from any app (firmware / watchface install). Install prompts the user, but parsing happens on untrusted files. |
| `GpxReceiverActivity` (L~690) | activity | SEND, SEND_MULTIPLE `*/*` | exported. Parses GPX from any app. |
| `TextReceiverActivity` (L~700) | activity | SEND `text/plain` | exported ("share text to watch") |
| `ExternalPebbleJSActivity` | activity | VIEW, scheme `gadgetbridge` | exported deep link used by Pebble app config pages (`gadgetbridge://...`). Runs JS in a WebView with `addJavascriptInterface` (`activities/ExternalPebbleJSActivity.java:196-197`). |
| `WeatherNotificationConfig` | activity | `ru.gelin.android.weather.notification.ACTION_WEATHER_SKIN_PREFERENCES` | exported |
| `OpenTracksController` | activity | none (exported) | exported with no filter. Reachable by explicit intent. |
| `CyclingLiveDataActivity`, `um25.DataActivity`, `supercars.ControlActivity`, `marstek.SolarEquipmentStatusActivity`, `binary_sensor.DataActivity` | activities | none | `exported=true` (explicit-intent only). Unnecessary exposure. |
| `qhybrid.*` (QHybridConfigActivity, QHybridAppChoserActivity, HRConfigActivity, ImageEditActivity, FileManagementActivity, AppsManagementActivity) | activities | none | `exported=true` |
| `SleepAsAndroidReceiver` (L122-138) | receiver | 11 `com.urbandroid.sleep.watch.*` actions (START_TRACKING, STOP_TRACKING, SET_PAUSE, SET_SUSPENDED, SET_BATCH_SIZE, START_ALARM, STOP_ALARM, UPDATE_ALARM, SHOW_NOTIFICATION, HINT, CHECK_CONNECTED) | exported, no permission. Gated only by pref `pref_key_sleepasandroid_enable` (`J/externalevents/sleepasandroid/SleepAsAndroidReceiver.java:19`). Any app can send these. |
| `WeatherNotificationReceiver` | receiver | `ru.gelin.android.weather.notification.ACTION_WEATHER_UPDATE_2` | exported, no permission; parcelable extra is deserialized (`J/externalevents/WeatherNotificationReceiver.java:45-50`) |
| `BluetoothStateChangeReceiver` | receiver | BT adapter STATE_CHANGED, CONNECTION_STATE_CHANGED, ACL_CONNECTED/DISCONNECTED/DISCONNECT_REQUESTED | exported, `permission="BLUETOOTH,BLUETOOTH_ADMIN"` (L541). Note: `android:permission` with a comma-separated list is not valid, so the effective protection is dubious. Only system broadcasts are expected, so exported is not needed. |
| `AutoStartReceiver` | receiver | BOOT_COMPLETED, MY_PACKAGE_REPLACED | `exported=false`, `permission=RECEIVE_BOOT_COMPLETED` |
| `GenericWeatherReceiver`, `GBMusicControlReceiver`, `GBCallControlReceiver`, `PeriodicExporter`, `SleepAlarmWidget`, `Widget` | receivers | internal actions | `exported=false` |
| `NotificationListener` (L467-480) | service | `android.service.notification.NotificationListenerService` | `permission=BIND_NOTIFICATION_LISTENER_SERVICE`, `exported=false`, `foregroundServiceType=specialUse` |
| `NotificationCollectorMonitorService` (L481) | service | none | `foregroundServiceType=specialUse`; started from `GBApplication.java:270` |
| `DeviceCommunicationService` (L488) | service | none | `foregroundServiceType=connectedDevice` |
| `PineTimeDFUService` | service | none | `connectedDevice` |
| `BLEScanService` | service | none | `exported=false`, `connectedDevice` |
| `PebbleContentProvider` (L717-720) | provider | authority `com.getpebble.android.provider` | `exported=true`, no permission. Read-only (query only). Leaks "connected / PebbleKit allowed / firmware string" to any app. Low sensitivity. |
| `FileProvider` (L722-730) | provider | authority `${applicationId}.screenshot_provider` | `exported=false`, `grantUriPermissions=true`. Paths (`res/xml/shared_paths.xml`): `external-path path="."` (the entire external storage root, over-broad), `files-path path="./"` (the entire internal files dir), `cache-path raw/` and `gpx/`. |

### 1.5 Dynamically registered receivers (not in the manifest, all `RECEIVER_EXPORTED`)

`J/service/DeviceCommunicationService.java:510-527` (always, while the service lives) and `:1344-1445` (when a device is initialized):

| Action(s) | Class | Gate | Lines |
|---|---|---|---|
| `nodomain.freeyourgadget.gadgetbridge.BLUETOOTH_CONNECT/DISCONNECT` | `bluetoothCommandReceiver` | pref `prefs_key_allow_bluetooth_intent_api` (`:316-322`) | `:518-520` |
| `nodomain.freeyourgadget.gadgetbridge.command.DEVICE_SETTINGS` | `DeviceSettingsReceiver` | per-device pref `third_party_apps_set_settings` (`J/externalevents/DeviceSettingsReceiver.java:~75`) | `:522-524` |
| `...command.ACTIVITY_SYNC`, `TRIGGER_EXPORT`, `DEBUG_SEND_NOTIFICATION`, `DEBUG_INCOMING_CALL`, `DEBUG_END_CALL`, `DEBUG_SET_DEVICE_ADDRESS`, `DEBUG_TEST_NEW_FUNCTION` | `IntentApiReceiver` | prefs `intent_api_allow_activity_sync`, `intent_api_allow_trigger_export`, `intent_api_allow_debug_commands` (default false) (`J/externalevents/IntentApiReceiver.java:71-170`) | `:526` |
| `GB_RECONNECT` | `AutoConnectIntervalReceiver` | none | `:515` |
| `GB_UPDATE_WEATHER` | `LineageOsWeatherReceiver` / `CMWeatherReceiver` | none | `:1408-1413` |
| `de.kaffeemitkoffein.broadcast.WEATHERDATA` | `TinyWeatherForecastGermanyReceiver` | none | `:1418` |
| `...ACTION_GENERIC_WEATHER` | `GenericWeatherReceiver` | none | `:1422` |
| `com.getpebble.action.SEND_NOTIFICATION` | `PebbleReceiver` | pref `notification_mode_pebblemsg` (default `when_screen_off`), app blacklist (`J/externalevents/PebbleReceiver.java:40-60`) | `:1352` |
| `...MUTE_CALL` (plus system `PHONE_STATE`, `NEW_OUTGOING_CALL`) | `PhoneCallReceiver` | any app can send `MUTE_CALL` while the phone rings (`J/externalevents/PhoneCallReceiver.java:55-63` sets ringer to SILENT) | `:1344` |
| `android.provider.Telephony.SMS_RECEIVED` | `SMSReceiver` | system broadcast | `:1348` |
| music player actions | `MusicPlaybackReceiver` | none | `:1360` |
| `TIME_SET`, `TIMEZONE_CHANGED`, `ACTION_DST_CHANGED_OR_PERIODIC_SYNC` | `TimeChangeReceiver` | | `:1368` |
| alarm-clock app actions | `AlarmClockReceiver` | | `:1384` |
| `com.banglejs.uart.tx` | `BangleJSDeviceSupport.globalUartReceiver` | per-device pref `PREF_DEVICE_INTENTS` (`J/service/devices/banglejs/BangleJSDeviceSupport.java:292-327`) | `:327` |
| BLE API `...READ` / `...WRITE` characteristic | `BleIntentApi` | per-device pref `prefs_device_ble_api_characteristic_read_write` (default false), optional package filter | `J/service/btle/BleIntentApi.java:176-190` |
| Qhybrid/Flipper/Pebble-kit command intents | various | | `QHybridSupport.java:397`, `FlipperZeroSupport.java:129`, `PebbleKitSupport.java:136` |

`RECEIVER_EXPORTED` was applied almost everywhere, including receivers that only need system broadcasts (`ACL_CONNECTED`, `BOND_STATE_CHANGED`, `ACTION_TIME_TICK`, `USER_PRESENT`). For system broadcasts `RECEIVER_NOT_EXPORTED` is sufficient and safer.

---------------------------------------------------------------------------

## 2. Permission-by-permission analysis

Legend: M = mandatory for core function, O = optional (feature-specific), A = avoidable by WearBridge.
"Denied" is what GB actually does.

| Permission | (a) Why | (b) Used by | (c) | (d) Avoidable? | (e) Android versions | (f) If denied |
|---|---|---|---|---|---|---|
| `BLUETOOTH` | legacy BT API | all BT code | M on <=30 | no, but cap at 30 | `maxSdk=30` (L11) | install-time, cannot be denied |
| `BLUETOOTH_ADMIN` | legacy discovery / pairing | same | M on <=30 | cap at 30 | `maxSdk=30` (L13) | install-time |
| `BLUETOOTH_SCAN` | LE scan for discovery (`DiscoveryActivityV2`, `BLEScanService` background scan for auto-reconnect) | `activities/discovery/DiscoveryActivityV2.java:353-560`, `J/service/btle/BLEScanService.java` | M for pairing and scan-based reconnect | no. Add `neverForLocation` (GB does not, so on 12+ Android ties scan results to location) | API 31+. Runtime. | Discovery shows toasts `error_no_bluetooth_scan` and asks again (`DiscoveryActivityV2.java:556-585`). On API 34 the FGS refuses to start if `BLUETOOTH_SCAN` is denied (`DeviceCommunicationService.java:1239`). |
| `BLUETOOTH_CONNECT` | connect/bond to paired devices, GATT, SPP, read names | everything (`BtLEQueue`, `BtClassicIoThread`, `DeviceManager`, `BondingUtil`) | M | no | API 31+. Runtime. | Requested together with SCAN in `PermissionsUtils` (`:107-113`) and Discovery. Without it nothing connects. |
| `BLUETOOTH_ADVERTISE` | not declared and not used (grep: no `BluetoothLeAdvertiser`) | - | - | n/a | API 31+ | - |
| `ACCESS_COARSE_LOCATION` | required with FINE on <=30 for BLE scan; also "get my location" button in Settings (`SettingsActivity.java:215-221`) | Discovery, Settings | M for scan on <=30 | cap `maxSdk=30` when only scanning | runtime | Discovery requests both coarse+fine together (`DiscoveryActivityV2.java:530-545`) |
| `ACCESS_FINE_LOCATION` | scan on API 29-30 needs FINE; also GPS-forwarding to watches (`J/externalevents/gps/GBLocationService.java`; Bangle.js, Huami, Xiaomi), weather location | Discovery, `GBLocationService` | M on <=30 for scan, O otherwise | yes on 31+ with `neverForLocation` | runtime, API 23+ | Discovery shows `error_no_location_access`; also GB insists that the system location switch is ON (`DiscoveryActivityV2.java:589-600`, even on 12+ where it is unnecessary if `neverForLocation` was set) |
| `ACCESS_BACKGROUND_LOCATION` | claimed need for background BLE scanning on <=30, and GPS forwarding | requested by Welcome/Permissions flow (`PermissionsUtils.java:~86-93`, `:297-305` dialog) and Discovery (`DiscoveryActivityV2.java:548-553`) | O | yes. Not needed for BLE scan on 31+, and on <=30 only background scan filtered / foreground service scanning is fine | API 29+. Separate prompt on API 30+ (settings screen) | Listed as "required" in the permissions screen, so user keeps getting nagged (see section 3) |
| `POST_NOTIFICATIONS` | show FGS notification, error notifications | `util/GB.java` notification channels, `PermissionsUtils.java:115` | M effectively (FGS notification hidden if denied but FGS still runs) | no for FGS visibility | API 33+ runtime | Service still runs, notification not visible. GB lists it as required. |
| `RECEIVE_BOOT_COMPLETED` | start on boot and reconnect | `AutoStartReceiver` (`J/externalevents/AutoStartReceiver.java:34-45`), pref `general_autostartonboot` default **true** (`util/GBPrefs.java:51,56`) | O | optional | none | n/a (normal permission) |
| `FOREGROUND_SERVICE` | keep connection alive | `DeviceCommunicationService.startForeground` (`:1234-1245`), `BLEScanService` (`:217-223`) | M | no | API 28+ | normal |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | FGS type `connectedDevice` for `DeviceCommunicationService`, `BLEScanService`, `PineTimeDFUService` | manifest L488-500 | M | no | API 34+. Requires one of the BT runtime perms (CONNECT/SCAN/ADVERTISE) to be granted at `startForeground` time | `DeviceCommunicationService.startForeground` returns without starting if `BLUETOOTH_SCAN` is denied on API 34 (`:1239-1240`) |
| `FOREGROUND_SERVICE_SPECIAL_USE` | FGS type `specialUse` for `NotificationListener` and `NotificationCollectorMonitorService` (`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` text, L471-486) | | O | yes. A `NotificationListenerService` is bound by the system and does not need to be a foreground service. `specialUse` triggers extra Play review. | API 34+ | normal |
| `REQUEST_COMPANION_RUN_IN_BACKGROUND` | lets associated companion apps run in the background | `util/BondingUtil.java` (`CompanionDeviceManager` association, L28, L293-314) | O | partly | API 26+ (companion device) | falls back to regular bonding (`BondingUtil.java:311-314`) |
| `WAKE_LOCK` | wake locks for time sync and notification handling | `PowerManager` users: `NotificationListener`, `SMSReceiver`, `PebbleReceiver`, `GoogleMapsNotificationHandler`, `AndroidUtils` | O (normal) | mostly | normal | n/a |
| `INTERNET` | NOT in mainline. Only `banglejs` flavor: Bangle.js app loader WebView and HTTP proxy for watch apps | `banglejs/AndroidManifest.xml:3`, `PermissionsUtils.java:121-125` | O (flavor) | yes: do not declare | normal, install-time | n/a. In mainline code that opens URLs would fail, but no such code path exists (see section 4). |
| `ACCESS_NETWORK_STATE` | banglejs only | `banglejs/AndroidManifest.xml:4` | O | yes | normal | n/a |
| `READ_PHONE_STATE` | call state, caller number for incoming call notification | `J/externalevents/PhoneCallReceiver.java`, `GBCallControlReceiver.java`, `DeviceCommunicationService.java:1344` | O (calls) | no, but only request when "call notifications" enabled | runtime (dangerous) | no call notifications |
| `READ_CALL_LOG` | on API 28+ `PHONE_STATE` broadcasts omit the number without it | no `CallLog.` API calls (grep: only `PermissionsUtils` references it). Used purely to unlock the number in the broadcast. | O | only when call-number display is wanted | runtime, restricted on Play | caller shows as unknown |
| `PROCESS_OUTGOING_CALLS` | outgoing call number via `NEW_OUTGOING_CALL` | `PhoneCallReceiver.java:53-54` | O | yes | deprecated API 29, ineffective on newer Android | n/a |
| `CALL_PHONE` | place a call from watch (`ACTION_CALL`) | `DeviceService.java`, `GBDeviceService.java` / `DeviceCommunicationService.java:943-946` (call-state plumbing) and device supports that dial | O | yes (watch dial-out is niche) | runtime | feature unavailable |
| `ANSWER_PHONE_CALLS` | answer/reject call from watch via `TelecomManager` | `J/service/receivers/GBCallControlReceiver.java:49,76-78` | O | optional | API 26+, runtime | answer/reject buttons do nothing. Fallback for <26 uses reflection `endCall` (`:62`). |
| `RECEIVE_SMS` | forward SMS to watch | `J/externalevents/SMSReceiver.java`, registered `DeviceCommunicationService.java:1348` | O | yes if notification-listener captures SMS app notifications | runtime, restricted | no SMS forwarding |
| `SEND_SMS` | canned reply from watch | `J/service/AbstractDeviceSupport.java:526` (`SmsManager.getDefault().sendTextMessage`) | O | yes (optional feature) | runtime, restricted | reply fails |
| `READ_CONTACTS` | resolve caller name, contact sync to watch | `J/GBApplication.java`, `impl/GBDeviceService.java`, `util/calendar/CalendarManager.java` (ContactsContract), `XiaomiPhonebookService` | O | optional | runtime | numbers shown instead of names |
| `READ_CALENDAR` | calendar sync to watch | `J/externalevents/CalendarReceiver.java`, `util/calendar/CalendarManager.java`, `CalBlacklistActivity` | O | optional | runtime | no calendar sync |
| Notification listener (special access) | capture notifications for forwarding, media sessions, call notifications | `J/externalevents/NotificationListener.java`, `PermissionsUtils.java:67-72,255-270,205-232` | M for notifications | no | user toggles in Settings; Android 11+ (R) opens listener detail page | Welcome/Permissions screen keeps listing it as required |
| `ACCESS_NOTIFICATION_POLICY` | read/set DND (phone DND sync) | `J/service/AbstractDeviceSupport.java` (`setInterruptionFilter`), `GBApplication.java` | O | yes unless DND sync wanted | special access (Settings screen) | DND sync disabled |
| `SYSTEM_ALERT_WINDOW` | start activities from background (Find My Phone, Bangle.js `WakeActivity` over lockscreen) | `PermissionsUtils.java:85-88,278-300`, `activities/WakeActivity.java`, `BangleJSDeviceSupport.java:773` | O | yes. Android 10+ restricts background activity starts, a full-screen intent notification is a better design | special access | features degrade |
| `SCHEDULE_EXACT_ALARM` | exact alarm for DST change time sync | `J/externalevents/TimeChangeReceiver.java:114,128-146,158-163` | O | yes | API 31+: special access, **denied by default API 33+** for newly installed apps | falls back to `setAndAllowWhileIdle` inexact (`:139-148`). Safe. `SleepAlarmWidget` also uses alarm APIs. |
| `MEDIA_CONTENT_CONTROL` | read/control media sessions | declared, but it is a system-only permission, never granted to a normal app. `MediaManager` uses `getActiveSessions(new ComponentName(context, NotificationListener.class))` (`J/util/MediaManager.java:88-93`), which only needs the notification-listener grant. | dead declaration | **yes, remove** | signature/privileged | n/a |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | not declared; no `isIgnoringBatteryOptimizations` anywhere (grep empty) | - | - | - | - | GB relies on FGS plus `REQUEST_COMPANION_RUN_IN_BACKGROUND` |
| `READ_EXTERNAL_STORAGE` | legacy firmware/file access | `maxSdk=32`; `requestLegacyExternalStorage=true` (L117). Requested in Permissions screen on <=S_V2 (`PermissionsUtils.java:~190`) | O | yes. Use SAF (`ACTION_OPEN_DOCUMENT`) everywhere | `maxSdk=32` | n/a |
| `QUERY_ALL_PACKAGES` | list installed apps for the notification-app filter and for launching music apps | `J/util/NotificationUtils.java`, `adapter/AppBlacklistAdapter.java`, `AppSpecificNotificationSettingsAppListAdapter`, `NotificationListener.java` (`getApplicationLabel`, `getInstalledApplications`) | O | partly. Required only for per-app notification filter UI. A `<queries>` launcher-intent block covers launcher apps. | API 30+, Play restricted | app filter only lists visible apps |
| `CAMERA` | camera remote (watch triggers phone shutter) | `activities/CameraActivity.java:89` (`ActivityResultContracts.RequestPermission`) | O | optional | runtime | feature unavailable |
| `VIBRATE` | find phone | `activities/FindPhoneActivity.java` | O (normal) | no | normal | n/a |
| Catima `READ_CARDS` (x2) | read loyalty cards to send to watch | `J/capabilities/loyaltycards/CatimaContentProvider.java`, `CatimaManager`, `LoyaltyCardsSettingsFragment.java:181` | O | yes (niche) | runtime (dangerous, third-party) | feature unavailable |
| `com.termux.permission.RUN_COMMAND` | run Termux commands from watch button actions. No usage found in code except the changelog (`res/xml/changelog_master.xml:512`). Possibly used via generic intent action. | none found | O | **yes, remove**. Allows arbitrary command execution in Termux if granted. | manual grant in Settings | n/a |
| Weather provider perms (CM/Lineage/OmniJaws) | read ROM weather | `LineageOsWeatherReceiver`, `CMWeatherReceiver`, `OmniJawsObserver` (`DeviceCommunicationService.java:1396-1422`) | O | yes | | no ROM weather |
| `usesPermissionFlags=neverForLocation` | NOT set on `BLUETOOTH_SCAN` | `main/AndroidManifest.xml:16` | - | should be set | API 31+ | - |

### 2.1 Notes

1. **Location is the biggest over-ask.** GB declares COARSE + FINE + BACKGROUND with no `maxSdkVersion`, and its Permissions screen marks FINE and BACKGROUND as required (`PermissionsUtils.java:84-93`). On API 31+ a BLE scan needs only `BLUETOOTH_SCAN` if the manifest says `neverForLocation` and the app does not derive location from scan results (GB does not). The fix is to declare `ACCESS_FINE_LOCATION` with `maxSdkVersion=30` and set `neverForLocation` on SCAN. `neverForLocation` has one caveat: some BLE beacon filters are dropped (not relevant to watches).
2. `ACCESS_BACKGROUND_LOCATION` is not needed for scanning even on 29-30, only foreground location (service running in foreground) is needed.
3. GB insists the global Location switch is ON before scanning (`DiscoveryActivityV2.java:589-602`), even on API 31+. That is unnecessary with `neverForLocation`.
4. On API 34 the FGS of type `connectedDevice` needs a BT runtime permission to be held when `startForeground` is called, otherwise `SecurityException`. GB works around it by skipping `startForeground` if `BLUETOOTH_SCAN` is denied (`DeviceCommunicationService.java:1239-1240`), but it checks SCAN, not CONNECT.
5. Two declared permissions are dead or dangerous: `MEDIA_CONTENT_CONTROL` (never granted) and `com.termux.permission.RUN_COMMAND` (no code usage).
6. `PROCESS_OUTGOING_CALLS` has no effect on modern Android.
7. Android-version matrix:
   - <=30: `BLUETOOTH`, `BLUETOOTH_ADMIN`, plus location needed for scan.
   - 31+: `BLUETOOTH_SCAN` / `CONNECT` runtime (nearby devices group).
   - 33+: `POST_NOTIFICATIONS` runtime; `SCHEDULE_EXACT_ALARM` denied by default.
   - 34+: FGS types must be declared in the manifest and the matching `FOREGROUND_SERVICE_<TYPE>` permission declared.
   - 11+ (R): `QUERY_ALL_PACKAGES` required for package visibility; background location must be requested separately.

---------------------------------------------------------------------------

## 3. Runtime permission flow

1. **Cold start**: `J/activities/ControlCenterv2.java:283-295`. If pref `first_run` is true (default), launches `WelcomeActivity` (`launchWelcomeActivity`). Otherwise, if `permission_pestering` (default **true**, `:290`) and `PermissionsUtils.checkAllPermissions(this)` is false, it starts `PermissionsActivity` **on every launch**. The nag stops only if the user turns off the "permission pestering" pref.
2. **Welcome flow** hosts `WelcomeFragmentPermissions` (`J/activities/welcome/WelcomeFragmentPermissions.java`): lists every entry of `PermissionsUtils.getRequiredPermissionsList()` (`J/util/PermissionsUtils.java:70-215`) with a per-row "request" button and a "Request all" button (`:60-115`).
3. **Order** in the list (`PermissionsUtils.java:70-215`): notification listener (special), DND access, display-over-apps, FINE location, BACKGROUND location (API 29+), `BLUETOOTH` / `BLUETOOTH_ADMIN` (<=R), `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` (S+), `POST_NOTIFICATIONS` (T+), `INTERNET` (banglejs only, shown as pseudo-permission), contacts, calendar, `RECEIVE_SMS`, `SEND_SMS`, `READ_CALL_LOG`, `READ_PHONE_STATE`, `CALL_PHONE`, `PROCESS_OUTGOING_CALLS`, `ANSWER_PHONE_CALLS` (O+), `READ_EXTERNAL_STORAGE` (<=S_V2), `QUERY_ALL_PACKAGES` (R+). 20+ entries, all treated as "required".
4. **Request all** (`requestAllPermissions`, `:97-114`): handles "special" permissions one at a time (listener / DND / overlay open Settings via dialogs and return `onResume`), then calls `ActivityCompat.requestPermissions(activity, combined, 0)` with the rest in one batch. Background location is requested on its own through a rationale dialog (`PermissionsUtils.showBackgroundLocationPermissionsDialog`, `:297-305`, uses `getBackgroundPermissionOptionLabel`).
5. **Rationale dialogs**: `MaterialAlertDialogBuilder` for the three special permissions (`:240-305`) with text pointing to Settings. For normal permissions there is a title/summary per row (`R.string.permission_*_summary`) but no `shouldShowRequestPermissionRationale` usage (grep empty).
6. **Discovery** (`J/activities/discovery/DiscoveryActivityV2.java:518-602`, `checkAndRequestLocationPermission`): re-checks location (coarse+fine requested together), background location, and `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT`; toasts `permission_granting_mandatory` on denial and registers an `ActivityResultLauncher` only on API 31+ (the result callback just toasts, "should we do startDiscovery here??" TODO). Also requires system location provider on.
7. **Other feature-local requests**: Settings "get location" button (`SettingsActivity.java:215-221`, COARSE), Camera (`CameraActivity.java:89`), Catima loyalty cards (`LoyaltyCardsSettingsFragment.java:181`, `LoyaltyCardsSettingsActivity.java:62`).
8. **Denial handling**: no permanent-denial detection. Denied permissions stay in the list with a request button. Features degrade silently (receivers early-return, `LOG.warn`). The persistent nag is the only enforcement.
9. **Takeaway for WearBridge**: GB asks for everything up front (all-or-nothing onboarding). WearBridge should request each permission just in time, when the user enables the matching feature.

---------------------------------------------------------------------------

## 4. Network usage

**Mainline flavors have no `INTERNET` permission**, so they cannot open sockets (apps without it get `SecurityException`/EPERM). The permission exists only in `banglejs` (`banglejs/AndroidManifest.xml:3`), gated at runtime by `BuildConfig.INTERNET_ACCESS` and the per-device pref `device_internet_access` (default off).

| Where | What / host | Opt-in? | Flavors |
|---|---|---|---|
| `J/devices/banglejs/AppsManagementActivity.java:217-233` | WebView (JS + DOM storage, `addJavascriptInterface("Android")`) loads default `https://banglejs.com/apps/android.html` (user-overridable pref `PREF_BANGLEJS_WEBVIEW_URL`). Page loads Bangle.js app catalog and (via `Android` JS interface) uploads apps to watch. `onPermissionRequest` **grants every web-requested resource** (`:~255`), `setWebContentsDebuggingEnabled(true)` ("FIXME"). | user opens the app loader | banglejs only (coordinator returns `AppsManagementActivity` only when `INTERNET_ACCESS`: `devices/banglejs/BangleJSCoordinator.java:168-173,240`) |
| `J/service/devices/banglejs/BangleJSDeviceSupport.java:866-1000` | Volley `StringRequest` for the `"http"` packet: the **watch sends an arbitrary URL/method/body** and the phone fetches it and returns the response over BLE. Gated by `BuildConfig.INTERNET_ACCESS` (`:876`) and per-device pref `PREF_DEVICE_INTERNET_ACCESS` (`:882`). | opt-in per device | banglejs only |
| Same file `:1059-1110` | `"intent"` packet: watch can send arbitrary broadcast / startActivity Intents (action, class, package, extras, data). Gated by per-device pref `PREF_DEVICE_INTENTS`. Allows the watch to drive any exported component on the phone. | opt-in per device | all flavors with Bangle.js device support |
| `J/service/devices/huami/zeppos/services/ZeppOsHttpService.java:85-115` | Zepp OS watches ask phone to proxy HTTP. GB only parses the URL, answers `/weather/*` from local data, and replies "no internet" otherwise. No outbound socket. | n/a | all |
| `J/service/devices/garmin/http/` (`GarminHttpRequest`, `HttpHandler`, `WeatherHandler`, `ContactsHandler`, `agps/AgpsHandler`) | Garmin watches' HTTP service is answered locally. AGPS data are served from a local file the user selects via SAF (`AgpsHandler.java:37-60`, `getAgpsFile`), no download by GB. | n/a | all |
| `J/activities/ExternalPebbleJSActivity.java:178-215`, `util/WebViewSingleton.java:72-110` | Pebble app config pages: WebView with JS enabled, `addJavascriptInterface`, `setWebContentsDebuggingEnabled(true)` (`WebViewSingleton.java:95`). Config pages can be remote (opened via `gadgetbridge://` deep link), but the mainline build lacks `INTERNET`, so only local `file:///android_asset` pages load. PebbleKit JS runtime XHR would require INTERNET. | n/a | all (functional net access only if INTERNET present) |
| `J/activities/appmanager/AbstractAppManagerFragment.java:639,651` | `ACTION_VIEW` intents to open `https://f-droid.org/app/ru.gelin.android.weather.notification` and `https://apps.rebble.io/en_US/search/...` in the external browser. Not GB network traffic. | user click | all |
| `J/util/GBChangeLog.java:72` | WebView for the in-app changelog (local resource) | - | all |
| other `https?://` literals | documentation links (bluetooth.com, openweathermap.org condition tables, GNU/ASF license, `api-mifit.huami.com` in a comment, `47.112.119.52` in a comment/doc string in a Huawei-related file) | not requested at runtime | - |

Searched and not found: Nominatim / OSM / map tile servers, AGPS download URLs, OkHttp/Retrofit, `HttpURLConnection` for real requests, `DownloadManager`, any analytics or crash-reporting SDK. `app/build.gradle` dependency list has Volley 1.2.1 (`:248`) for the Bangle.js path only and Nordic DFU (`:230`, BLE only). Firmware / watchface files are always supplied by the user locally (FwAppInstallerActivity, SAF).

---------------------------------------------------------------------------

## 5. Data storage and secrets

### 5.1 Database
- greenDAO via `DaoMaster.OpenHelper` (`J/database/DBOpenHelper.java:28-31`), plain **unencrypted SQLite** (no SQLCipher in `app/build.gradle`). Name `Gadgetbridge` (`GBApplication.DATABASE_NAME`, `GBApplication.java:122`), stored in the private DB dir (`DBHelper.java:180` `context.getDatabasePath(dbName)`). Contains health samples, devices (MAC, name), notification/app settings.
- Protection relies on app sandbox only. Rooted devices / `adb backup` (disabled: `allowBackup=false`) / Android file-based-encryption.

### 5.2 Device auth keys
- Stored as plain string `"authkey"` (`DeviceSettingsPreferenceConst.PREF_AUTH_KEY`, `:535`) in per-device **SharedPreferences XML** (plain text, private storage). Read in `service/devices/huami/operations/init/InitOperation.java:97`, `xiaomi/XiaomiAuthService.java:300,318`, `huawei/HuaweiSupportProvider.java:680-694`, `DiscoveryActivityV2.java:628`. No Android Keystore / EncryptedSharedPreferences. (Huami default key bytes `0x30..0x45` hardcoded as a fallback in `InitOperation.java:93`.)

### 5.3 Logs
- Logcat: root logger is DEBUG (`assets/logback.xml`), so everything is always logged to logcat. Readable via `adb`, not by other apps on 4.1+ without root.
- File logging is opt-in (`log_to_file`, default false: `GBApplication.isFileLoggingEnabled`, `:327`). When on: `RollingFileAppender`, gzip rolling `gadgetbridge-%d{yyyy-MM-dd}.%i.log.zip`, 2 MB per file, 10 days, 100 MB cap (`J/Logging.java:177-195`), written to the **external files dir** (`GBApplication.java:148-159` -> `FileUtils.getExternalFilesDir()` -> `/sdcard/Android/data/<pkg>/files`), which is readable by file managers, and by other apps with `READ_EXTERNAL_STORAGE` on <=10.
- Content: no redaction layer. Examples: MAC addresses and device names everywhere, notification package names (`NotificationListener.logNotification:896-906`), **full notification extras** (`dumpExtras(noti.extras)` called for call notifications at `NotificationListener.java:569`, logs `key value.toString()` at `:908-915`, includes caller / message text), BLE payload hexdumps (`GB.hexdump`, `Logging.logBytes`), Bangle intents (`BangleJSDeviceSupport.java:~1105 LOG.info("Executing intent...")`), HTTP packets. Auth keys are not logged explicitly (grep for `LOG.*authKey` empty), but raw BLE hexdumps during auth handshakes can contain key-derived material.

### 5.4 Exports / backups
- Zip export (`J/util/backup/ZipBackupExportJob.java:60-110`): global prefs as JSON, per-device prefs JSON (**contains `authkey`**, MACs, etc.), full SQLite DB, and the entire external files dir (including logs if enabled), written to a user-chosen SAF URI. **Not encrypted, no password**. The user is responsible for where it lands (e.g. synced cloud folder).
- `PeriodicExporter` (`J/database/PeriodicExporter.java`): periodic DB export to a user-defined location; optionally broadcasts success/fail (`intent_api_broadcast_export`, default off, `:133-142`).
- `allowBackup=false`, `fullBackupContent=false` (manifest L112-115): Android auto-backup off. Good. No `dataExtractionRules` (needed for API 31+ device-transfer rules; `allowBackup=false` covers it).

### 5.5 Content providers / shared files
- `PebbleContentProvider` exported, read-only, low sensitivity (see 1.4).
- `FileProvider` is `exported=false` but `res/xml/shared_paths.xml` maps `external-path path="."` and `files-path path="./"`, so any intent that grants a URI can expose any file in the app's internal `files/` dir (DB lives in `databases/`, prefs in `shared_prefs/`, so they are not under `files/`, but this is still far broader than needed).
- Notification pictures are cached in `getExternalCacheDir()/notification-pictures` (`NotificationListener.java:~885-890`), i.e. on external storage.

### 5.6 Broadcasts leaking data to other apps
| Broadcast | Data | Control | Evidence |
|---|---|---|---|
| `com.urbandroid.sleep.ACTION_EXTRA_DATA_UPDATE` (sendExtra) | heart rate, SpO2, RR, SDNN | **implicit, global broadcast without `setPackage`** while Sleep-as-Android tracking is active. Any app with a dynamic receiver gets health data. | `J/service/SleepAsAndroidSender.java:367-406` (compare `:489` where other messages use `setPackage`) |
| `...BLUETOOTH_CONNECTED` / `BLUETOOTH_SCANNED` | device MAC | only if `allowBluetoothIntentApi` | `DeviceCommunicationService.java:300-314` |
| BLE API `...CHARACTERISTIC_CHANGED` | raw GATT payload (hex) | per-device pref, optional package filter (`prefs_device_ble_api_package`); **if package empty the broadcast is global** | `J/service/btle/BleIntentApi.java:110-135,~176` |
| Activity sync finished, DB export finished | no payload, just event | prefs `intent_api_broadcast_*`, default off | `util/GB.java:685-694`, `PeriodicExporter.java:133-142` |
| Watch button "broadcast" action | arbitrary action string configured by the user | per-device settings | `AbstractDeviceSupport.java:~630-642` (global implicit broadcast) |
| Bangle.js `intent` packet | arbitrary Intent from the watch | per-device pref | see section 4 |

### 5.7 Exported receivers that accept commands (summary of protection)
- Good: the "Intent API" receivers (`IntentApiReceiver`, `DeviceSettingsReceiver`, `bluetoothCommandReceiver`, BLE API read/write) are all registered `RECEIVER_EXPORTED` with **no signature permission**, but each action checks an explicit opt-in pref (default off) before acting. `DeviceSettingsReceiver` is the most powerful: any app, once the user enables `third_party_apps_set_settings`, can write **any** key/value into the device's SharedPreferences (`DeviceSettingsReceiver.java:~76-104`), including `authkey` and the `third_party_apps_set_settings` flag itself. The check also does not verify caller identity.
- No opt-in gate: `SleepAsAndroidReceiver` (gated only by its feature pref), `PhoneCallReceiver` `MUTE_CALL`, `PebbleReceiver` (any app can inject notification text to the watch; blacklist only), weather receivers (`GB_UPDATE_WEATHER`, `WeatherNotificationReceiver` which deserializes a Parcelable), `GB_RECONNECT`, Pebble PebbleKit receivers. These allow spoofing / nuisance but not data theft.

---------------------------------------------------------------------------

## 6. Findings

Severity ranking (High / Med / Low), evidence in parentheses.

| # | Sev | Finding | Evidence |
|---|---|---|---|
| 1 | **High** | Backups and DB are unencrypted, and the zip export bundles auth keys, MACs and all health data with no password. Device auth keys sit in plain SharedPreferences. | `ZipBackupExportJob.java:60-130`; `DBOpenHelper.java:28`; `PREF_AUTH_KEY` usages |
| 2 | **High** | Over-broad permission set (~35 permissions) all presented as "required" in onboarding, including `ACCESS_BACKGROUND_LOCATION`, `QUERY_ALL_PACKAGES`, `SEND_SMS`, `RECEIVE_SMS`, `READ_CALL_LOG`, `SYSTEM_ALERT_WINDOW`, `READ_CONTACTS`, `READ_CALENDAR`, with a persistent launch nag (`permission_pestering`). Location also needed because `neverForLocation` is missing. | `main/AndroidManifest.xml:11-92`; `PermissionsUtils.java:70-215`; `ControlCenterv2.java:290-295` |
| 3 | **High** | Intent API: `DeviceSettingsReceiver` lets any installed app write arbitrary keys into a device's prefs (incl. `authkey`, and the gating flag) once the flag is on. Receivers are all `RECEIVER_EXPORTED` with no permission and no caller check. | `DeviceCommunicationService.java:510-527`; `DeviceSettingsReceiver.java:44-104` |
| 4 | **Med** | Health data leak: HR/SpO2/RR broadcast for Sleep-as-Android without `setPackage`. BLE API notifications are global when no package set. | `SleepAsAndroidSender.java:367-406`; `BleIntentApi.java:~110-135` |
| 5 | **Med** | Bangle.js watch can trigger arbitrary Intents (broadcast and `startActivity`) and arbitrary HTTP requests via phone (banglejs flavor). The Apps WebView grants all web permission requests and enables remote debugging in release builds. | `BangleJSDeviceSupport.java:866-1110`; `AppsManagementActivity.java:~221-260`; `WebViewSingleton.java:95` |
| 6 | **Med** | Logs: file logging has no redaction, writes to external storage, includes MACs, notification metadata, `Notification extras` (message text) and raw BLE hexdumps. Debug logging to logcat is always on. | `Logging.java:177-195`; `NotificationListener.java:569,908-915`; `assets/logback.xml` |
| 7 | **Med** | Exported components with no need: `OpenTracksController`, `CyclingLiveDataActivity`, `um25.DataActivity`, `supercars.ControlActivity`, `marstek.*`, `binary_sensor.*`, all `qhybrid.*` activities are `exported=true`. File-receiving activities parse untrusted files (`FwAppInstallerActivity`, `GpxReceiverActivity`). | `AndroidManifest.xml` (see section 1.4) |
| 8 | **Med** | `FileProvider` paths expose the entire external storage root and `files/` dir. | `res/xml/shared_paths.xml` |
| 9 | **Low** | Dead / risky declared permissions: `com.termux.permission.RUN_COMMAND` (no code use, allows command execution if granted), `MEDIA_CONTENT_CONTROL` (never granted), `PROCESS_OUTGOING_CALLS` (deprecated). | `AndroidManifest.xml:48-57,27` |
| 10 | **Low** | `BluetoothStateChangeReceiver` exported with a malformed comma-separated `android:permission` value, and many dynamic receivers that only need system broadcasts use `RECEIVER_EXPORTED`. Spoofable `MUTE_CALL`, `PebbleReceiver`, weather receivers. | `AndroidManifest.xml:538-552`; `DeviceCommunicationService.java:1344,1352,1408-1422` |
| 11 | **Low** | `FOREGROUND_SERVICE_SPECIAL_USE` declared for `NotificationListener`, unnecessary and Play-review-sensitive. FGS startup on API 34 depends on `BLUETOOTH_SCAN` only. | `AndroidManifest.xml:63,467-486`; `DeviceCommunicationService.java:1239` |
| 12 | **Low** | Reconnect and `auto start on boot` default **true** (`GBPrefs.AUTO_START_DEFAULT`), so the service starts at boot without a user decision. | `util/GBPrefs.java:51,56,93-95` |
| 13 | **Low** | `PebbleContentProvider` exported without permission (exposes connection and firmware strings). | `AndroidManifest.xml:717-720` |
| Pos | - | Positives: mainline has no INTERNET; `allowBackup=false`; auto-fetch/intent APIs default off; Garmin/ZeppOS HTTP is served locally; SCHEDULE_EXACT_ALARM has an inexact fallback; no trackers. | |

---------------------------------------------------------------------------

## 7. WearBridge permission-minimal baseline

### 7.1 Core manifest (always declared)

```xml
<!-- Classic / legacy Bluetooth on Android 6-11 (API 23-30) only -->
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />

<!-- Android 12+ (API 31+): scan never used for location -->
<uses-permission android:name="android.permission.BLUETOOTH_SCAN"
    android:usesPermissionFlags="neverForLocation"
    tools:targetApi="s" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />

<!-- Android 6-11 only: BLE scan results require location. No COARSE, no BACKGROUND. -->
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" android:maxSdkVersion="30" />

<!-- Foreground connection service (keeps GATT / RFCOMM alive) -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" /> <!-- API 34+ -->

<!-- Android 13+: needed so the user sees the persistent notification; request just-in-time -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<uses-feature android:name="android.hardware.bluetooth" android:required="true" />
<uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
```

Do not declare `INTERNET` or `ACCESS_NETWORK_STATE`.

Service declaration: `<service android:name=".conn.ConnectionService" android:foregroundServiceType="connectedDevice" android:exported="false"/>`. On API 34 `startForeground(..., FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)` requires `BLUETOOTH_CONNECT` to already be granted, so check it before starting the service (GB checks only SCAN: `DeviceCommunicationService.java:1239`).

Notification listener (the feature that replaces most of GB's SMS/call-log permissions):

```xml
<service android:name=".notif.WbNotificationListener"
    android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
    android:exported="true">   <!-- must be exported so the system can bind; protected by BIND_ permission -->
    <intent-filter><action android:name="android.service.notification.NotificationListenerService"/></intent-filter>
</service>
```

GB's `exported=false` on the listener works because the system holds the bind permission, but `exported=true` plus the `BIND_` permission is the documented configuration. No `FOREGROUND_SERVICE_SPECIAL_USE` is needed.

### 7.2 Optional, feature-gated (declare only when the feature ships; request at feature enable)

| Feature | Permissions | Request moment |
|---|---|---|
| Notification forwarding | Special access "Notification listener" (no manifest permission beyond `BIND_NOTIFICATION_LISTENER_SERVICE`) | when the user enables "Forward notifications"; deep-link with `ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS` (API 30+) |
| Call notifications (optional) | Prefer deriving them from the dialer's notification via the listener (no permission). If a real call-state API is needed: `READ_PHONE_STATE` (and `READ_CONTACTS` for names). Add `ANSWER_PHONE_CALLS` only for answer/reject buttons. Skip `READ_CALL_LOG`, `PROCESS_OUTGOING_CALLS`, `CALL_PHONE`, SMS permissions. | when the user enables "Call alerts" |
| Alarms / reminders | None. Use `setAndAllowWhileIdle` / `AlarmManager.setAlarmClock`; avoid `SCHEDULE_EXACT_ALARM` (denied by default on 33+). Only if a hard exact deadline is needed: `USE_EXACT_ALARM` is Play-restricted, so ask via `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`. | on first exact alarm only |
| Boot reconnect | `RECEIVE_BOOT_COMPLETED` (normal permission). Default off, toggle in Settings. | toggle |
| Bluetooth Classic SPP | No extra: uses `BLUETOOTH_CONNECT` (+ legacy `BLUETOOTH` <=30). Never needs location when the device is already bonded. If discovery of unpaired SPP devices is needed, `BLUETOOTH_SCAN` again. | at pairing |
| Companion pairing (recommended) | Use `CompanionDeviceManager` association (API 26+). Association removes the need for scan/location permissions during the pairing UI (the system shows the picker) and grants background start allowances. `REQUEST_COMPANION_RUN_IN_BACKGROUND` / `REQUEST_COMPANION_USE_DATA_IN_BACKGROUND` are normal permissions, optional. | at pairing |
| Battery optimisation | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is Play-restricted. With a `connectedDevice` FGS plus a companion association it is not needed. Offer a deep link to the battery settings page instead of declaring it. | on user demand |
| Calendar / contacts sync | `READ_CALENDAR` / `READ_CONTACTS` | when enabled |

Everything else GB declares should be left out: `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `QUERY_ALL_PACKAGES` (use `<queries>` for launcher intents or let the user pick apps from the listener's own seen-notification list instead), `SYSTEM_ALERT_WINDOW`, `SEND_SMS` / `RECEIVE_SMS`, `CAMERA`, `READ_EXTERNAL_STORAGE`, `MEDIA_CONTENT_CONTROL`, `ACCESS_NOTIFICATION_POLICY`, Termux/Catima/weather vendor permissions, `WAKE_LOCK` (not needed with FGS; keep only if a wake lock is actually used). Use SAF for files.

### 7.3 Request design rules (learned from GB)
1. Never put everything on one "Request all" screen. Request on enable, one at a time, with a rationale screen before the system dialog, and a permanent-denial path ("Open app settings").
2. No launch-time nag. Show a status row per feature instead.
3. Request `BLUETOOTH_CONNECT` first (needed for everything), `BLUETOOTH_SCAN` only at "Add device", `POST_NOTIFICATIONS` when starting the first connection.
4. On API <=30 request FINE location only at "Add device" and explain why (OS requirement for BLE scan).
5. Do not require the system location switch on API 31+.
6. Android 14: declare FGS type in manifest and hold the matching BT permission at start.

### 7.4 Network
An app cannot revoke its own `INTERNET` permission at runtime, so the only reliable "no network" guarantee is **not declaring `INTERNET`** (GB mainline does this; the manifest merge from libraries must be checked, e.g. `./gradlew :app:processReleaseManifest` and assert no `INTERNET` in `merged_manifest`, add a CI check that fails the build if it appears). Users who want a verifiable guarantee can use: `aapt dump permissions app.apk`; per-app network toggles in Android 15+/GrapheneOS "Network permission"/some OEM ROMs (MIUI, ColorOS, LineageOS "Data restrictions"); or a local-VPN firewall (RethinkDNS, NetGuard) that blocks the package. Any optional online feature (e.g. firmware lookup) should live in a separate companion APK or flavor with its own `INTERNET` declaration, the same pattern GB uses for `banglejs`.

### 7.5 Security defaults to adopt
- `allowBackup=false`, `dataExtractionRules` excluding everything.
- Encrypt device keys with the Android Keystore (AES-GCM wrapping key, `setUserAuthenticationRequired(false)`), or use SQLCipher/`EncryptedSharedPreferences`/Jetpack Security. Encrypt exports with a passphrase (Argon2/scrypt + AES-GCM).
- Any inter-app intent interface: off by default, protect with a signature-level custom permission or `RECEIVER_NOT_EXPORTED` plus an explicit package allow-list; always use explicit intents (`setPackage`) when sending health data.
- Export only the launcher activity. Everything else `exported=false`.
- Log redaction: never log notification text, MACs fully (mask last 3 bytes), keys, raw payloads; file logs in app-private storage, user-exportable via SAF.
- FileProvider paths narrowed to a specific `cache/exports/` subdir.
- Disable WebView remote debugging in release; do not use `addJavascriptInterface` with remote pages; avoid watch-triggered arbitrary Intents / HTTP proxying.
