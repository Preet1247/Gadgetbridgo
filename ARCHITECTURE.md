# WearBridge architecture

WearBridge is a local-first Android companion app for wearables. This document describes how the
code is organised, how data flows, and the decisions behind it. Each decision is recorded as an
ADR (architecture decision record) at the end of this file.

> **Verification status.** The pure-Kotlin modules are built and their tests run on every change.
> The Android modules **type-check** against the Android 16 framework and Compose, but this
> environment cannot reach Google Maven, so they **have not been built with the Android Gradle
> Plugin yet**. The CI workflow (`.github/workflows/android.yml`) does that build. Nothing has
> been tested on physical hardware. See [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md).

## 1. Module map

```
app/                    Android application: DI container, services, Compose screens
core/model/             (JVM) domain types: devices, capabilities, connection states, health data,
                         permission policy, redaction helpers
core/protocol/          (JVM) transport interfaces (GATT / stream), operation queue, request
                         correlation, reconnect policy, byte & CRC utilities, protobuf codec,
                         protocol log buffer, driver/registry interfaces
core/bluetooth/         (Android) Android implementations of the transports: GATT client,
                         RFCOMM socket, scanner, bonding, adapter state, permission checks
core/security/          (Android) Android Keystore-backed secret store for device keys
core/storage/           (Android) Room database, DataStore settings, JSON export/import
core/ui/                (Android) Material 3 theme and shared Compose components
device/xiaomi/          (JVM) Xiaomi protocol driver: SPP v1/v2 framing, auth, AES-CCM/CTR,
                         protobuf messages, XiaomiDevice state machine, model catalogue
device/zeppos/          (JVM) Zepp OS (Huami 2021): chunked transport with its encryption,
                         B-163 key exchange, authentication, service codecs, the model table,
                         ZeppOsChannel (transport over GattLink) and ZeppOsDevice (driver)
testing/simulator/      (JVM) simulated Xiaomi and Zepp OS watches and simulated links for tests
                         and the demo
```

Dependency rules (enforced by module boundaries):

```
            app
   ┌────────┼───────────┬─────────────┬──────────┬──────────┐
core/ui  core/storage  core/security  core/bluetooth  device/xiaomi  testing/simulator
   │          │             │              │               │               │
   └──────────┴─────────────┴──────► core/protocol ◄───────┴───────────────┘
                                          │
                                     core/model
```

* `core/model`, `core/protocol`, `device/*` and `testing/simulator` must not import `android.*`.
  This keeps all protocol logic unit-testable on a plain JVM and lets the JVM-only build
  (`-Pwearbridge.jvmOnly=true`) run without the Android SDK.
* Device drivers only see `DriverDependencies` (links, secrets, log sink, clock, time zone). They never
  touch Android APIs, the database, or the UI.
* The app depends on `testing/simulator` on purpose: the in-app demo watch runs the real Xiaomi
  stack against the simulator (ADR-007).

The module plan in the original brief listed `feature-*` and `device-amazfit/huawei` modules.
They are deferred: one app module with feature packages is simpler until a second device family
exists. Splitting later is mechanical because features already live in separate packages
(`ui/home`, `ui/devices`, `ui/health`, `ui/notifications`, `ui/settings`). See ADR-002.

## 2. Device abstraction

`core/model/WearableDevice.kt`:

```kotlin
interface WearableDevice {
    val address: String
    val model: DeviceModel
    val connectionState: StateFlow<ConnectionState>
    val deviceInfo: StateFlow<DeviceInfo?>
    val battery: StateFlow<BatteryInfo?>
    val events: Flow<DeviceEvent>              // initiated by the wearable
    val capabilities: StateFlow<Set<Capability>>
    suspend fun connect()                      // Ready, or throws DeviceException(ConnectionError)
    suspend fun disconnect()
    suspend fun dispose()                      // disconnect and release for good (default: disconnect)
    fun <T : DeviceFeature> feature(type: KClass<T>): T?
}
```

Optional functions are **capability interfaces** (`DeviceFeature`): `TimeSyncFeature`,
`NotificationFeature`, `CallFeature`, `AlarmFeature`, `MusicFeature`, `FindDeviceFeature`,
`FindPhoneFeature`, `RealtimeHeartRateFeature`, `ActivitySyncFeature` and others. The UI and services ask
`device.feature<AlarmFeature>()` and show a feature only when it is non-null. No device has to
implement methods it cannot support, and nothing pretends to work.

