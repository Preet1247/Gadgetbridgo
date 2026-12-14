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
testing/simulator/      (JVM) simulated Xiaomi watch and simulated links for tests and the demo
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
    fun <T : DeviceFeature> feature(type: KClass<T>): T?
}
```

Optional functions are **capability interfaces** (`DeviceFeature`): `TimeSyncFeature`,
`NotificationFeature`, `CallFeature`, `AlarmFeature`, `MusicFeature`, `FindDeviceFeature`,
`FindPhoneFeature`, `RealtimeHeartRateFeature` and others. The UI and services ask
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
                                    XiaomiSppChannel (framing, encryption, reassembly)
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
* **Link loss.** `XiaomiDevice` watches the channel's link state after `Ready`. A drop becomes
  `Failed(LinkLost)`, which the manager's loop turns into a backoff retry.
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
| Music | watch button / media session changes | `MediaBridge` (needs notification-listener access) | none | — |

## 5. Persistence

* **Room** (`wearbridge.db`, schema exported to `core/storage/schemas`). Tables: `devices`,
  `heart_rate`, `daily_steps`, `activity_samples`, `sleep_spans`, `notification_apps`. Health
  queries are paged and bounded by time range. A retention setting prunes old samples (0 = keep).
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
* No WorkManager jobs, alarms or periodic wake-ups exist yet. Activity sync, when implemented,
  will run on connect and on user request (ADR-009).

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

## 8. Testing seams

* `SimulatedXiaomiWatch` implements `StreamLink` and speaks the device side of the protocol (auth,
  SPP v1/v2, encryption, battery, info, alarms, notifications, music, find, realtime HR), so the
  real driver runs end to end in unit tests and in the demo.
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

### ADR-010 Licence
**Decision:** AGPL-3.0, the same as Gadgetbridge.
**Why:** WearBridge implements protocols learned from reading Gadgetbridge source. Constants such
as UUIDs, command numbers and session-config bytes are facts taken from it. Licence compatibility
avoids any question about derived work. The code is written independently, and protocol
constants cite their Gadgetbridge source location in comments and in
[BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md).
