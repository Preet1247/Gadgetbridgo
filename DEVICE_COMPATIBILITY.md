# Device compatibility

Which wearables WearBridge recognises, what it can do with each, and how sure we are.

> **No device in this file has been tested on physical hardware.** The hardware test matrix
> (section 6) is empty. A ✅ means that WearBridge's driver passed an automated test against
> `SimulatedXiaomiWatch`. The same team wrote that simulator from Gadgetbridge's phone-side source,
> so a ✅ shows that WearBridge agrees with our reading of Gadgetbridge. It does **not** show that
> a real watch works. WearBridge's Android modules have also not yet been built with the Android
> Gradle Plugin (only type-checked; see [TESTING_REPORT.md](TESTING_REPORT.md)).

Sources:
- Gadgetbridge (GB) v0.83.0, commit `a0948ee`, read-only snapshot.
- WearBridge `device/xiaomi/.../XiaomiModels.kt` and `app/.../devices/DemoWatch.kt`.
- The research notes [GB_DEVICE_MATRIX.md](docs/research/GB_DEVICE_MATRIX.md) and
  [XIAOMI_PROTOCOL.md §7](docs/research/XIAOMI_PROTOCOL.md).

Protocol details are in [BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md).

## 1. Support levels

These are the values of `SupportLevel` (`core/model/.../Capability.kt`). The app shows the level to
the user. A level is never raised without evidence.

