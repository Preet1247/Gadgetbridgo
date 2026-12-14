# Building and releasing WearBridge

## Requirements

* JDK 17 or newer (CI uses Temurin 21)
* Android SDK with platform 36 (`ANDROID_HOME` set), or Android Studio
* Network access to Google Maven and Maven Central for the first build

## Build

```bash
./gradlew jvmTests              # protocol, crypto and simulator tests (no Android SDK needed)
./gradlew testDebugUnitTest     # app and storage unit tests
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
```

Without the Android SDK you can still build and test the pure-Kotlin modules:

```bash
./gradlew -Pwearbridge.jvmOnly=true jvmTests
```

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the phone and open it. You will need to allow installation from that source.
WearBridge needs Android 8.0 (API 26) or newer and a phone with Bluetooth.

## First run

1. Open **Devices → Add device**. On Android 12+ allow "Nearby devices". On Android 11 and older,
   allow location, which Android requires for Bluetooth scanning.
2. Disconnect the wearable from any other companion app.
3. Pick the wearable and enter its pairing key. Xiaomi devices need the 32-hex-character key
   that belongs to **your** device. WearBridge does not retrieve keys for you.
4. To try the app without hardware, tap **Add the demo watch** on the same screen. It runs entirely inside
   the app.

## Release signing

The `release` build type is minified with R8. For convenience in CI it is signed with the debug
key, so its artifacts can be installed. **Do not distribute debug-signed builds.** For a real
release:

1. Create a keystore once (keep it outside the repository; `*.jks` and `*.keystore` are git-ignored):
   ```bash
   keytool -genkeypair -v -keystore ~/wearbridge-release.jks -alias wearbridge \
     -keyalg RSA -keysize 4096 -validity 10000
   ```
2. Create a signing config in `app/build.gradle.kts` that reads the keystore path and passwords from
   `keystore.properties` (git-ignored) or environment variables, and use it for `release`.
3. `./gradlew :app:assembleRelease` and verify:
   ```bash
   apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
   aapt2 dump permissions app/build/outputs/apk/release/app-release.apk   # must not list INTERNET
   ```
4. Publish the APK with its SHA-256 checksum and the matching source tag (AGPL-3.0 requires the
   corresponding source to be available).

## Release checklist

- [ ] CI green: JVM tests, unit tests, lint, debug and release builds, INTERNET check
- [ ] `core/storage/schemas/` committed for the new database version, with a migration and a
      migration test when the version changed
- [ ] Hardware test matrix updated in DEVICE_COMPATIBILITY.md; no support level raised without
      a recorded hardware test
- [ ] KNOWN_LIMITATIONS.md and CHANGELOG.md updated
- [ ] Release APK signed with the release key; checksum published
