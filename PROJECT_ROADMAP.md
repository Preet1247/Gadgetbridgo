# Roadmap

Phases follow the project brief. A phase is **done** only when its exit criteria are met. Code
existing is not enough: features count only when they work against a device, simulated or
real, and the support level says which.

| Phase | Scope | Status | Exit criteria |
|---|---|---|---|
| 1 Reconnaissance | Gadgetbridge source, architecture, Bluetooth, permissions | ✅ Done | `REVERSE_ENGINEERING_REPORT.md`, `docs/research/*` |
| 2 Protocol documentation | Xiaomi in depth; Amazfit, Huawei, Garmin summaries | ✅ Done (source-level) | `BLUETOOTH_PROTOCOLS.md` with every row labelled confirmed, inferred or unknown |
| 3 Architecture | Modules, interfaces, database, permission strategy | ✅ Done | `ARCHITECTURE.md` with ADRs |
| 4 App foundation | Gradle modules, Compose UI, navigation, Bluetooth engine, device abstraction | 🟡 Code complete, **AGP build pending** | CI green: unit tests, lint, debug and release APKs |
| 5 First device | Xiaomi SPP driver: scan, pair, auth, info, battery, time, notifications, calls, alarms, find, music, realtime HR | 🟡 Simulator-tested | Hardware test on at least one SPP model (Band 9 / 9 Pro / 8 Pro / Redmi Watch 4) recorded in the device matrix |
| 5b Band 10 / 11 / 11 Pro | Confirm names and protocol | 🔴 Blocked on hardware | Redacted protocol log from a real device |
| 6 Remaining features | Activity/sleep/workout sync, Xiaomi BLE transport, device settings, weather (via local provider), second device family (Amazfit / Zepp OS) | 🟡 Started: activity (daily details) and sleep-stage sync simulator-tested; Xiaomi BLE transport in progress; Zepp OS protocol core (transport, key exchange, auth) tested against independent vectors; the rest not started | Per feature: simulator test, then hardware test |
| 7 Security and optimisation | Permission audit, network audit, battery, UI performance, security testing | 🟡 Audits written; all high and medium audit findings fixed; measurements pending | Battery < 2 %/day attributed, no main-thread I/O (StrictMode), audit findings closed |
| 8 Release | Release APK, install guide, documentation | ⏳ | Signed APK, `docs/RELEASE.md` checklist complete |

## Next actions, in order

1. **Unblock CI:** grant the Claude GitHub App access to the repository, push, and fix whatever
   the first AGP build reports (Room KSP, resources, lint).
2. **Hardware test of a known SPP model** following TESTING_REPORT §5. Fix protocol differences
   found and record firmware versions.
3. **Band 10 / 11:** collect the advertised name and a redacted protocol log, then promote from
   `INFERRED` or document the differences.
4. **Activity and sleep sync** for Xiaomi: ~~parse activity files, simulator fixture, Room
   storage and Health screens~~ done for daily details and sleep stages (2026-12-14). Next: verify
   on hardware, then daily summaries, sleep details, manual samples (SpO2, stress) and workouts.
5. **Xiaomi BLE transport** (`XiaomiBleSupport` equivalent) to cover Smart Band 8 / 7 Pro and
   Redmi Watch 2.
6. **Compose UI tests:** navigation, permission denial, error states, dark mode, large fonts.
7. **Second family:** Amazfit / Zepp OS, which needs its own auth and key handling.

## Deliberately not planned

* Cloud accounts, analytics, crash reporting services, ads.
* Fetching pairing keys from vendor servers or other apps.
* Firmware flashing before the basic features are hardware-verified.
