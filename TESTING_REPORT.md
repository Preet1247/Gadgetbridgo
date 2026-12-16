# Testing report

What has been tested, how, and what has **not** been tested yet. This file is updated whenever a
test run changes the picture. Results are recorded with date and environment, and older entries
are kept in the history at the end.

## 1. Current status (2026-12-15, SpO2 and stress history, Compose UI tests)

| Layer | Status | How |
|---|---|---|
| Protocol, crypto, framing, engine, Xiaomi driver over SPP and BLE, activity sync, Zepp OS protocol core, codecs, driver, activity, stress and SpO2 history against a simulated watch (JVM modules) | ✅ **271 tests, 0 failures** (`cleanTest`, 2026-12-15) | `./gradlew -Pwearbridge.jvmOnly=true jvmTests` (here and in CI) |
| App logic: notification rules, credentials (Xiaomi key or user ID, Zepp OS key), DeviceManager with simulated watch, registry, activity rows, sleep nights, SpO2 and stress texts | ✅ **48 tests, 0 failures** here; in CI 44 of them before the SpO2 and stress work (run for `e319090`: 60 Android unit tests = app 44 + UI 10 + storage 6) | JVM harness (see §3). In CI, `./gradlew :app:testDebugUnitTest` |
| Android modules compile | ✅ **Compiled by AGP 9 in CI** (GitHub Actions, run 49377986446, commit `5592aad`) | `./gradlew :app:assembleDebug :app:assembleRelease`. The type-check harness (§3) is still used before pushing; it cannot see `api`/`implementation` visibility, which is what the first CI build caught. *Superseded: "Type-checked only".* |
| Room code generation, Robolectric storage tests (5) | ✅ **Pass in CI** (KSP validates every query; `StorageTest` 5/5 within the 47 Android unit tests) | Schema JSON (version 1) committed from the CI log; CI regenerates it and fails on a difference (matched in run 49382252005). *Superseded: "Schema JSON not committed yet: CI now prints it (L20)." and "Not run".* |
| APK assembly, R8, resource merge, lint | ✅ **Pass in CI**: debug and release APKs assembled; lint 0 errors and 5 warnings (run 49380661739; three fixed or suppressed with evidence, two kept, see SECURITY_AUDIT §6); the APK permission check finds no `INTERNET` | Not installed on a phone yet. *Superseded: "Not run".* |
| UI tests | ⚠️ **10 Compose UI tests, pass in CI** (Robolectric, `DeviceDialogsUiTest`, since `e319090`) | Pairing dialog states and troubleshooting, key and user-ID dialogs (masked until shown), activity sync line and summary text, dark theme. Locally only compiled (§3). Navigation, permission denial and the Home, Health and Settings screens have none (KNOWN_LIMITATIONS P7). *Superseded: "❌ None yet".* |
| Whole app on Android (emulator) | ✅ **Passes in CI** since run 49647212857 (`DemoWatchFlowTest`, Android 14 `aosp_atd` x86_64 emulator, job "Emulator test") | The demo watch is added, paired through the real Xiaomi driver, connected (battery 77 %, firmware read), its activity synced (2 of 2 files, 120 minutes, 1 sleep session, 120 SpO2/stress readings), then Health (all cards), Home, Notifications, Settings, Privacy dashboard, Protocol console and About are opened, and the watch is still connected afterwards. No Bluetooth hardware involved. |
| Physical hardware | ❌ **None** | No wearable is available to the team. Nothing is hardware-verified. |
| Battery, memory, startup performance | ❌ Not measured | Needs a device |

## 2. Automated test inventory

### core/model — `ModelTest` (3)
* alarm repeat mask maps Monday to bit 0
* permission policy is minimal per API level (no phone/contacts permissions, `INTERNET` listed as not requested)
* battery level is validated

### core/protocol (17)
* `BytesTest` (3): CRC check values match the CRC catalogue; reader and writer agree on endianness; hex parsing tolerates separators
* `EngineTest` (7): operations never overlap and run in FIFO order; a lost callback times out instead of stalling the queue; retryable failures are retried then surfaced; pending requests correlate responses registered before sending; requests with the same key are serialised instead of failing (audit M5); `failAll` releases waiters on disconnect; reconnect backoff grows, caps and stays within jitter bounds
* `LogBufferTest` (4): secret and personal payloads never reach the buffer; without debug mode only lifecycle and errors are kept, without payloads; ring buffer keeps the newest events; MAC addresses are masked
* `ProtoTest` (3): encodes canonical protobuf examples; round trips nested messages and repeated fields; rejects truncated input and a length varint near `Long.MAX_VALUE` (audit M7)

