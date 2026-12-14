# Known limitations

Everything WearBridge does **not** do yet, or does with caveats. Nothing here is hidden in the
UI: support levels and unsupported features are shown on the device screens. Items are removed
only when fixed and verified. The fix is then recorded in [CHANGELOG.md](CHANGELOG.md).

## 1. Verification gaps (most important)

| # | Limitation | Impact | What closes it |
|---|---|---|---|
| L1 | **No physical hardware has been tested.** Every device driver is tested only against the in-repo simulator and known-answer vectors. | Real devices may behave differently (timing, unexpected messages, firmware differences). No model is `HARDWARE_VERIFIED`. | Hardware test plan in [TESTING_REPORT.md](TESTING_REPORT.md) §5 on a device owned by a tester |
| L2 | **The Android modules have not been built with the Android Gradle Plugin.** They type-check against the Android framework and Compose APIs, but Google Maven is not reachable from the development environment. | Room SQL validation, resource/manifest merging, R8 and lint have not run. The first CI build may surface errors. | First green run of `.github/workflows/android.yml` |
| L3 | **Code has not been pushed yet.** The GitHub push was refused (403: the Claude GitHub App lacks access to the repository). | CI cannot run and no APK can be produced. | Grant repository access, then push the branch |
| L4 | **Xiaomi Smart Band 10, 11 and 11 Pro are `INFERRED`.** They are newer than the reference source (Gadgetbridge 0.83.0). Their Bluetooth names and use of the SPP protocol are assumptions based on Smart Band 9. | Pairing may fail, or features may differ. The UI labels them "Experimental", with the explanation "Not in the reference source; may not work". | One successful hardware test per model with a redacted protocol log, or Gadgetbridge ≥ 0.87.0 source (a search summary of its release notes says it added Band 10; Codeberg is unreachable here, see DEVICE_COMPATIBILITY.md) |
| L5 | The simulator was written from the same notes as the driver. | Shared misunderstandings are not caught by end-to-end tests. | Hardware tests. Crypto and framing are additionally anchored by independent vectors. |

## 2. Device support

| # | Limitation | Notes |
|---|---|---|
| D1 | **Superseded 2026-12-14:** the Xiaomi BLE transport is implemented (`XiaomiBleChannel`). The 9 BLE-only models are `SIMULATOR_TESTED`, not hardware-verified; see BLE-1 to BLE-7. *Original text: "Xiaomi BLE transport is not implemented. BLE-only Xiaomi models (Smart Band 8, 8 Active, 7 Pro, Redmi Watch 2/2 Lite, Redmi Smart Band 2/Pro, Mi Watch Lite, Mi Watch Color Sport) are `DETECTION_ONLY`."* | Gadgetbridge implements them via `XiaomiBleSupport`. |
| BLE-1 | **Clear-text Xiaomi BLE watches (UUID sets 2–5) need the numeric user ID** instead of the 32-hex key. The pairing and replace-key dialogs ask for it (models for which Gadgetbridge names no UUID set accept either). WearBridge never sends Gadgetbridge's default `0000000000` and never fetches IDs from vendor clouds. | Same policy as D4: the user enters the value for their own device. |
| BLE-2 | On the encrypted set (FE95), authentication fails with a timeout if the ATT MTU cannot be raised above about 90: the watch's chunked handshake reply carries encrypted flag 0 and Gadgetbridge's packet layer (copied here) drops it. Real firmware behaviour is UNKNOWN. | Test `the encrypted set cannot authenticate when the mtu stays at 23`. |
| BLE-3 | The data-upload characteristic (watch faces, firmware, notification icons) is not used. | See D5. |
| BLE-4 | The BLE packet layer has no message ids: an ack that arrives after the 5 s timeout can be taken for the ack of the next message (as in Gadgetbridge, which has no timeout at all). | |
| BLE-5 | After 65 535 encrypted messages in one session the driver refuses to send and asks for a reconnect, because the counter on the wire is 16-bit (Gadgetbridge would wrap and desynchronise). | |
| BLE-6 | **Link-layer bonding requirements are unknown.** Pairing creates an Android bond before the first connection, as Gadgetbridge does (`BondingUtil`); a failed bond fails pairing. Whether the watches need it is unknown, since authentication is at the application layer. | Record in the first hardware test. |
| BLE-7 | Gadgetbridge marks the encrypted flag of UUID sets 3 and 5 "FIXME check"; WearBridge copies its values (unencrypted). | |
| D2 | Models that support both transports (Redmi Watch 3 / 3 Active, Watch S1 / S1 Active) use Classic (SPP) only. | |
| D3 | **Amazfit / Zepp OS, Huawei, Garmin and other families have no driver.** For Zepp OS, the protocol core exists (`device/zeppos`: chunked transport, encryption, B-163 key exchange, authentication messages), tested only against independent vectors, and so do codecs for the first services (services list, connection, battery, time, find device, notifications, calls, alarms). The app recognises Zepp OS watches by name and says they are not supported yet. GATT setup, a simulator and the driver are missing, so no Zepp OS watch can be used. Live heart rate, steps and music are specified and encoded too; activity history, weather and settings are not even specified yet. *Superseded text (until 2026-12-14): same, without the Zepp OS core; then without the service codecs.* | Protocol notes are in [BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md) (B1.1 for Zepp OS) and [docs/research/OTHER_PROTOCOLS.md](docs/research/OTHER_PROTOCOLS.md). |
| D4 | **Pairing keys must be supplied by the user.** Xiaomi devices need a 16-byte per-device key (clear-text BLE models a numeric user ID instead, BLE-1). WearBridge does not obtain it for you: it never contacts a vendor cloud, and never extracts keys from other apps or other people's devices. | The pairing screen explains the format. Obtaining your own device's key is your responsibility. |
| D5 | Firmware updates, watch faces, and app installation on the watch are not supported. | Out of scope until basic features are hardware-verified. Firmware flashing risks bricking devices, so it will only be added with hardware tests. |

