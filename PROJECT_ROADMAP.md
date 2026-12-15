# Roadmap

Phases follow the project brief. A phase is **done** only when its exit criteria are met. Code
existing is not enough: features count only when they work against a device, simulated or
real, and the support level says which.

| Phase | Scope | Status | Exit criteria |
|---|---|---|---|
| 1 Reconnaissance | Gadgetbridge source, architecture, Bluetooth, permissions | ✅ Done | `REVERSE_ENGINEERING_REPORT.md`, `docs/research/*` |
| 2 Protocol documentation | Xiaomi in depth; Amazfit, Huawei, Garmin summaries | ✅ Done (source-level) | `BLUETOOTH_PROTOCOLS.md` with every row labelled confirmed, inferred or unknown |
| 3 Architecture | Modules, interfaces, database, permission strategy | ✅ Done | `ARCHITECTURE.md` with ADRs |
| 4 App foundation | Gradle modules, Compose UI, navigation, Bluetooth engine, device abstraction | ✅ Builds in CI (2026-12-14): unit tests, lint, debug and release APKs; not yet run on a phone | CI green: unit tests, lint, debug and release APKs |
| 5 First device | Xiaomi SPP driver: scan, pair, auth, info, battery, time, notifications, calls, alarms, find, music, realtime HR | 🟡 Simulator-tested | Hardware test on at least one SPP model (Band 9 / 9 Pro / 8 Pro / Redmi Watch 4) recorded in the device matrix |
| 5b Band 10 / 11 / 11 Pro | Confirm names and protocol | 🔴 Blocked on hardware | Redacted protocol log from a real device |
| 6 Remaining features | Activity/sleep/workout sync, Xiaomi BLE transport, device settings, weather (via local provider), second device family (Amazfit / Zepp OS) | 🟡 Started: activity (daily details) and sleep-stage sync simulator-tested; Xiaomi BLE transport simulator-tested; Zepp OS driver simulator-tested, with activity and sleep history since 2026-12-15; the rest not started | Per feature: simulator test, then hardware test |
| 7 Security and optimisation | Permission audit, network audit, battery, UI performance, security testing | 🟡 Audits written; all high and medium audit findings fixed; measurements pending | Battery < 2 %/day attributed, no main-thread I/O (StrictMode), audit findings closed |
| 8 Release | Release APK, install guide, documentation | ⏳ | Signed APK, `docs/RELEASE.md` checklist complete |

## Next actions, in order

1. ~~**Unblock CI**~~ done 2026-12-14 (green run 49377986446). Remaining: commit the Room schema.
2. **Hardware test of a known SPP model** following TESTING_REPORT §5. Fix protocol differences
   found and record firmware versions.
3. **Band 10 / 11:** collect the advertised name and a redacted protocol log, then promote from
   `INFERRED` or document the differences.
4. **Activity and sleep sync** for Xiaomi: ~~parse activity files, simulator fixture, Room
   storage and Health screens~~ done for daily details, sleep stages and sleep details
   (2026-12-14). Next: verify on hardware, then daily summaries, manual samples (SpO2, stress) and
   workouts.
5. ~~**Xiaomi BLE transport**~~ done 2026-12-14 (simulator-tested).
6. **Compose UI tests:** navigation, permission denial, error states, dark mode, large fonts.
7. ~~**Second family:** Amazfit / Zepp OS~~ driver done 2026-12-14 (simulator-tested); activity and
   sleep history done 2026-12-15 (simulator-tested). Next: hardware check, then sleep stages and
   workouts.

## Deliberately not planned

* Cloud accounts, analytics, crash reporting services, ads.
* Fetching pairing keys from vendor servers or other apps.
* Firmware flashing before the basic features are hardware-verified.