### device/xiaomi (139)
* `CryptoKnownAnswerTest` (6): session keys match an independently computed HKDF-SHA256 vector; handshake HMACs match; AES-CCM matches the Python `cryptography` library; a tampered CCM tag is rejected unless verification is disabled (needed for one model); AES-CTR with key-as-IV matches; auth-key parsing is strict. Vectors: `docs/research/vectors/gen.py`.
* `FramingTest` (7): SPP v1 version request matches the documented layout; v1 round trip; v2 checksum is CRC-16/ARC and matches a Python port of Gadgetbridge's code; corrupt v2 packets are skipped without losing alignment; Gadgetbridge's session-config bytes are reproduced exactly; the deframer reassembles arbitrary splits and skips garbage; session-config decoding tolerates the known quirky payload.
* `XiaomiEndToEndTest` (12), real driver against `SimulatedXiaomiWatch`: SPP v2 connect/auth/info; SPP v1 including fallback when the version request is unanswered; a dropped link becomes "link lost" and reconnect works; a wrong key fails with a clear auth error and leaks no secret into the log; a missing key is reported before any connection; an unresponsive device times out instead of hanging; alarms are created, edited, listed and deleted; notifications and calls reach the watch; watch-initiated events (find phone, music keys including the requested volume, dismiss, find-phone stop) are surfaced; feature commands reach the watch and battery updates are pushed; detection-only models refuse to connect; discovery matches Gadgetbridge's name patterns.
* `XiaomiRobustnessTest` (5), audit H1 and M4, over SPP v1 and v2: a truncated nested message and an overflowing length are dropped and the connection keeps working; 400 random command payloads per version never break the device (no unexpected-failure log, still Ready, battery push still applied); garbage between frames is skipped; a failing read stream becomes "link lost", not a crash; a command too large for one frame is refused and the session stays usable.
* `XiaomiActivitySyncTest` (10), real driver against the simulator's activity files: daily details and sleep stages sync over SPP v1 and v2; a sleep-details file with heart-rate and SpO2 blocks and garbage between packets syncs over both protocol versions; a file with a bad CRC is not acknowledged and the others still sync; a watch that stops mid-file times out that file only; a link drop during sync fails cleanly and the device can reconnect and sync; files without a parser are acknowledged as GB does; with `keepUnimportedFiles`, a workout and an intact but unparseable daily file stay unacknowledged, are listed again at the next sync, and are acknowledged once the option is off; a file the caller fails to store is not acknowledged; concurrent syncs run one after the other; sync needs a ready device.
* `SleepDetailsParserTest` (12), hand-built files: version 2 with heart-rate and SpO2 blocks, a data-less packet with a non-zero length, summary, RR and two stage packets with garbage between them; version 4's shifted block bits and quality byte (including SpO2 on bit 3, which version 3 uses for snore); version 1 blocks without a first-sample time; version 3's snore block; a negative block count; a cut-short stage packet or summary drops all stages as GB does; a packet header needs 17 bytes; versions above 4 unsupported, truncated header and missing block are format errors; impossible time ranges; stages at impossible times or far outside the night; overlapping, duplicate, zero-length and over-long entries; the stage mapping. Five deliberate breakages of the parser were each caught.
* `ActivityFileTransferTest` (7): standard CRC-32; container length and trailing CRC; chunk header (total, then number, little-endian); parts joined in arrival order; part 1 restarts a file and stray parts are appended as GB does; out-of-order parts complete early and are caught by the CRC; an absurd declared size is rejected.
* `ParserFuzzTest` (11), seeded random input (seed 20261214, about 40,000 inputs, under a second): both deframers never throw on random streams biased towards preambles; valid v1 and v2 frames with random headers, split at random with garbage between them, arrive complete and in order; a v2 frame with a wrong checksum is dropped and the next kept; v2 session-config and data payload decoders, protobuf and command decoding, and every message parser fail only with `ProtocolFormatException` or a null result; activity chunks, the assembler (stays within 4 MiB) and the container check never throw; activity parsers fed CRC-valid random files fail only with `ProtocolFormatException`, and what they import has heart rate within 10–250, non-negative steps and nights shorter than 3 days; file-id lists never throw. It found audit L21 (a night of 82 years from a corrupt header). A structured sleep-details fuzz (4,000 files built from random headers, blocks, packets and garbage) checks that nights stay under 3 days and spans never overlap.
* `ActivityParsersTest` (8): daily details v2 (present groups, validity bits, extra entry); v3 and v4 (SpO2 and stress read since 2026-12-15, then past light and body momentum); SpO2 and stress readings keep 1 to 100 only (0 and 255 dropped); truncated records, empty headers and unknown versions rejected; groups beyond the header; sleep stages v2 summary and records; files without data, other versions and the stage mapping; a night longer than 24 h between bed and wake-up time is refused (L21); only daily details and sleep stages are parsed.
* `XiaomiBleEndToEndTest` (19), real driver against `SimulatedXiaomiBleWatch`: connect and authenticate on every one of GB's five UUID sets; the first write on the encrypted set is the plain auth step 1; the clear-text handshake sends the user id chunked; every BLE-only model connects and exposes exactly its capabilities; name patterns; features and watch-initiated events; activity history over the activity characteristic; link drops during sync and after ready (reconnect works); wrong key and wrong user id fail with "auth failed" and are never logged; missing or unsuitable credentials; an unresponsive watch times out; no known service means unsupported; CCM tags skipped only for the Redmi Smart Band Pro; write type from the characteristic properties; indications when notifications are not offered; session keys and payloads stay out of displayable logs.
* `XiaomiBleTransportTest` (15): chunking both ways at small and large MTU; the counter in front of encrypted chunked messages; the encrypted set cannot authenticate at MTU 23 (KNOWN_LIMITATIONS BLE-2); a failed MTU exchange falls back to 20-byte writes; NACKs (session stays usable; a NACKed clock update does not fail the connection; a NACKed handshake fails cleanly); a lost ack times out and the next message goes through; requested chunks are resent; missing chunks are requested after 5 s; an undecodable chunk is requested again; a restart after an MTU change; a link drop mid-transfer; a command in hundreds of chunks; start and end acks.
* `XiaomiBleRobustnessTest` (6): random notifications on every characteristic, hand-made malformed packets, an oversized chunked message (bounded memory), garbage commands inside valid packets, a failing notification stream (reported as link loss), notifications from an unrelated characteristic.
* `ble/XiaomiBlePacketTest` (8) and `ble/XiaomiBleUuidsTest` (5): packet layouts from GB's code, the integer chunk count (GB's float version is wrong above 16 MiB), and UUID-set selection in GB's order, including a decoy service and the optional upload characteristic.
* `XiaomiActivityFileIdTest` (8): GB's decode and encode vectors (the encode vector only matches through bit-field truncation, see REVERSE_ENGINEERING_REPORT §5 #11); list decode/encode; all-zero id invalid; lists not a multiple of 7 bytes rejected; negative time zones and every flag bit round-trip; fetch order is GB's priority order; log description carries no timestamp.


