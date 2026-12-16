# Reverse-engineering report: how Gadgetbridge works

This report explains how Gadgetbridge (GB) is built and how each major feature flows through
its code. It is based on a read-only source snapshot: **Gadgetbridge v0.83.0**, commit `a0948ee`,
AGPL-3.0, `versionCode` 235. The last section explains what WearBridge takes from GB as ideas and
what it does differently.

> **Scope and honesty.**
> - This report describes GB's *source code*. Nothing here was observed on a device, and nothing
>   is hardware-verified.
> - WearBridge has not been tested on physical hardware.
> - WearBridge's Android modules have only been type-checked; they have not been built with the
>   Android Gradle Plugin ([TESTING_REPORT.md](TESTING_REPORT.md),
>   [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) L1–L2).
> - No GB code was copied. Facts are paraphrased and cited.

**Reliability labels:**
- CONFIRMED-SOURCE: read in GB at the cited place.
- CONFIRMED-TEST: asserted by a WearBridge test.
- INFERRED: reasoned, not stated in the source.
- UNKNOWN.

Unlabelled statements about GB in sections 1–3 are CONFIRMED-SOURCE.

**Paths** are relative to the GB repository root. `J/` stands for
`app/src/main/java/nodomain/freeyourgadget/gadgetbridge/`.

**Depth.** Each topic has a longer research note:

| Topic | Note |
|---|---|
| Architecture, build, data flows | [GB_ARCHITECTURE_MAP.md](docs/research/GB_ARCHITECTURE_MAP.md) |
| Every device and its capabilities | [GB_DEVICE_MATRIX.md](docs/research/GB_DEVICE_MATRIX.md) |
| Permissions, receivers, key storage, export | [GB_PERMISSIONS_SECURITY.md](docs/research/GB_PERMISSIONS_SECURITY.md) |
| Xiaomi protocol | [XIAOMI_PROTOCOL.md](docs/research/XIAOMI_PROTOCOL.md) |
| BLE engine, Huami/Zepp OS, Huawei, Garmin | [OTHER_PROTOCOLS.md](docs/research/OTHER_PROTOCOLS.md) |

The protocol specification derived from them is [BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md).

## 1. Executive summary

- **One app, many devices, one service.** Every request from the UI or from system events goes
  through one facade, `GBApplication.deviceService()`. The facade turns it into an `Intent` for a
  single long-running foreground service, `DeviceCommunicationService`. The service dispatches the
  request to the device's `DeviceSupport` object.
- **Two objects per device type.**
  - A stateless **coordinator** (`DeviceCoordinator`) describes capabilities, discovery
    matching, settings screens and database providers.
  - A stateful **support** (`DeviceSupport`) owns the Bluetooth connection and speaks the
    protocol.
  - The `DeviceType` enum (270 entries) links each type to its coordinator.
- **Bluetooth is wrapped in queues.**
  - BLE: `BtLEQueue` runs one dispatcher thread that executes `Transaction`s built with
    `TransactionBuilder`.
  - Classic: `BtBRQueue` uses an RFCOMM socket with read and write threads.
- **Data flows back as events.** Supports emit `GBDeviceEvent` objects (battery, music button,
  find phone, call control). `AbstractDeviceSupport.evaluateGBDeviceEvent` turns them into state
  changes, Android actions and `LocalBroadcastManager` broadcasts that the UI listens to.
- **Storage is greenDAO on SQLite.** 106 generated entities, schema version 92. Access is
  serialised by a global lock (`GBApplication.acquireDB()`). Per-device settings, *including the
  pairing key*, live in plain SharedPreferences.
- **Scale.** About 2,400 Java files and no Kotlin. 291 `*Coordinator.java` files, of which 19
  are abstract. 83 test files. One `app` module with build flavours. targetSdk 34, minSdk 21
  (`app/build.gradle:77-79`).

## 2. How Gadgetbridge is built

### 2.1 Entry points

| Entry point | File | Role |
|---|---|---|
| Application | `J/GBApplication.java` (2,096 lines), `onCreate` `:217` | Initialises prefs, logging, DB, notification channels and the device manager. Exposes the static `deviceService()` (`:361`) and `acquireDB()` (`:388`). |
| Main UI | `J/activities/ControlCenterv2.java`, `DevicesFragment`, `J/adapter/GBDeviceAdapterv2.java` | Device cards. Their buttons call `deviceService(device).onXxx(...)` (e.g. heart-rate test `:433`, sync `:464`, find device `:598`). |
| Discovery | `J/activities/discovery/DiscoveryActivityV2.java` | Scan, match and pair (section 3, rows 1–2). |
| Foreground service | `J/service/DeviceCommunicationService.java` (1,603 lines) | Holds the `DeviceSupport`s and registers runtime receivers (`setReceiversEnableState` `:1313`). Runs `startForeground` with type `connectedDevice` (`:1234-1243`). |
| System hooks | `J/externalevents/*` | `NotificationListener`, `PhoneCallReceiver`, `TimeChangeReceiver`, `MusicPlaybackReceiver`, `GenericWeatherReceiver`, `AlarmClockReceiver`, `BluetoothConnectReceiver`, `AutoStartReceiver`, the Intent-API receivers and more. |
| Charts | `J/activities/charts/*` | Read samples back from the DB through per-device `SampleProvider`s. |

### 2.2 The service chain