| `SupportLevel` | Meaning (from the code's KDoc) | Models today |
|---|---|---|
| `HARDWARE_VERIFIED` | Verified on physical hardware, with documented firmware and Android versions. Requires a row in section 6. | **none** |
| `SIMULATOR_TESTED` | Implemented from source-level protocol analysis and tested only against the simulator. | 21 Xiaomi models: 12 over Bluetooth Classic (SPP), 9 over BLE (since 2026-12-14). 21 Zepp OS models (since 2026-12-14). |
| `INFERRED` | Not in the reference source. Discovery name and protocol are *inferred* from sibling models. Connecting is allowed as an explicit experiment; nothing is claimed to work. | Xiaomi Smart Band 10, 11, 11 Pro |
| `DETECTION_ONLY` | Detected and listed, but no working protocol driver yet. | none. *Superseded: until 2026-12-14 the 21 Zepp OS models and the 9 Xiaomi BLE-only models.* |
| `SIMULATED` | Simulated device, for demos and tests. Never talks to real hardware. | WearBridge Demo Watch |

## 2. Legend

| Symbol | Meaning |
|---|---|
| ✅ | Simulator-tested: implemented, and a WearBridge test exercises it against the simulator. |
| 🧪 | Inferred or experimental: the code path exists, but the model is not in GB, so it is unknown whether the watch speaks this protocol. |
| ❌ | Not implemented in WearBridge for this model. |
| — | Not applicable: GB reports that the model lacks the feature. |

**Columns:**
- **GB support**: whether GB v0.83.0 has a coordinator, and which class (under
  `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/devices/`).
- **Transport**: GB's connection type, then the transport WearBridge uses.
- **Level**: the WearBridge `SupportLevel`.
- **Feature columns**: Pair = pairing and authentication with the user's key; Info = model, serial
  number and firmware; Time = set clock and time zone; HR RT = realtime heart rate; Activity =
  history sync (activity files); Find dev. = make the watch ring; Find ph. = watch rings the
  phone.

## 3. Compatibility matrix

### 3.1 Xiaomi (the implemented family)

| Model | GB support | Transport | Level | Pair | Battery | Info | Time | Notif. | Calls | Alarms | HR RT | Steps | Sleep | Activity | Music | Find dev. | Find ph. | Weather |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Xiaomi Smart Band 11 Pro | **no** (not in v0.83.0) | INFERRED Classic → SPP | `INFERRED` | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | ❌ |
| Xiaomi Smart Band 11 | **no** (not in v0.83.0) | INFERRED Classic → SPP | `INFERRED` | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | ❌ |
| Xiaomi Smart Band 10 | **no** (not in v0.83.0) | INFERRED Classic → SPP | `INFERRED` | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | 🧪 | ❌ |
| Xiaomi Smart Band 9 Pro | yes, `MiBand9ProCoordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Xiaomi Smart Band 9 | yes, `MiBand9Coordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Xiaomi Smart Band 8 Pro | yes, `MiBand8ProCoordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 4 | yes, `RedmiWatch4Coordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 5 Active | yes, `RedmiWatch5ActiveCoordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 5 Lite | yes, `RedmiWatch5LiteCoordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Xiaomi Watch S1 Pro | yes, `XiaomiWatchS1ProCoordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | —³ | ✅ | ❌ |
| Xiaomi Watch S3 | yes, `XiaomiWatchS3Coordinator` | BT_CLASSIC → SPP | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 3 Active | yes, `RedmiWatch3ActiveCoordinator` | BOTH → SPP⁴ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 3 | yes, `RedmiWatch3Coordinator` | BOTH → SPP⁴ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Xiaomi Watch S1 Active | yes, `XiaomiWatchS1ActiveCoordinator` | BOTH → SPP⁴ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | —³ | ✅ | ❌ |
| Xiaomi Watch S1 | yes, `XiaomiWatchS1Coordinator` | BOTH → SPP⁴ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | —³ | ✅ | ❌ |
| Xiaomi Smart Band 8 Active | yes, `MiBand8ActiveCoordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Xiaomi Smart Band 8 | yes, `MiBand8Coordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Xiaomi Smart Band 7 Pro | yes, `MiBand7ProCoordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Smart Band 2 | yes, `RedmiSmartBand2Coordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Smart Band Pro | yes, `RedmiSmartBandProCoordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | —⁵ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 2 Lite | yes, `RedmiWatch2LiteCoordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Redmi Watch 2 | yes, `RedmiWatch2Coordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Mi Watch Lite | yes, `MiWatchLiteCoordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | —⁶ | —⁶ | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |
| Mi Watch Color Sport | yes, `MiWatchColorSportCoordinator` | BLE → BLE⁸ | `SIMULATOR_TESTED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |

All Xiaomi coordinators are in `devices/xiaomi/<model>/` and extend `XiaomiCoordinator`. They need
a user-supplied pairing key (`BONDING_STYLE_REQUIRE_KEY`, `XiaomiCoordinator.java:234`).

**Footnotes**

1. **Calls**: an incoming call is shown on the watch, and the watch's *reject* or *ignore* is
   received and logged. WearBridge holds no phone-call permission, so it cannot end or silence the
   call. Call end (dismiss with id 0, package "phone") is implemented but not asserted by a test.
2. **Steps**: today's running total from the realtime stream (8,47) while connected, stored as a
   daily maximum (app `DeviceManagerTest`). Per-minute step history arrives with the activity sync
   (footnote 7); a day's total is then the higher of the two.
3. GB sets `supportsFindDevice() = false` for Watch S1, S1 Active and S1 Pro. WearBridge leaves
   `FIND_DEVICE` out of those models.
4. GB's connection type is `BOTH`, so GB uses **BLE by default** and Classic only when the user
   forces it (`XiaomiSupport.java:126-153`). WearBridge always uses Classic (SPP). For these four
   models WearBridge therefore relies on GB's *non-default* path. Whether these watches accept
   SPP for every feature is UNKNOWN.
5. GB sets `supportsAlarms() = false` for the Redmi Smart Band Pro: "Crashes when requesting
   alarms". GB also disables CCM tag checking for it (`checkDecryptionMac() = false`, issue 3766).
   WearBridge has that model in `skipMacCheck`, which the BLE driver uses: CCM tags from this band
   are not verified (test `invalid ccm tags are accepted only for the model gadgetbridge exempts`).
   *Superseded wording (kept for history): "ready for a future BLE driver".*
6. GB sets `supportsRealtimeData() = false` for the Mi Watch Lite. Realtime stats carry both heart
   rate and the running step total, so WearBridge withholds both live capabilities; per-minute
   steps and heart rate still arrive with the activity sync (footnote 7).
7. **Sleep and Activity** (simulator-tested, 2026-12-14): a manual "Sync activity" fetches the
   watch's activity files over SPP v1 and v2 (subtypes 8/1, 8/2, 8/3, 8/5 and the activity
   channel; [BLUETOOTH_PROTOCOLS.md A8.4a](BLUETOOTH_PROTOCOLS.md)). Imported: daily details
   versions 1–4 (per-minute steps and heart rate), sleep stages version 2 (deep, light, REM,
   awake) and, since 2026-12-14, sleep details versions 0–4 (bed and wake-up time and stages; not
   the heart-rate, SpO2, snore and RR samples inside them). Since 2026-12-15 also the SpO2 and
   stress readings in daily details files of version 3 and later (Health tab, 7-day charts), for
   every Xiaomi model except the Mi Watch Lite, for which Gadgetbridge claims neither
   (`MiWatchLiteCoordinator.java:56-64`). Not imported: daily summaries, manual samples (spot SpO2
   and stress readings), workouts and GPS; those files are acknowledged as GB does unless the
   user turns on "Keep unreadable activity files on the watch" (KNOWN_LIMITATIONS F1). *Superseded:
   "Not imported: daily summaries, sleep details, …" (until 2026-12-14).* No automatic or periodic sync (ADR-009). Tests:
   `XiaomiActivitySyncTest`, `ActivityParsersTest`, `ActivityFileTransferTest`,
   `XiaomiActivityFileIdTest`; app `DeviceManagerTest` (stored before acknowledged). Over BLE the
   same files arrive on the activity-data characteristic (`XiaomiBleEndToEndTest`).
