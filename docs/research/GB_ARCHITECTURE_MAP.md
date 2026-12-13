# Gadgetbridge Architecture Map (for WearBridge)

Source analysed: `/home/user/freeyourgadget/gadgetbridge`, HEAD `a0948ee` (2024-12-22), versionName 0.83.0 / versionCode 235 (`app/build.gradle:~87`). Read-only, AGPL-3.0 - everything below is a paraphrase; no code is reproduced.

Path shorthand: `J/` = `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/`. Line numbers refer to this snapshot and are exact where given as `:N`, approximate where given as `~N`.

Scale at a glance: about 2,400 Java files under `J/` (no Kotlin), 86 coordinator classes, 271 `DeviceType` enum entries, 106 greenDAO entities, 299 `devicesettings_*`-style preference XML files in `res/xml`, 83 test files. `GBApplication` is referenced statically about 1,350 times; `GBApplication.acquireDB()` is called about 236 times; `LocalBroadcastManager` is used in about 101 files.

---

## A. Repository and build

### A.1 Top-level layout
| Path | Purpose |
|---|---|
| `app/` | The single Android application module (`:app`). |
| `GBDaoGenerator/` | Plain Java module (`:GBDaoGenerator`) that generates greenDAO entity/DAO sources. One file: `GBDaoGenerator/src/nodomain/freeyourgadget/gadgetbridge/daogen/GBDaoGenerator.java` (1,591 lines). |
| `external/` | Build helpers for Fossil Hybrid HR apps: `build_fossil_hr_gbapps.sh`, `pack.py`, `patches/`, and two git submodules (`jerryscript`, `fossil-hr-gbapps`, see `.gitmodules`) that are empty in this snapshot. |
| `app/src/main/` | `java/`, `res/`, `assets/`, `aidl/`, `proto/`, `AndroidManifest.xml`, `lint.xml`. |
| `app/src/{mainline,banglejs,nightly,nopebble,banglejsNightly,test}/` | Flavor/build-type overlays (resources, manifest) and unit tests. |
| `CHANGELOG.md`, `CONTRIBUTORS.rst`, `renovate.json` | Meta. |

`settings.gradle` includes exactly `:app` and `:GBDaoGenerator`. There is no multi-module split of device families: all ~70 device families live in one module (`J/devices/*` for coordinators/UI, `J/service/devices/*` for protocol/transport code).