```
UI / system receiver
   └─ GBApplication.deviceService(device).onXxx(args)      J/GBApplication.java:361
        └─ GBDeviceService: builds an Intent (ACTION_*, extras) J/impl/GBDeviceService.java
             └─ startService → DeviceCommunicationService.onStartCommand   (synchronized, :699)
                  └─ handleAction(intent, action, device)                  :802
                       └─ switch on ACTION_*  (e.g. ACTION_NOTIFICATION :840, ACTION_SET_ALARMS :1044)
                            └─ ServiceDeviceSupport (decorator: throttling, busy checks)  J/service/ServiceDeviceSupport.java
                                 └─ <Family>Support.onXxx(...)  e.g. XiaomiSupport, HuamiSupport
```

- `ACTION_CONNECT` (`:720`) creates the support with `DeviceSupportFactory.createDeviceSupport`
  (`J/service/DeviceSupportFactory.java:61`, called at `DeviceCommunicationService.java:675`). The
  factory asks the coordinator for the support class.
- Every `onXxx` call is asynchronous and fire-and-forget: there is no return value and no error
  path back to the caller. Results arrive later as events (2.6). INFERRED from the `Intent`-based
  design.

### 2.3 Coordinator and support pattern

| Piece | File | What it does |
|---|---|---|
| `DeviceType` enum | `J/model/DeviceType.java` | 270 constants (from `UNKNOWN` `:316` to `TEST` `:586`). Each holds a coordinator class, instantiated by reflection in `getDeviceCoordinator()` (`:609`). Adding a device means editing this enum. |
| `DeviceCoordinator` | `J/devices/DeviceCoordinator.java` (818 lines), base `AbstractDeviceCoordinator` | Discovery match (`supports(candidate)`, usually a name regex from `getSupportedDeviceName()`). Bonding style (`BONDING_STYLE_*`). Connection type (`BLE`, `BT_CLASSIC`, `BOTH`). Capability flags (`supportsAlarms`, `supportsFindDevice`, …). Settings XML screens. Sample providers for the DB. Install handlers. |
| `DeviceSupport` | `J/service/DeviceSupport.java`, `AbstractDeviceSupport` (1,299 lines) | Empty default `onXxx` implementations (optional-feature pattern) and the event sink `evaluateGBDeviceEvent` (`:209`). |
| Transport bases | `AbstractBTLEDeviceSupport`, `J/service/btbr/AbstractBTBRDeviceSupport.java` | Own a `BtLEQueue` or `BtBRQueue`. |
| Xiaomi example | `J/devices/xiaomi/XiaomiCoordinator.java` + 21 model coordinators; `J/service/devices/xiaomi/XiaomiSupport.java` | `XiaomiSupport` delegates transport to `XiaomiBleSupport` or `XiaomiSppSupport` (`:140-157`). Protocol work is in per-domain services (`XiaomiAuthService`, `XiaomiSystemService`, `XiaomiNotificationService`, `XiaomiHealthService`, `XiaomiScheduleService`, `XiaomiMusicService`, `XiaomiWeatherService`, …). Each has a `COMMAND_TYPE` and a `handleCommand`. |

### 2.4 Bluetooth engine

| Component | Facts | Source |
|---|---|---|
| `BtLEQueue` | One dispatcher thread ("Gadgetbridge GATT Dispatcher", `:90`) takes `Transaction`s from a blocking queue (`:98`) and runs their actions one by one. It waits for each GATT callback with **untimed** `await()`s (`:111, :132, :181`), so a lost callback can stall the queue. | `J/service/btle/BtLEQueue.java` (828 lines) |
| Connect | Always `connectGatt(context, false, callback, TRANSPORT_LE)` (`:288`), with the comment "connectGatt with true doesn't really work". The coordinator's `useAutoConnect()` is only read by the service's reconnect logic (`DeviceCommunicationService.java:485`). | `BtLEQueue.java:286-290` |
| `TransactionBuilder` | Fluent `write`, `notify`, `requestMtu`, wait and state actions (`:60-97`). A support queues one transaction per logical step. | `J/service/btle/TransactionBuilder.java` |
| `BtBRQueue` | Opens the socket with `createRfcommSocketToServiceRecord(uuid)` (`:202`), with separate read and write threads. Bytes are passed to the support's `onSocketRead`. | `J/service/btbr/BtBRQueue.java` |
| Bonding | `BondingUtil` and the coordinator's bonding style: NONE, BOND, ASK, REQUIRE_KEY, LAZY (`DeviceCoordinator.java:84-105`). | `J/util/BondingUtil.java` |

Details, including pitfalls such as implicit-callback quirks and reconnect alarms, are in
[OTHER_PROTOCOLS.md Part 1](docs/research/OTHER_PROTOCOLS.md).

### 2.5 Database (greenDAO)

- Schema generator: `GBDaoGenerator/src/nodomain/freeyourgadget/gadgetbridge/daogen/GBDaoGenerator.java`.
  `new Schema(92, …)` is at `:57`, and there are 106 `addEntity` calls.
- Entities include `Device`, `User`, `Alarm`, `BatteryLevel`, and per-vendor sample tables such as
  `XiaomiActivitySample` and the sleep and SpO2 tables.
- Access goes through `J/database/DBHelper.java`, `DBHandler` and `DBAccess`.
- `GBApplication.acquireDB()` (`:388`) takes a global lock with a 30-second `tryLock` (`:390`).
  Each sample provider (`J/devices/*SampleProvider`) maps device samples onto the generic
  `ActivitySample` interface for charts.
- Per-device settings use SharedPreferences
  (`GBApplication.getDeviceSpecificSharedPrefs(address)`). This includes the Xiaomi and Huami
  pairing key under `"authkey"` (`DeviceSettingsPreferenceConst.java:535`), stored in plain text
  and included in GB's unencrypted zip export
  ([GB_PERMISSIONS_SECURITY.md](docs/research/GB_PERMISSIONS_SECURITY.md)).