8. **BLE models** (simulator-tested, 2026-12-14): driven by `XiaomiBleChannel` with the same
   command layer as SPP, on all five Gadgetbridge UUID sets (`XiaomiBleEndToEndTest`,
   `XiaomiBleTransportTest`, `XiaomiBleRobustnessTest`). Credential: the 32-hex key on UUID set 1
   (FE95, encrypted), the numeric user ID on sets 2–5 (clear text); models for which Gadgetbridge
   names no set accept either (`XiaomiModels.credentialFor`). Pairing creates an OS bond first, as
   Gadgetbridge does. Not hardware-verified. The cells were ❌ (`DETECTION_ONLY`, transport "BLE →
   none") until 2026-12-14; history kept here.

**Sleep and Activity** were ❌ for every model until 2026-12-14 (history kept here: the cells
changed only once the code existed and had simulator tests). They are now ✅ *simulator-tested* for
the SPP models (footnote 7) and 🧪 for the inferred ones. None is hardware-verified.

**What "simulator-tested" covers.** All end-to-end tests (`XiaomiEndToEndTest`, app
`DeviceManagerTest`) instantiate the **Smart Band 9** model entry. The other `SIMULATOR_TESTED`
models use exactly the same driver code (`XiaomiDevice`, `XiaomiSppChannel`). They differ only in
discovery name pattern and capability set, and the name patterns are tested separately. Per
feature:

| Feature | Test (all in `device/xiaomi/src/test/.../XiaomiEndToEndTest.kt` unless noted) | Framing |
|---|---|---|
| Pair/auth | `connects over spp v2…`, `connects over spp v1 including fallback…`, `wrong key fails…`, `missing key…`, `unresponsive device times out…`; `CryptoKnownAnswerTest` | v1 + v2 |
| Battery, info | `connects over spp v2…` (read on connect), `features reach the watch and battery updates are pushed` | v1 + v2 |
| Time | `connects over spp v2…` asserts the clock and 15-minute zone blocks | v2 |
| Notifications | `notifications and calls reach the watch` (send, dismiss); watch-side dismiss in `watch initiated events are surfaced` | v2 |
| Calls | `notifications and calls reach the watch` (ringing); reject in `watch initiated events…` | v2 |
| Alarms | `alarms can be created, edited, listed and deleted` | v1 + v2 |
| HR realtime, steps | `watch initiated events…` (HR 72), `features reach the watch…` (enable); app `DeviceManagerTest` `realtime heart rate and steps are persisted` | v1 + v2 |
| Music | `features reach the watch…` (track info), `watch initiated events…` (next, volume request 100) | v1 + v2 |
| Activity and sleep history | `XiaomiActivitySyncTest` (daily details + sleep stages, sleep details, bad CRC not acked, mid-file timeout, link drop, files without a parser, caller storage failure); parsers and transfer in `activity/*Test` | v1 + v2 |
| Malformed input from the watch | `XiaomiRobustnessTest` (truncated and overflowing commands, 800 random commands, garbage between frames, failing read stream, oversized outgoing command) | v1 + v2 |
| Find device / find phone | `features reach the watch…` / `watch initiated events…` (start, then phone-found) | v1 / v2 |
| Link loss, reconnect | `dropped link after ready…`; app `DeviceManagerTest` backoff tests | v2 |
| Discovery | `discovery matches gadgetbridge name patterns` (Band 9, 9 Pro, 10, Redmi Watch 3 Active, Watch S3 eSIM; rejects lower-case hex) | – |
| Detection only | `detection only models refuse to connect and expose no features` (a Band 8 entry downgraded to `DETECTION_ONLY`, since no Xiaomi model is detection-only any more); app `DeviceManagerTest` (a recognised-only model is refused; a Zepp OS entry downgraded for the test) | – |
| BLE transport (9 BLE-only models) | `XiaomiBleEndToEndTest` (all five UUID sets, encrypted and clear-text handshakes, features, activity sync, link loss), `XiaomiBleTransportTest` (chunking, acks, NACKs, resend, MTU restart, timeouts), `XiaomiBleRobustnessTest` (malformed packets), `ble/XiaomiBlePacketTest`, `ble/XiaomiBleUuidsTest` | BLE |

### 3.2 Zepp OS (simulator-tested) and other families (not implemented)

**Zepp OS (simulator-tested since 2026-12-14).** `ZeppOsDevice` drives all 21 models GB lists over
BLE: the chunked transport on `0x0016`/`0x0017`, the B-163 authentication with the user's auth key,
then GB's initialisation (time, device information, MTU and battery requests, services list). It is
tested only against `SimulatedZeppOsWatch` (testing/simulator), which plays the watch's side as GB's
code expects it; no real watch has been connected. Every model gets the same capabilities because
none of GB's 21 coordinators overrides them; at connection they shrink to the endpoints the watch
lists in its services list, so a watch without, say, the alarm endpoint shows no alarm feature.
Pairing bonds first, as GB does for these models (`getBondingStyle` = `REQUIRE_KEY`). Limitations:
KNOWN_LIMITATIONS ZEPP-1 to ZEPP-12.

| Feature | Test (`ZeppOsEndToEndTest`) |
|---|---|
| Pair, authenticate, info, battery | `connects in Gadgetbridge's order…`; wrong key, missing key, silent watch, missing services list |
| Capabilities from the services list | `capabilities shrink to the endpoints and characteristics the watch has` |
| Encryption per endpoint | `endpoints are encrypted exactly as listed, and only after the list` |
| MTU and chunk size | announced below the link MTU, above it, below 23, none |
| Time | `time sync writes the current time characteristic of GB's services` |
| Notifications, calls | `notifications, removals and calls…`, `a notification dismissed on the watch…` |
| Alarms | `alarms take free slots, can be edited and deleted`, all 10 slots used |
| HR realtime, steps | `live heart rate is kept alive every second and stopped with live steps` |
| Music | `music state goes out and buttons come back` |
| Find device / find phone | `find the watch, and the watch finds the phone` |
| Malformed input, link loss | `malformed traffic is dropped…`, `a lost link fails the device…` |
| Logging | `nothing logged reveals the key, and auth traffic is secret` |
| Activity and sleep history (since 2026-12-15) | `ZeppOsActivitySyncTest` (16): rounds, cursor, six-round limit, sleep runs, storage failure, refused and silent watch, unreadable rounds, CRC, logging, concurrent syncs |

*Superseded paragraphs (until 2026-12-14, kept for the record):*

`DeviceFamily` in `core/model` has entries for these families, but WearBridge has **no model
entries, no driver and no simulator** for them. They are not detected during a scan, so no
`SupportLevel` applies. *(Still true for Huami legacy, Huawei and Garmin.)*

Zepp OS (since 2026-12-14): the module `device/zeppos` holds the protocol core only, meaning the
"2021" chunked transport with its encryption, the B-163 key exchange and the authentication
messages. It is tested against independent vectors (OpenSSL and Python), not against a device.
Since the same day it also has message codecs for the first services (services list, connection,
battery, time, find device, notifications and calls, alarms), checked against bytes assembled from
GB's code. Without GATT setup and a driver these change nothing in the matrix below.
The app registers a detection-only Zepp OS driver: the scanner recognises the 21 GB models by
Bluetooth name (exact name, optionally followed by a space or hyphen and four characters) and shows
them as "Detected only"; pairing is refused. Every feature cell of the row stays ❌.
*Superseded text (until 2026-12-14): "Nothing in the app uses it yet, so every cell of the row stays ❌."*

| Family | GB support (coordinator) | GB transport | Level | Pair | Battery | Info | Time | Notif. | Calls | Alarms | HR RT | Steps | Sleep | Activity | Music | Find dev. | Find ph. | Weather |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Amazfit / Zepp OS (Mi Band 7, Amazfit Balance, GTR/GTS 3+, …) | yes, 21 entries; `huami/zeppos/ZeppOsCoordinator` subclasses, e.g. `MiBand7Coordinator`, `AmazfitBalanceCoordinator` | BLE | `SIMULATOR_TESTED` (since 2026-12-14; *until then detection only*) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅⁹ | ✅¹¹ | ✅¹¹ | ✅ | ✅ | ✅¹⁰ | ❌ |
| Huami legacy (Mi Band 2–6, Bip, GTR/GTS gen 1–2, …) | yes, 34 entries; `huami/HuamiCoordinator` subclasses, e.g. `MiBand6Coordinator` | BLE | not listed | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ |
| Huawei / Honor | yes, 33 entries; `huawei/HuaweiLECoordinator` or `huawei/HuaweiBRCoordinator` subclasses, e.g. `HuaweiBand6Coordinator`, `HuaweiWatchGT2Coordinator` | BLE (16) or Classic (17) | not listed | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ |
| Garmin | yes, 55 entries; `garmin/GarminCoordinator` subclasses | BLE | not listed | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ | ❌ |

9. **Zepp OS steps**: only while live heart rate is on, as GB's live screen turns both on together;
   WearBridge does not send the steps request GB defines but never sends. Steps per minute also come
   with the activity history (11). *Superseded (until 2026-12-15): "History (activity, sleep,
   workouts) is not implemented for Zepp OS (ZEPP-1)."*