## 3. Features

| # | Limitation | Notes |
|---|---|---|
| F1 | **Activity history sync is partial and simulator-tested only** (since 2026-12-14). A manual "Sync activity" on the device screen imports per-minute steps and heart rate (daily details files, versions 1–4) and sleep stages (version 2). **Not imported:** daily summaries, sleep details, manual samples (SpO2, stress), workouts and GPS tracks. Those files are still acknowledged, as Gadgetbridge does, so the watch may delete them and their data is lost to WearBridge. There is no automatic or periodic sync (ADR-009): the user starts each sync. A sleep file with more than 24 h between bed and wake-up time is treated as corrupt and imports no night (audit L21). *Superseded text (until 2026-12-14): "Activity history, sleep and workout sync are not implemented."* | Hardware test of the sync with a redacted log; then parsers for the other file types, and a setting to keep unparsed files on the watch (GB's "keep activity data on device") |
| F2 | **Weather is not supported.** There is no offline weather source, and WearBridge has no network access (ADR-004). | A future optional companion app or a local provider (another app broadcasting weather) could supply data. |
| F3 | **Calls cannot be answered or rejected from the watch.** That needs `ANSWER_PHONE_CALLS`, which WearBridge avoids. A reject or answer press on the watch is logged and ignored. | Calls are detected from the dialer notification (ADR-005). |
| F4 | **Caller identity relies on the dialer notification.** Some dialers show "Incoming call" without a name. Some dialers on Android 11 and older don't use a full-screen intent, so their calls may not be detected. | No contacts permission by design. |
| F5 | No SMS replies, canned responses, calendar sync, contacts sync, DND sync, camera remote, GPS forwarding or AGPS. | All of these need permissions WearBridge deliberately avoids or network access. |
| F6 | Device settings (display, wrist gestures, health monitoring intervals and similar) are not exposed. | `Capability.DEVICE_SETTINGS` exists but no driver implements it. |
| F7 | Music control depends on notification-listener access (Android media-session rule). | |
| F8 | **A command larger than one SPP frame is refused** (about 64 KB, for example a notification with a very long body). The send fails with a protocol error and the connection stays usable. Text is not shortened to fit. | Gadgetbridge does not cap notification text either, so the watch's own limit is unknown. Truncation needs that limit from a hardware test. |
| F9 | **Auto-connect is deliberately narrow.** A process start the user did not cause (for example Android binding the notification listener after boot) loads devices but connects none, unless "Reconnect after restart" is on. With a device's auto-connect off, "Connect" makes one attempt and a dropped link is not retried. | Privacy and battery (audit M3, L5). Opening the app connects the saved devices. |
| F10 | **Demo data is hidden where real data exists, not separated.** Demo rows share the health tables. Home and Health show them only where no real device has data: daily steps per day, heart rate and sleep per period shown (for example, demo heart rate stays visible on the day view if the real watch recorded nothing that day). Exports include demo rows. *Superseded text (until 2026-12-14): "Daily step totals ignore demo rows on days with real data, but heart-rate and sleep views show demo values next to real ones."* | Remove the demo watch to delete its data. |

## 4. Platform and reliability

| # | Limitation | Notes |
|---|---|---|
| P1 | No `WAKE_LOCK`. Reconnect backoff timers may be deferred in Doze. | To be measured on hardware. Adding a short wake lock around reconnect attempts is the fallback. |
| P2 | Battery optimisation exemption is not requested. Some OEMs (Xiaomi MIUI/HyperOS, Huawei EMUI, Samsung) kill foreground services aggressively. | The privacy screen shows whether the app is exempt. Users may need to allow background activity in OEM settings. Companion Device Manager association is under evaluation. |
| P3 | A wearable usually accepts only one companion app at a time. Using WearBridge and the vendor app together will cause disconnects. | Shown as a hint on the Add-device screen. |
| P4 | Export and import cover devices, notification rules and health data, but not app settings. Import upserts rows by primary key, so a re-imported sample replaces the existing one. There is no smarter merge. The file is streamed into one transaction, so an invalid file changes nothing. *(Until 2026-12-14 the file was parsed fully into memory before writing: audit M2.)* | Import is intended for restoring to a fresh install. |
| P5 | The protocol log is in memory only. It is lost when the process dies and capped at 2,000 events. | Deliberate, for privacy. |
| P6 | Device-to-device transfer copies the database and settings but not pairing keys (they are Keystore-bound). After moving to a new phone, re-enter each device's key. | By design (ADR-006). |
| P7 | No UI tests or performance measurements yet. Accessibility was reviewed by reading the code only (2026-12-14): labels for switches, icon buttons and day chips were fixed, but nothing has been checked with TalkBack, font scaling or Switch Access. | See TESTING_REPORT.md. A TalkBack pass belongs to the first hardware test session. |

## 5. Security notes

See [SECURITY_AUDIT.md](SECURITY_AUDIT.md) for the full audit. Protocol-level weaknesses that
belong to the device protocol itself, not to WearBridge, are listed there: for example how Xiaomi
SPP v2 uses AES-CTR. WearBridge implements the protocol as the device requires and cannot
change it.