### 2.6 How results reach the UI

- `GBDevice.sendDeviceUpdateIntent` (`J/impl/GBDevice.java:469-478`) sends `ACTION_DEVICE_CHANGED`
  through `LocalBroadcastManager`. Device cards and the service itself (`DeviceCommunicationService.java:505`) listen for it.
- `AbstractDeviceSupport.evaluateGBDeviceEvent` (`:209`) dispatches each event:
  - **battery**: updates `GBDevice` and stores a `BatteryLevel` row (`:549-552`, store task `:811`);
  - **version info** (`:376`);
  - **find phone**: starts `FindPhoneActivity` or posts a notification (`:258-300`);
  - **music control**: broadcast to `GBMusicControlReceiver` (`:344`);
  - **call control**: broadcast to `GBCallControlReceiver` (`:353`), which uses `TelecomManager`
    with an `ITelephony` reflection fallback (`J/service/receivers/GBCallControlReceiver.java:45-83`);
  - **notification control**: dismissals (`:222`).
- Realtime samples are broadcast as `DeviceService.ACTION_REALTIME_SAMPLES`.
  `LiveActivityFragment` (`:163`) and `HeartRateDialog` (`:67`) receive them.
- History reaches charts only through the DB (sample providers).

## 3. Per-feature flows

Each row follows one feature from its trigger to the UI. "Bluetooth operations" uses the
**Xiaomi** implementation as the worked example (command `(type, subtype)` as in
[BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md)). Huami-specific differences are noted where they
matter. Paths: `XS/` = `J/service/devices/xiaomi/`, `XV/` = `XS/services/`, `DCS` =
`DeviceCommunicationService.java`.

