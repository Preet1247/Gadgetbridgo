# Changelog

All notable changes to WearBridge. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions follow semantic versioning once the first release is tagged.

## [Unreleased] — 0.1.0 development

### Added
- **Automatic activity and sleep sync** (opt-in, Settings): syncs about 10 s after a watch
  connects and every 4 hours while connected (ADR-018). Simulator-tested only.
- **Emulator test of the whole app in CI:** the demo watch is paired, connected and synced and
  every screen is opened on an Android 14 emulator (`DemoWatchFlowTest`, CI job "Emulator test").
  Passing since run 49647212857.

### Fixed
- The sync summary says "1 sleep session", not "1 sleep sessions".

### Added (earlier)
- **SpO2 and stress history (simulator-tested):** "Sync activity" now imports blood-oxygen and
  stress readings. Xiaomi watches: the SpO2 and stress values in their per-minute files (version 3
  and later; not the Mi Watch Lite, which Gadgetbridge says has neither). Zepp OS watches: automatic
  and manual stress and SpO2, fetched after activity in Gadgetbridge's order, each continuing from
  where its last sync ended; a type the watch refuses does not stop the others, and data with a bad
  checksum stays on the watch. The Health tab shows 7-day SpO2 and stress charts, labelled as
  wearable estimates, not medical measurements. Readings are included in export, import, retention
  and "forget device". New database version 2 with a tested migration (ADR-017; KNOWN_LIMITATIONS
  ZEPP-13). 27 new tests; not hardware-verified.
- **Compose UI tests:** 10 Robolectric tests for the pairing dialog, the key and user-ID dialogs
  and the activity sync line run in CI. They found that the pairing dialog could not scroll, which
  hid its troubleshooting button on small screens (fixed).
- **Zepp OS activity and sleep history (simulator-tested):** "Sync activity" now works for the 21
  Zepp OS models. It fetches minutes with steps and heart rate the way Gadgetbridge does, up to six
  rounds per sync, the first reaching back 100 days, and continues from where the last sync ended.
  Sleep is shown as asleep, without stages (Gadgetbridge guesses deep and REM sleep with thresholds
  it calls arbitrary; WearBridge does not). Minutes are stored before the watch is told it may drop
  them; data that cannot be read is left on the watch. Workouts, SpO2 and stress are not fetched
  (KNOWN_LIMITATIONS ZEPP-1, ZEPP-10 to ZEPP-12). 26 new tests; not hardware-verified.
  *SpO2 and stress added 2026-12-15, see above.*
- Drivers can keep small per-device bookkeeping, such as where the next history fetch starts, in a
  separate `device_state` file; it is removed when the device is forgotten (ADR-016).
- **Zepp OS watches can be paired (simulator-tested):** the 21 Amazfit and Mi Band 7 models
  Gadgetbridge supports now connect with the user's 16-byte auth key and offer battery, device
  information, time, notifications and their dismissal, calls, alarms, live heart rate with live
  steps, music control, find watch and find phone. The features shown are those the watch lists in
  its services list. Tested against a new simulated Zepp OS watch only (28 end-to-end tests); not
  hardware-verified; no activity, sleep or workout history (KNOWN_LIMITATIONS ZEPP-1 to ZEPP-9).
  *Activity and sleep history added 2026-12-15, see above.*
- CI prints the lint report in its log.
- CI actions are pinned to full commit SHAs, the ones our last green run used (audit I11).
- **Xiaomi sleep-details files are imported (simulator-tested):** Gadgetbridge's second sleep
  format (activity subtype 0x08, versions 0–4), which carries the bed and wake-up time and the
  sleep stages. The heart-rate, SpO2, snore and RR samples in these files are skipped. A night
  without stages is shown as "asleep, stage unknown". Parser written from the protocol notes with
  12 tests, a fuzz test and an end-to-end sync test; five deliberate breakages were each caught.
- **Setting "Keep unreadable activity files on the watch"** (Settings › Privacy & data, off by
  default): Xiaomi activity files WearBridge cannot read yet (workouts, summaries, SpO2 and
  others) are then left unacknowledged on the watch instead of being acknowledged as Gadgetbridge
  does, and are downloaded again at each sync. The sync summary says how many were kept.
- The Room database schema (version 1) is committed (`core/storage/schemas/`), so later schema
  changes are visible in review and migrations can be tested (audit L20).