10. **Zepp OS find phone**: the phone always rings; the watch's "vibrate only" mode is ignored (ZEPP-6).
11. **Zepp OS activity and sleep history** (since 2026-12-15, simulator-tested): minutes with steps
   and heart rate, fetched over `…0004`/`…0005` as GB does (BLUETOOTH_PROTOCOLS B1.4). Sleep is
   stored as asleep without stages (ZEPP-10). Since 2026-12-15 also automatic and manual stress and
   SpO2, each fetched after activity with its own cursor (BLUETOOTH_PROTOCOLS B1.5, ZEPP-13).
   Workouts, PAI and GB's other fetch types are not fetched (ZEPP-1). *Superseded (until
   2026-12-15): "Workouts, SpO2, stress and GB's other fetch types are not fetched (ZEPP-1)."*

Entry counts are from [GB_DEVICE_MATRIX.md §1](docs/research/GB_DEVICE_MATRIX.md). Which features
each of these watches supports *in GB* depends on the model and is often negotiated at runtime;
see that note.

### 3.3 Simulated demo watch

| Model | GB support | Transport | Level | Pair | Battery | Info | Time | Notif. | Calls | Alarms | HR RT | Steps | Sleep | Activity | Music | Find dev. | Find ph. | Weather |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| WearBridge Demo Watch | no (WearBridge only) | in-process `SimulatedXiaomiWatch`, SPP v2 framing; no radio | `SIMULATED` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅¹ | ✅ | ✅ | ✅² | ✅⁷ | ✅⁷ | ✅ | ✅ | ✅ | ❌ |

