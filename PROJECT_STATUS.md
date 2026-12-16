# Project status

_Last updated: 2026-12-15 (SpO2 and stress history; Compose UI tests)_

## Summary

WearBridge has a complete source-level reverse-engineering record of Gadgetbridge. It has a
tested pure-Kotlin protocol core with two drivers. Xiaomi over SPP and BLE (21 models):
authentication, notifications, calls, alarms, music, find device and phone, realtime heart rate,
and activity and sleep history sync. Zepp OS over BLE (21 Amazfit / Mi Band 7 models, since
2026-12-14): authentication, battery, time, notifications, calls, alarms, live heart rate and steps,
music, find device and phone, and since 2026-12-15 activity and sleep history (sleep without
stages). Since 2026-12-15 both drivers also import SpO2 and stress readings, shown on the Health
tab. Since 2026-12-16 activity and sleep can sync automatically while connected (opt-in). All of it is verified against simulators and
independent crypto vectors, not hardware.
The Android app (Compose UI, Bluetooth links, storage, services) builds in CI: unit tests, lint
and debug and release APKs pass (first green run 2026-12-14). Every high and medium audit finding
is fixed. **One blocker** remains for any support claim beyond "simulator-tested": **physical
hardware**. *Superseded: push access (403) was the other blocker until 2026-12-14.*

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
| Xiaomi activity and sleep history sync (daily details v1–4, sleep stages v2, sleep details v0–4 since 2026-12-14) | 44 driver tests (sync, transfer, parsers, file ids) + fuzzing + 6 DeviceManager tests |
| SpO2 and stress history (2026-12-15): Xiaomi daily details v≥3; Zepp OS automatic and manual stress and SpO2 fetch types with per-type cursors; `measurements` table (database v2, `MIGRATION_1_2`, ADR-017); export/import, retention, forget; Health tab charts | 13 Zepp OS tests, 1 Xiaomi parser test, 3 app text tests, 1 row test; 2 storage tests and 2 migration tests (CI); mutation run 7/8 caught, 1 equivalent |
| Compose UI tests (2026-12-15): pairing dialog, key and user-ID dialogs, activity sync line, dark theme | `DeviceDialogsUiTest` 10/10 in CI (Robolectric); found the non-scrolling pairing dialog |
| Robustness against malformed watch input (audit H1, M4) | 5 tests, including 800 random commands over SPP v1 and v2 |
| Zepp OS activity and sleep history (2026-12-15): GB's Huami fetch on `…0004`/`…0005`, rounds, cursor in a new `DeviceStateStore` (ADR-016, DataStore in the app, cleared on forget), acknowledgement after storing, sleep without stages; simulator fetch with fault injection | 26 tests (`ZeppOsFetchTest` 10, `ZeppOsActivitySyncTest` 16), twelve deliberate breakages caught; 1 Robolectric store test (CI) |
| Zepp OS driver (`ZeppOsDevice`, `ZeppOsChannel`) over `GattLink`: GB's connection order, capabilities from the services list (ADR-015), per-endpoint encryption, MTU handling, battery, time, notifications, calls, alarms, live heart rate and steps, music, find device and phone; `SimulatedZeppOsWatch`; app key entry; models `SIMULATOR_TESTED` | 28 end-to-end tests against the simulator (three deliberate breakages each caught), 1 app test |
| Zepp OS protocol core (`device/zeppos`): chunked transport and encryption, B-163 key exchange, auth messages; codecs for services list, connection, battery, time, find device, notifications, calls, alarms, live heart rate, steps and music; model table | 45 tests against OpenSSL and Python vectors and hand-assembled bytes; no driver, no device |
| Parser fuzz tests: every parser that reads watch data, seeded random input | 10 tests, about 40,000 inputs; found and fixed audit L21 (a decades-long night from a corrupt sleep header) |
| Simulated Xiaomi watch with fault injection and activity files | used by the end-to-end, sync, robustness and DeviceManager tests |
| Android Bluetooth layer (RFCOMM, GATT queue, scanner, bonding, adapter state) | compiled in CI; not run on a phone |
| Keystore secret store | compiled in CI; not run on a phone |
| Room storage, DataStore settings, export/import (streamed, validated); demo data hidden where real data exists | Room queries validated by KSP in CI; Robolectric storage tests in CI (6 before the SpO2 work; 10 with it) |
| Compose UI: Home, Devices (scan/pair/detail/alarms/activity sync), Health (incl. sleep nights), Notifications, Settings, Privacy dashboard, Protocol log, About | compiled and linted in CI; never displayed on a phone |
| DeviceManager (one loop per device, backoff, Bluetooth-off handling, user-initiated reconnect, persistence, activity sync) | 17 tests against the simulator |
| Notification bridge without phone/contacts permissions | 8 rule tests |
| Permission-minimal manifest (9 permissions, no INTERNET) | PERMISSIONS_AUDIT.md; CI guard |
| Independent audit and fixes | SECURITY_AUDIT.md §5: all high and medium fixed; L20 fixed (Room schema v1 committed); I11 fixed (CI actions pinned to commit SHAs) |
| First lint report reviewed (run 49380661739: 0 errors, 5 warnings) | 3 handled (icon folder renamed; 2 suppressed with evidence), 2 kept (SDK 37, KNOWN_LIMITATIONS P8) |
| Setting "Keep unreadable activity files on the watch" (Xiaomi) | 1 driver test, 1 DeviceManager test |
| CI workflow and first Android build | `.github/workflows/android.yml`: green since run 49377986446 (`5592aad`) after two fixes (`core:storage` api dependencies, one lint error) |
| Documentation set | README, ARCHITECTURE, PERMISSIONS_AUDIT, SECURITY_AUDIT, BLUETOOTH_PROTOCOLS, REVERSE_ENGINEERING_REPORT, DEVICE_COMPATIBILITY, TESTING_REPORT, KNOWN_LIMITATIONS, ROADMAP, CHANGELOG, CLAUDE.md, RELEASE |