### device/zeppos (112)
Vectors: `device/zeppos/src/test/resources/zeppos_vectors.txt`, generated by `docs/research/vectors/zeppos_gen.py` from OpenSSL 3.0 (`sect163r2`) and Python (AES-ECB, CRC-32). Reproducible: the script derives its test keys from fixed labels.
* `B163Test` (7): public keys and shared secrets equal OpenSSL's for 4 key pairs; the device key from GB's test routine is a valid point and its shared secret matches OpenSSL; invalid peer keys are refused (off the curve, 163 bits or more, all zero, the order-2 point (0, √b), wrong size); generated key pairs agree; private keys outside 1..n-1 are refused; inversion and the base point; key pairs hide and can wipe the private key.
* `Chunked2021Test` (10): plain and encrypted chunks equal the vectors and the sequence advances; the vectors decode back with the right acknowledgements; a single chunk carries flags 0x07; 300 round trips over sizes, MTUs 23–517 and handles, plain and encrypted, with the sequence wrapping; a lost last chunk does not block the next message; a lost middle chunk drops the message; length mismatches, oversize declarations, encryption before the session and non-chunks are dropped without ack; a damaged trailer is reported but delivered; 20,000 random chunks never throw.
* `ZeppOsAuthTest` (3): the whole exchange (public-key command, watch reply, session key, first sequence, proof) equals the vectors; reply parsing; auth keys must be exactly 32 hex digits.
* `ZeppOsModelsTest` (4): 21 models, all simulator-tested BLE models needing a key and a bond, with the same capability set, which includes activity and sleep history but no workout, weather or settings capability; unique ids; names match exactly or with a 4-character upper-case suffix after a space or hyphen, and nothing else; creating a device opens no link and asks for no key. *Until 2026-12-14: all detection-only, and the driver refused to create devices.*
* `ZeppOsMusicTest` (5): the full state message (flags, playing, position and duration in seconds, artist/album/track order); empty and unknown fields left out; 80-character truncation, NUL removal and 16-bit caps; the volume message clamped to 0-100; screen opened/closed and the six buttons from the watch; 10,000 random inputs.
* `ZeppOsRealtimeTest` (4): live heart rate start/continue/stop, acknowledgement and fell-asleep/woke-up events; only the 2-byte `00 | bpm` measurement is accepted, as in GB; steps request, live on/off, reply and update records (u16 LE at record byte 1, lengths exactly 15 and 14), acknowledgement; 20,000 random inputs throw only `ProtocolFormatException`.
* `ZeppOsServicesTest` (12): service codecs against bytes assembled by hand from the cited GB code. Services list (unknown flags kept as unknown, short lists refused); connection MTU (+3) and ping; battery level and state, refusing short replies and levels outside 0-100; find watch and find phone in both directions; alarm set, delete and list, refusing impossible slots, times and repeat values; notification show for capability versions 0, 4 and 5, unsigned ids, NUL removed, the 512-character body limit without splitting a surrogate pair; remove and call messages; capabilities, dismiss, mute and reject from the watch; the 11-byte time value with Sunday = 0 and negative, half-hour and DST offsets; 20,000 random inputs to every parser throw only `ProtocolFormatException`.
* `ZeppOsEndToEndTest` (28), `ZeppOsDevice` against `SimulatedZeppOsWatch` (testing/simulator), which fails the test through `violations` whenever the phone does something GB would not: connection order (key exchange, proof, time, device information, MTU, battery, services list, notification capabilities); capabilities shrink to the listed endpoints and present characteristics; per-endpoint encryption exactly as listed, flag 2 treated as clear, nothing encrypted before the list; wrong key, key mismatch, missing key, detection-only model, silent auth, missing services list; chunk size within announced and link MTU (four cases); notifications, removal and calls byte-equal to the codecs with the reported capabilities; dismissal from the watch; alarms in free slots, edit, delete, slot reuse, all slots used; live heart rate with a continue every second, live steps, 0 bpm dropped, stop; find watch and find phone with the ack; music state, volume and buttons; time on 0x2A2B of GB's services, not the 0x1805 decoy; ping; malformed chunks and messages dropped without losing the connection; link loss then a fresh session; features refuse after disconnect; the key never logged and auth traffic `SECRET`. Three deliberate breakages of the driver (no encryption, keep-alive every 10 s, announced MTU ignored) each made tests fail.
* `ZeppOsFetchTest` (10), activity fetch codec against bytes worked out by hand from GB's layouts: the start command in local time with the offset in quarter hours (UTC+2, UTC-5 as a signed byte, UTC+5:30), seconds written as 0; fetch and acknowledgement commands (`03 01` drop, `03 09` keep); start answers of 15 bytes or 16 ending in 0, other lengths and impossible dates refused; a refused start; end of data with and without CRC; unknown answers refused; 8-byte minutes; heart rate kept only in 10-250; runs of sleeping minutes (kind 120) become sessions without stages, split by a gap.
* `ZeppOsActivitySyncTest` (16), `ZeppOsDevice` against `SimulatedZeppOsWatch` holding activity minutes: the first sync reaches back 100 days in rounds (1440 + 1440 + 120 minutes, then an empty answer acknowledged with keep) and acknowledges each with drop; the next sync starts at the stored cursor; at most six rounds per sync, the next sync carries on; a round that reaches the present is the last; sleep runs and heart-rate filtering end to end; a storage failure keeps the round on the watch and leaves the cursor; a refused start or end fails without acknowledgement; a silent watch fails the sync with a timeout (start and data); rounds with a bad packet counter or a size that is not whole minutes are failed and kept; data announced but not sent is failed and kept; the CRC is logged (matches, does not match, absent) and never enforced; the Mi Band 7's 16-byte start answer; an empty watch; fetch traffic logged as personal with no payload for data packets; two syncs at once run one after the other; a disconnected watch fails. Twelve deliberate breakages were tried and all were caught, one only after the bad-counter case was given 240-byte packets (see History).
* `ZeppOsHistoryParserTest` (7), stress and SpO2 data built by hand from GB's layouts: type codes and order; automatic stress one byte per minute, `FF` none, cursor on the last byte's minute; manual stress 5-byte records, the last record sets the cursor, other sizes fail; SpO2 version byte and 65-byte records with the automatic flag in bit 7; another version or size fails, no records keeps the start; activity still whole minutes only; out-of-scale measurements cannot be built.
* `ZeppOsHealthHistorySyncTest` (6), `ZeppOsDevice` against `SimulatedZeppOsWatch` with stress and SpO2 records: stress and SpO2 follow activity in GB's order, each with its own cursor; a wrong CRC keeps stress and SpO2 on the watch (`03 09`) but is only logged for activity; SpO2 data of another version is kept; a refused type does not stop the others; a watch that stops answering during SpO2 fails the sync but keeps what was already stored; without the fetch characteristics there is no SpO2 or stress capability. Eight deliberate breakages of the parsers and fetcher were tried; seven were caught, and the eighth (removing the `FF` check) is equivalent because the range check drops 255 anyway.
### app (48)
* `NotificationRulesTest` (8): forwarding off means nothing is forwarded; per-app allow and default rules; own, ongoing, group-summary, local-only and empty notifications are ignored; incoming calls need call alerts, not message forwarding; ongoing and outgoing calls are not treated as ringing (`EXTRA_CALL_TYPE`, and the full-screen-intent fallback before Android 12); category mapping; stable, non-negative wear ids.
* `AuthKeysTest` (9): 32-hex-digit keys with optional `0x` prefix; Classic and encrypted-set BLE models ask for the key; clear-text BLE models ask for a numeric user ID stored as ASCII digits (non-ASCII digits and over-long input refused); models with an unknown UUID set accept either, and 32 decimal digits are stored as both; every Xiaomi spec clears both secret names; credential values never print their bytes; models without a key requirement; the demo key is the documented public value. Zepp OS models ask for the 16-byte key, stored under `zeppos_auth_key` only; short, long and empty entries are refused, never padded.
* `DeviceManagerTest` (20), with an in-memory `DeviceStore` and the simulated watch: pairing stores the device only after it authenticated; pairing keeps the paired connection and opens no second one; a wrong key fails with `AuthFailed` and stores nothing; a dropped link is reconnected with backoff (`WaitingToReconnect(1)`, then Ready); no reconnect while auto-reconnect is off; waits for Bluetooth to be on before reconnecting (`BluetoothOff` is shown meanwhile); realtime heart rate and steps are persisted; disconnect stops the loop and forget removes the device; activity sync stores every file before acknowledging it and records the sync time; the keep-unreadable-files setting reaches the driver (the workout is not acknowledged) and the sync status counts the kept file; a storage failure fails the sync and leaves the file on the watch; a started sync runs once at a time and publishes its progress; sync on a disconnected device stores nothing; the demo watch history is readable by the driver; saved devices are connected only once `connectSaved()` is called (audit M3); `connectSaved()` does not reconnect a device the user disconnected; turning auto-connect off stops the retries (audit L5); with auto-connect off a connected device stays connected but is not reconnected; a recognised-only (Zepp OS) model is refused and the saved device at that address is left alone; a driver that cannot create the device fails pairing, stores nothing and leaves the address free for the next pairing.
* `RegistryTest` (2): with the registry as the app builds it, every Zepp OS name (with and without a suffix) reaches the Zepp OS driver and no Xiaomi name does.
* `ActivityRowsTest` (4): step days follow the local calendar; heart-rate rows only for minutes with a reading; measurement rows keep kind, value and the automatic flag; sleep without stages is kept as one unknown span.
* `MeasurementTextsTest` (3): stress bands at their boundaries (39/40, 59/60, 79/80); SpO2 and stress subtitles (count, latest, range or average); empty lists explain where readings come from.
* `DeviceDialogsUiTest` (10, Robolectric, CI only): see §1.
* `SleepNightsTest` (2): spans are grouped into nights per device, newest first; an unknown stage name counts as unknown.