`DeviceModel` carries the discovery name pattern, transports, whether a pairing key is required,
the advertised `Capability` set and a `SupportLevel`:

| SupportLevel | Meaning |
|---|---|
| `HARDWARE_VERIFIED` | Verified on physical hardware with recorded firmware/Android versions (none yet) |
| `SIMULATOR_TESTED` | Implemented from source-level analysis, tested against the simulator only |
| `INFERRED` | Not in the reference source; protocol inferred from sibling models |
| `DETECTION_ONLY` | Recognised during scanning, no driver |
| `SIMULATED` | The in-app demo watch |

The support level is shown in the UI on the scan list and the device screen.

`ConnectionState` is a small state machine:
`Disconnected → Connecting → DiscoveringServices → Authenticating → Initializing → Ready`, plus
`WaitingToReconnect(attempt, delayMs)` and `Failed(ConnectionError)`. `ConnectionError` is a
sealed type with a user-facing title and explanation (Bluetooth off, permission missing, device
not found, auth key missing, auth failed, timeout, link lost, unsupported, protocol error). Raw
Bluetooth exceptions never reach the UI.

## 3. Bluetooth engine

```
DeviceManager (app)  ── one connection loop per device ──►  WearableDevice (driver)
                                                                  │
               XiaomiChannel: XiaomiSppChannel or XiaomiBleChannel (framing, encryption, reassembly)
                                                                  │
                                    StreamLink / GattLink (core/protocol interfaces)
                                                                  │
                    AndroidRfcommLink / AndroidGattLink (core/bluetooth)  or  simulator
```

* **Transports.** `GattLink` (connect, discover, MTU, read, write with or without response,
  notifications/indications) and `StreamLink` (RFCOMM byte stream). `LinkFactory` creates them;
  `RoutingLinkFactory` sends the demo address to the simulator and everything else to Android.
* **Serialisation.** `AndroidGattLink` runs every GATT operation through `OperationQueue`: one
  operation in flight, a timeout on each, and callbacks matched to the pending operation
  (kind + UUID). Stale callbacks from a timed-out operation are ignored, so an operation cannot
  complete with someone else's result.
* **Response correlation.** `PendingRequests<K, V>` keys outstanding requests (for Xiaomi,
  command type and subtype), registers the waiter *before* sending, and fails every waiter when
  the link drops.
* **Reconnection.** `ReconnectPolicy` uses exponential backoff with jitter (2 s doubling to a
  5 min cap). `DeviceManager` waits for the adapter to be ON before retrying, stops on errors a
  retry cannot fix (missing key, auth failure, missing permission, unsupported), and never runs
  two loops for one device (a mutex guards the device map).
* **Xiaomi transports.** `XiaomiDevice` owns authentication, dispatch, features and activity
  sync, and talks to the watch through `XiaomiChannel` (ADR-014). `XiaomiSppChannel` frames SPP
  v1/v2 over a `StreamLink`; `XiaomiBleChannel` runs Gadgetbridge's per-characteristic packet
  layer over a `GattLink` (stop-and-wait with acks, chunking, missing-chunk requests, the
  encrypted-index prefix). The channel reports which handshake the watch needs (`authMode`):
  encrypted on SPP and BLE UUID set 1, clear-text user ID on sets 2–5.
* **Link loss.** `XiaomiDevice` watches the channel's link state after `Ready`. A drop becomes
  `Failed(LinkLost)`, which the manager's loop turns into a backoff retry. A read stream that
  fails with an error closes the link, so it ends the same way.
* **Fault isolation.** Input from a wearable is untrusted. The channel handles each packet, and
  the device each command, inside its own `try/catch`: a malformed one is logged (class name
  only) and dropped, and a waiting request still receives the reply so its own parser reports a
  protocol error. The device and app scopes carry a `CoroutineExceptionHandler` as a last line of
  defence, so an escaped exception fails the connection instead of killing the process. Frame
  length fields are checked: a command that does not fit one frame is refused.