### A.2 Gradle setup
* Root `build.gradle`: Android Gradle Plugin 8.6.1, `protobuf-gradle-plugin` 0.9.4; repositories: mavenCentral, google, **jitpack** (needed for MPAndroidChart, emojify, the custom greenDAO generator fork, durationformatter).
* `gradle.properties`: `android.useAndroidX=true`, jetifier off, **R8 full mode disabled** (comment: full mode optimises away classes that are needed, issue #3853), 2 GB daemon heap.
* `app/build.gradle`:
  * SDK levels: **minSdk 21, targetSdk 34, compileSdk 34** (`:~92-94`). Java 8 source/target with core library desugaring (`desugar_jdk_libs` 2.1.3).
  * `applicationId nodomain.freeyourgadget.gadgetbridge`; `buildConfigField INTERNET_ACCESS=false` for the default flavor.
  * `versionCode` for nightly/nopebble variants is overridden with `git rev-list --count HEAD`; a changelog XML (`changelog_git.xml`) is generated from `git log` into `app/build/generated/res/changelog` at configure time (shell-out via `providers.exec`).
  * Release/nightly/nopebble build types: `minifyEnabled true` with `proguard-rules.pro`; `nightly` appends the git hash and uses a store file passed through system properties.
  * Lint: `abortOnError true` with a baseline file (`app/lint-baseline.xml`).
  * Tests: JUnit 4, Mockito 5, Robolectric 4.14, Hamcrest, `org.json` for stubs; test JVM gets a `GB_LOGFILES_DIR` temp dir and `logback.configurationFile` system properties.
  * `buildFeatures { aidl true, buildConfig true }`.

### A.3 Product flavors (dimension `device_type`)
* `mainline` (default): standard app. **No INTERNET permission** - the main manifest has the permission commented out ("Comment in for testing Pebble Emulator", `AndroidManifest.xml:5-8`).
* `banglejs`: `applicationId com.espruino.gadgetbridge.banglejs`, `INTERNET_ACCESS=true`; `app/src/banglejs/AndroidManifest.xml:3` adds `android.permission.INTERNET` (Bangle.js apps need to fetch data from the net).
* Build types besides debug/release: `nightly` (id suffix `.nightly`) and `nopebble` (id suffix `.nightly_nopebble`).

### A.4 Third-party dependencies (all in `app/build.gradle`)
| Dependency | Purpose |
|---|---|
| androidx constraintlayout 2.2.0, appcompat 1.7.0, preference 1.2.1, cardview, recyclerview, legacy-support-v4, gridlayout, palette, activity 1.9.3, fragment 1.8.5, viewpager2 | UI framework; `preference` drives all per-device settings screens. |
| androidx camera (core, camera2, view, lifecycle) 1.4.1 | Remote camera shutter from watch (`CameraActivity`). |
| com.google.android.material 1.10.0 (pinned back, issue 3924) | Material components/dialogs. |
| flexbox 3.0.0 | Flexible layouts. |
| gson 2.11.0 | JSON (backup prefs, weather JSON, Bangle.js, some protocols). |
| no.nordicsemi.android:dfu 2.5.0 | Nordic DFU firmware flashing (PineTime `PineTimeDFUService`, others). |
| logback-android 3.0.0 + slf4j-api 2.0.16 | Logging with rolling file appender. |
| MPAndroidChart 3.1.0 | All charts (steps, sleep, HR, ...). |
| durationformatter 0.1.1 | Human-readable durations. |
| ckchangelog 1.2.2 | Changelog dialog. |
| solarpositioning 0.1.10 | Sunrise/sunset for watch data. |
| co.nstant.in:cbor 0.9 | CBOR (Gadgetbridge-specific / Garmin / ZeppOS payloads). |
| org.greenrobot:greendao 2.2.1 | ORM runtime (generator is a patched fork, see A.5). |
| commons-lang3 3.17.0 | Misc. helpers. |
| org.cyanogenmod:platform.sdk 6.0 | CM weather API stubs. |
| jaredrummler colorpicker 1.1.0 | Colour preference dialog. |
| wax911 android-emojify (contract/emojify/gson) 1.9.5 | Emoji to text conversion for notifications. |
| protobuf-javalite 4.29.1 (+ protoc 4.29.1 via plugin) | Protocol buffers for Huami/Zepp, Xiaomi, Garmin, smaq2oss. |
| volley 1.2.1 | HTTP (Bangle.js flavor, Pebble JS; unused by mainline due to no INTERNET). |
| msgpack-core 0.9.8 | Msgpack (Huawei/others). |
| ahocorasick 0.6.3 | Multi-pattern replace for Armenian transliteration. |
| Bouncy Castle (vendored, shaded) | Source copied into `app/src/main/java/org/bouncycastle/shaded/` (comment: avoids pulling the whole library; shaded to avoid Robolectric conflicts). |
| Vendored source | `com/mobeta/android/dslv` (drag-sort list), `com/google/gson/typeadapters`, `ru/gelin/android/weather` (notification-weather lib), `net/osmand/aidlapi` and `lineageos/...` AIDL files (OsmAnd + LineageOS weather). |

### A.5 greenDAO code generation
1. `app/build.gradle` makes `preBuild` depend on `:GBDaoGenerator:genSources` (also forced from `gradle.beforeProject`).
2. `GBDaoGenerator` (JavaExec, working dir = repo root) depends on a **Freeyourgadget fork of greenDAO** (`com.github.Freeyourgadget:greendao:<commit>` via jitpack) and runs `new DaoGenerator().generateAll(schema, "app/src/main/java")` (`GBDaoGenerator.java:178`).
3. Output goes straight into the **source tree** `J/entities/` (DaoMaster, DaoSession, every `*Dao`, every entity). `cleanGenerated` deletes `entities/*.java` except `Abstract*.java` (which are hand-written base classes). Generated files are therefore not committed, but they are written in-tree, not into `build/`.
4. The schema version is passed to `new Schema(92, ...)` (`GBDaoGenerator.java:57`) - this integer is the SQLite `user_version`.
5. Runtime consumes plain greenDAO 2.2.1 ("pristine"; the customisations are only in the generator, per the comment in `app/build.gradle`).

### A.6 Protobuf compilation
`apply plugin: 'com.google.protobuf'`; `protoc` artifact 4.29.1; every generate task uses the Java builtin with option `lite`; generated sources dir added to `java.srcDirs`. Proto files: `app/src/main/proto/huami.proto`, `xiaomi.proto`, `smaq2oss.proto`, and `garmin/gdi_*.proto` + `garmin_contacts.proto` (11 files under `garmin/`).

### A.7 Other build-adjacent facts
* AIDL: `com/android/internal/telephony/ITelephony.aidl` (used by reflection-based call-end fallback), LineageOS weather, OsmAnd.
* Firmware/app support files are in `app/src/main/assets` (logback.xml, device-specific assets, e.g. `logback.xml` for tests).
* No Kotlin, no Compose, no DI framework, no coroutines/RxJava.

---

## B. Application structure

### B.1 GBApplication init sequence (`J/GBApplication.java`)
Constructor sets a static `context` and does nothing else (`:~193`). `onCreate()` (`:217`) executes, in order:
1. `app = this`; guard against re-entry (Robolectric) by checking `lockHandler != null`.
2. Load default `SharedPreferences`, wrap in `GBPrefs` (`:~227`).
3. If `GBEnvironment` not set: set up the device environment and call `setupDatabase()` (`:333`): open `DBOpenHelper` (name `"Gadgetbridge"`, `:122`), build `DaoMaster`, init the singleton `LockHandler` (`:345-348`).
4. `setupLogging(isFileLoggingEnabled())` - must be before any slf4j use (explicit comment).
5. Prefs migration if stored prefs version != `CURRENT_PREFS_VERSION = 45` (`:130`, `:240`) - a long chain of imperative migration code inside `GBApplication` itself (it reads the DB for every device and rewrites device-specific prefs, e.g. `:652-1209`).
6. Install `GBExceptionHandler` (crash notification optional).
7. `Weather.getInstance().setCacheFile(...)` (weather cache on disk).
8. `deviceManager = new DeviceManager(this)` (creates the device list; registers receivers).
9. Language setup; `deviceService = createDeviceService()` -> `GBDeviceService` (`:256`).
10. Load notification and Pebble app blacklists; `PeriodicExporter.enablePeriodicExport`.
11. On API 23+: register `BluetoothStateChangeReceiver` (API 26+), start `NotificationCollectorMonitorService` (keeps the `NotificationListenerService` bound).
`onTrimMemory` drops the DAO session cache (`DBHelper.clearSession()`) if no device is busy (`:290`).

Static facade accessors on `GBApplication`: `deviceService()`, `deviceService(GBDevice)`, `acquireDB()`/`releaseDB()`, `getPrefs()`, `getDeviceSpecificSharedPrefs(String)`, `getDevicePrefs(GBDevice)`, `getContext()`, `app().getDeviceManager()`. This is the app's de-facto service locator.

### B.2 Main activities (Manifest-declared; `AndroidManifest.xml`)
| Activity | Purpose |
|---|---|
| `activities/ControlCenterv2` | Launcher/main screen; ViewPager2 with `DashboardFragment` (page 0) and `DevicesFragment` (page 1) (`ControlCenterv2.java:414-436`); listens to `ACTION_DEVICE_CHANGED`/`ACTION_REALTIME_SAMPLES` etc. |
| `activities/welcome/WelcomeActivity` (+ 5 Welcome fragments) | First-run onboarding, permission walkthrough. |
| `activities/discovery/DiscoveryActivityV2` | BLE/classic scan, list candidates, start pairing. |
| `activities/discovery/DiscoveryPairingPreferenceActivity` | Pairing-related pref screen. |
| `activities/AndroidPairingActivity` | Handles Android system pairing intents. |
| `devices/*/...PairingActivity` | Device-specific pairing (MiBand, Pebble, Watch9, Lenovo). |
| `activities/SettingsActivity` (+ `AbstractSettingsActivityV2`) | Global preferences. |
| `activities/devicesettings/DeviceSettingsActivity` + `DeviceSpecificSettingsFragment` (1,472 lines) | Per-device settings. |
| `activities/charts/ActivityChartsActivity` (+ ~50 chart fragments) | Steps/sleep/HR/stress/SpO2/etc. charts. |
| `activities/ActivitySummariesActivity`, `ActivitySummaryDetail`, `ActivitySummariesFilter`, `workouts/` | Workouts list/detail, GPS track view. |
| `activities/appmanager/AppManagerActivity` | Watch app/watchface management. |
| `activities/FwAppInstallerActivity`, `InstallActivity`, `OpenFwAppInstallerActivity` | Firmware/app install (VIEW intent handler for `.fw/.pbw/.pbz/.bin` etc.). |
| `activities/ConfigureAlarms`, `AlarmDetails`, `ConfigureReminders`, `ConfigureWorldClocks`, `ConfigureContacts` | Alarm/reminder/world-clock/contacts editors. |
| `activities/NotificationManagementActivity`, `AppBlacklistActivity`, `CalBlacklistActivity`, `NotificationFilterActivity`, `app_specific_notifications/*` | Notification filtering UI. |
| `activities/DataManagementActivity`, `BackupRestoreProgressActivity`, `files/FileManagerActivity` | Export/import/backup, file manager. |
| `activities/DebugActivity` (1,260 lines), `AboutActivity`, `BatteryInfoActivity`, `PermissionsActivity`, `FindPhoneActivity`, `VibrationActivity`, `CameraActivity`, `WakeActivity`, `GpxReceiverActivity`, `TextReceiverActivity` | Debug, misc, share-intent receivers. |
| `devices/qhybrid/*`, `devices/vesc`, `devices/idasen`, `devices/um25`, `devices/supercars`, `devices/marstek`, `devices/binary_sensor`, `devices/cycling_sensor` | Device-family-specific activities (also declared in the manifest, several `exported="true"`). |
| Widgets: `Widget`, `SleepAlarmWidget` + config activities | Home-screen widgets. |

Fragments of note: `DashboardFragment` (+ `activities/dashboard/*Widget`), `DevicesFragment`, `AbstractGBFragment`, `appmanager/AbstractAppManagerFragment` + subclasses, `charts/*Fragment`, `devicesettings/DeviceSpecificSettingsFragment`, `AbstractPreferenceFragment`, `ActivitySummariesChartFragment/GpsFragment`.

### B.3 The service chain
```
UI / external receivers
   |  GBApplication.deviceService()              (interface model/DeviceService.java, 196 lines of ACTION_*/EXTRA_* constants)
   v
impl/GBDeviceService (588 lines)               builds an Intent per call, startService()  [GBDeviceService.java:106-124]
   |  Intent(ACTION_xxx, extras incl. Parcelable GBDevice / Serializable specs)
   v
service/DeviceCommunicationService (1,603 lines)   foreground Service, onStartCommand() synchronized (:699) -> handleAction() (:802)
   |  per-device DeviceStruct {GBDevice, DeviceCoordinator, DeviceSupport}
   v
service/ServiceDeviceSupport (544)             decorator: BUSY_CHECKING and THROTTLING flags
   v
service/DeviceSupport (interface) <- AbstractDeviceSupport (1,299) <- AbstractBTLEDeviceSupport (478) / AbstractSerialDeviceSupport (315) / AbstractBTBRDeviceSupport
   v
device family support, e.g. service/devices/huami/HuamiSupport (4,358 lines), xiaomi/XiaomiSupport, garmin, huawei, pebble ...
```
Key points:
* **`GBDeviceService`** is the facade used by *everything* (activities, receivers, notification listener). Each method packs an `Intent` and calls `startService`. Text extras are optionally RTL-fixed. `forDevice(GBDevice)` returns a facade bound to one device (adds `EXTRA_DEVICE`). Complex objects (alarms, weather, calendar specs) ride as `Serializable` extras - subject to Binder transaction limits.
* **`DeviceCommunicationService`**:
  * `onCreate` (`~520`): creates `DeviceSupportFactory`, registers internal (LocalBroadcast: `GBDevice.ACTION_DEVICE_CHANGED`, `BLEScanService.EVENT_DEVICE_FOUND`) and external receivers (ACL_CONNECTED, "GB_RECONNECT", Intent API, device-settings receiver), starts foreground notification (`startForeground` `:1234`), optionally starts `BLEScanService` for scan-based reconnect.
  * `onStartCommand`: `ACTION_CONNECT` -> `connectToDevice` (`:591`); everything else is routed to targeted devices, defaulting to *all initialized devices*; notifications destined for reconnecting devices are cached (max 10 per device, `NOTIFICATIONS_CACHE_MAX`) and replayed after init (`sendCachedNotifications`).
  * `handleAction` is a ~600-line `switch` that unpacks every intent type into a spec object (`NotificationSpec`, `CallSpec`, `MusicSpec`, `WeatherSpec`, `CalendarEventSpec`, ...) and calls the matching `DeviceSupport.onXxx()` method. Before dispatching, text extras are emoji-sanitised and transliterated per device.
  * `setReceiversEnableState` (`:1313`): dynamically (un)registers system receivers (phone call, SMS, music, time, calendar, alarm clock, silent mode, weather receivers, Sleep-as-Android, OsmAnd) depending on the union of capabilities (`FeatureSet.logicalOr(coordinator)`) of the devices currently connected or auto-connecting. So receivers exist only while a device needs them.
  * Holds `deviceStructs` (an `ArrayList` accessed under `synchronized` methods).
* **`DeviceSupportFactory`** (`service/DeviceSupportFactory.java`, 159 lines): picks transport by address shape - one colon -> TCP (Pebble emulator, `createTCPDeviceSupport`), several colons -> Bluetooth, no colon -> treat as a class name (reflection; used by virtual/test devices). For BT it reflects `coordinator.getDeviceSupportClass()`, tries a `(DeviceType)` constructor then a no-arg constructor, wraps in `ServiceDeviceSupport(supportInstance, coordinator.getInitialFlags())` and calls `setContext(device, btAdapter, context)`. It also warns via toast if Bluetooth is off/unsupported.
* **`ServiceDeviceSupport`**: pure decorator. With `BUSY_CHECKING` it drops notifications/set-time/call-state while `GBDevice.isBusy()` (e.g. mid-firmware-install or mid-sync); with `THROTTLING` it drops repeated identical event kinds within 1 s.

### B.4 DeviceManager (`J/devices/DeviceManager.java`, 196 lines)
In-memory authoritative list of known `GBDevice` objects (`deviceList`, "never recreated, only contents change" so ListAdapters can bind directly). It registers a local+global `BroadcastReceiver` for `ACTION_REFRESH_DEVICELIST`, `ACTION_DEVICE_CHANGED`, `BOND_STATE_CHANGED`, `NAME_CHANGED`, alias changes; `refreshPairedDevices()` (`:151`) loads devices from the DB through `DeviceHelper.getAvailableDevices()`, sorts by state then alias, and emits `ACTION_DEVICES_CHANGED`. It also tracks "selected devices" and refreshes the persistent notification via `GB.updateNotification`.

Note: the `GBDevice` held by `DeviceManager`, the Parcelable *copy* inside `ACTION_DEVICE_CHANGED` intents, and the `GBDevice` in `DeviceStruct` are separate objects that are re-synchronised by broadcast (see `DeviceCommunicationService.mReceiver`).

### B.5 GBDevice model and state machine (`J/impl/GBDevice.java`, 754 lines)
Mutable, `Parcelable`. Holds: address (MAC, or class name for virtual), name, alias, `DeviceType` (-> coordinator), firmware versions, model, up to 3 battery levels/states/voltages, RSSI, `DeviceInfo` list, extra info map, busy-task string, and `mState`.

`GBDevice.State` enum (`:712-728`), in increasing order:
`NOT_CONNECTED` -> `WAITING_FOR_RECONNECT` -> `WAITING_FOR_SCAN` -> `SCANNED` -> `CONNECTING` -> `CONNECTED` -> `INITIALIZING` -> `AUTHENTICATION_REQUIRED` -> `AUTHENTICATING` -> `INITIALIZED`. `equalsOrHigherThan` relies on declaration order. "Connected" for UI purposes uses `getSimpleStringId` (CONNECTED/INITIALIZING/INITIALIZED all show as "connecting"/"connected").
* `isConnected()` is true for `CONNECTED` and above; `isInitialized()` true only for `INITIALIZED`.
* State changes are made by (a) `BtLEQueue.setDeviceConnectionState` (CONNECTING/CONNECTED/NOT_CONNECTED/WAITING_FOR_RECONNECT/WAITING_FOR_SCAN), (b) `SetDeviceStateAction` queued inside transactions (INITIALIZING, INITIALIZED, AUTHENTICATING...), (c) `GBDeviceEventUpdateDeviceState`, (d) `DeviceCommunicationService` (SCANNED, WAITING_FOR_SCAN, NOT_CONNECTED on disconnect).
* `GBDevice.DeviceUpdateSubject` (NOTHING, UNKNOWN, DEVICE_STATE, CONNECTION_STATE, ...) tells receivers what changed.
* `sendDeviceUpdateIntent(context, subject)` (`:474`) broadcasts `ACTION_DEVICE_CHANGED` via `LocalBroadcastManager` carrying the parcelled device. A `// TODO: this doesn't really belong here` comment is above it (UI wiring inside the model).
* Busy tracking: `setBusyTask(String)` / `unsetBusyTask()` (`:364/378`; nested busy not supported) feed `ServiceDeviceSupport.checkBusy` and `GBApplication.hasBusyDevice`.

### B.6 DeviceCoordinator interface (`J/devices/DeviceCoordinator.java`, 818 lines; base impl `AbstractDeviceCoordinator` 912 lines; variants `AbstractBLEDeviceCoordinator`, `AbstractBLClassicDeviceCoordinator`)
A coordinator is a stateless descriptor object per `DeviceType` (instantiated lazily by reflection in `DeviceType.getDeviceCoordinator()`, `model/DeviceType.java:609`). `DeviceType` is a 271-entry enum whose constants each carry a coordinator class, so adding a device means editing the enum (single registry, no ServiceLoader/annotations). Main capability groups:
* **Discovery/identity**: `getConnectionType()` (BLE / classic / both), `isConnectable()` (false for beacon-like "scannable" devices), `supports(GBDeviceCandidate)` (default: regex match on advertised *name* via `getSupportedDeviceName()`), `createBLEScanFilters()`, `createDevice(...)`, `getOrderPriority()`, `getManufacturer()`, `getDeviceSupportClass()`, `getInitialFlags()`, `getDeviceNameResource()`, icons.
* **Pairing/bonding**: `getBondingStyle()` (NONE/LAZY/ASK/BOND/REQUIRE_KEY constants), `suggestUnbindBeforePair()`, `getPairingActivity()`, `validateAuthKey()`, `getSupportedDeviceSpecificAuthenticationSettings()`, `getPasswordCapability()`.
* **Health capabilities (boolean flags)**: `supportsActivityDataFetching/Tracking/Tracks`, `supportsStepCounter`, `supportsSleepMeasurement`, `supportsRemSleep/AwakeSleep/SleepScore`, `supportsHeartRateMeasurement/RestingMeasurement/ManualMeasurement/HeartRateStats`, `supportsSpo2(device)`, `supportsStressMeasurement`, `supportsBodyEnergy`, `supportsHrvMeasurement`, `supportsVO2Max*`, `supportsPai*`, `supportsRespiratoryRate`, `supportsTemperatureMeasurement`, `supportsWeightMeasurement`, `supportsCyclingData`, `supportsSpeedzones`, `supportsRealtimeData`, `supportsActiveCalories`.
* **Sample providers (storage binding)**: `getSampleProvider(device, session)` and ~15 typed `get*SampleProvider` methods (stress, body energy, HRV summary/value, VO2max, temperature, SpO2, cycling, HR max/resting/manual, PAI, respiratory, weight, RMR, sleep score); `getActivitySummaryParser`.
* **Device features**: alarms (`getAlarmSlotCount`, `supportsSmartWakeup*`, `supportsAlarmSnoozing/Title/Description`), reminders, world clocks, contacts, canned replies slot counts, `supportsWeather`, `supportsFindDevice`, `supportsMusicInfo`, `supportsCalendarEvents`, `supportsNavigation`, `supportsSleepAsAndroid`, `supportsLedColor/RgbLedColor`, `supportsUnicodeEmojis`, `supportsScreenshots`, `supportsPowerOff`, `supportsWidgets/getWidgetManager`, notification vibration/LED pattern support, `getBatteryCount/getBatteryConfig`, `addBatteryPollingSettings`, `getHeartRateMeasurementIntervals`.
* **Apps/firmware**: `supportsFlashing`, `findInstallHandler(Uri, Context)`, `supportsAppsManagement`, `supportsCachedAppManagement`, `supportsInstalledAppManagement`, `supportsWatchfaceManagement`, `getAppsManagementActivity`, `getWatchfaceDesignerActivity`, `getAppCacheDir`, `getWritableExportDirectory`, `supportsAppListFetching/Reordering`.
* **Settings**: `getSupportedDeviceSpecificSettings(device)` returns an `int[]` of `R.xml.*` resource ids; `getDeviceSpecificSettings(device)` builds a `DeviceSpecificSettings` (screens + sub-screens); `getDeviceSpecificSettingsCustomizer(device)` for runtime tweaks; `getSupportedLanguageSettings`.
* **Lifecycle**: `deleteDevice(device)`; `isExperimental()`; `getCalibrationActivity()`.
The interface is therefore a very wide "feature matrix" (about 150 methods); `FeatureSet.logicalOr` in `DeviceCommunicationService` ORs six of the capability booleans to decide which system receivers to enable.

### B.7 DeviceSupport hierarchy
* `DeviceSupport` (interface, `service/DeviceSupport.java`): `setContext`, `connect()`, `connectFirstTime()`, `isConnected()`, `dispose()`, `setAutoReconnect`/`setScanReconnect`, `useAutoConnect()`, plus ~60 `onXxx()` handlers mirroring `DeviceService` actions (`onNotification`, `onSetTime`, `onSetAlarms`, `onSetCallState`, `onSetMusicInfo/State`, `onSendWeather`, `onFetchRecordedData`, `onFindDevice`, `onInstallApp`, `onEnableRealtimeSteps/HeartRateMeasurement`, `onHeartRateTest`, `onSendConfiguration`, `onReset`, `onPowerOff`, ...).
* `AbstractDeviceSupport` (1,299 lines): holds `gbDevice`, `btAdapter`, `context`; supplies empty default implementations of all `onXxx` (the "optional feature" pattern), and contains **the event sink** `evaluateGBDeviceEvent(GBDeviceEvent)` (`:209`), a long `instanceof` chain dispatching ~20 event types to handlers. Handlers do real app-level work: music events -> `GBMusicControlReceiver` broadcast; call events -> `GBCallControlReceiver`; version/battery/info events -> mutate `GBDevice` and `sendDeviceUpdateIntent`; battery events additionally persist a `BatteryLevel` row via an inner `StoreDataTask extends DBAccess` (`:815`) and raise low/full battery notifications; find-phone events start `FindPhoneActivity` or a notification; sleep-state events trigger configured actions/broadcasts; DND control through `NotificationManager.setInterruptionFilter`; screenshot saving; silent mode.
* `AbstractBTLEDeviceSupport` (478 lines): owns a `BtLEQueue`. `connect()` lazily creates the queue and calls `mQueue.connect()` (`:81`). Implements `GattCallback`/`GattServerCallback`; on `onServicesDiscovered` it builds an "Initializing device" transaction from the subclass's `initializeDevice(TransactionBuilder)` and queues it (`:357-371`; skipped if state is already >= INITIALIZING). Provides `performInitialized(taskName)` (ensures connect + init, returns a builder), `performConnected`, `performImmediately`, `getCharacteristic(UUID)`, `addSupportedService(UUID)`, `addSupportedProfile(...)` (GATT profile helpers in `service/btle/profiles`), optional GATT server services, optional `BleIntentApi`. `getImplicitCallbackModify()` defaults false but "all older devices got this overridden to true" (comment) - a compat flag showing legacy debt.
* `AbstractSerialDeviceSupport` (315 lines): pairs a `GBDeviceIoThread` (transport; e.g. `BtClassicIoThread`) with a `GBDeviceProtocol` (encoder/decoder, 187 lines; `encodeXxx(...)` returns `byte[]`, `decodeResponse(byte[])` returns `GBDeviceEvent[]`). Each `onXxx` -> `sendToDevice(protocol.encodeXxx(...))`; incoming bytes -> `decodeResponse` -> `evaluateGBDeviceEvent`. Used by Pebble, Casio-like, QC35, etc.
* `AbstractBTBRDeviceSupport` + `service/btbr/BtBRQueue` (a socket-based queue with a `HandlerThread` writer and a read thread) - newer BR/EDR RFCOMM abstraction used by newer SPP devices.

### B.8 Event classes (`J/deviceevents/`)
Device -> app events, all subclasses of the marker class `GBDeviceEvent`: `GBDeviceEventAppInfo`, `AppManagement`, `AppMessage`, `BatteryInfo`, `CallControl`, `CameraRemote`, `DisplayMessage`, `FindPhone`, `FmFrequency`, `LEDColor`, `MusicControl`, `NotificationControl`, `Screenshot`, `SendBytes`, `SilentMode`, `SleepStateDetection`, `UpdateDeviceInfo`, `UpdateDeviceState`, `UpdatePreferences`, `VersionInfo`, `WearState`, plus `GBDeviceMusicData`/`GBDeviceMusicUpdate` and a `pebble/` subpackage. Protocol parsers produce them; `AbstractDeviceSupport.evaluateGBDeviceEvent` consumes them (no polymorphic `handle()` on the event; central `instanceof` switch).

### B.9 How events get back to the UI
Mechanism: **in-process `LocalBroadcastManager`** (deprecated androidx API; ~101 files use it) plus plain `sendBroadcast` for a few cross-component/intent-API cases.
* Device state/info changes: `GBDevice.sendDeviceUpdateIntent` -> `ACTION_DEVICE_CHANGED` (parcelled `GBDevice` + `EXTRA_UPDATE_SUBJECT`). Receivers: `DeviceCommunicationService.mReceiver` (refreshes struct, enables/disables receivers, flushes notification cache after init), `DeviceManager`, `ControlCenterv2`, `DevicesFragment`, chart/detail activities.
* Device list: `DeviceManager.ACTION_DEVICES_CHANGED`.
* Messages/toasts/progress: `GB.ACTION_DISPLAY_MESSAGE`, `GB.ACTION_SET_PROGRESS_BAR/TEXT` (used by `FwAppInstallerActivity`, `AbstractDeviceSupport.handleGBDeviceEvent(GBDeviceEventDisplayMessage)`).
* App list: `AbstractAppManagerFragment.ACTION_REFRESH_APPLIST` with parallel indexed extras (`app_name0`, `app_uuid0`, ...) - a hand-rolled serialisation (`AbstractDeviceSupport` `handleGBDeviceEvent(GBDeviceEventAppInfo)`).
* Real-time samples: `DeviceService.ACTION_REALTIME_SAMPLES` with a Serializable sample (e.g. `HuamiSupport.java:2654-2657`); received by `ControlCenterv2`, `DevicesFragment`, `HeartRateDialog`, `LiveActivityFragment`, `DebugActivity`.
* There is **no database observer / Flow**; charts read from the DB when opened or on `ACTION_DEVICE_CHANGED`/refresh.
* Persistent state shown to user: foreground notification built in `GB.updateNotification`.

---

## C. Generic Bluetooth engine

### C.1 BtLEQueue (`J/service/btle/BtLEQueue.java`, 828 lines)
**Threading model**
* One `BtLEQueue` per connected BLE device (created lazily by `AbstractBTLEDeviceSupport.connect()`).
* A dedicated worker thread named "Gadgetbridge GATT Dispatcher" (`:90`) loops on `LinkedBlockingQueue<AbstractTransaction>.take()` (`:98`). It processes `Transaction` (client GATT) and `ServerTransaction` (GATT server) objects strictly sequentially.
* Android's `BluetoothGattCallback` methods run on Binder threads; `InternalGattCallback` (`:492`) forwards to the active `GattCallback` and counts down a latch.
* Volatile flags (`mDisposed`, `mCrashed`, `mAbortTransaction`, `mPauseTransaction`) plus a `mGattMonitor` object for synchronising connect/disconnect.
* Service discovery is posted to the main looper ("appears to fix Samsung connection problems", `:~548`).

**Serialisation of GATT ops**
* Before each action the dispatcher creates a fresh `CountDownLatch(1)` (`:168`), runs `action.run(gatt)`; if `expectsResult()` it blocks on `latch.await()` (`:181`). The latch is released by the matching callback: `onCharacteristicWrite/Read`, `onDescriptorWrite/Read`, `onMtuChanged`, or `checkWaitingCharacteristic` (matches the characteristic stored in `mWaitCharacteristic`). Android's Bluedroid allows one GATT op at a time, and the `BtLEAction` javadoc says exactly that.
* If `action.run` returns false, the rest of the transaction is dropped.
* `GattListenerAction` (last action in a transaction) swaps the per-transaction callback.
* Per-transaction `GattCallback`: `setTransactionGattCallback(transaction.getGattCallback())`; with `mImplicitGattCallbackModify` the callback is *always* replaced by the transaction's (even null).
* `WriteAction`s are held while `mPauseTransaction` is set (polling `Thread.sleep(100)`), used by devices that need to pause writes (e.g. during bonding).

**Timeouts (important finding):** there are **no timeouts** on any latch - all three `await()` calls (`:111` connection, `:132` server action, `:181` client action) are untimed. If Android never delivers the callback, the dispatcher thread blocks until disconnect/`abortCurrentTransaction`/dispose count the latch down (`handleDisconnected` does so, `:336-341`). Higher-level timeouts, where present, are device-specific (operations in `service/devices/*/operations` use `Handler.postDelayed` etc.).

**Waiting for connection:** if a transaction is dequeued while the device is not connected, the dispatcher waits on `mConnectionLatch` (`:110-112`), released by `onServicesDiscovered` success (`:575`). The code comment says no automatic connect is performed by the queue; the DeviceSupport must trigger it.

**Crash handling:** any `Throwable` in the loop sets `mCrashed` and kills the thread (`:197-199`) - the queue is then permanently dead until the support object is recreated.

### C.2 Transactions and actions
* `TransactionBuilder` (167 lines): fluent builder - `read`, `write`, `writeChunkedData(char, data, chunkSize)`, `requestMtu`, `requestConnectionPriority`, `bond`, `notify(char, enable)`, `wait(millis)`, `run(FunctionAction.Function)`, `add(BtLEAction)`, `setCallback(GattCallback)`, `queue(BtLEQueue)`.
* Action classes in `service/btle/actions/`: `WriteAction`, `ReadAction`, `NotifyAction`, `RequestMtuAction`, `RequestConnectionPriorityAction`, `BondAction`, `WaitAction`, `FunctionAction`, `PlainAction`, `ConditionalWriteAction`, `SetDeviceStateAction`, `SetDeviceBusyAction`, `SetProgressAction`, `CheckInitializedAction`, `AbortTransactionAction`, `ServerResponseAction`, `AbstractGattListenerWriteAction`.
* Typical use: `performInitialized("name").write(characteristic, bytes).queue(getQueue())`.
* **Notification subscription** (`NotifyAction.run`, `:96-121`): `setCharacteristicNotification`, then write the CCCD descriptor (ENABLE_NOTIFICATION or ENABLE_INDICATION value depending on characteristic properties); `expectsResult` only if a descriptor was written. Incoming data goes to `onCharacteristicChanged` of the active callback.
* **MTU** (`RequestMtuAction.run` -> `gatt.requestMtu`): `onMtuChanged` counts down the latch. Used by e.g. `PineTimeJFSupport:513` (256) and `HuamiSupport:2168/4190`; the support class stores the negotiated MTU (`AbstractBTLEDeviceSupport.getMTU`).
* **Initialisation** is a transaction assembled by `initializeDevice(builder)`, starting with `CheckInitializedAction` (aborts if already initialised) and ending with `SetDeviceStateAction(INITIALIZED)` provided by each device support (e.g. Huami `InitOperation`).

### C.3 Connection and reconnection
1. `DeviceCommunicationService.connectToDevice` -> `DeviceSupportFactory.createDeviceSupport` -> `DeviceSupport.connect()` -> `BtLEQueue.connect()` (`:~257`).
2. `connect()`: refuses if already connected; closes any previous `BluetoothGatt` ("tribal knowledge says you're better off not reusing"); `cancelDiscovery()`; optionally opens a GATT server; calls `connectGatt(context, autoConnect=false, callback, TRANSPORT_LE)` (`:286-291`; comment: `autoConnect=true` "doesn't really work, too often connection problems"). State -> CONNECTING.
3. `onConnectionStateChange`: CONNECTED -> state CONNECTED, use cached services if present else `discoverServices()` on main thread; DISCONNECTED -> `handleDisconnected` (`:~330`): reset callbacks, clear all queued transactions, set abort flags, release latches, state NOT_CONNECTED, then `maybeReconnect()`.
4. **Auto-reconnect** (`maybeReconnect`, `:363`): if `mAutoReconnect`: (a) when "reconnect via scan" is enabled -> state `WAITING_FOR_SCAN` (`BLEScanService` will emit `EVENT_DEVICE_FOUND`, `DeviceCommunicationService` then calls `connectToDevice`); (b) otherwise `mBluetoothGatt.connect()` (Android-level background connect) and state `WAITING_FOR_RECONNECT`. If neither applies the GATT is closed (`disconnect()`).
5. **Scan-before-reconnect**: `BLEScanService` (429 lines; foreground service of type connectedDevice) scans via `BluetoothLeScanner` and broadcasts `EVENT_DEVICE_FOUND` with address/RSSI. For non-connectable "scannable" devices `DeviceCommunicationService` applies debounce/RSSI thresholds from device prefs and sets state `SCANNED`, resetting to `WAITING_FOR_SCAN` after a timeout. `scanAllDevices()` (`:~552`) pre-sets BLE devices with auto-reconnect to `WAITING_FOR_SCAN` on service start.
6. Additional triggers: `BluetoothConnectReceiver` (ACL_CONNECTED from a known device -> `deviceService(device).connect()`, only if the device pref allows), `AutoStartReceiver` (BOOT_COMPLETED -> connect if "general_autoconnectonbluetooth"), `BluetoothStateChangeReceiver`, `AutoConnectIntervalReceiver` (alarm "GB_RECONNECT" repeating connect attempts).
7. Foreground service kept alive with `START_STICKY`.

### C.4 Bonding helpers
* `util/BondingUtil.java` (441 lines) + `BondingInterface` (implemented by activities). Flow chosen by `coordinator.getBondingStyle()`: NONE/LAZY -> connect immediately (`connectThenComplete`); ASK -> dialog; otherwise `tryBondThenComplete`. `bluetoothBond` calls `BluetoothDevice.createBond()` and listens for `ACTION_BOND_STATE_CHANGED` via `getBondingReceiver`; `getPairingReceiver` handles pairing requests.
* **CompanionDeviceManager**: `BondingUtil` builds an `AssociationRequest` (`:~303`) and calls `CompanionDeviceManager.associate` with a callback; result handled in `handleActivityResult` (`:253`). Used on API 26+ when available, and also grants `REQUEST_COMPANION_RUN_IN_BACKGROUND` (manifest permission).
* `attemptToFirstConnect` (`:136`): after bonding, delayed `deviceService.disconnect()` then `connect(true)` via `DeviceService.connect(firstTime=true)` -> `DeviceSupport.connectFirstTime()`.
* In-queue `BondAction` for devices that bond mid-transaction. `BluetoothPairingRequestReceiver` handles auto-accept of pairing PINs for some devices. `GBDeviceCandidate.isBonded()` is read during discovery.

### C.5 Bluetooth Classic (serial)
* **Legacy path:** `service/btclassic/BtClassicIoThread` (abstract, extends `GBDeviceIoThread extends Thread`). `run()` -> `connect()`: read the device's SDP UUIDs (gives up if none), pick one via overridable `getUuidToConnect(ParcelUuid[])`, `createRfcommSocketToServiceRecord(uuid)`, blocking `connect()` (`:144-159`); then a blocking read loop feeds `GBDeviceProtocol.decodeResponse`; writes are `synchronized write(byte[])`. Reconnect is handled by `AbstractSerialDeviceSupport` / the thread restarting.
* **Newer path:** `service/btbr/BtBRQueue` (Read thread + `HandlerThread` writer) with `AbstractBTBRDeviceSupport`, `BtBRAction`, `SocketCallback`, and its own `Transaction`/`TransactionBuilder`; mirrors the BLE API shape.
* `AbstractBLClassicDeviceCoordinator` marks `ConnectionType.BL_CLASSIC`; `AbstractDeviceCoordinator.getSupportedDeviceSpecificSettings` inserts reconnect settings XML according to the connection type (`:746-752`).

### C.6 Device discovery
* `DiscoveryActivityV2` (932 lines): `startDiscovery()` (`:270`) starts BLE scan with `getBluetoothLeScanner().startScan(null, scanSettings, cb)` (`:363` - **no filters**, there is a "TODO getScanFilters maybe"; filters built from every coordinator's `createBLEScanFilters()` at `:506-509` exist but are unused for the scan call) and classic `BluetoothAdapter.startDiscovery()` (`:410`). Scan settings: LOW_LATENCY, ALL_MATCHES, aggressive match, `PHY_LE_ALL_SUPPORTED` (`:489-500`). Results are queued as `GBScanEvent`s to `GBScanEventProcessor` (dedicated thread that merges per-MAC events) and shown as `GBDeviceCandidate`s.
* **Matching candidates to coordinators**: `DeviceHelper.resolveDeviceType(candidate)` (`util/DeviceHelper.java:128-151`) sorts all `DeviceType`s by `coordinator.getOrderPriority()` and returns the first whose `coordinator.supports(candidate)` is true; result cached per lower-cased MAC (so a wrong first match persists until cache bypass). Default `supports` is a regex match on the advertised *device name* (`AbstractDeviceCoordinator:105-120`); coordinators override it to check service UUIDs, etc. Un-supported devices: tap copies name/MAC/UUIDs to the clipboard for issue reports (`:~700`).
* On tap (`onItemClick :604`): resolve type; if `BONDING_STYLE_REQUIRE_KEY` verify the stored `authkey` pref via `validateAuthKey` (`:625-636`); optionally ask to unbind first; `startPair` -> coordinator's `getPairingActivity()` or `BondingUtil.initiateCorrectBonding`.
* Permissions handled in the activity: BLUETOOTH_SCAN/CONNECT (API 31+), location (<31), plus a location-services-enabled check.
* The Device row in the DB is created lazily the first time `DBHelper.getDevice(gbDevice, session)` is called (e.g. when first storing samples/battery), not at pair time (see `DBHelper:418-430`); `DeviceHelper.getDatabaseDevices()` (`:157-173`) reads "active" devices from the DB to build the app's device list.

---

## D. Feature flows

Legend per feature: (1) start, (2) classes, (3) services, (4) BT ops, (5) parsing, (6) storage, (7) UI.

### D.1 Device discovery and pairing
1. `ControlCenterv2` FAB -> `DiscoveryActivityV2` (also `DiscoveryPairingPreferenceActivity`, `AndroidPairingActivity` for system pairing intents).
2. `DiscoveryActivityV2`, `GBScanEventProcessor`, `GBDeviceCandidate`, `DeviceHelper`, `DeviceType`, `DeviceCoordinator`, `BondingUtil`, `BondingInterface`, device pairing activities.
3. Android `BluetoothLeScanner`/`BluetoothAdapter`, `CompanionDeviceManager`, `GBApplication.deviceService().connect(true)`.
4. LE scan, `createBond`, optional CDM association, then a first connect (`connectFirstTime`) with the "first time" flag, which makes the device support run its pairing/authentication variant (e.g. `HuamiSupport.connectFirstTime` sets a first-time flag consumed in `InitOperation`).
5. Candidate parsing = advertised name/UUID matching only.
6. Device row created on first `DBHelper.getDevice`; auth key (if required) stored in device-specific prefs before pairing (`discovery_need_to_enter_authkey` warning).
7. `ACTION_DEVICES_CHANGED` / `ACTION_DEVICE_CHANGED` update `DevicesFragment`; `BondingInterface.onBondingComplete` finishes the activity.

### D.2 Connect and initialise
1. `GBApplication.deviceService(device).connect()` from `DevicesFragment` card, auto-reconnect triggers (C.3), boot, ACL connect, Intent API (`BLUETOOTH_CONNECT` action, gated by "allow intent API").
2. `GBDeviceService` -> `DeviceCommunicationService.connectToDevice` -> `DeviceSupportFactory` -> `ServiceDeviceSupport` -> `XxxSupport` -> `BtLEQueue`.
3. Services: `DeviceCommunicationService` (foreground), `BLEScanService` (if scan reconnect).
4. `connectGatt`, `discoverServices`, then the init transaction: CheckInitialized -> (optional MTU) -> enable notifications -> auth/handshake -> read device info (battery, firmware) -> set time -> `SetDeviceStateAction(INITIALIZED)`.
5. Per-vendor protocol classes (e.g. Huami `InitOperation`, Xiaomi `XiaomiAuthService`).
6. `Device`/`DeviceAttributes` rows (firmware versions, validity dates) via `DBHelper.getDevice` when state becomes INITIALIZED (`DBHelper:426`).
7. `ACTION_DEVICE_CHANGED` after each state change; `DeviceCommunicationService.mReceiver` on INITIALIZED: `sendCachedNotifications`, `sendDeviceConnectedBroadcast` (Intent API), `updateReceiversState` (registers feature receivers).

### D.3 Notifications (phone -> watch)
1. Android `NotificationListenerService`: `externalevents/NotificationListener` (1,113 lines; manifest-bound with the BIND permission). Also `SMSReceiver`, `CalendarReceiver`, generic Intent API.
2. `NotificationListener`, `AppNotificationType`, `NotificationSpec`, `NotificationType`, `notifications/GoogleMapsNotificationHandler`, `NotificationFilter*` entities, `AppSpecificNotificationSettingsRepository`, `WearableAction` handling for replies.
3. `GBApplication.deviceService().onNotification(spec)` -> `DeviceCommunicationService.handleAction(ACTION_NOTIFICATION)` which re-assembles the spec from the intent, sanitises emojis, transliterates, injects canned replies from device prefs, and calls `deviceSupport.onNotification`.
4. Device-specific: BLE write(s) via a transaction, or serial `encodeNotification`.
5. `onNotificationPosted` (`:284`) runs a long filter chain: service running? quiet hours (`isOutsideNotificationTimes`), work-profile ignore, media sessions (diverted to music), per-app blacklist/whitelist, maps navigation handler, DnD ranking, VoIP call notifications (routed to `onSetCallState`), per-app **DB word filters** (`checkNotificationContentForWhiteAndBlackList`, `:~517`, acquires the DB lock on the listener thread), type mapping, dissecting `Notification` extras into title/body/actions/picture. Notification ID mapping, picture saved to a cache dir for devices that show images.
6. DB read: `NotificationFilter`, `NotificationFilterEntry`, `AppSpecificNotificationSetting`; blacklist in prefs (`GBApplication.loadAppsNotifBlackList`).
7. UI: none directly; `onNotificationRemoved` sends `ACTION_DELETE_NOTIFICATION`; actions from the watch (dismiss, open, mute, reply) return as `GBDeviceEventNotificationControl` -> `AbstractDeviceSupport` -> LocalBroadcast `NotificationListener.ACTION_DISMISS/OPEN/MUTE/REPLY` handled in `NotificationListener.mReceiver` (`:156-250`). While the watch is reconnecting, up to 10 notifications are cached.

### D.4 Incoming calls
1. `externalevents/PhoneCallReceiver` (PHONE_STATE / NEW_OUTGOING_CALL broadcast) or VoIP notification path in `NotificationListener.handleCallNotification` (`:561`).
2. `CallSpec`, `PhoneCallReceiver`, `GBCallControlReceiver`, `GBDeviceEventCallControl`, `GBPrefs` (call delay, "call_privacy_mode").
3. `deviceService().onSetCallState(callSpec)` (optionally delayed via `scheduleOnSetCallState`) -> `deviceSupport.onSetCallState`.
4. Vendor-specific write of ring state; watch buttons reply with a call-control event.
5. State machine in `PhoneCallReceiver` maps RINGING/OFFHOOK/IDLE + last state to `CALL_INCOMING/START/END/OUTGOING`; contact name lookup with READ_CONTACTS.
6. No storage.
7. Reverse path: `AbstractDeviceSupport.handleGBDeviceEvent(GBDeviceEventCallControl)` sends an in-package broadcast -> `GBCallControlReceiver`, which uses `TelecomManager.acceptRingingCall()/endCall()` and falls back to reflection on `ITelephony` for old Android (`GBCallControlReceiver:49-83`); mute via `<package>.MUTE_CALL` broadcast.

### D.5 Alarms
1. `ConfigureAlarms` (list/detail UI, `AlarmDetails`), also phone-alarm forwarding via `AlarmClockReceiver` / `AlarmReceiver` and Sleep-as-Android.
2. `model/Alarm` (interface) implemented by greenDAO entity `Alarm`; `DBHelper.getAlarms(GBDevice)` / `DBHelper.store(alarm)`; `AlarmUtils`; coordinator slots (`getAlarmSlotCount`, smart wake-up etc.).
3. `GBApplication.deviceService(device).onSetAlarms(list)` (`ConfigureAlarms:171`) -> `ACTION_SET_ALARMS` (list ships as Serializable) -> `deviceSupport.onSetAlarms`.
4. Vendor-specific (write alarm slot characteristic, or protocol message).
5. Alarm repetition bitmask, smart wake-up interval, snooze, title/description per coordinator capability.
6. Table `ALARM` (unique index deviceId+userId+position); legacy alarms migrated from prefs (`storeMigratedAlarms`, `ConfigureAlarms:~108-118`).
7. UI re-reads DB.

### D.6 Activity/steps sync (the core data path)
1. Triggers: manual (Charts pull-to-refresh, `ControlCenterv2`/`DevicesFragment` sync button -> `deviceService().onFetchRecordedData(RecordedDataTypes.TYPE_SYNC)`), periodic via `GBAutoFetchReceiver` (alarm; throttled by `auto_fetch_interval_limit`), on-connect auto fetch, Intent API (`COMMAND_ACTIVITY_SYNC`, gated by pref `intent_api_allow_activity_sync`).
2. `DeviceCommunicationService` `ACTION_FETCH_RECORDED_DATA` (`:923`) -> `deviceSupport.onFetchRecordedData(dataTypes)`. Example family - Huami (`HuamiSupport:1687`): enqueue `FetchActivityOperation`, `FetchSportsSummaryOperation`, `FetchStressAutoOperation`, `FetchPaiOperation`, `FetchSpo2NormalOperation`, ... into a `fetchOperationQueue` (`service/devices/huami/operations/fetch/*`, base `AbstractFetchOperation` -> `AbstractBTLEOperation`).
3. `AbstractBTLEOperation` (218 lines) subclasses implement a multi-step state machine on top of `TransactionBuilder`; the device is marked busy (`setBusyTask`) during fetch.
4. BLE: write "fetch from timestamp" command to a control characteristic, device streams chunks on a notification characteristic, app ACKs (`sendAck(keepDataOnDevice)` - choosing whether the band deletes the data), optional second fetch step for more data.
5. `AbstractFetchOperation.onCharacteristicChanged` (`:120`) buffers chunks, validates, and `processBufferedData()` -> `handleActivityData(timestamp, bytes)`; `FetchActivityOperation.handleActivityData` (`:68`) turns each fixed-size record into a `MiBandActivitySample` (one per minute, timestamp incremented).
6. Storage inside the BT operation itself (no separate repository layer): `GBApplication.acquireDB()` -> `coordinator.getSampleProvider(device, session)` -> `DBHelper.getDevice/getUser` -> `sampleProvider.addGBActivitySamples(...)` (`FetchActivityOperation:101-119`). Entities: `MiBandActivitySample`, `HuamiExtendedActivitySample`, `XiaomiActivitySample`, `GarminActivitySample`, etc. (see E). Last-sync timestamp kept in device prefs (`getLastSyncTimeKey`).
7. UI: sync progress via `GB.ACTION_SET_PROGRESS_*`/busy state in `GBDevice` shown on the device card; when done, charts reload from the DB via `SampleProvider`s (charts hold their own `AbstractChartFragment` logic with a `ChartsHost`).

### D.7 Heart rate (realtime and history)
1. Realtime: user starts measurement in the UI (`HeartRateDialog`, `LiveActivityFragment`, `DebugActivity` -> `deviceService().onHeartRateTest()` / `onEnableRealtimeHeartRateMeasurement(true)` / `onEnableRealtimeSteps(true)`; actions `ACTION_HEARTRATE_TEST`, `ACTION_ENABLE_REALTIME_HEARTRATE_MEASUREMENT`).
2. Vendor Support (`HuamiSupport:1583,1600,1754`), `HeartRateCapability`, `HeartRateUtils`.
3. `DeviceCommunicationService` routes ACTIONs to support.
4. BLE: write to heart-rate control characteristic (start/continuous), keep-alive pings; subscribe to HR measurement notification.
5. Notification payload parsed into an `ActivitySample` subclass (steps/HR) and, for live data, a `Serializable` sample.
6. Samples are stored as normal activity samples through the provider (`HuamiSupport` around `:2640-2662`, "Unable to acquire db for saving realtime samples" warning on DB-lock failure) and broadcast.
7. `ACTION_REALTIME_SAMPLES` LocalBroadcast -> `HeartRateDialog`, `LiveActivityFragment` chart, `ControlCenterv2`.
History: part of `ActivityKind` samples (`heartRate` column in activity sample entities); separate entities for HR max/resting/manual (`HuamiHeartRate*Sample`, `GarminHeartRateRestingSample`, `ColmiHeartRateSample`, `CmfHeartRateSample`, `HeartPulseSample`); provider getters `getHeartRateMax/Resting/ManualSampleProvider`. Devices that support periodic HR measure intervals expose `getHeartRateMeasurementIntervals()`.

### D.8 Sleep
1. Sleep arrives together with activity fetch (D.6): devices report per-minute samples with a raw kind (light/deep/REM), or dedicated sleep stage/session records (Xiaomi, Garmin, CMF, Colmi).
2. `SampleProvider.normalizeType(rawKind)` -> `ActivityKind` (`model/ActivityKind.java`); `SleepAnalysis`, `ActivitySleepChartFragment`, `DaySleepChartFragment`, `SleepCollectionFragment`; entities such as `XiaomiSleepTimeSample`, `XiaomiSleepStageSample`, `GarminSleepStageSample`, `GarminSleepStatsSample`, `CmfSleepSessionSample/StageSample`, `ColmiSleepSessionSample`, `SleepScore` via `getSleepScoreProvider`.
3-5. As D.6; Xiaomi uses `XiaomiActivityFileFetcher` / `XiaomiActivityParser` to download binary activity files then parse them on the phone (`service/devices/xiaomi/activity/impl`).
6. Tables per family (see E).
7. Charts via `SleepAnalysis` (post-processing on the phone). Real-time sleep detection: `GBDeviceEventSleepStateDetection` -> user-configured broadcasts/actions (`AbstractDeviceSupport:698-760`). Sleep-as-Android integration: `externalevents/sleepasandroid/*`, `service/SleepAsAndroidSender`.

### D.9 Firmware and app install
1. User opens a file (VIEW intent -> `OpenFwAppInstallerActivity`/`FwAppInstallerActivity`), or app manager actions. Manifest has hundreds of `pathPattern` lines for `.pbw/.pbz/.pbl` etc. (`AndroidManifest.xml:~395-420`).
2. `FwAppInstallerActivity` (extends `AbstractGBActivity`), `InstallActivity` base, `InstallHandler` (from `coordinator.findInstallHandler(uri, context)`; first coordinator that recognises the file wins, `FwAppInstallerActivity:~251`), `GenericItem`, `ItemWithDetails`, device-specific `*InstallHandler`/`*FWHelper` (e.g. `HuamiFWHelper`).
3. `GBApplication.deviceService(device).onInstallApp(uri)` -> `ACTION_INSTALL` -> `deviceSupport.onInstallApp(uri)` (`DeviceCommunicationService:1037`).
4. Chunked BLE or serial file transfer inside long-running operations (`service/devices/*/operations/update*`); Nordic DFU for some (PineTime via `PineTimeDFUService` extends `DfuBaseService`).
5. Firmware validity check in install handler (version/hw compatibility, CRC) before enabling "Install".
6. No DB storage; cached apps stored in app dirs (`getAppCacheDir`).
7. `FwAppInstallerActivity` registers for `ACTION_DEVICE_CHANGED`, `GB.ACTION_DISPLAY_MESSAGE`, `ACTION_SET_PROGRESS_BAR/TEXT` (`:~196-201`); `GBDevice.setBusyTask` blocks other actions while installing.

### D.10 Weather (no internet in mainline)
1. **External app pushes data**; Gadgetbridge never fetches weather itself in the mainline flavor (no INTERNET permission). Sources: (a) generic broadcast `nodomain.freeyourgadget.gadgetbridge.ACTION_GENERIC_WEATHER` with JSON extras `WeatherJson` (+ `WeatherSecondaryJson`) handled by `externalevents/GenericWeatherReceiver` (`:44-88`); (b) "Weather notification" protocol (`ru.gelin.android.weather.notification.ACTION_WEATHER_UPDATE_2`) -> `WeatherNotificationReceiver` (manifest `exported=true`); (c) LineageOS/CM weather provider (AIDL + `LineageOsWeatherReceiver`/`CMWeatherReceiver`); (d) TinyWeatherForecastGermany (`TinyWeatherForecastGermanyReceiver`); (e) OmniJaws content-provider observer (`OmniJawsObserver`).
2. `WeatherSpec`, `model/Weather` singleton (cache file in cache dir, `Weather.getInstance().setCacheFile`), receivers above.
3. `GBApplication.deviceService().onSendWeather(list)` -> `ACTION_SEND_WEATHER` -> `deviceSupport.onSendWeather` (`DeviceCommunicationService:1098`). Weather receivers are only registered while at least one connected/auto-connecting device `supportsWeather()` (`setReceiversEnableState:~1420`).
4. Vendor-specific write (e.g. Xiaomi `XiaomiWeatherService`, Huami weather condition mapping in `HuamiWeatherConditions`).
5. JSON -> `WeatherSpec` with `safelyGet` defaults.
6. Cached on disk only (no DB).
7. None (silent), except debug.
Security note: `GenericWeatherReceiver` is registered at runtime with `RECEIVER_EXPORTED` and no permission (`DeviceCommunicationService:1422`), so any installed app can feed weather.

### D.11 Music control and track info
1. Phone -> watch: playback state/metadata come from `NotificationListener.handleMediaSessionNotification` (`:741-790`) using `MediaController` callbacks (the NotificationListener's component name is used to get active sessions via `MediaSessionManager`, `util/MediaManager.java:92-93`), and from legacy broadcast receivers (`MusicPlaybackReceiver` listening to a list of player intents defined in `DeviceCommunicationService.mMusicActions`, e.g. Spotify/PowerAmp/Android music).
2. `MusicSpec`, `MusicStateSpec`, `MediaManager`, `MusicPlaybackReceiver`, `GBMusicControlReceiver`, `GBDeviceEventMusicControl`.
3. `deviceService().onSetMusicInfo/State` (debounced 100 ms in `NotificationListener` via `Handler`) -> support.
4. Vendor-specific writes.
5. Direct field mapping.
6. None.
7. Watch->phone: `GBDeviceEventMusicControl` -> `AbstractDeviceSupport` broadcast -> `GBMusicControlReceiver` which sends media `KeyEvent`s through `AudioManager` (`:25-70`) or adjusts volume.

### D.12 Find phone / find device
1. Watch->phone: `GBDeviceEventFindPhone` (START, START_VIBRATE, VIBRATE, STOP) emitted by the vendor parser.
2. `AbstractDeviceSupport.handleGBDeviceEvent(GBDeviceEventFindPhone)` (`:258-340`): either launches `activities/FindPhoneActivity` (ring + vibrate, can be dismissed) or posts a notification (when a background activity start is not allowed).
3. Phone->watch: `deviceService().onFindDevice(boolean)` (`ACTION_FIND_DEVICE`), plus `ACTION_PHONE_FOUND` back to the device (stop signal).
4-5. Vendor-specific.
6. None.
7. FindPhoneActivity UI (sound via `RingtoneManager` or `GBTextToSpeech`-like utils).

### D.13 Time sync
1. On connect (device init transactions call their own `setTime`), plus `externalevents/TimeChangeReceiver` for `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED` and an app-defined DST/periodic alarm (re-scheduled after each firing, `:78-90`), gated by pref `datetime_synconconnect`.
2. `TimeChangeReceiver`, `DeviceService.onSetTime`.
3. `ACTION_SETTIME` -> `deviceSupport.onSetTime()` (throttled and busy-gated by `ServiceDeviceSupport`).
4-5. Vendor-specific write of local time + TZ offset (calendar packing, etc.); wake lock acquired for 10 s in receiver.
6. None. 7. None.

### D.14 Device settings (DeviceSpecificSettings)
1. `DevicesFragment` card -> `DeviceSettingsActivity` -> `DeviceSpecificSettingsFragment` (1,472 lines).
2. `DeviceCoordinator.getDeviceSpecificSettings(device)` returns a `DeviceSpecificSettings` object (a tree of screens, each a list of `R.xml.devicesettings_*` resources; `AbstractDeviceCoordinator:~759-770` also inserts connection/reconnect/auth sets automatically). `DeviceSpecificSettingsCustomizer` runs per-device logic (hide/show, dynamic summaries, e.g. `HuamiSettingsCustomizer`). `DeviceSpecificSettingsHandler`, `DeviceSettingsUtils`, `DeviceSettingsPreferenceConst` (~500 lines of preference key constants).
3. Prefs live in `SharedPreferences` file `devicesettings_<MAC>` (see F). Changes are observed in the fragment and, for each changed key, it calls `GBApplication.deviceService(device).onSendConfiguration(key)` (action `ACTION_SEND_CONFIGURATION`) -> `deviceSupport.onSendConfiguration(config)` where the support class reads the pref and writes the corresponding command to the device. `GBDeviceEventUpdatePreferences` lets a device push settings back to prefs (`AbstractDeviceSupport:~416`).
4. Per-vendor.
5. Preference XML -> typed values via `DevicePrefs`.
6. Prefs only (not DB), with a few exceptions (alarms, reminders, world clocks, contacts in DB).
7. Third-party control: `DeviceSettingsReceiver` accepts `SET_DEVICE_SETTING` broadcasts for a device if the device pref `third_party_apps_set_settings` is true and the MAC matches a strict pattern (`DeviceSettingsReceiver:56-75`).

### D.15 Data export / import / backup
1. `DataManagementActivity` (DB export/import/delete, ZIP backup), `PeriodicExporter` (auto-export via `AlarmManager`; pref `auto_export_enabled`, interval hours, location = a URI), Intent API `COMMAND_TRIGGER_EXPORT` (pref-gated), `ActivityTrackExporter`/`GPXExporter` (`J/export`).
2. `database/DBHelper.exportDB/importDB`, `util/backup/ZipBackupExportJob` / `ZipBackupImportJob`, `AbstractZipBackupJob` (`preferences/global.json`, `preferences/device_<id>.json`, DB file, external files dir, metadata), `JsonBackupPreferences`, `GBZipFile`, `GBTarFile`, `ImportExportSharedPreferences`, `FileUtils`.
3. Runs as `AsyncTask`/threads in activities.
4. n/a.
5. SQLite file copy (`exportDB` writes the raw DB through `DBHandler`); prefs JSON via `JsonBackupPreferences.exportFrom(SharedPreferences)` which iterates `getAll()` - **this includes device-specific prefs and therefore auth keys in clear text** (`ZipBackupExportJob:~91-105` exports global prefs and the prefs of every active device).
6. Output to a user-chosen SAF URI; the ZIP also bundles everything under `FileUtils.getExternalFilesDir()` (logs, GPX, caches) (`:~53-61`).
7. `BackupRestoreProgressActivity` shows progress; after import `GBApplication.restart()` is used (`:176-189`, hard process exit via alarm restart).
Manifest: `allowBackup="false"`, `fullBackupContent="false"` (`AndroidManifest.xml:112-114`).

### D.16 Logging / debug
1. `GBApplication.setupLogging(boolean)` toggled by pref `log_to_file` (default false); `Logging` base class + `GBEnvironment`-aware subclass; logback `RollingFileAppender` with `SizeAndTimeBasedRollingPolicy`: **2 MB** per file, **10** history files (`Logging.java:192-193`); log dir = `FileUtils.getExternalFilesDir()` (`GBApplication:150`). Tests set the log dir through system properties.
2. `GB.java` (700 lines): static helper for toasts, notifications, `GB.log(msg, level, exception)`, progress broadcasts, export-failed notifications; `GBExceptionHandler` installs an uncaught exception handler writing the stack trace to the log and optionally notifying; `DebugActivity` (1,260 lines) = manual triggers for nearly every `DeviceService` call plus log sharing and "fetch debug logs" for Huami (`FetchDebugLogsOperation`).
3-7. Sensitive-data logging: BLE payloads are logged at debug level using `Logging.formatBytes` (e.g. `BtLEQueue:~603-640`) and `WriteAction.writeValue` logs written bytes when debug is on; auth keys can therefore appear in file logs if debug logging is enabled and an auth packet is written.

---

## E. Database

### E.1 Technology
SQLite via greenDAO 2.2.1; one database named `Gadgetbridge` in app-private storage (no SQLCipher/Keystore in code: grep for `AndroidKeyStore|EncryptedSharedPreferences|SQLCipher` returns nothing). Access via singleton `LockHandler` (`J/LockHandler.java`) holding `DaoMaster`/`DaoSession`.

### E.2 Access pattern and locking
`GBApplication.acquireDB()` (`:388`) tries a single global `ReentrantLock` for up to 30 s and returns the shared `DBHandler` (must be released on the same thread; try-with-resources is the idiom, `DBHandler` is `AutoCloseable` that calls `releaseDB`). Everything - UI, BLE threads, notification listener, receivers - serialises on this one lock, and callers must not retain the handler. `DBAccess` (`database/DBAccess.java`) is an `AsyncTask` wrapper (deprecated API) used by background writes (battery, etc.). The DAO session has an identity cache; `DBHelper.clearSession()` is called on memory trim.

### E.3 Entities (106 in `GBDaoGenerator`, `addEntity(schema, "...")`)
* **Core**: `User`, `UserAttributes` (height, weight, goals, validity dates), `Device`, `DeviceAttributes` (firmware versions + validity window), `Tag`, `ActivityDescription`, `ActivityDescTagLink`, `BatteryLevel`, `BaseActivitySummary` (workouts: start/end, kind, GPX path, raw details path, summary JSON), `CalendarSyncState`, `PendingFile`.
* **Per-device-family activity samples** (composite PK `timestamp + deviceId`, FK to `Device`/`User`, plus `userId`): `MiBandActivitySample`, `HuamiExtendedActivitySample`, `XiaomiActivitySample`, `CmfActivitySample`, `ColmiActivitySample`, `PebbleHealthActivitySample`, `PebbleMisfitSample`, `PebbleMorpheuzSample`, `HPlusHealthActivitySample`, `No1F1ActivitySample`, `XWatchActivitySample`, `ZeTimeActivitySample`, `ID115ActivitySample`, `JYouActivitySample`, `WatchXPlusActivitySample`, `TLW64ActivitySample`, `SonySWR12Sample`, `CasioGBX100ActivitySample`, `LefunActivitySample`, `BangleJSActivitySample`, `FitProActivitySample`, `PineTimeActivitySample`, `WithingsSteelHRActivitySample`, `HybridHRActivitySample`, `VivomoveHrActivitySample`, `GarminActivitySample`, `MakibesHR3ActivitySample`, `HuaweiActivitySample`, `Wena3ActivitySample`, `CyclingSample`.
* **Per-family time-series (non-minute) samples**: Huami (`HuamiStressSample`, `HuamiSpo2Sample`, `HuamiHeartRateManual/Max/RestingSample`, `HuamiPaiSample`, `HuamiSleepRespiratoryRateSample`), Xiaomi (`XiaomiSleepTimeSample`, `XiaomiSleepStageSample`, `XiaomiManualSample`, `XiaomiDailySummarySample`), `HeartPulseSample`, CMF (`CmfStressSample`, `CmfSpo2Sample`, `CmfSleepSessionSample`, `CmfSleepStageSample`, `CmfHeartRateSample`, `CmfWorkoutGpsSample`), Colmi (HR, stress, SpO2, sleep session/stage, HRV value/summary), Garmin (`GarminFitFile` (raw FIT blobs), `GarminStressSample`, `GarminBodyEnergySample`, `GarminSpo2Sample`, `GarminSleepStageSample`, `GarminEventSample`, `GarminHrvSummary/ValueSample`, `GarminRespiratoryRateSample`, `GarminHeartRateRestingSample`, `GarminRestingMetabolicRateSample`, `GarminSleepStatsSample`, `GarminIntensityMinutesSample`), Sony Wena 3 (`Wena3BehaviorSample`, `Wena3Vo2Sample`, `Wena3StressSample`, `Wena3HeartRateSample`, `Wena3EnergySample`, `Wena3CaloriesSample`), Lefun (`LefunBiometricSample`, `LefunSleepSample`), `HybridHRSpo2Sample`, `FemometerVinca2TemperatureSample`, `MiScaleWeightSample`.
* **Overlays / workouts**: `PebbleHealthActivityOverlay`, `HPlusHealthActivityOverlay`, `WatchXPlusHealthActivityOverlay`, Huawei (`HuaweiWorkoutSummarySample`, `HuaweiWorkoutDataSample`, `HuaweiWorkoutPaceSample`, `HuaweiWorkoutSwimSegmentsSample`, `HuaweiDictData`, `HuaweiDictDataValues`).
* **Configuration-like data**: `Alarm`, `Reminder`, `WorldClock`, `Contact`, `NotificationFilter`, `NotificationFilterEntry`, `AppSpecificNotificationSetting`.
Observation: no "one canonical sample table" - each vendor family has its own table(s), which scales poorly (the schema is 92 versions old).

### E.4 Sample provider pattern
* `devices/SampleProvider<T extends ActivitySample>` interface; `AbstractSampleProvider<T>` (generic greenDAO-backed implementation: `getAllActivitySamples(from,to)`, `getActivitySamples`, `addGBActivitySample(s)`, `getLatestActivitySample`, `hasHighResData`, `normalizeType(rawKind) -> ActivityKind`, `toRawActivityKind`, `normalizeIntensity`).
* One concrete provider per family (e.g. `MiBandSampleProvider`, `HuamiExtendedSampleProvider`, `XiaomiSampleProvider`, ...), obtained from the coordinator: `coordinator.getSampleProvider(device, session)`.
* Typed `TimeSampleProvider<T>` / `AbstractTimeSampleProvider` / `AbstractSampleToTimeSampleProvider` for stress/SpO2/HRV/etc. (`getAllSamples(from,to)`, `addSample`, `getLatestSample`, first/last sample queries). Generated entity base classes (`Abstract*Sample` in `J/entities/`, committed) give a common interface (`ActivitySample`, `HeartRateSample`, `StressSample`, ...), and codegen adds `@Override` to the specific getters via `codeBeforeGetterAndSetter(OVERRIDE)`.
* UI/Charts code is device-agnostic: it asks the coordinator for provider(s) and works against interfaces, with `ActivityKind` normalisation.

### E.5 Schema versioning and migrations
* The schema number (92) is bumped by hand in `GBDaoGenerator`. `DBOpenHelper extends DaoMaster.OpenHelper` (`J/database/DBOpenHelper.java:20-50`): on `onUpgrade` it **first** runs `DaoMaster.createAllTables(db, true)` (create-if-not-exists for every entity) and **then** `new SchemaMigration("GadgetbridgeUpdate_").onUpgrade(db, old, new)`; `onDowngrade` likewise.
* `database/schema/SchemaMigration` (`:36-75`) loops versions and loads class `GadgetbridgeUpdate_<N>` by reflection (`Class.forName(prefix + N)`); each implements `DBUpdateScript { upgradeSchema(db); downgradeSchema(db); }`. Only versions that need non-trivial SQL have a class (26 scripts: 14, 15, 17, 22, 23, 24, 26, 27, 29, 30, 35, 42, 44, 45, 51, 62, 66, 71, 72, 73, 79, 80, 83, 84, 85, 89). Adding a column/table that greenDAO can create needs no script, because `createAllTables(..., ifNotExists)` handles new tables; ALTERs and data moves need scripts.
* Consequence: downgrades are "supported" (scripts have `downgradeSchema`) but the generic downgrade just creates tables and runs whatever scripts exist, so correctness is not verified automatically. Unit tests for schema upgrade are limited. (There are no exported schema JSONs as in Room.)
* App-level prefs have their own version (45) and migrations in `GBApplication` (see B.1).

---

## F. Preferences

### F.1 Layout
* **Global prefs**: default `SharedPreferences` (`PreferenceManager.getDefaultSharedPreferences`), wrapped by `util/GBPrefs` (extends `Prefs`; `GBApplication:~228`). `Prefs` is a null/empty-safe wrapper over `SharedPreferences` (string "" is treated as unset). Key constants live in `GBPrefs` and `activities/SettingsActivity`. Examples: `log_to_file`, `language`, `minimize_priority`, `auto_export_*`, `datetime_synconconnect`, `notification_filter`, intent-API gates (`intent_api_allow_activity_sync`, `intent_api_allow_trigger_export`, `PREF_ALLOW_INTENT_API`), `GBPrefs.LAST_DEVICE_ADDRESSES`, `RECONNECT_*`.
* **Device-specific prefs**: a separate `SharedPreferences` file per device: name = `"devicesettings_" + <MAC or identifier>` in `MODE_PRIVATE` (`GBApplication.java:1927-1932`). `GBApplication.getDevicePrefs(GBDevice)` wraps it in `util/preferences/DevicePrefs`. Preference screens are driven by the coordinator's XML list; key names are shared constants in `DeviceSettingsPreferenceConst` (a ~535-line list of string constants; `PREF_AUTH_KEY = "authkey"` at `:535`).
* Device identifier note: the file is keyed by `getAddress()`, so MAC address changes (volatile identifiers, `DeviceAttributes.volatileIdentifier`) matter for some devices; `GBApplication.deleteDeviceSpecificSharedPrefs` removes a device's file when it is deleted.
* Widgets: `WidgetPreferenceStorage`.
* Per-app/per-calendar blacklists: global prefs keys plus DB for finer filters.

### F.2 Where auth keys are stored (security relevant)
* Plain-text strings in the device-specific SharedPreferences file under key `authkey` (XML file `shared_prefs/devicesettings_<MAC>.xml` in app-private storage). Entry UI: `res/xml/devicesettings_pairingkey.xml` (an `EditTextPreference`, max length 16) shown via `getSupportedDeviceSpecificAuthenticationSettings`.
* Readers/writers found: `service/devices/huami/operations/init/InitOperation.java:97`, `service/devices/xiaomi/XiaomiAuthService.java:300,318`, `service/devices/huawei/HuaweiSupportProvider.java:680-706` (it also *writes* a derived key as hex), `service/devices/soflow/SoFlowSupport.java:125`, `service/devices/cmfwatchpro/CmfWatchProSupport.java:285,493` (key learned from the device and stored by emitting `GBDeviceEventUpdatePreferences("authkey", ...)`), `service/devices/qhybrid/adapter/fossil_hr/FossilHRWatchAdapter.java:1627`, `devices/miband/MiBandPairingActivity.java:97-102` (generates a random key and stores it), `activities/discovery/DiscoveryActivityV2.java:628` (presence/validity check).
* No encryption at rest: no Android Keystore, no `EncryptedSharedPreferences`; the app relies on Android app sandboxing and `allowBackup=false`.
* They are exported in clear text into the user's ZIP backup (`preferences/device_<id>.json`, `AbstractZipBackupJob:37`) and can be logged if debug file logging + bytes logging is on.
* Other secrets-like data in the DB: none (the DB stores health data in plain SQLite; Garmin raw FIT files are stored as blobs).

### F.3 Preferences vs service synchronisation
`DeviceCommunicationService` registers itself as `OnSharedPreferenceChangeListener` on global prefs (auto-reconnect toggle, HR chart limits, Intent API allow flag) (`:1572-1586`); device-specific changes flow through `onSendConfiguration`.

---

## G. Dependency map

```mermaid
flowchart TD
  subgraph UI[UI layer - activities/fragments]
    CC[ControlCenterv2 + Dashboard/Devices fragments]
    DISC[DiscoveryActivityV2]
    SET[DeviceSettingsActivity / Fragment]
    CH[Charts / Workouts]
    FW[FwAppInstallerActivity]
  end

  subgraph EXT[External triggers - externalevents/]
    NL[NotificationListener]
    PCR[PhoneCallReceiver / SMS / Calendar]
    WX[Weather receivers]
    MU[MusicPlaybackReceiver / MediaManager]
    TC[TimeChangeReceiver / AutoStart / ACL]
    API[IntentApiReceiver / DeviceSettingsReceiver]
  end

  APP[GBApplication static facade]
  DS[GBDeviceService - Intent builder]
  DCS[DeviceCommunicationService - foreground]
  DM[DeviceManager]
  SDS[ServiceDeviceSupport decorator]
  SUP[AbstractDeviceSupport - AbstractBTLE / Serial / BTBR]
  FAM[Per-family Support + Operations + Protocol/Parsers]
  Q[BtLEQueue / BtBRQueue / BtClassicIoThread]
  BT[(Android BT stack)]
  COORD[DeviceType enum -> DeviceCoordinator]
  DB[(SQLite via greenDAO: LockHandler/DaoSession)]
  PREF[(SharedPreferences: global + devicesettings_MAC)]
  BC{{LocalBroadcastManager}}

  CC --> APP
  DISC --> APP
  SET --> APP
  FW --> APP
  EXT --> APP
  APP --> DS
  DS -->|startService Intent| DCS
  DCS --> COORD
  DCS --> SDS --> SUP --> FAM
  FAM --> Q --> BT
  BT --> Q --> FAM
  FAM -->|GBDeviceEvent| SUP
  SUP -->|sendDeviceUpdateIntent etc| BC
  BC --> CC
  BC --> DM
  BC --> DCS
  BC --> FW
  FAM -->|acquireDB| DB
  CH -->|SampleProvider| DB
  DISC --> COORD
  SET --> COORD
  SET --> PREF
  FAM --> PREF
  NL --> DB
  DM --> DB
  APP --> PREF
```

Layering reality: UI and external receivers talk to the service through a **static singleton** (`GBApplication.deviceService()`), the service talks to device supports synchronously on its main-thread `onStartCommand`, device supports talk to the BT stack through per-device queues, and responses come back as **broadcasts**. The DB is touched from every layer (UI, BT operations, listener service) through one global lock.

---

## H. Lessons for WearBridge

### Strengths worth reusing conceptually
1. **Coordinator (descriptor) vs Support (runtime) split.** `DeviceCoordinator` is a stateless capability/metadata object; `DeviceSupport` is the stateful protocol driver (`DeviceType.java:609`, `DeviceSupportFactory.createServiceDeviceSupport`). Keeps UI free of protocol code - UI asks capability questions only. Reuse, but replace the 150-method interface with small capability interfaces (e.g. `SupportsAlarms`, `SupportsWeather`).
2. **Single outbound command vocabulary.** `DeviceService`/`DeviceSupport` define one set of verbs (notify, set time, alarms, music, weather, fetch) so new transports/devices plug in without changing callers. Reuse as a typed command bus (sealed command classes) instead of Intents with loose extras.
3. **Transaction/action queue for GATT** (`TransactionBuilder` + `BtLEQueue`): atomic multi-step command sequences, per-transaction callbacks, abort-on-disconnect, "wait for result" semantics reflect Bluedroid's single-op limit (`BtLEAction` javadoc). Reuse the idea, but add per-action timeouts and a coroutine/`suspend` API.
4. **Init-gating via `GBDevice.State`** with a fine-grained ladder (SCANNED..INITIALIZED) and `CheckInitializedAction`; makes UI states explicit and lets features wait for INITIALIZED. Reuse as an immutable sealed-class state exposed via `StateFlow`.
5. **Capability-driven receiver registration** (`setReceiversEnableState`, `FeatureSet.logicalOr`): system receivers (call, SMS, weather, calendar) exist only if a connected device needs them. Good for battery/privacy.
6. **Decorator for cross-cutting policy** (`ServiceDeviceSupport`: busy-check + throttling) - keeps policy out of vendor code. Reuse as interceptors in the command bus.
7. **Event normalisation from device to app** (`GBDeviceEvent` family): protocol parsers emit semantic events rather than touching the app. Keep, but dispatch polymorphically/sealed-`when` instead of one `instanceof` ladder in `AbstractDeviceSupport` (`:209-250`).
8. **Per-device settings as data** (XML + coordinator list + customizer): settings screens are composed from reusable fragments. Reuse by modelling settings as a schema (typed definitions + defaults) rather than 299 XML files plus 535 string constants.
9. **Intent API with explicit per-feature opt-in prefs** (`intent_api_allow_*`, `third_party_apps_set_settings`, MAC regex validation): privacy-friendly pattern for automation.
10. **Weather via push from external apps, no INTERNET permission** (`GenericWeatherReceiver`; permission commented out in the main manifest; only the `banglejs` flavor adds INTERNET) - aligns with WearBridge's privacy goal. Keep the architecture, but protect the receiver with a signature permission or a user-selected sender allow-list.
11. **Flavor-level capability gating of network access** (`INTERNET_ACCESS` build config + manifest overlay) - reuse so a "network" flavor is physically separate.
12. **Pluggable sample providers over per-family entities**: the UI never sees vendor tables, only `SampleProvider` / `TimeSampleProvider` interfaces and normalised `ActivityKind`. Reuse the abstraction, but store normalised samples (see weakness 5).

### Weaknesses to avoid (with evidence)
1. **God classes and giant switch statements**: `HuamiSupport` 4,358 lines, `PebbleProtocol` 2,723, `HuaweiSupportProvider` 2,514, `DeviceCommunicationService` 1,603 (a ~600-line `handleAction` switch from `:802`), `GBApplication` 2,096 lines mixing app init, DB lock, prefs migration, static facades, blacklist loading, locale; `DeviceSpecificSettingsFragment` 1,472; `DebugActivity` 1,260. Split by feature (notifications, fetch, settings) and by layer.
2. **Global mutable state / service locator**: `GBApplication.deviceService()`, `acquireDB()` (about 236 call sites), `getPrefs()`, `getContext()` (about 1,350 static refs); statics set in the constructor (`context = this`, `GBApplication.java:~193`). Hard to test and creates hidden init-order requirements ("don't do anything before logging is set up"). Use DI (Hilt/Koin) and interfaces for DB/prefs/device service.
3. **Intent-as-RPC between UI and service** (`GBDeviceService.invokeService`): large specs shipped as `Serializable` extras (alarms, weather, calendar) risk `TransactionTooLargeException`; `startService` can throw `IllegalStateException` in background (caught and logged at `GBDeviceService:119-123`, i.e. silently dropped command). Use a bound service/in-process interface or `Flow` of commands.
4. **Broadcast-based state propagation** (`LocalBroadcastManager`, deprecated, ~101 files) with parcelled `GBDevice` *copies*, which then have to be re-synced into `DeviceStruct` (`DeviceCommunicationService.mReceiver`), with "TODO: doesn't belong here" in `GBDevice:473`. Use a single source of truth exposed as `StateFlow<DeviceState>` plus a repository.
5. **One table per vendor** (106 entities, schema version 92; ~75 sample entities) and per-vendor `SampleProvider` classes: huge generated surface, migrations by hand, adds new tables for every device. For WearBridge use a small normalised schema (heart rate, steps, sleep stage, SpO2, workout, stress, ...) with a `source_device` column and optional raw-blob table.
6. **Single global DB lock with 30-second wait** (`GBApplication:125,388-398`); BLE operation threads and the notification listener (`NotificationListener:524`) take it on their own threads, and `DBAccess` is a deprecated `AsyncTask`. Use Room + coroutines (WAL, per-DAO threading) and never block listener/BLE threads on DB.
7. **No timeouts in the GATT dispatcher** (`BtLEQueue:111,132,181` are untimed `CountDownLatch.await()`); a lost callback stalls the queue; any `Throwable` kills the dispatcher permanently (`:197-199`). Add per-operation timeouts, retries, watchdog, and recoverable error handling.
8. **Busy-wait / polling** for paused writes (`Thread.sleep(100)` loop, `BtLEQueue:158-166`) and `new Handler()`-based debounce in the service (`DeviceCommunicationService` SCANNED timer). Prefer suspend/delay and structured concurrency.
9. **Device identity coupled to name regexes and a global enum**: `supports(candidate)` is a name regex; `DeviceType` has 271 entries and must be edited for every device; resolution is first-match by priority and **cached per MAC** (`DeviceHelper:128-151`); the discovery scan passes no filters despite code that builds them (`DiscoveryActivityV2:363` vs `:506`). Use service-UUID/manufacturer-data based matching with unit-tested matchers and a registry.
10. **Security hygiene**: auth keys in plain SharedPreferences (`authkey`) and in plain ZIP backups; many exported components (`WeatherNotificationReceiver`, `BluetoothStateChangeReceiver`, `PebbleContentProvider`, Intent API receivers registered `RECEIVER_EXPORTED` at runtime, `DeviceCommunicationService:~484-500`); `QUERY_ALL_PACKAGES`, `READ_CALL_LOG`, `SEND_SMS`, `SYSTEM_ALERT_WINDOW` and others requested globally in the manifest. WearBridge should store keys with Android Keystore-wrapped encryption, encrypt backups (user passphrase), minimise exported surface and request permissions per feature/flavor.
11. **Legacy compat flags leaking into the core**: `getImplicitCallbackModify()` "all older devices got this overridden to true" (`AbstractBTLEDeviceSupport:133-146`), reflection-based `ITelephony.endCall()` fallback (`GBCallControlReceiver:49-83`), Pebble TCP emulator path in `DeviceSupportFactory` (address-shape heuristics: one colon => TCP, none => class name), prefs-migration code in `GBApplication`. Decide minSdk and supported device families up front; keep legacy out of the core.
12. **UI logic in domain/model code and the reverse**: `AbstractDeviceSupport` (a service-layer class) launches activities, posts notifications, controls DND, writes screenshots, queries `NotificationManager`; `GBDevice` sends broadcasts. Introduce a use-case/domain layer with ports for platform actions.
13. **Instance-field-based busy state** (`GBDevice.setBusyTask`, "nested busy tasks not supported", `GBDevice:~359`) drives the throttling/busy decorator; races are possible since the same `GBDevice` object is mutated from BLE threads and read on the main thread (non-volatile fields). Use immutable state updated atomically.
14. **Process-level hacks**: `GBApplication.quit()/restart()` call `System.exit`/`Runtime.exit` and an alarm restart (`:~172-190`); restore of backups depends on it. Prefer proper lifecycle reload.
15. **Tests**: 83 test files for 2,400 sources; BLE protocol code is mostly untested at the transaction level. Design WearBridge protocol parsers as pure functions with fixture-based tests from day one.

### What a minimal WearBridge core could borrow
Coordinator (capability descriptor) + Support (protocol driver) + Event stream + Command bus + transaction queue with timeouts + normalised sample store (Room) + opt-in Intent API + push-based weather. Start with one or two device families rather than reproducing the 70-family sprawl.

---

### Appendix: key files quick index
| Topic | File |
|---|---|
| App init, prefs, DB lock | `J/GBApplication.java` |
| Service entry | `J/service/DeviceCommunicationService.java`, `J/impl/GBDeviceService.java`, `J/model/DeviceService.java` |
| Support chain | `J/service/{DeviceSupportFactory,ServiceDeviceSupport,AbstractDeviceSupport}.java`, `J/service/btle/AbstractBTLEDeviceSupport.java`, `J/service/serial/*`, `J/service/btbr/*` |
| BLE engine | `J/service/btle/{BtLEQueue,TransactionBuilder,Transaction,BtLEAction,BLEScanService,GattCallback}.java`, `J/service/btle/actions/*` |
| Bonding | `J/util/BondingUtil.java`, `J/activities/discovery/*` |
| Classic BT | `J/service/btclassic/BtClassicIoThread.java` |
| Coordinators | `J/devices/{DeviceCoordinator,AbstractDeviceCoordinator,AbstractBLEDeviceCoordinator,DeviceManager}.java`, `J/model/DeviceType.java`, `J/util/DeviceHelper.java` |
| Device model | `J/impl/GBDevice.java`, `J/deviceevents/*` |
| DB | `GBDaoGenerator/.../GBDaoGenerator.java`, `J/database/*`, `J/database/schema/*`, `J/LockHandler.java`, `J/devices/AbstractSampleProvider.java` |
| Notifications etc. | `J/externalevents/*` |
| Backup/export | `J/util/backup/*`, `J/database/PeriodicExporter.java`, `J/activities/DataManagementActivity.java` |
| Settings | `J/activities/devicesettings/*`, `res/xml/devicesettings_*.xml`, `J/util/preferences/DevicePrefs.java` |
| Logging | `J/Logging.java`, `J/GBExceptionHandler.java`, `J/util/GB.java`, `app/src/main/assets/logback.xml` |
