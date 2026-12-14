# Project status

_Last updated: 2026-12-14 (parser fuzz tests; BLE transport in progress)_

## Summary

WearBridge has a complete source-level reverse-engineering record of Gadgetbridge. It has a
tested pure-Kotlin protocol core with a Xiaomi driver over SPP and, since 2026-12-14, BLE (21
Xiaomi models): authentication, notifications, calls, alarms, music, find device and phone,
realtime heart rate, and activity and sleep history sync. All of it is verified against a simulator and independent crypto vectors, not hardware.
The Android app (Compose UI, Bluetooth links, storage, services) is written and type-checked.
Every high and medium audit finding is fixed. **Two blockers** prevent going further: GitHub push
access, which CI needs to build the APK, and **physical hardware**, which any support claim
beyond "simulator-tested" needs.

## Team and assignments

| Role | Worker | Current assignment |
|---|---|---|
| Lead / architect / integrator | Opus (team leader) | Integration, reviews, docs, final verification |
| W1 Android architecture | worker agent | Done: activity-sync persistence and UI wiring |
| W2 Bluetooth protocol | worker agent | Done: activity/sleep sync protocol; BLUETOOTH_PROTOCOLS.md |
| W3 Gadgetbridge source analyst | worker agent | Done: REVERSE_ENGINEERING_REPORT.md, DEVICE_COMPATIBILITY.md |
| W4 Security and permissions | lead | PERMISSIONS_AUDIT.md, SECURITY_AUDIT.md (audit statuses current) |
| W5 UI/UX | lead | Five-tab Compose UI, permission and error states |
| W6 QA | lead | JVM test harness, Android type-check harness, CI workflow, robustness tests |
| W7 Independent auditor | worker agent | Done: read-only audit; findings and statuses in SECURITY_AUDIT.md §5 |

Worker output was reviewed by the lead before integration: constants re-checked against the GB
snapshot, tests re-run independently, and documentation claims checked against the code (several
corrections, recorded in the commits and in REVERSE_ENGINEERING_REPORT §5).

## Completed

| Task | Evidence |
|---|---|
| Gadgetbridge source analysis (architecture, devices, permissions, protocols) | `docs/research/*.md`; REVERSE_ENGINEERING_REPORT.md; BLUETOOTH_PROTOCOLS.md; DEVICE_COMPATIBILITY.md |
| Architecture and ADRs | ARCHITECTURE.md |
| JVM core: model, transports, operation queue, correlation, backoff, protobuf, CRC, redacting log | 17 protocol tests + 3 model tests |
| Xiaomi SPP v1/v2 driver: auth, encryption, info, battery, time, notifications, calls, alarms, HR, steps, music, find device/phone, link loss | Known-answer crypto vectors, 7 framing tests, 12 end-to-end simulator tests |
| Xiaomi BLE transport for the 9 BLE-only models (worker W2, reviewed by the lead: GB citations and UUIDs re-checked, code read in full); app credential entry for the user ID and bonding of BLE models | 53 driver tests against a new BLE simulator, 5 new app tests |
| Xiaomi activity and sleep history sync (daily details v1–4, sleep stages v2) | 30 driver tests (sync, transfer, parsers, file ids) + 5 DeviceManager tests |
| Robustness against malformed watch input (audit H1, M4) | 5 tests, including 800 random commands over SPP v1 and v2 |
| Zepp OS protocol core (`device/zeppos`): chunked transport and encryption, B-163 key exchange, auth messages; codecs for services list, connection, battery, time, find device, notifications, calls, alarms, live heart rate, steps and music; model table | 45 tests against OpenSSL and Python vectors and hand-assembled bytes; no driver, no device |
| Parser fuzz tests: every parser that reads watch data, seeded random input | 10 tests, about 40,000 inputs; found and fixed audit L21 (a decades-long night from a corrupt sleep header) |
| Simulated Xiaomi watch with fault injection and activity files | used by the end-to-end, sync, robustness and DeviceManager tests |
| Android Bluetooth layer (RFCOMM, GATT queue, scanner, bonding, adapter state) | type-checked |
| Keystore secret store | type-checked |
| Room storage, DataStore settings, export/import (streamed, validated); demo data hidden where real data exists | type-checked; changed SQL run on SQLite; 5 Robolectric tests written (not run) |
| Compose UI: Home, Devices (scan/pair/detail/alarms/activity sync), Health (incl. sleep nights), Notifications, Settings, Privacy dashboard, Protocol log, About | type-checked |
| DeviceManager (one loop per device, backoff, Bluetooth-off handling, user-initiated reconnect, persistence, activity sync) | 17 tests against the simulator |
| Notification bridge without phone/contacts permissions | 8 rule tests |
| Permission-minimal manifest (9 permissions, no INTERNET) | PERMISSIONS_AUDIT.md; CI guard |
| Independent audit and fixes | SECURITY_AUDIT.md §5: all high and medium fixed; open: L20 (schema export, needs AGP), I11 (CI action SHAs, needs GitHub lookup) |
| CI workflow | `.github/workflows/android.yml` (not yet run) |
| Documentation set | README, ARCHITECTURE, PERMISSIONS_AUDIT, SECURITY_AUDIT, BLUETOOTH_PROTOCOLS, REVERSE_ENGINEERING_REPORT, DEVICE_COMPATIBILITY, TESTING_REPORT, KNOWN_LIMITATIONS, ROADMAP, CHANGELOG, CLAUDE.md, RELEASE |