- **Xiaomi over BLE (simulator-tested):** the 9 BLE-only Xiaomi models (Smart Band 8, 8 Active,
  7 Pro, Redmi Smart Band 2 and Pro, Redmi Watch 2 and 2 Lite, Mi Watch Lite, Mi Watch Color Sport)
  can be paired and used with the same features as the SPP models, through a new BLE transport
  (`XiaomiBleChannel`) on all five Gadgetbridge UUID sets, including the clear-text user-ID
  handshake. Tested against a new BLE simulator only (53 tests); not hardware-verified.
- Pairing asks for the numeric user ID on clear-text Xiaomi BLE watches, and accepts either the
  key or the user ID where Gadgetbridge does not say which set a model uses. The user ID is stored
  in the Keystore-backed secret store like the key.
- **Research:** Gadgetbridge 0.83.0 architecture map, device matrix, permission and security
  audit, Xiaomi protocol notes, Amazfit/Huawei/Garmin protocol notes (`docs/research/`).
- **Zepp OS protocol core (`device/zeppos`, no driver yet):** the Huami 2021 chunked transport
  with its encryption, B-163 elliptic-curve key exchange (own implementation, checked against
  OpenSSL), and the authentication messages. Not usable with a watch yet.
- **Zepp OS service codecs (`device/zeppos/services`, no driver yet):** encode and decode for the
  services list, connection (MTU, ping), battery, current time, find watch / find phone,
  notifications and calls, and alarms, as Gadgetbridge sends them. Notification text has NUL
  characters removed and the body is cut at 512 characters without splitting a character.
- **Zepp OS live heart rate, steps and music codecs** (`device/zeppos/services/`), no driver yet.
- **Zepp OS watches are recognised in the scanner:** the 21 models Gadgetbridge supports appear as
  "Detected only" instead of not at all. They cannot be paired yet. *(Superseded the same day:
  they can now be paired, see above.)*
- **Pairing refuses recognised-only models** before touching a device saved at the same address,
  and a driver that fails to create a device no longer leaves the address marked as pairing.
- **Core (JVM):** domain model with capability-based device abstraction and support levels;
  transport interfaces for GATT and RFCOMM; serial operation queue with timeouts and stale-callback
  protection; request correlation; reconnect backoff with jitter; CRC utilities; protobuf
  codec; in-memory protocol log that drops secret and personal payloads.
- **Xiaomi driver:** SPP v1 and v2 framing, CRC-16/ARC, authentication (HKDF-SHA256, HMAC,
  AES-CCM), AES-CTR session encryption, device info, battery, time sync, notifications and
  dismissal, incoming calls, alarms, realtime heart rate and steps, music control, find device,
  find phone. Includes link-loss detection.
- **Simulator:** a simulated Xiaomi watch speaking the device side of the protocol, with fault
  injection (silent, unanswered version, dropped link).
- **Android:** Bluetooth Classic (RFCOMM) and BLE GATT links, scanner (bonded + BLE + Classic),
  bonding, adapter-state flow, Keystore-encrypted secret store, Room database, DataStore
  settings, JSON export/import without keys.
- **App:** five-tab Material 3 interface (Home, Devices, Health, Notifications, Settings),
  device pairing flow with progress and clear errors, device dashboard with alarms editor,
  health charts, per-app notification forwarding, privacy dashboard, protocol log viewer,
  connected-device foreground service, opt-in reconnect after reboot, find-my-phone alert,
  media controls, in-app demo watch.
- **Activity and sleep sync (Xiaomi SPP, simulator-tested):** manual "Sync activity" on the
  device screen fetches the watch's activity files ((8,1)/(8,2) lists, (8,3) per file, activity
  channel, CRC-32, (8,5) ack) and imports per-minute steps and heart rate (daily details v1–4) and
  sleep stages (v2). Each file is stored before it is acknowledged. The Health screen shows sleep
  nights by stage.
- **Simulator:** activity files, bad-CRC and stalled-file faults, and robustness hooks (raw
  commands, raw bytes, failing read stream).
- **Settings:** "Show what's playing on the wearable" (off by default); track and artist are only
  sent when it is on.
- **Tests:** 80 JVM tests (protocol, crypto known-answer vectors, framing, end-to-end, activity
  sync and robustness against the simulator), 33 app tests (notification rules, auth keys,
  DeviceManager, activity rows, sleep nights), 4 Robolectric storage tests (not yet run).
- **CI:** GitHub Actions workflow for JVM tests, Android unit tests, lint, APK builds and an
  INTERNET-permission guard.
- **Docs:** architecture with ADRs, permission audit, security audit, protocol specification,
  device compatibility, testing report, known limitations, release guide.

