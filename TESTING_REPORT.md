# Testing report

What has been tested, how, and what has **not** been tested yet. This file is updated whenever a
test run changes the picture. Results are recorded with date and environment, and older entries
are kept in the history at the end.

## 1. Current status (2026-12-14)

| Layer | Status | How |
|---|---|---|
| Protocol, crypto, framing, engine (JVM modules) | ✅ **44 tests, 0 failures** | `./gradlew -Pwearbridge.jvmOnly=true jvmTests` |
| App logic: notification rules, auth keys, DeviceManager with simulated watch | ✅ **19 tests, 0 failures** | JVM harness (see §3). In CI, `./gradlew :app:testDebugUnitTest` |
| Android modules compile | ⚠️ **Type-checked only** | Kotlin compiler against the Android 16 framework (`android-all`) and Compose Multiplatform 1.8.2 desktop jars, with small stubs for androidx APIs. No errors, no warnings except known Room annotation-target notes. |
| Room code generation, schema export, Robolectric storage tests (4) | ❌ **Not run** | Needs the Android Gradle Plugin from Google Maven, which this environment cannot reach |
| APK assembly, R8, resource merge, lint | ❌ **Not run** | Same reason. CI workflow prepared (`.github/workflows/android.yml`) |
| UI tests | ❌ None yet | Planned: Compose UI tests for navigation, permission denial, error rendering |
| Physical hardware | ❌ **None** | No wearable is available to the team. Nothing is hardware-verified. |
| Battery, memory, startup performance | ❌ Not measured | Needs a device |

## 2. Automated test inventory

### core/model — `ModelTest` (3)
* alarm repeat mask maps Monday to bit 0
* permission policy is minimal per API level (no phone/contacts permissions, `INTERNET` listed as not requested)
* battery level is validated

### core/protocol (16)
* `BytesTest`: CRC check values match the CRC catalogue; reader and writer agree on endianness; hex parsing tolerates separators
* `EngineTest`: operations never overlap and run in FIFO order; a lost callback times out instead of stalling the queue; retryable failures are retried then surfaced; pending requests correlate responses registered before sending; `failAll` releases waiters on disconnect; reconnect backoff grows, caps and stays within jitter bounds
* `LogBufferTest`: secret and personal payloads never reach the buffer; without debug mode only lifecycle and errors are kept, without payloads; ring buffer keeps the newest events; MAC addresses are masked
* `ProtoTest`: encodes canonical protobuf examples; round trips nested messages and repeated fields; rejects truncated input

### device/xiaomi (25)
* `CryptoKnownAnswerTest` (6): session keys match an independently computed HKDF-SHA256 vector; handshake HMACs match; AES-CCM matches the Python `cryptography` library; a tampered CCM tag is rejected unless verification is disabled (needed for one model); AES-CTR with key-as-IV matches; auth-key parsing is strict. Vectors: `docs/research/vectors/gen.py`.
* `FramingTest` (7): SPP v1 version request matches the documented layout; v1 round trip; v2 checksum is CRC-16/ARC and matches a Python port of Gadgetbridge's code; corrupt v2 packets are skipped without losing alignment; Gadgetbridge's session-config bytes are reproduced exactly; the deframer reassembles arbitrary splits and skips garbage; session-config decoding tolerates the known quirky payload.
* `XiaomiEndToEndTest` (12), real driver against `SimulatedXiaomiWatch`: SPP v2 connect/auth/info; SPP v1 including fallback when the version request is unanswered; a dropped link becomes "link lost" and reconnect works; a wrong key fails with a clear auth error and leaks no secret into the log; a missing key is reported before any connection; an unresponsive device times out instead of hanging; alarms are created, edited, listed and deleted; notifications and calls reach the watch; watch-initiated events (find phone, music keys, dismiss, find-phone stop) are surfaced; feature commands reach the watch and battery updates are pushed; detection-only models refuse to connect; discovery matches Gadgetbridge's name patterns.

### app (19)
* `NotificationRulesTest` (8): forwarding off means nothing is forwarded; per-app allow and default rules; own, ongoing, group-summary, local-only and empty notifications are ignored; incoming calls need call alerts, not message forwarding; ongoing and outgoing calls are not treated as ringing (`EXTRA_CALL_TYPE`, and the full-screen-intent fallback before Android 12); category mapping; stable, non-negative wear ids.
* `AuthKeysTest` (3): 32-hex-digit keys with optional `0x` prefix; models without a key requirement; the demo key is the documented public value.
* `DeviceManagerTest` (8), with an in-memory `DeviceStore` and the simulated watch: pairing stores the device only after it authenticated; a wrong key fails with `AuthFailed` and stores nothing; a dropped link is reconnected with backoff (`WaitingToReconnect(1)`, then Ready); no reconnect while auto-reconnect is off; waits for Bluetooth to be on before reconnecting (`BluetoothOff` is shown meanwhile); realtime heart rate and steps are persisted; disconnect stops the loop and forget removes the device; stored auto-connect devices are connected on start.