### core/storage — `StorageTest` (7), `MigrationTest` (2), `DeviceStateStoreTest` (1); Robolectric, run in CI only (compiled locally since 2026-12-15)
* daily steps keep the highest value per day, and the daily total takes the highest device (not the sum) and ignores demo rows on days with real data; heart-rate and sleep queries hide demo rows where a real device has data in the period, and show them otherwise; forgetting a device removes its data; export then import restores everything (1,200 measurements across export pages since 2026-12-15); pruning applies retention (measurements included); measurements are stored by kind, demo rows hidden where real data exists, and forgotten with the device; import rejects an unknown kind, a value outside the kind's range and a non-boolean `auto`.
* `MigrationTest`: a version 1 database built from the committed `1.json` migrates to version 2 with its rows intact and a working `measurements` table; without the migration Room refuses to open it (no silent data loss).
* `DeviceStateStoreTest`: values are kept per device and read back by a new instance; forgetting a device removes only its values, also when its address is a prefix of another's; "Delete all data" removes all.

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
   runtime. Since 2026-12-15 the project also compiles the Compose UI tests (against the Robolectric
   4.16 jars) and the `core/storage` tests (against a stub `ApplicationProvider`, a `Migration` and
   a `SupportSQLiteDatabase` stub). Neither runs locally: Compose UI tests need `androidx.collection`
   at runtime and the storage tests need Room's generated code, both from Google Maven.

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
* activity files (`SimulatedXiaomiActivity`): the (8,1)/(8,2) id lists, (8,3) requests answered
  with daily-details and sleep-stages files in `total | part | bytes` chunks on the activity
  channel, and (8,5) acks that delete the file;