* **Protocol log.** Drivers emit `ProtocolEvent`s to a bounded in-memory ring buffer
  (`ProtocolLogBuffer`, 2,000 events) that the debug screen shows. Events carry direction, sizes,
  command ids and timing. Only payloads tagged `Sensitivity.PUBLIC` are kept: secret and
  personal payloads are dropped when they are logged, so the UI cannot show them even by
  mistake. MAC addresses are partially redacted, and text content is reduced to its length
  (`Redaction`). With protocol debugging off (the default), only lifecycle and error events are
  kept, without payloads. The buffer is never written to disk.

## 4. Data flow per feature

| Feature | Start | Path | Storage | UI |
|---|---|---|---|---|
| Pairing | Add-device screen | `BluetoothScanner` → `DeviceRegistry.match` → key entry → `BondManager.bond` (Classic) → `DeviceManager.pair` → `WearableDevice.connect` | Device stored only after auth succeeds; key stored in `KeystoreSecretStore` | `AddDeviceScreen` progress steps |
| Battery / info | `connect()` and watch pushes | driver `StateFlow`s | last battery and firmware cached in `devices` | Home, device screen |
| Time sync | on connect, user action, `TIME_SET` / `TIMEZONE_CHANGED` broadcast | `TimeSyncFeature.syncTime` | last sync time | device screen |
| Notifications | `WearBridgeNotificationListener` | `NotificationRules.decide` → `NotificationFeature.send` on ready devices; dismissals both ways | per-app allow list in `notification_apps` | Notifications tab |
| Calls | listener sees a `CATEGORY_CALL` notification | `CallFeature.incomingCall` / `callEnded` | none | — |
| Alarms | device screen | `AlarmFeature` read/write/delete on the device | none (the device is the source of truth) | alarm editor |
| Heart rate / steps | watch realtime push | `DeviceEvent` → `DeviceStore.recordHeartRate` / `recordDailySteps` (keeps the max for the day) | `heart_rate`, `daily_steps` | Home, Health charts |
| Find phone | watch event | `PhoneIntegration` → `FindPhoneAlert` (alarm-stream sound + notification) → stop is reported back with `FindPhoneFeature.findPhoneStopped` | none | dialog + notification |
| Music | watch button / media session changes | `MediaBridge` (needs notification-listener access). The volume key carries the volume the watch asks for; the phone steps once towards it, as GB does | none | — |
| Activity and sleep history | "Sync activity" on the device screen | `DeviceManager.startActivitySync` → `ActivitySyncFeature.syncActivity` → `XiaomiActivityFetcher`: (8,1)/(8,2) id lists, (8,3) per file, parts on the activity channel, CRC-32, parse → `DeviceStore.saveActivity` in one transaction → then (8,5) ack | `activity_samples`, `heart_rate`, `daily_steps` (day total = max of stored minutes and live total), `sleep_spans` (a night replaces earlier reports of the same night), `measurements` (SpO2 and stress; Zepp OS: `ZeppOsActivityFetcher`, one loop per fetch type, ADR-017) | progress and result on the device screen; Health charts, sleep nights, SpO2 and stress cards |

## 5. Persistence

* **Room** (`wearbridge.db`, schema exported to `core/storage/schemas`). Tables: `devices`,
  `heart_rate`, `daily_steps`, `activity_samples`, `sleep_spans`, `notification_apps` and, since
  version 2, `measurements` (SpO2 and stress readings, ADR-017). Health
  queries are paged and bounded by time range. A retention setting prunes old samples (0 = keep).
  Time-range queries use an index (`heart_rate.timestampEpochSec`, `sleep_spans.endEpochSec`,
  `measurements(kind, timestampEpochSec)`).
  The demo watch's rows are kept in the same tables, and every query that feeds Home or Health
  shows them only where no real device has data (daily steps: per day; heart rate and sleep: per
  queried period).
* **Schema versions:** every change bumps the version and adds a migration; destructive fallback
  is off. Version 1 is the schema the first CI build exported (2026-12-14). Version 2 adds
  `measurements` (`MIGRATION_1_2`, tested by `MigrationTest` from the committed 1.json). CI fails
  when the exported schema differs from the committed one. *Superseded (until 2026-12-15):
  "Version 1 has never been built or installed, so it is defined by the schema the first CI build
  exports (SECURITY_AUDIT L20)."*
* **DataStore** (`settings`): theme, forwarding, call alerts, reconnect, boot reconnect, protocol
  debug, retention. Privacy-sensitive options default to **off**.