The demo watch (`app/.../devices/DemoWatch.kt`) has:
- name "WearBridge Demo Watch";
- the locally administered address `02:00:57:42:00:01`, which no real device uses;
- a public, documented demo key (the first 16 bytes of SHA-256 of "WearBridge demo watch").

It runs the **real** Xiaomi driver against the simulator inside the app process. It never opens a
Bluetooth connection. It exists so that the UI can be tried without a watch, and so that
reviewers can see the protocol log.

## 4. Xiaomi model details

The WearBridge regex is identical to GB's `getSupportedDeviceName()` for every model GB has. GB
matches names case-sensitively, so a lower-case hex suffix does not match (tested).

| Model | Discovery name regex | GB added (CHANGELOG) | GB notes |
|---|---|---|---|
| Smart Band 11 Pro | `^Xiaomi Smart Band 11 Pro [0-9A-F]{4}$` (WearBridge guess) | – | not in GB |
| Smart Band 11 | `^Xiaomi Smart Band 11 [0-9A-F]{4}$` (WearBridge guess) | – | not in GB |
| Smart Band 10 | `^Xiaomi Smart Band 10 [0-9A-F]{4}$` (WearBridge guess) | – | not in GB |
| Smart Band 9 Pro | `^Xiaomi Smart Band 9 Pro [0-9A-F]{4}$` | 0.83.0 "Initial support" (`CHANGELOG.md:14`) | experimental |
| Smart Band 9 | `^Xiaomi Smart Band 9 [0-9A-F]{4}$` | 0.82.0 "Experimental support" (`CHANGELOG.md:84`) | experimental; a parser comment cites FW 2.3.93, HW M2345B1 |
| Smart Band 8 Pro | `^Xiaomi Smart Band 8 Pro [0-9A-F]{4}$` | earlier | experimental |
| Redmi Watch 4 | `^Redmi Watch 4 [0-9A-F]{4}$` | earlier | experimental |
| Redmi Watch 5 Active | `^Redmi Watch 5 Active [0-9A-F]{4}$` | 0.82.0 (`CHANGELOG.md:83`) | experimental |
| Redmi Watch 5 Lite | `^Redmi Watch 5 Lite [0-9A-F]{4}$` | earlier | the only Xiaomi watch GB does **not** mark experimental |
| Watch S1 Pro | `^(Xiaomi Watch S1 Pro [0-9A-F]{4}\|[Ll]61.*[0-9A-F]{4})$` | earlier | experimental; no find device |
| Watch S3 | `^Xiaomi Watch S3( eSIM)? [0-9A-F]{4}$` | 0.79.0 and again 0.82.0 (`CHANGELOG.md:336, 85`) | experimental |
| Redmi Watch 3 Active | `^Redmi Watch 3 Active [A-Z0-9]{4}$` | earlier | experimental; BOTH |
| Redmi Watch 3 | `^Redmi Watch 3 [A-Z0-9]{4}$` | earlier | experimental; BOTH |
| Watch S1 Active | `^XiaomiWatchS1Active [0-9A-Z]{4}$` | earlier | experimental; BOTH; no find device |
| Watch S1 | `^Xiaomi Watch S1 [0-9A-F]{4}$` | earlier | experimental; BOTH; no find device |
| Smart Band 8 Active | `^Xiaomi( Smart)? Band 8 Active [A-Z0-9]{4}$` | earlier | experimental |
| Smart Band 8 | `^Xiaomi Smart Band 8 [A-Z0-9]{4}$` | earlier | experimental; BLE UUID set 1 |
| Smart Band 7 Pro | `Xiaomi Smart Band 7 Pro.*` | earlier | experimental |
| Redmi Smart Band 2 | `^Redmi Smart Band 2 [A-Z0-9]{4}$` | earlier | experimental; BLE UUID set 1 |
| Redmi Smart Band Pro | `^Redmi Band Pro [A-Z0-9]{4}$` | earlier | experimental; no alarms; no CCM tag check |
| Redmi Watch 2 Lite | `^Redmi Watch 2 Lite [A-Z0-9]{4}$` | earlier | experimental; BLE UUID set 1 |
| Redmi Watch 2 | `^Redmi Watch 2 [A-Z0-9]{4}$` | earlier | experimental |
| Mi Watch Lite | `^Mi Watch Lite_[A-Z0-9]{4}$` | earlier | experimental; BLE UUID set 2; no realtime |
| Mi Watch Color Sport | `^Mi ColorS [0-9A-Z]{4}$` | earlier | experimental; BLE UUID set 4 |