## In progress

| Task | Worker | Notes |
|---|---|---|
| — | — | Nothing in progress between commits |

## Pending

1. ~~First AGP build in CI~~ done 2026-12-14; ~~commit the Room schema (L20), review lint warnings~~ done 2026-12-14. ~~Once CI confirms the committed schema, make a schema difference fail CI~~ done (run 49382252005 matched).
2. Hardware tests (TESTING_REPORT §5, now including activity sync and the volume key), starting with an SPP Xiaomi model.
3. Smart Band 10/11/11 Pro confirmation with a real device.
4. Hardware check of the Xiaomi BLE path: MTU, bonding (BLE-6), the encrypted-set handshake at low MTU (BLE-2), `AndroidGattLink` with `autoConnect = false`.
5. More activity file types (daily summary, manual samples, workouts). *Sleep details done 2026-12-14.* ~~A "keep unparsed files on the watch" setting~~ done 2026-12-14.
6. ~~Compose UI tests~~ started 2026-12-15 (dialogs; navigation and permission-denial tests still to do); battery and performance measurement.
7. ~~Zepp OS driver~~ done 2026-12-14; ~~activity and sleep history~~ done 2026-12-15 (simulator-tested). Next for Zepp OS: hardware check (ZEPP-3/4/9/11), then sleep stages from a capture (ZEPP-10) and more fetch types (workouts, PAI). ~~SpO2, stress~~ done 2026-12-15 (ZEPP-13).
8. ~~Pin CI actions to commit SHAs (I11)~~ done 2026-12-14.

## Test results

| Suite | Result |
|---|---|
| JVM (`jvmTests`) | 271 / 271 passed (`cleanTest`, 2026-12-15) |
| App unit tests (JVM harness) | 51 / 51 passed (2026-12-16) |
| Emulator test (whole app, demo watch, Android 14) | 1 / 1 passed (run 49647212857) |
| Android unit tests in CI (app + Compose UI + Robolectric storage) | 60 / 60 passed (run for `e319090`); the SpO2 commit adds 10 (see TESTING_REPORT history) |
| Lint, APK assembly, no-INTERNET check (CI) | passed; lint 0 errors, 5 warnings reviewed |
| Hardware | none |

## Blockers

| Blocker | Effect | Owner / fix |
|---|---|---|
| Google Maven unreachable from the sandbox | No local AGP build; Android errors surface only in CI | CI on GitHub |
| *Resolved 2026-12-14:* `git push` returned 403 | *Was: work committed locally only, no CI* | *Push access granted; CI runs on every push* |
| No physical wearable | No hardware verification; Band 10/11 stay inferred | Tester with their own device |

## Dependencies

* The APK and release depend on CI (running since 2026-12-14).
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
| 2026-12-14 | Push access restored; first Android CI builds. Fixed the app compile (`core:storage` api dependencies) and one lint error; run 49377986446 all green: 47 Android unit tests, lint, debug and release APKs, no `INTERNET`. |
| 2026-12-14 | Zepp OS driver: `ZeppOsDevice` and `ZeppOsChannel`, `SimulatedZeppOsWatch`, 28 end-to-end tests; the 21 Zepp OS models are `SIMULATOR_TESTED` (ADR-015, KNOWN_LIMITATIONS ZEPP-1 to ZEPP-9). JVM 216/216, app 43/43. Doc correction #19 (GB does not request an MTU on a Huami announcement). |
| 2026-12-14 | CI green for the Zepp OS driver (run 49380661739). First lint report reviewed; Room schema v1 committed (L20). Setting to keep unreadable Xiaomi activity files on the watch. JVM 217/217, app 44/44. |
| 2026-12-14 | CI actions pinned to SHAs (I11 fixed) and the Room schema check made strict; both green in CI. Xiaomi sleep-details files imported (simulator-tested). |
| 2026-12-15 | Zepp OS activity and sleep history (task ZEPP-1, part): fetch codec, fetcher, simulator support, `DeviceStateStore` and its DataStore implementation; docs B1.4, ADR-016, ZEPP-10 to ZEPP-12, RE report #21-22. JVM 257/257, app harness 44/44. |
| 2026-12-16 | Opt-in automatic activity and sleep sync (ADR-018), simulator-tested. |