* fault injection: `silent` (never answers), `answersVersion = false`, `dropConnection()`, bad
  CRC and stalled activity files, and the robustness hooks `sendRawCommand()` (any bytes as an
  encrypted command), `sendRawBytes()` (unframed bytes) and `failIncoming()` (the read stream
  fails).

`testing/simulator/SimulatedXiaomiBleWatch` (2026-12-14) plays the same services over a `GattLink`
on any of GB's five UUID sets. The services and handshakes moved into `SimulatedXiaomiWatchBase`,
shared with the SPP simulator. It mirrors GB's phone-side packet layer (chunking, acks, NACKs,
missing-chunk requests, the encrypted index) and adds fault hooks: lost acks, NACKs, dropped or
truncated chunks, an MTU restart, corrupt CCM tags, a failing MTU exchange, a failing notification
stream and raw notifications. How a real watch chunks its own messages is not in GB's code, so the
simulator's choice (GB's phone rule) is INFERRED, and the GATT database is a test fixture.

The simulator was written from the same protocol notes as the driver. **It can therefore share
the driver's misunderstandings.** It proves that the code is internally consistent and robust,
not that a real band behaves this way. Known-answer vectors (§2) anchor the crypto and framing to
independent implementations.

`testing/simulator/SimulatedZeppOsWatch` (since 2026-12-14) is a `GattLink` whose far end is a Zepp
OS watch: GB's registered services plus a 0x1805 decoy, the chunked transport in both directions
with acknowledgements, the B-163 authentication (a different key fails), the services list with
configurable endpoints and encryption flags, the MTU announcement, battery, notification
capabilities (version 5), alarms in 10 slots, find watch and find phone, live heart rate on 0x2A37
and live steps, and ping. It reuses WearBridge's transport and auth codecs, which are checked
against independent vectors separately, so it does not re-verify the framing; what it checks is
the phone's behaviour, recorded in `violations`: message order, encryption per endpoint, write
sizes and types, messages before authentication or to unlisted endpoints. Which endpoints it
encrypts, where 0x2A2B sits and the status bytes of its acknowledgements are test choices, not
recordings (KNOWN_LIMITATIONS ZEPP-3, ZEPP-4).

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
14. **Activity sync:** wear the band for a day and a night, then "Sync activity". Compare the
    step total, a few heart-rate minutes and the sleep stages with the band's own screens. Run
    the sync again: nothing is duplicated. Note which file types are listed as unsupported.
