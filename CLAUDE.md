# CLAUDE.md — working notes for WearBridge

WearBridge is an independent, privacy-first Android companion app for wearables (AGPL-3.0),
informed by reading Gadgetbridge's source. Read this before changing anything.

## Build and test

```bash
./gradlew -Pwearbridge.jvmOnly=true jvmTests   # JVM modules only; works without Android SDK
./gradlew jvmTests testDebugUnitTest :app:assembleDebug   # full build (needs Google Maven + SDK)
```

* `-Pwearbridge.jvmOnly=true` drops the Android modules (settings.gradle.kts) and Google Maven.
* AGP 9 with **built-in Kotlin**: do not apply `org.jetbrains.kotlin.android`. Configure Kotlin via
  `KotlinAndroidProjectExtension`. Versions are in `gradle/libs.versions.toml`.
* minSdk 26, target/compile 36, JVM target 17.

## Module rules

* `core/model`, `core/protocol`, `device/*` and `testing/*` are pure Kotlin/JVM. **No `android.*`
  imports.** Drivers get everything through `DriverDependencies`.
* New device family: add `device/<family>` implementing `DeviceDriver` and `WearableDevice` with
  capability interfaces (`DeviceFeature`). Add a simulator in `testing/simulator` and end-to-end
  tests. Then register it in `AppContainer.registry`.
* Manual DI in `app/.../AppContainer.kt`. No Hilt.

## Non-negotiable rules (from the project brief)

1. **Evidence before claims.** Never invent UUIDs, command numbers or packet layouts. Every
   protocol constant must be traceable to the Gadgetbridge source (cite the path) or to a
   recorded hardware capture. Label findings CONFIRMED-SOURCE, CONFIRMED-TEST, INFERRED or
   UNKNOWN.
2. **Support levels are honest.** `HARDWARE_VERIFIED` only with a recorded test (device,
   firmware, Android version) in DEVICE_COMPATIBILITY.md. UI existing ≠ feature working.
3. **No INTERNET permission.** CI fails if the APK declares it. Online features go in a separate
   optional app (ADR-004).
4. **Minimal permissions.** Do not add a permission without a row in PERMISSIONS_AUDIT.md and a
   rule in `PermissionPolicy`. Prefer designs that avoid them (ADR-005).
5. **Secrets.** Pairing keys live only in `KeystoreSecretStore`. They are never in Room,
   DataStore, exports, logs, `toString`, exceptions or UI after entry. Never obtain keys from
   vendor clouds or other apps, and only test devices you own.
6. **Logging.** Protocol events go to `ProtocolLogSink` with the correct `Sensitivity`. Health
   values and notification text are `PERSONAL`; keys and nonces are `SECRET`. No
   `android.util.Log` of payloads.
7. **Never modify** the Gadgetbridge snapshot. Do not copy its code wholesale; implement
   independently and cite sources for protocol facts.
8. **Never hide limitations.** Update KNOWN_LIMITATIONS.md with every gap you find.

## Documentation to keep current

PROJECT_STATUS.md (after every significant task), CHANGELOG.md, TESTING_REPORT.md (append to
the history), KNOWN_LIMITATIONS.md, DEVICE_COMPATIBILITY.md, and ARCHITECTURE.md (add an ADR
for architectural changes). Do not delete findings; mark them superseded instead.

## Environment notes (development sandbox)

* Google Maven and codeberg.org are unreachable from the sandbox. The Gadgetbridge reference is a
  local read-only snapshot (v0.83.0, commit a0948ee).
* Android code is type-checked outside the repo against `android-all` and Compose Multiplatform
  desktop jars (TESTING_REPORT §3). This is not a substitute for the CI build.