* **Secrets** live outside both: `KeystoreSecretStore` encrypts each device key with AES-256-GCM.
  The wrapping key is in the Android Keystore under alias `wearbridge_device_secrets_v1`, and the
  ciphertext is stored in the separate prefs file `wearbridge_secrets`. Keys are never exported,
  logged or shown again after entry.
* **Export/import** (`DataExporter`): streaming JSON (`wearbridge-export` v1) through the Storage
  Access Framework. Exports devices, per-app notification rules and health data. It never
  exports keys, and app settings are not included.
* **Deletion.** Forgetting a device deletes its rows and secrets. "Delete all data" wipes the
  database, settings and secret store.

## 6. Background behaviour

* `ConnectionService` is a `connectedDevice` foreground service. It runs only while a real device
  should stay connected (`DeviceManager.keepAlive`) and stops itself otherwise. The demo watch
  never starts it.
* `BootReceiver` is **disabled** in the manifest. It is enabled through `PackageManager` only when
  the user turns on "Reconnect after restart".
* No WorkManager jobs, alarms or periodic wake-ups exist yet. Activity sync runs only when the
  user starts it (ADR-009).
* Saved devices are connected only when the start is user-initiated (ADR-011):
  `DeviceManager.start()` loads them and `connectSaved()` connects them. `connectSaved()` is
  called from `MainActivity`, from `BootReceiver` and when Android restarts the sticky connection
  service.

## 7. UI

* A single `Scaffold` with a five-tab `NavigationBar`: Home, Devices, Health, Notifications,
  Settings. Sub-screens (device detail, add device, privacy, protocol log, about) are pushed onto
  a small back stack held in `NavViewModel`. There is no navigation library dependency.
* State comes from `StateFlow`s collected with `collectAsStateWithLifecycle`. ViewModels are
  created with `viewModel { … }` initializers from the app container.
* Material 3 with dynamic colour on Android 12+, a teal fallback scheme, and light, dark and
  system themes.
* Connection errors are rendered from `ConnectionError.title/explanation` with a Connect button.
  The background loop only retries errors where `isRetryable()` is true. Others (missing key,
  failed auth, missing permission) wait for the user to act.