15. **Volume key:** with the phone at about 80 % and about 20 % media volume, press volume down
    and up on the band; each press moves the phone's volume one step the right way.

## History

| Date | Change |
|---|---|
| 2026-12-14 | JVM suite 44/44 passing. App unit tests 19/19 passing in the JVM harness. Android modules type-check. No AGP build, no hardware. |
| 2026-12-14 | After the first audit fixes and the activity and sleep sync (`27bf153`): JVM suite 75/75, app tests 30/30 in the JVM harness; type-check clean. |
| 2026-12-14 | After the second audit fix batch (`3275075`: H1, M3, M4, M6, L1, L3–L7, L11, L15, L19, SPPv2 ack after handling): JVM suite 80/80 (new `XiaomiRobustnessTest`), app tests 33/33 (four new DeviceManager tests, one replaced); type-check clean. New SQL checked with SQLite only. Still no AGP build, no hardware. |
| 2026-12-14 | Parser fuzz tests (`ParserFuzzTest`, 10 tests): JVM suite 90/90. The fuzzer found one real bug, a sleep session spanning decades from a corrupt sleep-stages header (audit L21), fixed with a 24 h bed-to-wake limit and a regression test. App tests not affected (33/33 at the previous run). |
| 2026-12-14 | Demo filtering for heart rate and sleep (F10) and a time index on `heart_rate`. SQL checked with SQLite 3.53: the new `StorageTest` scenario passes; with a year of per-minute samples (about 578,000 rows) a day's heart rate takes 0.6 ms instead of 13 ms and the latest reading under 0.1 ms instead of 53 ms (desktop, in memory). App tests 33/33, type-check clean. Room's own query check and the Robolectric test run only in CI. |
| 2026-12-14 | Zepp OS protocol core (`device/zeppos`, 20 tests): B-163 ECDH checked against OpenSSL, including the device key in GB's sources; chunked transport and authentication checked against Python vectors built from the documented layout. JVM suite 110/110. No device, no driver. |
| 2026-12-14 | Zepp OS service codecs (12 tests, hand-assembled bytes from GB's code, plus 20,000 random inputs per parser). All passed on the first run. JVM suite 122/122 for the committed code. No device, no driver. |
| 2026-12-14 | Zepp OS watches recognised in the scanner (detection only): `ZeppOsModelsTest` (4), JVM suite 126/126 for the committed code; app tests 37/37 (2 new in `DeviceManagerTest`, new `RegistryTest`), type-check of the app with the new module clean. |
| 2026-12-14 | Zepp OS live heart rate and steps codecs (`ZeppOsRealtimeTest`, 4 tests). JVM suite 130/130 for the committed code. |
| 2026-12-14 | Zepp OS music codec (`ZeppOsMusicTest`, 5 tests). JVM suite 135/135 for the committed code. |
| 2026-12-14 | Xiaomi BLE transport (`XiaomiBleChannel`, worker-written, reviewed by the lead): 53 new tests (`XiaomiBleEndToEndTest` 19, `XiaomiBleTransportTest` 15, `XiaomiBleRobustnessTest` 6, `XiaomiBlePacketTest` 8, `XiaomiBleUuidsTest` 5) against a new `SimulatedXiaomiBleWatch`. JVM suite 188/188 (forced re-run with `cleanTest`). App: credential entry for the user ID and bonding of BLE models, `AuthKeysTest` 3 → 8; app tests 42/42, type-check clean. Not exercised: `AndroidGattLink` with this channel, real MTU and bonding behaviour, any hardware. |
| 2026-12-14 | First Android CI builds. Run 49375808386: app compile failed (40 errors, `core:storage` hid Room and DataStore types; fixed by `api` dependencies). Run 49376684911: 47/47 Android unit tests (incl. Robolectric `StorageTest` 5/5), APKs assembled, lint 1 error (`MissingPermission` on a notification update; fixed). Run 49377986446 (`5592aad`): all green, JVM job and Android job, APK has no `INTERNET`. |
| 2026-12-14 | Zepp OS driver (`ZeppOsDevice`, `ZeppOsChannel`) and `SimulatedZeppOsWatch`: `ZeppOsEndToEndTest` 28 tests, all passed on the first run, so three deliberate breakages were tried and each was caught. JVM suite 216/216; app harness 43/43 (new Zepp OS key test; two app tests rewritten because Zepp OS models are no longer detection-only). No device. |
| 2026-12-14 | CI run 49380661739 (`bce1c8f`, Zepp OS driver): all green; 48 Android unit tests; lint 0 errors, 5 warnings (handled, see SECURITY_AUDIT §6); Room schema v1 printed and committed. Then the keep-unreadable-activity-files setting: `XiaomiActivitySyncTest` +1, `DeviceManagerTest` +1. JVM suite 217/217 (`cleanTest`); app harness 44/44. |
| 2026-12-14 | CI run 49382252005 (`2fda742`): all green; lint 0 errors, 2 warnings (SDK 37, P8); the regenerated Room schema matches the committed file, so the check now fails on a difference. |
| 2026-12-14 | CI run 49383268070 (`bdf3d50`): green with every action fetched by its pinned SHA and the strict Room schema check. Xiaomi sleep-details parser: `SleepDetailsParserTest` 12, sync +1, fuzz +1; all passed on the first run, so five breakages were tried (v4 bit shift, quality byte, stage mapping, dropping stages of a cut-short file, data-less packet types); the bit shift was missed at first (the packet scan resynchronised after the misread block), so a version-4 SpO2 case was added; then all five were caught. JVM suite 231/231. |
| 2026-12-15 | Zepp OS activity history (`ZeppOsFetch`, `ZeppOsActivityFetcher`, simulator fetch): `ZeppOsFetchTest` 10 and `ZeppOsActivitySyncTest` 16. One test expectation was wrong on the first run (the second sync's cursor; the watch held 100 minutes, not 120) and was corrected. Twelve breakages were tried (acknowledgement bytes swapped, cursor without the last minute, counter check removed, offset read unsigned, notifications left on, seven rounds, no keep after a storage failure, cursor never stored, heart-rate range widened, wrong sleep kind, any 16-byte start answer, empty answer acknowledged with drop): eleven were caught at once; the counter check was masked by the size check with 243-byte packets, so its test now uses 240-byte packets (30 whole minutes) and catches it. JVM suite 257/257. `DeviceStateStore` moved to `core/model`; `DataStoreDeviceStateStore` with a Robolectric test (CI only). App harness 44/44, after adding `longPreferencesKey`, `asMap` and `minusAssign` to its DataStore stub (published API). No device. |
| 2026-12-15 | CI run 49544329258 (`bc8c7f5`, re-run after a runner failure): all green; `DeviceStateStoreTest` 1/1 in CI; Room schema unchanged. |
| 2026-12-15 | Compose UI tests (`DeviceDialogsUiTest`, Robolectric with `ui-test-junit4`). First CI run 8/10: the troubleshooting button was off-screen because the pairing dialog did not scroll (a real bug, fixed with `verticalScroll`), and two assertions were wrong. Password semantics follow the keyboard type, not visibility, and in androidx Compose 1.9 `hasText` also matches the unmasked `InputText`. Fixed by matching the masked `EditableText`. Run for `e319090`: 10/10, 60 Android unit tests, lint and Room schema green. |
| 2026-12-15 | SpO2 and stress history (`d44f772`): `ZeppOsHistoryParserTest` 7, `ZeppOsHealthHistorySyncTest` 6, `ActivityParsersTest` +1, `MeasurementTextsTest` 3, `ActivityRowsTest` +1, `StorageTest` +2, `MigrationTest` 2. Four existing expectations changed because of the new types (progress totals, log labels, the v3 fixture now reading SpO2 and stress, and the Xiaomi fetcher dropping measurements, which was a real bug caught by `XiaomiActivitySyncTest`). JVM suite 271/271 (`cleanTest`); app harness 48/48; storage tests compiled. Mutation run: 8 breakages, 7 caught, 1 equivalent. CI: see the next row. |
| 2026-12-15 | CI for the SpO2 and stress work green (run 49551755843: schema 2 committed from the CI log, `MigrationTest` and `StorageTest` pass, Robolectric offline). First emulator test of the whole app (`DemoWatchFlowTest`). Six CI runs to get it working: the emulator hung without diagnostics (waits now time out), the AVD was created outside the emulator's search path, then the test itself was wrong twice (it looked for a button that is not on the empty Devices screen, and for the tab bar on a detail page). The app itself showed no fault; the only product change was "1 sleep session" instead of "1 sleep sessions". Run 49647212857: all three jobs green. |
| 2026-12-16 | Opt-in automatic activity sync (ADR-018): `DeviceManagerTest` +3 (off by default, first sync after connecting and the 4 h interval, switching off and a manual sync resetting the interval). App harness 51/51. No device. |