| Feature | Starts at | Classes and services | Bluetooth operations | Parsing | Storage | Reaches the UI |
|---|---|---|---|---|---|---|
| **Discovery** | User opens `DiscoveryActivityV2`: BLE `startScan(null, …)` with **no filters** (`:363`), plus Classic `startDiscovery()` (`:410`) | `GBScanEventProcessor`; `DeviceHelper.resolveDeviceType` (`J/util/DeviceHelper.java:128`) asks every coordinator `supports(candidate)` | LE scan and BR inquiry; no connection | Advertised name against each coordinator's regex (e.g. `^Xiaomi Smart Band 9 [0-9A-F]{4}$`, `MiBand9Coordinator.java:32`). Some families (Huawei LE) also build scan filters, but the scan does not use them. | Resolved type cached per MAC (`DeviceHelper:128-151`); nothing in the DB yet | `DeviceCandidateAdapter` list (shows whether a key is needed, `:86`) |
| **Pairing / auth** | Tap a candidate. For `BONDING_STYLE_REQUIRE_KEY`, GB refuses until a valid `authkey` is set (`DiscoveryActivityV2.java:625-633`); the key is entered in `DiscoveryPairingPreferenceActivity` | `BondingUtil`; `DCS` `ACTION_CONNECT` (`:720`); `XiaomiSupport` → `XiaomiSppSupport` or `XiaomiBleSupport` → `XiaomiAuthService` | SPP: version probe, v2 session config, then (1,26) nonce and (1,27) auth step 3. BLE: enable notifications, MTU 512, same handshake (cleartext (1,5) on unencrypted UUID sets). | Protobuf `Auth`; HKDF "miwear-auth"; HMAC check (`XiaomiAuthService.java:201-245`) | `Device` row via `DBHelper`; key in device SharedPreferences (plain text) | `GBDevice` state AUTHENTICATING → INITIALIZED via `ACTION_DEVICE_CHANGED`; failure toast `authentication_failed_check_key` (`XiaomiAuthService.java:161`) |
| **Notifications** | `J/externalevents/NotificationListener.java` `onNotificationPosted` (`:279/284`) | Filters (per-app rules and other preferences) → `NotificationSpec` → `deviceService().onNotification` (`:491`) → `DCS` `ACTION_NOTIFICATION` (`:840`) → `XiaomiSupport.onNotification` (`:298`) → `XiaomiNotificationService` | P→W (7,0) `Notification3` (package, app name, title, body, timestamp, id). Removal: `onNotificationRemoved` (`:795`) → (7,1). W→P (7,1) dismiss → `GBDeviceEventNotificationControl` | Protobuf | Content is not stored. Per-app settings in `AppSpecificNotificationSettingsRepository` | Nothing on the phone except settings screens |
| **Calls** | `PhoneCallReceiver.onReceive` (`:51`; `PHONE_STATE`) or VoIP call notifications (`NotificationListener.handleCallNotification` `:561`) | State machine → `CallSpec` → `onSetCallState` (`PhoneCallReceiver:142-162`, `NotificationListener:612`) → `DCS` `ACTION_CALLSTATE` (`:943`) → `XiaomiNotificationService` | Incoming: (7,0) with `isCall`, package "phone". End: (7,1) dismiss `{id 0, "phone"}` (`XV/XiaomiNotificationService.java:275-300`). W→P (7,2) reject / (7,5) ignore → `GBDeviceEventCallControl` | Protobuf | None | `GBCallControlReceiver` ends or answers the call through `TelecomManager` (needs phone permissions) |
| **Alarms** | `J/activities/ConfigureAlarms.java` / `AlarmDetails` | Store in DB (`DBHelper.store`, `ConfigureAlarms:118`) → `deviceService(dev).onSetAlarms` (`:171`) → `DCS` `ACTION_SET_ALARMS` (`:1044`) → `XiaomiSupport.onSetAlarms` (`:308`) → `XiaomiScheduleService` | Diff against the watch: create (17,1), edit (17,2), delete (17,4); after all create ACKs, re-read with (17,0) (`XV/XiaomiScheduleService.java:105-115`) | Protobuf `Alarms` → DB alarms updated (`:540`) | greenDAO `Alarm` | `ConfigureAlarms` list |
| **Activity / steps** | Sync button (`GBDeviceAdapterv2:464` → `onFetchRecordedData`) or generic auto-fetch | `DCS` `ACTION_FETCH_RECORDED_DATA` (`:923`) → `XiaomiHealthService.onFetchRecordedData` (`:782`) → `XiaomiActivityFileFetcher` → `activity/impl/DailyDetailsParser`, `DailySummaryParser` | (8,1) today, then (8,2) past → list of 7-byte file ids; (8,3) per file; file arrives on the **activity channel** in `total \| part \| bytes` chunks; CRC-32 check; (8,5) ack (sent before parsing) | Binary, versioned per file type ([XIAOMI_PROTOCOL.md §5](docs/research/XIAOMI_PROTOCOL.md)) | `acquireDB` → `getSampleProvider` → `addGBActivitySamples` (`DailyDetailsParser.java:175-189`) | `GB.signalActivityDataFinish`; charts (`StepsDailyFragment`, `ActivitySleepChartFragment`, …) read sample providers. Huami equivalent: `FetchActivityOperation:105-119` |
| **Heart rate** | Live: `LiveActivityFragment` (`:351, 371-372`). One-shot: `GBDeviceAdapterv2:433` → `onHeartRateTest` | `DCS` `ACTION_ENABLE_REALTIME_HEARTRATE_MEASUREMENT` (`:1079`) / `ACTION_HEARTRATE_TEST` (`:919`) → `XiaomiSupport` (`:373-383`) → `XiaomiHealthService` | (8,45) start, (8,46) stop; W→P (8,47) `realTimeStats{steps, calories, heartRate}`. The one-shot test stops at the first HR > 10 (`XiaomiHealthService:866`). | Protobuf | Realtime values are **not stored** (broadcast only). History HR comes from activity files. | `ACTION_REALTIME_SAMPLES` → `LiveActivityFragment:163`, `HeartRateDialog:67`. Huami: `HuamiSupport:2654` |
| **Sleep** | Same fetch as activity | `SleepDetailsParser`, `SleepStagesParser` (`XS/activity/impl/`); providers `XiaomiSleepTimeSampleProvider`, `XiaomiSleepStageSampleProvider` | Same file transfer (ACTIVITY subtype 0x08 sleep, 0x03 sleep stages) | Binary; versions ≤ 4 and 2 | greenDAO sleep tables via `acquireDB` (`SleepDetailsParser.java:283-339`) | `DaySleepChartFragment`, `WeekSleepChartFragment`, `SleepCollectionFragment` |
| **Time sync** | After auth if pref `datetime_synconconnect` (`XiaomiSupport.onAuthSuccess` `:422-433`); `TimeChangeReceiver.onReceive` (`:54`, same pref `:62`) → `deviceService().onSetTime` (`:83`) | `DCS` `ACTION_SETTIME` (`:962`) → `XiaomiSupport.onSetTime` (`:252`) → `XiaomiSystemService.setCurrentTime` (`:293`) | (2,3) `Clock{date, time, timezone (15-minute blocks), isNot24hour}` | Protobuf | None | None (watch only) |
| **Find phone** | Watch: W→P (2,17) `findDevice` 0 = start | `XiaomiSystemService` (`:173-183`) → `GBDeviceEventFindPhone` → `AbstractDeviceSupport` (`:258-300`) | Stop from phone: (2,17) `findDevice = 1` (`:896-909`) | Protobuf | None | `J/activities/FindPhoneActivity.java` (ring and vibrate) or a notification if a background activity start is not allowed |
| **Find device** (watch rings) | `GBDeviceAdapterv2:598-607` | `DCS` `ACTION_FIND_DEVICE` (`:928`) → `XiaomiSupport.onFindDevice` (`:273`) | (2,18) `findDevice` 0 start, 1 stop (`:912-923`). Disabled for Watch S1, S1 Active, S1 Pro. | – | None | Dialog on the device card |
| **Music** | `MusicPlaybackReceiver.onReceive` (`:38`) and media-session tracking → `onSetMusicInfo` (`:104`) / `onSetMusicState` (`:112`) | `DCS` `ACTION_SETMUSICINFO` (`:965`) / `SETMUSICSTATE` (`:983`) → `XiaomiSupport` (`:323-328`) → `XiaomiMusicService` (`:111-122`) | P→W (18,1) `MusicInfo`. W→P (18,0) asks for state; (18,2) `MediaKey` → `GBDeviceEventMusicControl` (`XV/XiaomiMusicService.java:74-80`) | Protobuf | None | `GBMusicControlReceiver` sends media key events to the player (`AbstractDeviceSupport:344`) |
| **Weather** | A weather app broadcasts → `GenericWeatherReceiver` (registered `RECEIVER_EXPORTED`, `DCS:1422`) | `Weather.getInstance().setWeatherSpec` (`:87`) → `onSendWeather` (`:88`) → `DCS` `ACTION_SEND_WEATHER` (`:1098`) → `XiaomiSupport.onSendWeather` (`:408`) → `XiaomiWeatherService.onSendWeather` (`:406`) | (10,0) current, (10,1) daily, (10,2) hourly forecast; (10,3) conditions for a location is also handled (`XV/XiaomiWeatherService.java:132`) | Protobuf | `J/model/Weather.java` singleton with a cache file | None on the phone; GB needs an external weather app |
| **Firmware update** | `FwAppInstallerActivity` (`:209` → `onInstallApp`); the coordinator's install handler validates the file (`XiaomiInstallHandler`, `XiaomiFWHelper`) | `DCS` `ACTION_INSTALL` (`:1037`) → `XiaomiSupport.onInstallApp` (`:333`) → `XiaomiSystemService` → `XiaomiDataUploadService` | (2,5) firmware install request → status 0 → (22,0) upload request → `DataUploadAck{chunkSize}` → blob (`00 \| type \| md5 \| len \| bytes \| CRC32`) in `total \| part \| data` parts on the data channel (`XiaomiSystemService.java:146-157`; `XV/XiaomiDataUploadService.java:120-175`) | Protobuf + upload chunk layer ([XIAOMI_PROTOCOL.md §2.3](docs/research/XIAOMI_PROTOCOL.md)) | None | Progress through the device's busy state and a transfer notification |

