# Security audit

The threat model, the security controls WearBridge implements, the independent audit findings
and their resolution. Gadgetbridge's own security analysis, used as input, is in
[docs/research/GB_PERMISSIONS_SECURITY.md](docs/research/GB_PERMISSIONS_SECURITY.md).

## 1. Assets

| Asset | Where | Sensitivity |
|---|---|---|
| Device pairing keys (Xiaomi 16-byte auth key; Zepp OS 16-byte auth key `zeppos_auth_key`, since 2026-12-14) | `KeystoreSecretStore` | **Secret**: anyone holding the key can impersonate the phone to the wearable. The Zepp OS key, the B-163 private key, the shared secret and the session key are zeroed after use; the authentication endpoint is logged as `SECRET` (tested in `ZeppOsEndToEndTest`) |
| Xiaomi user ID for clear-text BLE watches (ASCII digits, since 2026-12-14) | `KeystoreSecretStore` (`xiaomi_user_id`) | **Secret**: it authenticates the phone to those watches (X7). Never logged (the handshake is logged as `SECRET`), exported or shown after entry; `CredentialValue.toString()` is redacted |
| Session keys, nonces | Memory only, inside `XiaomiSppChannel` | Secret, short-lived |
| Health data (heart rate, steps, sleep; SpO2 and stress readings since 2026-12-15, table `measurements`) | Room database, exports | Personal / special category. SpO2 and stress values are never logged: the fetchers log counts and CRC results only, and raw data packets are `PERSONAL` |
| Notification content | Transient, in memory while forwarding | Personal |
| Device identifiers (MAC, serial) | Room, UI | Personal-ish |
| Sync cursors (since 2026-12-15; Zepp OS: time up to which history was fetched) | DataStore `device_state`, keys `<address>/<key>` | Low: says when data was last synced, no health values. Not exported (the app has backups off); removed when the device is forgotten and by "Delete all data". Fetch traffic is logged as `PERSONAL`, data packets by size only (tested in `ZeppOsActivitySyncTest`) |

## 2. Threat model

| Threat | Mitigation |
|---|---|
| Network exfiltration (by a malicious or compromised library, or a future bug) | No `INTERNET` permission. The OS blocks sockets, and CI fails if the permission is ever merged into the APK. |
| Another app on the phone sending commands or reading data | Only three components are exported, each required by Android. The notification listener is protected by `BIND_NOTIFICATION_LISTENER_SERVICE`. The boot receiver is disabled unless the user opts in and only reacts to `BOOT_COMPLETED`. Runtime receivers for time changes and the adapter state are registered `RECEIVER_NOT_EXPORTED`. The Classic-discovery and bond-state receivers are registered exported only for their `BluetoothDevice.ACTION_FOUND` / `ACTION_BOND_STATE_CHANGED` filters. These are protected broadcasts that only the system Bluetooth stack can send, so other apps cannot spoof them. No content providers. |
| Backups leaking data | `allowBackup=false`; `data_extraction_rules` exclude everything from cloud backup and exclude the secrets file from device-to-device transfer. |
| Key disclosure through logs, crash reports, exports or UI | Keys are stored only in the secret store, never exported, and never shown after entry. `toString()` is redacted. The protocol log drops non-public payloads. No crash reporter exists. |
| Physical access to an unlocked phone with root | Out of scope. The Keystore protects keys at rest, but an attacker with root on an unlocked phone can use the app's identity. |
| Over-the-air attacker near the user | Depends on the device protocol (see §4). WearBridge uses Bluetooth Classic secure RFCOMM (bonded) and the device's application-level encryption. |
| Malicious import file | Import validates the format and version marker. Rows are inserted with typed parsing. See the audit findings for resource bounds. |
| Malicious or malfunctioning wearable sending crafted packets | Bounded deframers, CRC checks, protobuf parser that rejects truncated and overflowing input, timeouts on every request. Each packet and command is handled in isolation: a malformed one is dropped and logged without content, never crashing the app (H1, fuzzed in `XiaomiRobustnessTest` and `ParserFuzzTest`). |

## 3. Implemented controls

* **Secret storage:** AES-256-GCM with a non-exportable Android Keystore key
  (`wearbridge_device_secrets_v1`). A fresh random IV for every write. Stored as
  `Base64(ivLen ‖ iv ‖ ciphertext‖tag)` in a separate `wearbridge_secrets` preferences file. A
  failed decryption (for example after a Keystore reset) means "no key", so the user is asked
  again; it does not crash.
* **Key handling in the driver:** the driver fetches the key through `SecretProvider` on each
  connect, uses copies, and never logs it. Session keys come from HKDF-SHA256 per connection.
