# WearBridge

A privacy-first Android companion app for wearables. No cloud account, no analytics, and **no
internet permission at all**. Everything stays on your phone.

WearBridge is an independent implementation informed by reading the source of
[Gadgetbridge](https://codeberg.org/Freeyourgadget/Gadgetbridge). It aims for a modern Material 3
interface, a small and fully justified permission set, and honest labelling of what has and has
not been verified.

> **Status: early development, not hardware-verified.** The Xiaomi and Zepp OS drivers pass
> end-to-end tests against simulated watches, but have not been run on a physical device. CI builds
> debug and release APKs; none has been installed on a phone yet. See [PROJECT_STATUS.md](PROJECT_STATUS.md) and
> [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md).

## What works today (simulator-tested)

Xiaomi SPP (Bluetooth Classic) models: Smart Band 9 / 9 Pro / 8 Pro, Redmi Watch 3 / 3 Active / 4 /
5 Active / 5 Lite, Watch S1 / S1 Active / S1 Pro / S3:

pairing with your device key · device info and battery · time sync · notification forwarding
with per-app control and dismissal · incoming call alerts · alarms · realtime heart rate and
steps · music control · find band · find phone · activity history (per-minute steps and heart
rate), sleep (both of Gadgetbridge's sleep formats) and SpO2 and stress readings, synced when
you tap "Sync activity" or, if you turn it on in Settings, automatically while the watch is connected

Xiaomi BLE models: Smart Band 8 / 8 Active / 7 Pro, Redmi Smart Band 2 / Pro, Redmi Watch 2 /
2 Lite, Mi Watch Lite, Mi Watch Color Sport: the same features (the Mi Watch Lite without live
heart rate, live steps, SpO2 and stress, as in Gadgetbridge).

Zepp OS models (Amazfit Active / Active Edge, Balance, Band 7, Bip 5 / 5 Unity, Cheetah Pro / R /
S, Falcon, GTR 3 / 3 Pro / 4 / Mini, GTS 3 / 4 / 4 Mini, T-Rex 2 / 3 / Ultra, Xiaomi Smart Band 7;
21 in all): pairing with your auth key ·
device info and battery · time sync · notifications and dismissal · call alerts · alarms ·
live heart rate and steps · music control · find watch · find phone · activity and sleep
history (sleep without stages) · stress and SpO2 history.

SpO2 and stress are the watch's own estimates and are shown as such, not as medical measurements.

Not yet: workouts, spot SpO2 and stress readings from Xiaomi manual-sample files, Zepp OS sleep stages, weather, and Huawei, Garmin and older
Amazfit watches ([KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md)).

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