Line numbers in this table were checked against the snapshot for the Xiaomi path. Line ranges for
generic receivers come from [GB_ARCHITECTURE_MAP.md §D](docs/research/GB_ARCHITECTURE_MAP.md)
and were spot-checked (`PhoneCallReceiver`, `TimeChangeReceiver`, `GBCallControlReceiver`,
`AbstractDeviceSupport` find-phone handler: all correct).

### 3.1 The three core flows in short

1. **Notification.** System notification → `NotificationListener` → filter → `NotificationSpec` →
   `GBDeviceService` intent → `DeviceCommunicationService` → `DeviceSupport.onNotification` →
   protocol encode → queue → watch. There is no delivery confirmation back to the listener.
2. **Alarm.** The UI writes the DB first, then sends the whole alarm list to the support. The
   support reconciles it with the watch and re-reads the result. The DB, not the watch, is GB's
   source of truth.
3. **Activity.** User or auto sync → list files on the watch → fetch each file → validate → ack →
   parse → insert samples under the global DB lock → charts query sample providers. Failures are
   logged and the next file is fetched. A file that fails to parse is lost from the watch,
   because the ack was already sent.

## 4. What WearBridge reuses conceptually vs. does differently

WearBridge's design is in [ARCHITECTURE.md](ARCHITECTURE.md) (ADR-001 to ADR-010). Its permissions
are in [PERMISSIONS_AUDIT.md](PERMISSIONS_AUDIT.md).

### 4.1 Reused as ideas, with independent code

| Idea from GB | Where it is in WearBridge | Reliability |
|---|---|---|
| Split between a static device description and a stateful connection | `DeviceModel` + `DeviceDriver` (description, discovery match) and `WearableDevice` (connection) | Design choice |
| Discovery by advertised-name regex | `XiaomiModels.kt` uses GB's regexes for every model GB has | CONFIRMED-SOURCE + CONFIRMED-TEST (`discovery matches gadgetbridge name patterns`) |
| Per-domain protocol services | `XiaomiMessages.{Auth, System, Notification, Schedule, Music, Health}` | Design choice |
| The Xiaomi wire protocol: SPP v1/v2 framing, session config bytes, handshake, HKDF, AES-CCM, AES-CTR, command and field numbers | `device/xiaomi/` (`spp/`, `crypto/`, `proto/`) | CONFIRMED-SOURCE + CONFIRMED-TEST (known-answer and framing tests) |
| Feature set per model, including GB's per-model exclusions (no find device on Watch S1 family; no MAC check on Redmi Smart Band Pro) | `XiaomiModels.kt` | CONFIRMED-SOURCE |
| Serialised Bluetooth operations | `OperationQueue` (`core/protocol`) | Design choice |
| Foreground service while connected | `ConnectionService` (`connectedDevice` type) | Design choice |

### 4.2 Done differently, and why

