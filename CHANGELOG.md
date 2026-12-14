# Changelog

All notable changes to WearBridge. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).
Versions follow semantic versioning once the first release is tagged.

## [Unreleased] — 0.1.0 development

### Added
- **Research:** Gadgetbridge 0.83.0 architecture map, device matrix, permission and security
  audit, Xiaomi protocol notes, Amazfit/Huawei/Garmin protocol notes (`docs/research/`).
- **Core (JVM):** domain model with capability-based device abstraction and support levels;
  transport interfaces for GATT and RFCOMM; serial operation queue with timeouts and stale-callback
  protection; request correlation; reconnect backoff with jitter; CRC utilities; protobuf
  codec; in-memory protocol log that drops secret and personal payloads.
- **Xiaomi driver:** SPP v1 and v2 framing, CRC-16/ARC, authentication (HKDF-SHA256, HMAC,
  AES-CCM), AES-CTR session encryption, device info, battery, time sync, notifications and
  dismissal, incoming calls, alarms, realtime heart rate and steps, music control, find device,
  find phone. Includes link-loss detection.
- **Simulator:** a simulated Xiaomi watch speaking the device side of the protocol, with fault
  injection (silent, unanswered version, dropped link).
- **Android:** Bluetooth Classic (RFCOMM) and BLE GATT links, scanner (bonded + BLE + Classic),
  bonding, adapter-state flow, Keystore-encrypted secret store, Room database, DataStore
  settings, JSON export/import without keys.
- **App:** five-tab Material 3 interface (Home, Devices, Health, Notifications, Settings),
  device pairing flow with progress and clear errors, device dashboard with alarms editor,
  health charts, per-app notification forwarding, privacy dashboard, protocol log viewer,
  connected-device foreground service, opt-in reconnect after reboot, find-my-phone alert,
  media controls, in-app demo watch.
- **Tests:** 44 JVM tests (protocol, crypto known-answer vectors, framing, end-to-end against
  the simulator), 19 app tests (notification rules, auth keys, DeviceManager), 4 Robolectric
  storage tests (not yet run).
- **CI:** GitHub Actions workflow for JVM tests, Android unit tests, lint, APK builds and an
  INTERNET-permission guard.
- **Docs:** architecture with ADRs, permission audit, security audit, protocol specification,
  device compatibility, testing report, known limitations, release guide.

### Not yet verified
- Android build with AGP (see KNOWN_LIMITATIONS L2) and any physical hardware (L1).