"Earlier" means before 0.79.0. The exact release was not checked. Coordinator line references are
in [XIAOMI_PROTOCOL.md §7](docs/research/XIAOMI_PROTOCOL.md).

## 5. Smart Band 10, 11 and 11 Pro: what is inferred, and why

**Confirmed (from the source).**
- None of these three models appears anywhere in the GB v0.83.0 snapshot. A case-insensitive search
  of code, resources, changelog and metadata found nothing ([GB_DEVICE_MATRIX.md §4](docs/research/GB_DEVICE_MATRIX.md)).
- The newest Xiaomi band in the snapshot is the Smart Band 9 Pro ("Initial support", 0.83.0).
- The snapshot predates all three devices.
- **Newer upstream, secondary evidence only (2026-12-14).** The GitHub mirror the snapshot came
  from stops at 0.83.0 (`git ls-remote`: `master` = tag `0.83.0` = `a0948ee`). Upstream moved to
  Codeberg, which this environment cannot reach (nor gadgetbridge.org or release-note mirrors). A
  web search summary of Gadgetbridge's release notes states that **0.87.0 added "initial support"
  for Xiaomi Smart Band 10** (with Smart Band 9 Active and Watch S4), and a Codeberg issue
  (#5606, "[Xiaomi Band 10] current experience") exists. This is a search result, not source:
  it suggests Band 10 works with Gadgetbridge's Xiaomi protobuf code, but it says nothing
  checkable about Band 10's **name pattern or transport (Classic SPP vs BLE)**, which stay
  INFERRED below. Reading Gadgetbridge ≥ 0.87.0's `MiBand10Coordinator` would settle both.

**Inferred (by WearBridge, unverified).** Each guess and the reason for it:

| Inferred property | Basis | Could be wrong if… |
|---|---|---|
| Advertised name `Xiaomi Smart Band N XXXX` (four upper-case hex digits) | Same pattern as Band 8 Pro, 9 and 9 Pro in GB | The name format changed, e.g. a different suffix or a regional name |
| Bluetooth Classic SPP transport | Band 8 Pro, 9 and 9 Pro are `BT_CLASSIC` in GB | The device is BLE-only or needs BLE for some steps |
| SPP v1/v2 framing, auto-detected | GB detects the version per connection, with no per-model knowledge | A new framing version is introduced |
| Same handshake (nonces, HKDF "miwear-auth", AES-CCM, AES-CTR on v2) | Same across every Xiaomi model in GB | The vendor changed the key derivation or the ciphers |
| Same command numbers and protobuf fields | `xiaomi.proto` is shared by all models in GB | Fields were renumbered or moved |
| Same 32-hex-digit pairing key | All Xiaomi coordinators in GB | Key format changed |
| Capability set = the SPP driver's 14 features (12 until 2026-12-14, before activity and sleep sync) | Same driver | Firmware dropped or changed a feature |

**Why connecting is still allowed.** `INFERRED` lets the user run an explicit, clearly labelled
experiment. That is the only way to collect the evidence needed to promote or reject these
entries. If an inferred model fails, the failure is reported with a redacted protocol log
(section 7). Nothing is claimed to work.

## 6. Hardware test matrix

A support level may be raised to `HARDWARE_VERIFIED` only with a row here, and only for the
features the row covers.

| Device | Firmware | Android version | Tester | Date | Result |
|---|---|---|---|---|---|
| *No hardware tests performed yet* | – | – | – | – | – |

When adding a row, also record:
- the phone model;
- the WearBridge version or commit;
- the framing detected (SPP v1 or v2), from the protocol log;
- a per-feature result (pass, fail or partial) for each column of section 3.

## 7. How to contribute a hardware test

**Ground rules**
- Test only a device **you own**.
- Use **your own pairing key**, obtained through a legitimate route. The key is created when your
  own watch is paired with the vendor app you already use, on your own account.
- WearBridge never fetches keys from any vendor cloud, and never extracts keys from other people's
  devices or from other apps. Do not use a key that belongs to someone else's watch, and do not
  share your key.
- WearBridge does not ship or document key-extraction tooling. The key is entered by hand once and
  stored only in the Android Keystore-backed secret store. It is never exported, logged or shown
  again.

**Steps**
1. Install a WearBridge build. The CI workflow produces one; no build has been verified on a device yet.
2. In **Settings**, turn on **Protocol debugging**. It "records commands, sizes and timing. Keys
   and personal content are always redacted." Then open the protocol log and turn on **Record
   protocol traffic**.
3. Add the device from the scan list. Note the support level the app shows. Enter your key.
4. Exercise each feature column of section 3 that the app offers, one at a time. Note pass, fail
   or partial, and anything odd, such as wrong time zone, garbled text or duplicated alarms.
5. In the protocol log, use **Share** to export it.
   - By design it contains no keys or nonces (`SECRET`), and no notification text or health values
     (`PERSONAL`); MAC addresses are masked. Unit tests check this (`LogBufferTest`).
   - **Read the file before sharing anyway.** If you find anything personal in it, report that as a
     privacy bug instead of posting the log.
6. Report:
   - device model;
   - firmware version (shown on the device screen after connecting);
   - Android version and phone model;
   - WearBridge version;
   - date;
   - per-feature results;
   - the redacted log.

   A maintainer adds the row to section 6. Support levels change only after review, and only for
   the features you verified.

Particularly valuable reports:
- any Smart Band 10, 11 or 11 Pro (does it connect at all?);
- any `BOTH` model over SPP;
- the SPP framing version each model reports.

See [BLUETOOTH_PROTOCOLS.md §C](BLUETOOTH_PROTOCOLS.md) for the open questions.