| Area | GB | WearBridge | Why |
|---|---|---|---|
| Language, structure | Java; one module; static `GBApplication` access everywhere | Kotlin; pure-JVM protocol modules (`core/model`, `core/protocol`, `device/*`, `testing/*`) with no `android.*`; manual DI (`AppContainer`) | Protocol logic is unit-testable without Android (ADR-001, ADR-002) |
| Request path | Fire-and-forget `Intent`s through a service; results come back as broadcasts | Suspend functions on capability interfaces (`AlarmFeature`, `NotificationFeature`, …) that return or throw typed `ConnectionError`s | Errors reach the caller; no stringly-typed intent extras |
| Waiting for replies | Untimed `await()` in `BtLEQueue`; no Xiaomi reply timeouts | Per-operation timeouts; `PendingRequests` registers waiters before sending and fails them all on disconnect | A lost callback cannot stall the app (CONFIRMED-TEST: `unresponsive device times out instead of hanging`, `EngineTest`) |
| Reconnect | Service-driven reconnect ([OTHER_PROTOCOLS.md §1.5](docs/research/OTHER_PROTOCOLS.md)); `connectGatt(autoConnect = false)` | `ReconnectPolicy`: exponential backoff with jitter, waits for Bluetooth on, stops on unrecoverable errors | CONFIRMED-TEST (`DeviceManagerTest`) |
| Pairing key storage | Plain SharedPreferences `authkey`; included in unencrypted zip exports; writable through the Intent API once enabled | `KeystoreSecretStore` (AES-256-GCM, Keystore-wrapped); never exported, logged or shown again | ADR-006; GB finding in [GB_PERMISSIONS_SECURITY.md](docs/research/GB_PERMISSIONS_SECURITY.md) |
| Key validation | Pads short keys; accepts digits-only keys | Exactly 32 hex digits (optional `0x`) | Wrong keys fail early (CONFIRMED-TEST) |
| Watch HMAC check | `Arrays.equals` | `MessageDigest.isEqual` (constant time) | Hygiene |
| Network | Mainline flavor: no `INTERNET`; line 7 of `app/src/main/AndroidManifest.xml` is inside a comment ("Comment in for testing Pebble Emulator", lines 5-8). Only the Bangle.js flavor adds `INTERNET` (`app/src/banglejs/AndroidManifest.xml:3`), used through Volley in `BangleJSDeviceSupport.java:238` behind the per-device `PREF_DEVICE_INTERNET_ACCESS` setting. *Superseded text (until 2026-12-16): "Declares `INTERNET` (`app/src/main/AndroidManifest.xml:7`)", a misreading of the commented line.* | No `INTERNET` permission; CI fails if one appears | ADR-004 |
| Calls | `READ_PHONE_STATE`, `READ_CALL_LOG`, `ANSWER_PHONE_CALLS`, `READ_CONTACTS` (`AndroidManifest.xml:25-33`) | Calls detected from the dialer's call notification; no phone or contacts permission. Reject or ignore on the watch is logged, not acted on. | ADR-005; limitation F3 |
| Logging | Debug logs can include keys and payloads (e.g. `LOG.debug` of derived keys in `XiaomiAuthService.java:210-213`) | `ProtocolLogSink` with `Sensitivity`; `SECRET` and `PERSONAL` payloads never reach the buffer; in memory only | CONFIRMED-TEST (`LogBufferTest`, wrong-key test) |
| Storage | greenDAO, global lock, 106 entities | Room, a few tables, time-bounded queries, retention setting | Smaller surface |
| Transport for `BOTH` Xiaomi models | BLE by default | SPP only (BLE is implemented for the BLE-only models since 2026-12-14, but `BOTH` models stay on SPP; was "BLE not implemented") | Scope. Uses GB's non-default path (UNKNOWN on hardware). |
| SPP v2 ACK timing | ACK after handling the packet | Same as GB since 2026-12-14 | *Superseded:* WearBridge acked before handling until then. Handling is now isolated per packet, so a malformed packet is acked and dropped as in GB. |
| Version compare | Signed byte `payload[0] >= 2` | Unsigned compare | Only differs for values ≥ 128 (INFERRED harmless) |
| Music volume key | Compares the watch's `volume` with the current phone volume | Same as GB since 2026-12-14 | *Superseded:* WearBridge treated `volume ≥ 50` as up (audit M6) |
| Activity file ack | Acks (8,5) before parsing | Parses and stores first, then acks; a file that cannot be stored stays on the watch | No data loss on a storage failure. Wire order unchanged ([BLUETOOTH_PROTOCOLS.md A8.4a](BLUETOOTH_PROTOCOLS.md)) |
| Malformed input from the watch | Packet handlers wrapped in `try/catch` and logged | Same, plus a coroutine exception handler on the device and app scopes | Audit H1; fuzzed in `XiaomiRobustnessTest` |
| Testing | 83 unit-test files; a `TEST` device type (`TestDeviceCoordinator`, `J/service/devices/test/TestDeviceSupport.java`) fakes data without any protocol; no simulator of a vendor protocol | In-repo `SimulatedXiaomiWatch`, end-to-end driver tests, crypto vectors generated independently | The simulator comes from the same reading of GB, so it cannot catch shared misunderstandings ([KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) L5) |
| Not (yet) implemented | — | BLE Xiaomi, workout and GPS sync, daily summaries, sleep details, manual samples (spot SpO2 and stress readings), weather, firmware, watchfaces, calendar, contacts, other families. Activity (daily details v1–4) and sleep stages (v2) sync exist since 2026-12-14, simulator-tested only; SpO2 and stress from daily details v≥3 and from Zepp OS fetch types since 2026-12-15 | See [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) and [DEVICE_COMPATIBILITY.md](DEVICE_COMPATIBILITY.md) |

## 5. Corrections to the research notes

These statements in `docs/research/` disagree with the GB snapshot or could not be verified. The
notes are left unchanged; this list supersedes them.

