# WearBridge

A privacy-first Android companion app for wearables. No cloud account, no analytics, and **no
internet permission at all**. Everything stays on your phone.

WearBridge is an independent implementation informed by reading the source of
[Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge). It aims for a modern Material 3
interface, a small and fully justified permission set, and honest labelling of what has and has
not been verified.

> **Status: early development, not hardware-verified.** The Xiaomi driver passes end-to-end tests
> against a simulated watch, but has not been run on a physical device. The Android build has not
> yet been produced by CI. See [PROJECT_STATUS.md](PROJECT_STATUS.md) and
> [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md).

## What works today (simulator-tested)

Xiaomi SPP (Bluetooth Classic) models: Smart Band 9 / 9 Pro / 8 Pro, Redmi Watch 3 / 3 Active / 4 /
5 Active / 5 Lite, Watch S1 / S1 Active / S1 Pro / S3:

pairing with your device key · device info and battery · time sync · notification forwarding
with per-app control and dismissal · incoming call alerts · alarms · realtime heart rate and
steps · music control · find band · find phone · activity history (per-minute steps and heart
rate) and sleep stages, synced when you tap "Sync activity"

Not yet: workouts, SpO2 and stress history, weather, BLE-only Xiaomi models and other brands
([KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md)).

Smart Band 10, 11 and 11 Pro are listed as **experimental (inferred)**. An in-app **demo watch**
lets you try every screen without hardware.

## Privacy

| | |
|---|---|
| Network | `INTERNET` is not declared, so Android blocks all network access. CI fails if it is ever added. |
| Permissions | 3 runtime permissions on Android 12+ (Nearby devices: scan and connect; notifications). Notification access (a system setting you grant) only for forwarding, call alerts or music control. No phone, contacts, SMS, location (Android 12+) or package-list permissions. |
| Pairing keys | Encrypted with the Android Keystore. Never exported, logged or backed up. |
| Backups | No cloud backup. Phone-to-phone transfer moves settings and health data, never pairing keys. Explicit JSON export/import that you control (exports contain device addresses and health data in plain JSON). |
| Logs | The protocol debug log is in memory only, and drops keys, notification text and health values. |

Details: [PERMISSIONS_AUDIT.md](PERMISSIONS_AUDIT.md), [SECURITY_AUDIT.md](SECURITY_AUDIT.md).

## Build

```bash
./gradlew -Pwearbridge.jvmOnly=true jvmTests   # protocol tests, no Android SDK needed
./gradlew :app:assembleDebug                   # needs the Android SDK
```

See [docs/RELEASE.md](docs/RELEASE.md) for installation and signing.

## Documentation

| Document | Contents |
|---|---|
| [ARCHITECTURE.md](ARCHITECTURE.md) | Modules, device abstraction, Bluetooth engine, data flow, ADRs |
| [REVERSE_ENGINEERING_REPORT.md](REVERSE_ENGINEERING_REPORT.md) | How Gadgetbridge works, feature by feature |
| [BLUETOOTH_PROTOCOLS.md](BLUETOOTH_PROTOCOLS.md) | Protocol specifications with reliability labels |
| [DEVICE_COMPATIBILITY.md](DEVICE_COMPATIBILITY.md) | Device and feature matrix, hardware test matrix |
| [PERMISSIONS_AUDIT.md](PERMISSIONS_AUDIT.md) | Every permission, why, and what is avoided |
| [SECURITY_AUDIT.md](SECURITY_AUDIT.md) | Threat model and audit findings |
| [TESTING_REPORT.md](TESTING_REPORT.md) | Test inventory and results |
| [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) | What does not work yet |
| [PROJECT_STATUS.md](PROJECT_STATUS.md), [PROJECT_ROADMAP.md](PROJECT_ROADMAP.md), [CHANGELOG.md](CHANGELOG.md) | Progress |
| [docs/research/](docs/research/) | Detailed research notes |

## Licence

AGPL-3.0 (see [LICENSE](LICENSE)), the same licence as Gadgetbridge, whose source
informed the protocol implementations. Gadgetbridge is © its contributors. WearBridge is not
affiliated with Gadgetbridge, Xiaomi, Amazfit/Zepp, Huawei or Garmin.