## In progress

| Task | Worker | Notes |
|---|---|---|
| Zepp OS driver over `GattLink` (GATT setup, auth, first services) with a GATT fake in its tests | Lead | Codecs done; models stay `DETECTION_ONLY` until the driver is tested. |

## Pending

1. First AGP build in CI: fix Room/KSP, resource and lint issues it finds; commit the Room schema (L20).
2. Hardware tests (TESTING_REPORT §5, now including activity sync and the volume key), starting with an SPP Xiaomi model.
3. Smart Band 10/11/11 Pro confirmation with a real device.
4. Hardware check of the Xiaomi BLE path: MTU, bonding (BLE-6), the encrypted-set handshake at low MTU (BLE-2), `AndroidGattLink` with `autoConnect = false`.
5. More activity file types (daily summary, sleep details, manual samples, workouts) and a "keep unparsed files on the watch" setting.
6. Compose UI tests; battery and performance measurement.
7. Zepp OS driver on top of the new protocol core: GATT setup, services (notifications, alarms, battery, time), simulator, end-to-end tests. Starts after the Xiaomi BLE transport, so both use the same simulated GATT link.
8. Pin CI actions to commit SHAs (I11).

## Test results

| Suite | Result |
|---|---|
| JVM (`jvmTests`) | 188 / 188 passed |
| App unit tests (JVM harness) | 42 / 42 passed |
| Android type-check | 0 errors |
| Robolectric storage | not run (needs AGP) |
| Hardware | none |

## Blockers

| Blocker | Effect | Owner / fix |
|---|---|---|
| `git push` returns 403: the Claude GitHub App has no access to the repository | Work is committed locally only; CI cannot run; no APK | Repository owner: install the Claude GitHub App for the repository, or reconnect GitHub in claude.ai settings |
| Google Maven unreachable from the sandbox | No local AGP build | CI on GitHub (after push) |
| No physical wearable | No hardware verification; Band 10/11 stay inferred | Tester with their own device |

## Dependencies

* The APK and release depend on CI, which depends on push access.
* Raising any support level depends on hardware tests.
* Activity sync on hardware depends on SPP basics working on hardware first.

## History

| Date | Event |
|---|---|
| 2026-12-14 | Research complete; JVM core and Xiaomi driver; Android app foundation; docs and CI. Push blocked (403). |
| 2026-12-14 | Protocol, reverse-engineering and compatibility documents written (W2/W3) and re-checked by the lead. Independent audit (W7): 3 high, 7 medium, 20 low, 12 info. First audit fix batches (`0e6f4b1`, `73db401`). |
| 2026-12-14 | Activity and sleep sync for Xiaomi SPP (W1+W2, `27bf153`), reviewed and re-tested by the lead. |
| 2026-12-14 | Second audit fix batch (`3275075`): every high and medium finding is now fixed. JVM 80/80, app 33/33. Push still blocked (403). |
| 2026-12-14 | Parser fuzz tests added (90 JVM tests); they found and fixed audit L21. Upstream GB 0.87.0 reportedly added Smart Band 10 (secondary evidence only, recorded in DEVICE_COMPATIBILITY). BLE transport started. Push still blocked (403). |
| 2026-12-14 | Demo heart rate and sleep hidden where real data exists (F10); time index on heart rate. |
| 2026-12-14 | Zepp OS protocol core added (ADR-013); 110 JVM tests. |
| 2026-12-14 | Accessibility pass by code review: switch rows, alarm controls, day chips. |
| 2026-12-14 | Zepp OS connection sequence and first services (battery, time, find device, notifications, calls, alarms) read from GB and specified in BLUETOOTH_PROTOCOLS B1.2, ready for the driver. |
| 2026-12-14 | Codecs for those Zepp OS services (`device/zeppos/services`), 12 tests; Zepp OS module now 32 tests. |
| 2026-12-14 | Zepp OS watches (21 models from GB) are recognised in the scanner and shown as "Detected only"; pairing them is refused. |
| 2026-12-14 | Xiaomi BLE transport reviewed and integrated: the 9 BLE-only Xiaomi models are `SIMULATOR_TESTED`. Pairing asks for the user ID on clear-text watches and bonds BLE models first (ADR-014). Doc corrections from the worker's review, checked against GB. |