| # | Note and location | Statement | Finding | Evidence |
|---|---|---|---|---|
| 1 | `GB_ARCHITECTURE_MAP.md:7, 174, 554` | "271 `DeviceType` enum entries" | **Wrong: 270.** `GB_DEVICE_MATRIX.md` §1 has the right total. | Counting `J/model/DeviceType.java` from `UNKNOWN` (`:316`) to `TEST` (`:586`) gives 270 entries |
| 2 | `GB_ARCHITECTURE_MAP.md:7` | "86 coordinator classes" | **Unverifiable / wrong.** There are 291 `*Coordinator.java` files under `J/` (19 abstract) and 270 `DeviceType` entries. No count of 86 matches. | `find J -name '*Coordinator.java'` |
| 3 | `GB_DEVICE_MATRIX.md:367` | Band 9 support in "0.80.x", Band 9 Pro in "0.81.x" | **Wrong.** "Experimental support for Xiaomi Smart Band 9" is under 0.82.0; "Initial support for Xiaomi Smart Band 9 Pro" is under 0.83.0. | `CHANGELOG.md:68, 84` and `:3, 14` |
| 4 | `XIAOMI_PROTOCOL.md:819` (§6.1) and `:873` (§6.5) | "GB connects with autoConnect (`useAutoConnect() = true`)", "autoConnect = true" | **Misleading.** `BtLEQueue` always passes `autoConnect = false`. `useAutoConnect()` only gates the service's reconnect behaviour. `OTHER_PROTOCOLS.md` §1.5 is correct. | `J/service/btle/BtLEQueue.java:286-290`; `DeviceCommunicationService.java:485` |
| 5 | `GB_ARCHITECTURE_MAP.md:29` | SDK levels at `app/build.gradle:~92-94` | **Wrong lines.** The values are right but sit at `:77-79` (`GB_PERMISSIONS_SECURITY.md` cites them correctly). | `app/build.gradle:77-79` |
| 6 | `XIAOMI_PROTOCOL.md:286` (§2.5) | "Rx: GB decrypts when the received opcode is 2…" | **Imprecise.** GB acks a DATA packet only *after* handling it, and a packet with a bad CRC is skipped with **no** ACK. | `J/service/devices/xiaomi/XiaomiSppProtocolV2.java:95-125` |
| 7 | `OTHER_PROTOCOLS.md` §2.2, §3.1, §3.2 | Full 128-bit UUIDs for FEE0, FEE1, FF03, FE86/FE01/FE02 and the Garmin ML service | **Correct expansions, but not verbatim.** GB builds them with `String.format(BASE_UUID, …)`, so grepping for the full string finds nothing. `BLUETOOTH_PROTOCOLS.md` writes them in short form. | `HuamiService.java:26-28`; `HuaweiConstants.java:25-27`; `CommunicatorV2.java:43-44` |
| 8 | `XIAOMI_PROTOCOL.md` §4 (Health) vs `PROTO:439` | – | The notes follow GB code (8,1 today / 8,2 past / 8,3 request). The **proto comment itself** says "8, 2 get today \| 8, 3 get past". This is an inconsistency inside GB, not in the note; recorded as UNKNOWN in `BLUETOOTH_PROTOCOLS.md` A8.4. | `XiaomiHealthService.java:72-75`; `xiaomi.proto:439` |
| 9 | `XIAOMI_PROTOCOL.md:664` (§5.1) | "Duplicates are ignored" (activity file ids) | **Imprecise.** GB checks `mFetchQueue.contains(fileId)`, which uses `equals`; `XiaomiActivityFileId` does not override `equals` or `hashCode`, so only the same object is detected, not an equal id. WearBridge de-duplicates by value, as GB's comment intends. | `SA/XiaomiActivityFileFetcher.java:160-161`; `SA/XiaomiActivityFileId.java` (no `equals`) |
| 10 | `XIAOMI_PROTOCOL.md:699` (§5) | Effect of the CRC tail on `SleepStagesParser` "UNKNOWN" | **Narrowed by reading (INFERRED, not run).** GB wraps the whole file, CRC included, and reads 5-byte records (`u32` time, `u8` stage) until the buffer ends. When the records fill a multiple of 5 bytes, the 4-byte CRC is read as a timestamp and the following `get()` throws `BufferUnderflowException`. WearBridge bounds the records before the CRC. What real files contain is UNKNOWN without a capture. | `SAI/SleepStagesParser.java:49-55, 112-121` |
| 11 | (GB test, not a note) | `XiaomiActivityFileIdTest.testEncode` | **Test passes only by truncation.** The constructor order is (time, tz, type, subtype, detail, version), so the test builds type 3, subtype 1, detail 8, version 0. These overflow their bit fields: `3 << 7 \| 1 << 2 \| 8` = `0x18C`, stored as `0x8C`. The expected bytes decode to type 1, subtype 3, detail 0. WearBridge tests the bytes, not GB's arguments. | GB `app/src/test/.../xiaomi/activity/XiaomiActivityFileIdTest.java:33-46`; `SA/XiaomiActivityFileId.java:39-51, 89-98` |
| 12 | `OTHER_PROTOCOLS.md` §2.4 step 1 | "Generate a random private key" | **Incomplete: the generator is predictable.** GB fills the ECDH private key from `java.util.Random`, a 48-bit linear congruential generator that is not a secure random source. Anyone who can guess its state can compute the session key's ECDH share. The auth key still protects the session, but the key exchange adds nothing. WearBridge uses `SecureRandom`. | `J/service/devices/huami/operations/init/InitOperation2021.java:107-111` |
| 13 | `OTHER_PROTOCOLS.md` §2.5 | "The decoder drops chunks whose handle differs from the in-progress one" | **Correct; consequence added.** The handle is only cleared when a last chunk arrives. If a last chunk is lost, every later message is ignored until a message reuses that handle, after up to 255 others. WearBridge lets a new first chunk replace the unfinished message. | `J/service/devices/huami/Huami2021ChunkedDecoder.java:83-86, 142-143` |
| 14 | `XIAOMI_PROTOCOL.md:57` (§1.3) | GB "looks up the four characteristic UUIDs anywhere in the discovered GATT database… never checks the service UUID key" | **Wrong in effect.** `gattServicesDiscovered` keeps only the characteristics of services in `getSupportedServices()`, which for Xiaomi BLE are the five map keys. The lookup is by characteristic UUID, but only within those services. Found by the BLE worker, verified by the lead. | `J/service/btle/AbstractBTLEDeviceSupport.java:292-334`; `S/XiaomiBleSupport.java:60-63` |
| 15 | `XIAOMI_PROTOCOL.md:68` (§1.3 notes) | "Sets 2–4 use the base suffix `…00807f9b34fb`" | **Wrong for set 4.** Only sets 2 and 3 do; set 4 is `1314f0xx-1000-9000-7000-301291e21220` (the table above the note is right). | `S/XiaomiUuids.java:62-69` |
| 16 | `XIAOMI_PROTOCOL.md` §2.1.1 and `:872` | "Xiaomi-layer retries: none, apart from BLE chunk resend and MTU-change requeue" | **Wrong for the resend.** GB builds a transaction with the requested chunks but never queues it, so nothing is resent. The MTU-change requeue does happen, and it encrypts the already encrypted payload a second time (`:362` keeps the ciphertext, `:437-441` encrypts again). §2.1.1 mentions neither. WearBridge resends and re-encrypts from the plaintext. | `S/XiaomiCharacteristic.java:342-367, 437-441` |
| 17 | `BLUETOOTH_PROTOCOLS.md` §A5 crypto table (fixed in place, old text kept) | "`encryptedIndex` starts at 0 and is written as u16 before the ciphertext" | **Incomplete.** `reset()` sets it to 1 on authentication success ("0 is used by auth service"), so the first counter on the wire is 1; W→P messages carry no counter and are decrypted with counter 0. | `S/XiaomiCharacteristic.java:108-117`; `S/XiaomiAuthService.java:188-199` |
| 18 | `BLUETOOTH_PROTOCOLS.md` B1.2 (fixed in place, old text kept) | "Default encryption before the services list arrives: alarms off, notifications on" | **Wrong.** `writeToChunked2021` ignores the service's default (`encryptIgnored`) and encrypts only endpoints in `mIsEncrypted`, which starts empty and is refilled from each services list. Before the list arrives, everything is sent unencrypted. | `Z/ZeppOsSupport.java:196, 1126-1131, 1188-1206` |
| 19 | `OTHER_PROTOCOLS.md:324` (§3, Huami device events) | "MTU announce triggers `requestMTU` (`HuamiSupport.java:1965-1975`)" | **Wrong.** At `HuamiSupport.java:1969-1977` the `requestMTU` call is inside a block comment (the inner `* /` has a space, so the comment only ends after the call). The announcement only calls `setMtu`, as the Zepp OS handler does (`ZeppOsSupport.java:1536-1541`). GB requests an MTU itself only on reconnection (`HuamiSupport.java:4186-4192`). Found by the lead while writing `ZeppOsChannel`, 2026-12-14. |
| 20 | `XIAOMI_PROTOCOL.md` §5.7 (sleep details blocks) | "`unit u16 \| count u16 \| [firstTs u32 if v ≥ 2] \| count × u8`" | **Incomplete.** The first-sample time is read only when `count > 0`, and unit and count are read with `getShort()`, i.e. signed: a block with count 0, or with a count of 0x8000 or more, has no time field and no samples. Found while implementing `SleepDetailsParser.kt`; covered by `SleepDetailsParserTest`. | `SAI/SleepDetailsParser.java:106-118, 124-136, 142-154` |
| 21 | `OTHER_PROTOCOLS.md` §2.8, activity fetch step 6 | "CRC32 u32 at bytes 3..6 on Zepp OS; checked against CRC32 of the buffer, `validChecksum`" | **Wrong for activity data.** `FetchActivityOperation` overrides `validChecksum` to return true ("Checksum not implemented for activity data, assuming it's valid"), so GB never checks the CRC of activity minutes. Also: on Zepp OS the empty answer (step 3, "0 length -> ack") is acknowledged with keep, `03 09`. Found by the lead while implementing `ZeppOsActivityFetcher`, 2026-12-15. | `S/huami/operations/fetch/FetchActivityOperation.java:133-138`; `AbstractFetchOperation.java:259-264, 322-331` |
| 22 | `OTHER_PROTOCOLS.md` §2.8, sample record formats | "details beyond that UNKNOWN here" | **Resolved.** A Zepp OS minute is 8 bytes: raw kind, raw intensity, steps, heart rate, an unknown byte, sleep, deep sleep, REM, all unsigned. Kind 120 is sleep; GB derives deep and REM from bytes 6 and 7 with thresholds it calls arbitrary. | `FetchActivityOperation.java:149-160`; `J/devices/huami/HuamiExtendedSampleProvider.java:37, 91-106` |
| 23 | `OTHER_PROTOCOLS.md` §2.8 step 7 (data types and queue) | "SpO2 sleep 0x26 …"; "Operations are chained through a queue (`onOperationFinished` -> next)"; stress and SpO2 formats UNKNOWN | **Correct, two precisions, formats resolved** (2026-12-15). (a) GB defines `FetchSpo2SleepOperation` (type 0x26) but never queues it. (b) `onOperationFinished` starts the next operation after a failure too, so one refused type does not stop the others. (c) Automatic stress: one byte per minute, `FF` = none. Manual stress: 5-byte records (u32 time, u8 value). SpO2: version byte 2, then 65-byte records (u32 time, value byte with the automatic flag in bit 7, 60 bytes unread). (d) Unlike activity, these types do check the CRC-32. | `HuamiSupport.java:1691-1733`; `AbstractFetchOperation.java:137-153, 170-172, 298-307`; `FetchStressAutoOperation.java:59-88`; `FetchStressManualOperation.java:61-92`; `FetchSpo2NormalOperation.java:60-97` |

Statements in the notes about WearBridge's own code that have since changed are out of scope here.
[TESTING_REPORT.md](TESTING_REPORT.md) and [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) track
WearBridge's current state.
