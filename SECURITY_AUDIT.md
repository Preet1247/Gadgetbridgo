# Security audit

The threat model, the security controls WearBridge implements, the independent audit findings
and their resolution. Gadgetbridge's own security analysis, used as input, is in
[docs/research/GB_PERMISSIONS_SECURITY.md](docs/research/GB_PERMISSIONS_SECURITY.md).

## 1. Assets

| Asset | Where | Sensitivity |
|---|---|---|
| Device pairing keys (Xiaomi 16-byte auth key) | `KeystoreSecretStore` | **Secret**: anyone holding the key can impersonate the phone to the wearable |
| Session keys, nonces | Memory only, inside `XiaomiSppChannel` | Secret, short-lived |
| Health data (heart rate, steps, sleep) | Room database | Personal / special category |
| Notification content | Transient, in memory while forwarding | Personal |
| Device identifiers (MAC, serial) | Room, UI | Personal-ish |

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
| Malicious or malfunctioning wearable sending crafted packets | Bounded deframers, CRC checks, protobuf parser that rejects truncated input, timeouts on every request. See the audit findings. |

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

These are properties of the Xiaomi protocol as Gadgetbridge implements it. WearBridge must speak
the protocol the device expects, so it cannot fix them. They are recorded so that users and
reviewers understand the residual risk.

| # | Observation | Source | Assessment |
|---|---|---|---|
| X1 | SPP v2 encrypts with AES-CTR using the session key as the IV, restarted for every packet. Every packet in a session in the same direction reuses the same keystream. | XIAOMI_PROTOCOL.md §3.6, §3.8; GB `XiaomiSppProtocolV2` | Two ciphertexts XOR to the XOR of their plaintexts. Over-the-air confidentiality relies mainly on the Bluetooth link encryption of the bonded RFCOMM connection. WearBridge uses secure (bonded) RFCOMM sockets only. |
| X2 | One model (Redmi Smart Band Pro) sends invalid CCM tags. GB skips verification for it. | GB `RedmiSmartBandProCoordinator` | WearBridge keeps verification on for all other models (`XiaomiModels.skipMacCheck`). This is tested. |
| X3 | The auth key is static per device pairing and is the root of trust. | §3.1 | Users must protect it. WearBridge stores it Keystore-encrypted and never transmits it. |

## 5. Independent audit (Worker 7)

_Findings are being consolidated. This section is updated with each finding, its severity and
its resolution._

## 6. Open items

* Run Android lint security checks in CI (`lintDebug` is in the workflow) and review the
  results.
* Fuzz the deframers and protobuf parser with random input. This is a property-based test to add
  to the JVM suite.
* Check the merged manifest of the first CI build for components or permissions that libraries
  add.