* **Log hygiene:** `ProtocolLogBuffer` keeps payloads only for `Sensitivity.PUBLIC` events, masks
  MAC addresses, keeps text only as a length, lives in memory only, and holds at most 2,000 events.
  Unit-tested (`LogBufferTest`, and the XiaomiEndToEndTest "wrong key … leaks no secret").
* **No dynamic code, WebView or reflection-based plugins.**
* **Minimal dependencies:** Kotlin stdlib, coroutines, AndroidX (core, activity, lifecycle,
  Compose, Room, DataStore). No networking, analytics or ads libraries.
* **R8 without obfuscation:** reproducible, auditable release builds.

## 4. Protocol-level observations (device protocol, not WearBridge code)

These are properties of the Xiaomi and Zepp OS protocols as Gadgetbridge implements them.
WearBridge must speak the protocol the device expects, so it cannot fix them. They are recorded so that users and
reviewers understand the residual risk.

| # | Observation | Source | Assessment |
|---|---|---|---|
| X1 | SPP v2 encrypts with AES-CTR using the session key as the IV, restarted for every packet. Every packet in a session in the same direction reuses the same keystream. | XIAOMI_PROTOCOL.md §3.6, §3.8; GB `XiaomiSppProtocolV2` | Two ciphertexts XOR to the XOR of their plaintexts. Over-the-air confidentiality relies mainly on the Bluetooth link encryption of the bonded RFCOMM connection. WearBridge uses secure (bonded) RFCOMM sockets only. |
| X2 | One model (Redmi Smart Band Pro) sends invalid CCM tags. GB skips verification for it. | GB `RedmiSmartBandProCoordinator` | WearBridge keeps verification on for all other models (`XiaomiModels.skipMacCheck`). This is tested. |
| X3 | The auth key is static per device pairing and is the root of trust. | §3.1 | Users must protect it. WearBridge stores it Keystore-encrypted and never transmits it. |
| X4 | SPP v1 messages from the watch are decrypted with AES-CCM nonce counter 0 every time, so the watch reuses its (key, nonce) pair. | GB `XiaomiSppSupport` (v1 receive path) | Same class of weakness as X1. WearBridge matches GB because the watch dictates it. |
| X5 | Zepp OS encrypts each message with AES-128-ECB under the session key XOR the message handle. Equal 16-byte blocks within a message give equal ciphertext, and the trailing CRC-32 is not a MAC, so tampering is not detected by the protocol. | GB `Huami2021ChunkedEncoder.java:82-111`; BLUETOOTH_PROTOCOLS B1.1 | Not used by any WearBridge feature yet (protocol core only). Confidentiality and integrity over the air rely mainly on BLE link encryption once the watch is bonded. |
| X6 | In the Zepp OS key exchange, the session key is 13 bytes of the ECDH result XOR the auth key, plus 3 bytes equal to the auth key's last 3 bytes (the x coordinate has only 21 significant bytes). The exchange is authenticated only by the auth-key proof. | GB `InitOperation2021.java:154-160`; vectors in `docs/research/vectors/zeppos_gen.py` | As with X3, the auth key is the root of trust. WearBridge generates its ECDH key with `SecureRandom`; GB uses `java.util.Random` (REVERSE_ENGINEERING_REPORT §5 #12). |
| X7 | Xiaomi BLE UUID sets 2–5 use no encryption at the protocol layer: the phone proves itself with the user ID in clear text (command 1,5) and all later traffic is plaintext. | GB `XiaomiAuthService.java:99-111, 146-158`; `XiaomiBleSupport.java:162-178` | Anyone who can read the BLE traffic learns the user ID and the data. Protection relies on BLE link encryption once bonded (WearBridge bonds these models before connecting, as GB does). WearBridge never sends GB's default ID `0000000000`. |

## 5. Independent audit (Worker 7), 2026-12-14

A read-only audit of the committed tree at `f3d5fdb` found 0 critical, 3 high, 7 medium, 20 low
and 12 info findings. The lead re-checked every high and medium finding against the code before
fixing it. Status: **Fixed** (commit given), **Open** (scheduled), **Accepted** (documented,
no change).

### High and medium