### Changed
- Xiaomi BLE watches are bonded with Android before the first connection, as Gadgetbridge does.
  Whether a model is bonded is now a model property (`bondBeforeConnect`, ADR-014) instead of
  "Classic only".
- Accessibility: every setting with a switch is one row that toggles as a whole, and screen
  readers announce its label with the state (they read an unnamed "switch" before). Alarm buttons
  name their alarm, and the alarm editor's day chips are read as full day names instead of
  ambiguous letters. Not yet checked with TalkBack on a device.
- Heart-rate charts and the latest reading use a new time index instead of scanning the whole
  table. With a year of data this is roughly 20 to 500 times faster (measured with SQLite on a
  desktop).
- Music volume key: the watch's requested volume is compared with the phone's media volume to
  step up or down, as Gadgetbridge does (was: requested volume ≥ 50 meant up).
- SPP v2 data packets are acknowledged after they are handled, as in Gadgetbridge (was: before).
- Saved devices are connected when the user opens the app, at boot when "Reconnect after restart"
  is on, or when Android restarts the connection service; not on every process start.
- Turning a device's auto-connect off stops a running reconnect loop; a dropped link is then not
  retried.
- Daily step totals take the highest device count per day instead of the sum; demo-watch rows
  count only on days without real data.
- Export pages by primary key; import is streamed into one transaction with value-range checks,
  a format marker that must come first, and size and row caps.
- The region sent during Xiaomi authentication is the upper-cased language code, as in
  Gadgetbridge.
- Data retention is applied daily, not only at start-up. "Delete all data" cannot be cut short by
  leaving the screen.

### Fixed
- The 5 lint warnings from the first lint report: the launcher icon folder no longer has an
  unnecessary `-v26` qualifier; two warnings were checked and suppressed with the evidence in a
  comment (call type on Android 12–13, backup rules before Android 12); the SDK 37 warnings are
  recorded as KNOWN_LIMITATIONS P8.
- A malformed message from the watch, or a failed acknowledgement write, could crash the app
  (audit H1).
- A sleep-stages file with a valid checksum but a corrupt bed or wake-up time created a sleep
  session spanning decades. Nights longer than 24 h between bed and wake-up time are now
  refused (audit L21, found by fuzzing).
- Demo watch heart rate and sleep no longer appear next to a real watch's data on Home and
  Health; they are shown only for periods without real data (KNOWN_LIMITATIONS F10).
- Bluetooth Classic link close in a cancelled coroutine leaked the socket (H2). `core/security`
  referenced a deleted Gradle script, breaking every Android build and the INTERNET guard (H3).
- Pairing could race with the device list (M1). Same-key requests failed instead of waiting (M5).
  Oversized commands were framed with a truncated length (M4). Protobuf length overflow threw the
  wrong exception (M7).
- Keys from failed first pairings were left behind (L2); the auth key copy was not zeroed on
  failure (L3); channel close could race with a send (L4); `disconnect()` ran without the
  structure lock (L6); removed devices were not disposed (L7); Home's "today" never rolled over
  (L12); the find-phone player leaked when it could not be prepared (L13); the dispatcher could
  miss the first frames (L15); a late GATT callback could complete the next operation (L16);
  Keystore key creation was not synchronised (L17).
- See SECURITY_AUDIT.md §5 for the full list and commits.
- Documentation corrections checked against the Gadgetbridge source: GB only considers the
  characteristics of the five Xiaomi services; UUID set 4 has its own base; GB never sends the
  BLE chunks the watch asks for again; the BLE counter restarts at 1 after authentication; Zepp OS
  encryption per service comes only from the services list (the constructor default is ignored).
  Recorded in REVERSE_ENGINEERING_REPORT §5 #14–18. GB does not request an MTU when a Huami
  watch announces one (the call is commented out), #19.
- The first Android CI build failed to compile the app: `core:storage` hid Room and DataStore
  types its public API uses (now `api` dependencies). Lint then failed on one unhandled
  `SecurityException` from updating the connection notification after the notification permission
  is revoked.

### Security
- The "Replace authentication key" field hides the key and uses a password keyboard (L1).
- Seeded fuzz tests for every parser that reads watch data (`ParserFuzzTest`).
- Exports warn that they are plain JSON containing health data and MAC addresses (I5).

### Not yet verified
- Any physical hardware (KNOWN_LIMITATIONS L1). *Superseded: "Android build with AGP (L2)": since
  2026-12-14 CI compiles the app, runs its 47 unit tests and lint, and assembles debug and release
  APKs; the APKs have not been installed on a phone.*