### core/storage — `StorageTest` (4, Robolectric; not yet run)
* daily steps keep the highest value per day; forgetting a device removes its data; export then import restores everything; pruning applies retention.

## 3. How the Android code was checked without the Android Gradle Plugin

This environment can reach Maven Central but not Google Maven (`dl.google.com`). AndroidX, AGP
and Compose for Android are therefore unavailable. To catch errors anyway:

1. The JVM modules are built and tested normally.
2. A separate Kotlin/JVM project (not committed) compiles `core/bluetooth`, `core/security`,
   `core/storage`, `core/ui` and `app` together:
   * `compileOnly org.robolectric:android-all:16-robolectric-13921718` provides the real Android
     16 framework API (from Maven Central);
   * JetBrains Compose Multiplatform 1.8.2 desktop artifacts provide the Compose runtime, UI,
     foundation, Material 3 and icons APIs;
   * hand-written stubs provide the signatures of the few AndroidX APIs used (activity-compose,
     lifecycle, `ViewModel`, `NotificationCompat`, `ServiceCompat`, `ContextCompat`, Room
     annotations, DataStore).
3. The app's unit tests run in that project on a plain JVM. They don't touch Android classes at
   runtime.

This finds type errors, wrong API usage and missing imports. It **cannot** find mistakes in the
stubs, Room query errors (KSP validates SQL), resource or manifest problems, R8 issues or runtime
behaviour on Android. Only the CI build and real devices can.

## 4. Bluetooth simulation

`testing/simulator/SimulatedXiaomiWatch` implements the device side of the Xiaomi protocol on a
`StreamLink`:

* SPP v1 and v2 framing, including the version request, session config and CRC-16/ARC;
* the authentication handshake with a configurable device key (a phone using a different key
  fails authentication);
* AES-CCM (v1) and AES-CTR (v2) encryption;
* device info, battery (including pushes), clock, alarms (with a capacity limit), notifications,
  calls, dismissals, music info and keys, find device, find phone, realtime heart rate and steps;
* fault injection: `silent` (never answers), `answersVersion = false`, `dropConnection()`.

The simulator was written from the same protocol notes as the driver. **It can therefore share
the driver's misunderstandings.** It proves that the code is internally consistent and robust,
not that a real band behaves this way. Known-answer vectors (§2) anchor the crypto and framing to
independent implementations.

## 5. Hardware test plan (pending a device)

For each device (start with Xiaomi Smart Band 9, since Band 10/11 are inferred), record firmware,
Android version and phone model in [DEVICE_COMPATIBILITY.md](DEVICE_COMPATIBILITY.md).

1. **Discovery:** the device appears with the correct model; the support badge is shown.
2. **Pairing:** wrong key leads to "Authentication failed" and no stored device; correct key
   leads to Ready. Check the Android bond state.
3. **Info:** firmware, serial, model and battery match the device's own settings screen.
4. **Time:** set the phone to another time zone; the band follows within one minute.
5. **Notifications:** an allowed app is forwarded and a blocked app is not; dismissal works on
   the phone and on the band; long text, emoji and RTL text display correctly.
6. **Calls:** a ringing call shows on the band and stops when the call is answered or declined
   on the phone.
7. **Alarms:** create, edit, disable and delete; changes survive a band reboot.
8. **Heart rate:** realtime HR starts and stops; values are stored.
9. **Find:** find band rings; find phone rings, and stopping it on the phone stops it on the
   band.
10. **Music:** play/pause/next/previous/volume from the band control the phone's player; track
    info appears.
11. **Reliability:** walk out of range for 2 minutes, then return; reconnects without user
    action. Toggle Bluetooth off and on. Reboot the phone with "Reconnect after restart" on.
12. **Battery:** 24 h with the band connected, using Android's battery usage screen. Target:
    below 2 % per day attributed to WearBridge.
13. **Protocol log:** export a debug log and confirm it contains no key, nonce, notification
    text or health values.

## History

| Date | Change |
|---|---|
| 2026-12-14 | JVM suite 44/44 passing. App unit tests 19/19 passing in the JVM harness. Android modules type-check. No AGP build, no hardware. |