| ID | Finding | Status |
|---|---|---|
| H1 | Device coroutines have no exception boundary: a malformed frame, or a write failing while sending an ack, can crash the app | **Fixed** (`3275075`): each packet and each command is handled in isolation and dropped if malformed; a failing read stream becomes a link loss; device and app scopes have a `CoroutineExceptionHandler`. `XiaomiRobustnessTest` sends truncated, overflowing and 800 random commands over SPP v1 and v2 |
| H2 | `AndroidRfcommLink.close()` threw in cancelled coroutines, leaking the socket and reader thread and leaving the link in DISCONNECTING | **Fixed** (`0e6f4b1`) |
| H3 | `core/security` applied a deleted Gradle script and had no `compileSdk`, so every Android build, and with it the CI INTERNET guard, failed | **Fixed** (`0e6f4b1`) |
| M1 | Race between `pair()` and the device-list observer can remove a device mid-pairing and leave two loops | **Fixed** (`27bf153`): addresses being paired are excluded from removal, and only the still-managed instance gets a loop |
| M2 | Import read the whole file into memory with no bounds or validation; `runCatching` swallowed OutOfMemoryError | **Fixed** (`0e6f4b1`): streamed in one transaction, format marker first, value ranges, size and row caps |
| M3 | Devices reconnect when the process starts (for example when the system binds the notification listener after boot) even with "Reconnect after restart" off | **Fixed** (`3275075`): `DeviceManager.start()` only loads devices; `connectSaved()` connects them, called from `MainActivity`, `BootReceiver` (enabled only with the setting on) and a sticky restart of the connection service. Tests added |
| M4 | Frame length fields silently truncated to 16 bits; oversized commands desynchronise framing | **Fixed** (`3275075`): `ByteWriter.u16le/u16be` reject out-of-range values and the channel refuses a command that does not fit one frame (`ProtocolError`, session stays usable; tested). Notification text is not capped: GB does not cap it either, so no watch-side limit is known (KNOWN_LIMITATIONS) |
| M5 | Two concurrent requests with the same command key failed with `IllegalStateException` | **Fixed** (`0e6f4b1`): same-key requests are serialised; regression test added |
| M6 | Music volume button mapped with an invented rule (`>= 50` = up); GB compares with the current volume | **Fixed** (`3275075`): new `DeviceEvent.MusicVolume(requested)`; the phone steps up when the request is above its current volume, else down, with GB's rounding (`XiaomiMusicService.java:88-97`, `MediaManager.getPhoneVolume`) |
| M7 | Protobuf length check could overflow and throw the wrong exception type | **Fixed** (`0e6f4b1`); regression test added |

### Low

| ID | Finding | Status |
|---|---|---|
| L1 | "Replace key" dialog shows the key in clear with autocorrect on | **Fixed** (`3275075`): hidden by default, password keyboard, no autocorrect |
| L2 | Keys from failed first-time pairings were never deleted | **Fixed** (`0e6f4b1`) |
| L3 | Plaintext key copy is zeroed only on the success path | **Fixed** (`3275075`): zeroed in `finally` |
| L4 | `close()` can destroy session keys while a send is encrypting (PLAUSIBLE) | **Fixed** (`3275075`): keys destroyed under the write lock after the link is closed; sends after close fail with "not connected" |
| L5 | Turning auto-connect off does not stop a running reconnect loop | **Fixed** (`3275075`): a retrying loop is stopped; a connected device stays connected but is not reconnected after a drop. Tests added |
| L6 | `disconnect()` changes the loop without the structure lock | **Fixed** (`3275075`) |
| L7 | Removed devices are not disposed (their own scope lives on) | **Fixed** (`3275075`): `WearableDevice.dispose()` is called on removal |
| L8 | Retention pruning runs only at start-up and on change | **Fixed**: runs daily |
| L9 | "Delete all data" can be cancelled partway when leaving the screen | **Fixed**: runs under `NonCancellable` |
| L10 | Track and artist were sent to the watch with no setting | **Fixed** (`0e6f4b1`): new setting, off by default |
| L11 | "Steps today" adds the demo watch's steps to real ones | **Fixed** (`3275075`): the highest count per day is used, not the sum; demo rows count only on days without real data. Query checked with SQLite; Room test updated (runs in CI only) |
| L12 | Home's "today" is computed once per ViewModel | **Fixed**: re-emitted after each midnight |
| L13 | MediaPlayer leaked when the find-phone sound cannot be prepared | **Fixed** (`0e6f4b1`) |
| L14 | Region sent during auth differs from GB (country vs upper-cased language) | **Fixed**: now matches GB (`XiaomiAuthService.java:226-227`, which GB itself marks TODO) |
| L15 | Dispatcher subscription could miss the first inbound frames (PLAUSIBLE) | **Fixed** (`3275075`): launched `UNDISPATCHED` before `open()` |
| L16 | A late GATT callback could complete the next operation of the same kind | **Fixed** (`0e6f4b1`): a timeout now drops the connection |
| L17 | Keystore key creation not synchronised | **Fixed** (`0e6f4b1`) |
| L18 | Any decrypt failure is reported as "no key" | Accepted: a transient Keystore error asks the user to re-enter the key, which is safe; no secret is exposed |
| L19 | Export pages with LIMIT/OFFSET outside a transaction; ties can shift pages | **Fixed** (`3275075`): keyset paging on the primary key, which uses its index (checked with SQLite `EXPLAIN QUERY PLAN`); rows added during an export may or may not be included, but none is written twice or skipped |
| L20 | Room schema not committed although `exportSchema = true` | **Fixed** 2026-12-14: version 1 (`identityHash ca929399…`) taken from the CI log of run 49380661739 and committed under `core/storage/schemas/`; CI regenerates it on every run; it matched in run 49382252005, and since then a difference fails the build. *Superseded: "Open: generated by the first AGP build, then committed (release checklist)".* |
| L21 | A sleep-stages file with a valid CRC but a corrupt bed or wake-up time produced a sleep session of up to 136 years, which would be stored and charted. Found by `ParserFuzzTest`, not by review. GB has the same gap: it rejects only zero values (`activity/impl/SleepStagesParser.java:93-96`) and stores the times as read. | **Fixed**: a file whose wake-up time is more than 24 h after its bed time yields no session (`XiaomiActivityParsers.MAX_BED_TO_WAKE_SEC`, a WearBridge limit, not a protocol fact) |