* Accessibility: rows with a switch use `SwitchListItem` / `SwitchRow` (`core/ui`), which make
  the whole row one toggleable node with `Role.Switch`, so a screen reader announces the label
  with the state. Icon-only buttons have descriptions naming their target ("Delete alarm at
  7:00"), and one-letter day chips are read as full day names. Charts carry a text summary.

## 8. Testing seams

* `SimulatedXiaomiWatch` implements `StreamLink` and speaks the device side of the protocol (auth,
  SPP v1/v2, encryption, battery, info, alarms, notifications, music, find, realtime HR, activity
  files), so the real driver runs end to end in unit tests and in the demo. Its robustness hooks
  (`sendRawCommand`, `sendRawBytes`, `failIncoming`) feed malformed input to the driver.
* `DeviceStore` abstracts Room for `DeviceManager`, so the connection loop is tested on the JVM
  (`app/src/test/.../DeviceManagerTest.kt`).
* Crypto has known-answer vectors generated independently (`docs/research/vectors/gen.py`).

---

## Architecture decision records

### ADR-001 Manual dependency injection
**Decision:** a hand-written `AppContainer` built in `WearBridgeApp.onCreate`.
**Why:** the graph has about 20 objects with one lifetime (process). Hilt would add an annotation
processor, generated code and build time for no testability gain: the classes take their
dependencies as constructor parameters anyway.
**Revisit when:** there are per-screen scopes or more than one implementation per binding.

### ADR-002 JVM-first modules, one app module
**Decision:** protocol, crypto, model and simulator are plain Kotlin/JVM modules. All Android code
sits in five small modules plus `app`.
**Why:** about 90 % of the risk is in protocol logic, which can then be tested quickly with no
emulator. Feature modules are deferred until a second device family exists.

### ADR-003 Hand-written protobuf codec
**Decision:** a ~150-line wire-format codec (`core/protocol/proto`) with typed message builders in
`XiaomiMessages`, instead of protoc with generated classes.
**Why:** WearBridge uses a small subset of the Xiaomi schema. The generated code and the protobuf
runtime would be most of the app's method count, and the protoc Gradle plugin is another
build-time dependency. Field numbers follow Gadgetbridge's `xiaomi.proto` and are listed in
[BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md).

### ADR-004 No INTERNET permission
**Decision:** the manifest does not declare `INTERNET`. CI fails if a merged manifest does.
**Why:** every implemented function is local. Without the permission the OS guarantees that no
code in the process, including third-party libraries, can open a socket. Android has no runtime
switch for an app to drop the permission, so this guarantee is only possible by not declaring it.
**Consequences:** no firmware downloads, no online weather, no AGPS. If an online feature is ever
added it will ship as a **separate optional companion APK** (with its own permission, visible in
system settings), so the core app keeps the guarantee. Users who want per-app network control on
stock Android can also check app info or use a firewall app built on a local VPN, as the
privacy screen explains.

### ADR-005 Calls from notifications, not telephony
**Decision:** incoming calls are detected from the dialer's `CATEGORY_CALL` notification
(`EXTRA_CALL_TYPE` on Android 12+, otherwise a full-screen intent) through the notification
listener.
**Why:** this avoids `READ_PHONE_STATE`, `READ_CALL_LOG` and `READ_CONTACTS`. The caller name is
already the notification title, resolved by the dialer.
**Cost:** answering or rejecting from the watch is not supported (it would need
`ANSWER_PHONE_CALLS`). It is documented as a limitation.

### ADR-006 Secrets in a separate Keystore-encrypted store
**Decision:** pairing keys are stored with `KeystoreSecretStore` and never in Room or DataStore.
They are excluded from export and from device-to-device transfer.
**Why:** this follows the brief's requirement to keep authentication material separate. Because
the Keystore key is non-exportable, a copied prefs file is useless on another phone.

### ADR-007 Demo watch inside the app
**Decision:** ship a simulated watch (`02:00:57:42:00:01`, locally administered MAC) that uses the
real Xiaomi driver against `SimulatedXiaomiWatch`. Its key is public:
SHA-256("WearBridge demo watch") truncated to 16 bytes.
**Why:** it lets people and reviewers exercise every screen and the full protocol stack without
hardware. It is labelled "Simulated" everywhere and never touches the radio.

### ADR-008 Pairing key is user-supplied
**Decision:** Xiaomi devices need a per-device 16-byte key. WearBridge asks the user to enter the
key for **their own** device and validates its format. It never fetches keys from a vendor cloud,
never scrapes them from other apps, and never accepts them from other devices.
**Why:** this follows the brief's rule against extracting or reusing proprietary credentials.
Obtaining the key is the user's responsibility. The pairing screen explains this.

### ADR-009 No periodic background work by default
**Decision:** no WorkManager or alarms. The connection is kept by the foreground service only
while a real device is paired with auto-connect on. Boot start is opt-in.
**Why:** battery and privacy. Users can see exactly what runs on the privacy screen.
**Amended by ADR-018 (2026-12-16):** an opt-in automatic activity sync runs while a device is connected.

### ADR-010 Licence
**Decision:** AGPL-3.0, the same as Gadgetbridge.
**Why:** WearBridge implements protocols learned from reading Gadgetbridge source. Constants such
as UUIDs, command numbers and session-config bytes are facts taken from it. Licence compatibility
avoids any question about derived work. The code is written independently, and protocol
constants cite their Gadgetbridge source location in comments and in
[BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md).

### ADR-011 Saved devices connect only on a user-initiated start
**Decision:** loading saved devices and connecting them are separate steps.
`DeviceManager.start()` runs on every process start and only loads them. `connectSaved()`
connects those with auto-connect on. It is called when the user opens the app, at boot only when
"Reconnect after restart" is on, and when Android restarts the sticky connection service. Only the
first call in a process does anything.
**Why:** Android starts the process for reasons the user did not choose, such as binding the
notification listener after boot. Reconnecting then would ignore the "Reconnect after restart"
setting (off by default), and on Android 12+ the foreground service could not even start from the
background (audit M3). The one-shot rule keeps a device the user disconnected from being
reconnected when the activity is recreated.

### ADR-012 Store activity files before acknowledging them
**Decision:** for activity sync, WearBridge parses and stores a file and only then sends the (8,5)
acknowledgement. Gadgetbridge acknowledges before parsing. Files without a parser are still
acknowledged, as in Gadgetbridge.
**Why:** the acknowledgement lets the watch delete the file. Storing first means a storage failure
leaves the data on the watch for the next sync. The messages on the wire keep Gadgetbridge's
order (ack, then the next request); only the delay before the ack differs. Whether any watch
cares about that delay is UNKNOWN until a hardware test. Acknowledging
unparsed files keeps Gadgetbridge's behaviour until a hardware test shows what the watch does with
files that are never acknowledged (KNOWN_LIMITATIONS F1).
**Amended 2026-12-14:** the default is unchanged, but the user can opt in to keeping files that
are not imported (Settings, "Keep unreadable activity files on the watch"). The option goes through
`ActivitySyncFeature.syncActivity(keepUnimportedFiles)`, so it stays a per-call parameter for any
driver and not Xiaomi-specific state. Unlike Gadgetbridge's "keep activity data on device", imported
files are still acknowledged: their data is safely stored, and keeping them would only make every
sync download them again.

### ADR-013 Zepp OS key exchange implemented in Kotlin
**Decision:** the B-163 elliptic-curve arithmetic for Zepp OS authentication is written in
`device/zeppos` (a López–Dahab Montgomery ladder over GF(2^163)), with no crypto library added.
**Why:** Android's built-in providers (Conscrypt/BoringSSL) have no binary curves, and recent JDKs
dropped them too. A general crypto library such as Bouncy Castle would be a large dependency for
one curve. Gadgetbridge also carries its own port. The code follows the published standard and is checked against
OpenSSL's `sect163r2`, including a device key from Gadgetbridge's sources
(BLUETOOTH_PROTOCOLS.md B1.1). Its loops and branches do not depend on secret bits, but the JVM
gives no constant-time guarantee. The keys are ephemeral and used once per connection.

### ADR-014 One Xiaomi driver over two transports; bonding is a model property
**Decision:** the Xiaomi command layer (`XiaomiDevice`) is shared by SPP and BLE through a small
`XiaomiChannel` interface (open, `authMode`, session keys, `onAuthenticated`, send, close, inbound
flow, link state). BLE-only models use `XiaomiBleChannel`; models Gadgetbridge drives over either
transport stay on SPP (KNOWN_LIMITATIONS D2). Whether pairing creates an Android bond first is a
field of `DeviceModel` (`bondBeforeConnect`, default: Classic only). Xiaomi BLE models set it,
because Gadgetbridge bonds every `REQUIRE_KEY` device and fails pairing when the bond fails.
**Why:** the protobuf commands, authentication and activity files are the same on both transports
in Gadgetbridge (`XiaomiSupport` with `XiaomiSppSupport` or `XiaomiBleSupport`), so one command
layer avoids two copies of every feature and lets the BLE models reuse the SPP features' tests. The
interface stays internal to `device/xiaomi`. Bonding was decided by the transport until now; that
cannot express "BLE, but bond like the reference does". Whether the BLE watches need the bond is
unknown (KNOWN_LIMITATIONS BLE-6), so WearBridge follows the only flow known to work on hardware.
**Credentials:** clear-text BLE watches authenticate with a numeric user ID instead of the key.
It is stored like the key, as a separate secret (`xiaomi_user_id`) in `KeystoreSecretStore`. The
pairing screen asks for what `XiaomiModels.credentialFor` names, and clears both secret names
before storing, so a credential of the other kind never lingers.

### ADR-015 Zepp OS capabilities come from the watch's services list
**Decision:** `ZeppOsDevice` waits for the services list before reporting `Ready`, and its
capabilities are the model's capabilities that the list (and, for time and live heart rate, the
GATT characteristics) back. Until then, and after a disconnection, it offers none. The 21 Zepp OS
models share one capability set, because none of Gadgetbridge's coordinators overrides the
features WearBridge implements.
**Why:** Gadgetbridge initialises only the services a watch lists and decides encryption per
listed endpoint, so the list is the watch's own statement of what it supports. Gadgetbridge marks
the watch ready before the list arrives; WearBridge does not, so the UI never offers a feature the
watch turns out not to have, and every message to an encrypted endpoint is encrypted from the
first. Cost: a watch that never sends the list cannot be used (KNOWN_LIMITATIONS ZEPP-5).
**Alternatives:** per-model capability tables (Gadgetbridge has none that differ for these
features, so they would be guesses); offering features before the list (messages could go out in
clear to endpoints the watch wants encrypted).
**Testing:** `SimulatedZeppOsWatch` lives in `testing/simulator`, like the Xiaomi simulators. It
reuses the transport and auth codecs (checked separately against independent vectors) and records
every deviation from Gadgetbridge's behaviour in `violations`, which the end-to-end tests assert
is empty.

