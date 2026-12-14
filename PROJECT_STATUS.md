# Project status

_Last updated: 2026-12-14_

## Summary

WearBridge has a complete source-level reverse-engineering record of Gadgetbridge. It has a
tested pure-Kotlin protocol core with a working Xiaomi SPP driver, verified against a simulator
and independent crypto vectors. The Android app (Compose UI, Bluetooth links, storage,
services) is written and type-checked. **Two blockers** prevent going further: GitHub push access,
which CI needs to build the APK, and **physical hardware**, which any support claim beyond
"simulator-tested" needs.

## Team and assignments

| Role | Worker | Current assignment |
|---|---|---|
| Lead / architect / integrator | Opus (team leader) | Integration, reviews, docs, final verification |
| W1 Android architecture | worker agent | Activity-sync persistence and UI wiring (with W2) |
| W2 Bluetooth protocol | worker agent | Xiaomi activity/sleep sync protocol; protocol spec document |
| W3 Gadgetbridge source analyst | worker agent | Reverse-engineering report, compatibility matrix |
| W4 Security and permissions | lead | PERMISSIONS_AUDIT.md (done), SECURITY_AUDIT.md |
| W5 UI/UX | lead | Five-tab Compose UI (done), permission and error states |
| W6 QA | lead | JVM test harness, Android type-check harness, CI workflow |
| W7 Independent auditor | worker agent | Read-only code audit, findings in SECURITY_AUDIT.md |

Every worker result is reviewed by the lead before integration. Protocol constants are checked
against the Gadgetbridge source.

## Completed

| Task | Evidence |
|---|---|
| Gadgetbridge source analysis (architecture, devices, permissions, protocols) | `docs/research/*.md` (2,700 lines, file:line citations) |
| Architecture and ADRs | ARCHITECTURE.md |
| JVM core: model, transports, operation queue, correlation, backoff, protobuf, CRC, redacting log | 16 protocol tests + 3 model tests |
| Xiaomi SPP v1/v2 driver: auth, encryption, info, battery, time, notifications, calls, alarms, HR, steps, music, find device/phone, link-loss | 25 tests incl. known-answer crypto vectors and 12 end-to-end simulator tests |
| Simulated Xiaomi watch with fault injection | used by 20 end-to-end tests |
| Android Bluetooth layer (RFCOMM, GATT queue, scanner, bonding, adapter state) | type-checked |
| Keystore secret store | type-checked |
| Room storage, DataStore settings, export/import | type-checked; 4 Robolectric tests written (not run) |
| Compose UI: Home, Devices (scan/pair/detail/alarms), Health, Notifications, Settings, Privacy dashboard, Protocol log, About | type-checked |
| DeviceManager (single loop per device, backoff, Bluetooth-off handling, persistence) | 8 tests against the simulator |
| Notification bridge without phone/contacts permissions | 8 rule tests |
| Permission-minimal manifest (9 permissions, no INTERNET) | PERMISSIONS_AUDIT.md; CI guard |
| CI workflow | `.github/workflows/android.yml` (not yet run) |
| Documentation set | README, ARCHITECTURE, PERMISSIONS_AUDIT, TESTING_REPORT, KNOWN_LIMITATIONS, ROADMAP, CHANGELOG, CLAUDE.md, RELEASE |

## In progress

| Task | Worker | Notes |
|---|---|---|
| Xiaomi activity history and sleep sync | W1+W2 | Protocol from GB `XiaomiHealthService`, `XiaomiActivityFileFetcher`, daily-details and sleep-stages parsers |
| BLUETOOTH_PROTOCOLS.md, REVERSE_ENGINEERING_REPORT.md, DEVICE_COMPATIBILITY.md | W2/W3 | Synthesis of research notes, re-verified against source |
| Independent code audit | W7 | Results go into SECURITY_AUDIT.md |

## Pending

1. First AGP build in CI: fix Room/KSP, resource and lint issues it finds.
2. Hardware tests (TESTING_REPORT §5), starting with an SPP Xiaomi model.
3. Smart Band 10/11/11 Pro confirmation with a real device.
4. Xiaomi BLE transport.
5. Compose UI tests; battery and performance measurement.
6. Second device family (Amazfit / Zepp OS).

## Test results

| Suite | Result |
|---|---|
| JVM (`jvmTests`) | 44 / 44 passed |
| App unit tests (JVM harness) | 19 / 19 passed |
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