### Info

| ID | Note | Status |
|---|---|---|
| I1 | SPP v2 AES-CTR keystream reuse (protocol property) | Accepted, see X1 |
| I2 | SPP v1 inbound CCM uses nonce counter 0 for every message (protocol property, same as GB) | Accepted, see X4 |
| I3 | Plaintext command frames accepted after the session is encrypted (same as GB) | Accepted for compatibility; revisit after hardware tests |
| I4 | README "Backups" row did not mention device-to-device transfer of health data | **Fixed** (`0e6f4b1`) |
| I5 | Exports are plaintext JSON with MAC addresses and health data | **Fixed**: the export row warns about it |
| I6 | CI release build signed with the debug key | Accepted (documented in docs/RELEASE.md) |
| I7, I8, I9 | Permissions, log hygiene, constant-time comparisons: checked and sound | — |
| I10 | No SPDX headers in source files | Accepted; licence in LICENSE, README and About screen |
| I11 | CI actions pinned to major tags, not commit SHAs | **Fixed** 2026-12-14: every `uses:` names a full commit SHA, the one GitHub resolved for `v4` in our own green run 49380661739 (from its "Download action repository" log lines). Updating an action is now a deliberate edit. *Superseded: "Open: needs SHAs looked up on GitHub".* |
| I12 | The CI INTERNET guard never ran (because of H3); the lint comment contradicted `abortOnError` | **Fixed** (`0e6f4b1`) |

Corrections to claims made earlier in this document:
* "The protobuf parser rejects truncated input" was not true for overflowing lengths before M7
  was fixed.
* "The driver uses copies of the key" is true, but a failed authentication left a copy un-zeroed
  (L3).
* The CI INTERNET check had never actually run (H3).

## 6. Open items

* ~~Run Android lint security checks in CI (`lintDebug` is in the workflow) and review the
  results.~~ Done 2026-12-14 (run 49380661739): 0 errors, 5 warnings, none a security issue.
  `InlinedApi` (`EXTRA_CALL_TYPE` read on Android 12–13): suppressed after checking that Android
  12's `Notification.CallStyle` writes the same key. `DataExtractionRules`: suppressed, because
  `allowBackup="false"` disables all backup on Android 8–11 (no data reaches a backup there).
  `ObsoleteSdkInt`: the icon folder was renamed. `OldTargetApi` and `GradleDependency` (SDK 37
  exists): kept at 36 until it can be tested (KNOWN_LIMITATIONS P8).
* ~~Fuzz the deframers and protobuf parser with random input.~~ Done. Decrypted commands through
  the driver: `XiaomiRobustnessTest` (800 random inputs over SPP v1 and v2, plus garbage between
  frames). Every parser on its own: `ParserFuzzTest` (2026-12-14, seeded, about 40,000 inputs):
  both deframers, valid frames with random headers in random splits with garbage between them,
  v2 frames with a bad checksum, v2 payload decoders, protobuf and command decoding, the
  message parsers, activity chunks, the file assembler, the container check, file-id lists, and
  the activity parsers with CRC-valid random files. Only `ProtocolFormatException` or a null
  result is accepted. It found L21. Not covered: coverage-guided fuzzing (for example Jazzer),
  which needs a dependency the project does not have.
* Check the merged manifest of the first CI build for components or permissions that libraries
  add.