### ADR-016 Drivers keep small per-device state in a `DeviceStateStore`
**Decision:** `DriverDependencies.state` (interface in `core/model`) lets a driver keep numbers per
device across connections and app restarts. The app's implementation, `DataStoreDeviceStateStore`
(`core/storage`), is a DataStore file of its own (`device_state`), keys `<address>/<key>`.
`AppContainer.forgetDevice` and "Delete all data" clear it. The first user is the Zepp OS activity
fetch, which stores where its next fetch starts (`zeppos_activity_cursor`).
**Why:** the Zepp OS fetch is driven by a start time chosen by the phone (Gadgetbridge keeps it in
its per-device shared preferences, `AbstractFetchOperation.java:355-371`); the Xiaomi sync needs no such state.
A DataStore file needs no Room schema change and keeps bookkeeping out of health exports. It holds
no secrets (those stay in the Keystore store) and no health values.
**Alternatives:** a Room table (a schema version and migration for one number per device); the
newest stored sample as the cursor (Gadgetbridge does not do this, and after the user deletes
health data the next sync would reach back 100 days again); the settings DataStore (mixes user preferences with
device bookkeeping, and "reset settings" would reset the cursor).

### ADR-017 SpO2 and stress in one `measurements` table; one fetch loop over several Zepp OS types
**Decision:** SpO2 and stress readings are `HealthMeasurement(kind, time, value, automatic?)` in
`ActivityData.measurements`, stored in one Room table `measurements` keyed by (address, kind, time)
with an index on (kind, time). The database goes to version 2 with an explicit migration. The Zepp
OS fetcher runs one loop over `ZeppOsHistoryType` (activity, automatic stress, manual stress, SpO2,
GB's order), each with its own cursor in `DeviceStateStore` and its own round limit; a refusal or a
bad round ends only that type, a timeout or a storage failure ends the sync. Values outside each
kind's scale are dropped by the parsers, and `HealthMeasurement` refuses them.
**Why:** both are single numbers at a time from the same sources (Xiaomi minute records, Zepp OS
fetch types), shown the same way (a 7-day chart). One table keeps export, import, pruning and
forgetting a device to one code path each. GB keeps one preference per operation and starts the
next operation after a failure (`AbstractFetchOperation.java:137-153`), so per-type cursors and
per-type failure match it. The activity cursor key is unchanged, so an existing install keeps its
place.
**Alternatives:** a table per kind (twice the DAO, export and migration code for the same shape);
columns on `activity_samples` (Xiaomi gives per-minute values, but Zepp OS manual stress and SpO2
are spot readings at arbitrary seconds, and most minutes would hold nulls); one shared cursor for
all Zepp OS types (a refused type would stall or skip the others).
**Consequences:** a manual and an automatic stress reading at the same second share a row
(ZEPP-13 d). New kinds (temperature, respiratory rate) can be added to `MeasurementKind` without a
schema change, but each needs its range and UI.

### ADR-018 Opt-in automatic activity sync while connected (amends ADR-009)
**Decision:** a setting "Sync activity and sleep automatically", off by default. When on, the
`DeviceManager` connection loop starts a coroutine for each device that is `Ready` and has
`ActivitySyncFeature`: it waits 10 s, syncs, then syncs again 4 h after the last activity sync
(manual or automatic), 30 min after a failure. It shares the manual sync's busy flag, so two syncs
never run at once. It stops when the device leaves `Ready` or the setting is turned off.
**Why:** users asked for sleep to appear without tapping "Sync activity". Tying it to an existing
connection adds no wake-ups, no connections and no permission: the foreground service already
keeps the link (ADR-009). The interval is WearBridge's choice; Gadgetbridge's own periodic sync is
not used as evidence.
**Alternatives:** WorkManager periodic work (would reconnect a sleeping watch and needs more
background policy; rejected for now); sync on every connection only (no data during a long
connection).
**Consequences:** syncs can be deferred by Doze and do not run when the app process is gone. The
battery cost is unmeasured (KNOWN_LIMITATIONS F1).
