# Permissions audit

How WearBridge's permission set compares with Gadgetbridge's, and why each permission is
declared, avoided or deferred.

* Source of truth in code: `app/src/main/AndroidManifest.xml` and the declarative policy in
  `core/model/.../Permissions.kt` (`PermissionPolicy.rules` and `PermissionPolicy.notRequested`).
  The privacy dashboard renders that policy and checks it against what the **installed package
  actually declares**, read with `PackageManager`.
* Gadgetbridge analysis with line references: [docs/research/GB_PERMISSIONS_SECURITY.md](docs/research/GB_PERMISSIONS_SECURITY.md).
* CI guard: the workflow dumps the built APKs' permissions with `aapt2` and fails if
  `android.permission.INTERNET` appears. That covers anything a library might merge in.

## 1. Summary

| | Gadgetbridge 0.83.0 (mainline flavor) | WearBridge 0.1.0 |
|---|---|---|
| `<uses-permission>` entries | 39 active (plus `INTERNET` commented out), 8 of them third-party | **9**, three of them limited to Android 11 and older |
| Dangerous (runtime) permissions | 15+ | **3 on Android 12+** (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`), **1 on Android 11 and older** (`ACCESS_FINE_LOCATION`) |
| Special access | notification listener, DND policy, overlay, exact alarms | notification listener only, and only when the user enables forwarding or call alerts |
| `INTERNET` | not in mainline (Bangle.js flavor only) | **not declared** |
| `QUERY_ALL_PACKAGES` | yes | no (`<queries>` for launcher apps) |
| Exported components | 22 with `exported="true"`, several accepting commands from any app, plus ~15 runtime receivers registered as exported | 3, each required by Android (launcher activity, notification listener protected by `BIND_NOTIFICATION_LISTENER_SERVICE`, boot receiver disabled by default) |

## 2. Declared permissions

Legend: **M** = mandatory for the core function, **O** = optional, enabled by a feature.

| Permission | Why | Feature | M/O | Avoidable? | Android versions | If denied |
|---|---|---|---|---|---|---|
| `BLUETOOTH` | Legacy Bluetooth API access | Everything Bluetooth | M | No on ≤ 11; capped with `maxSdkVersion=30` | Install-time, API ≤ 30 | Cannot be denied |
| `BLUETOOTH_ADMIN` | Legacy discovery, bonding | Scan, pair | M | No on ≤ 11; capped at 30 | Install-time, API ≤ 30 | Cannot be denied |
| `ACCESS_FINE_LOCATION` | Android 11 and older return no scan results without it | Scan only | M for scanning on ≤ 11 | **Yes on 12+**: capped with `maxSdkVersion=30`. Location is never read. | Runtime, API ≤ 30 | The Add-device screen shows an explanation card with a Continue button instead of scanning. Devices already paired keep connecting, because connecting does not need location. |
| `BLUETOOTH_SCAN` (`neverForLocation`) | Find nearby wearables | Scan | M for adding a device | No. `neverForLocation` means Android does not treat it as location access. | Runtime ("Nearby devices"), API ≥ 31 | The Add-device screen shows an explanation card and asks again on Continue. It does not scan without permission. |
| `BLUETOOTH_CONNECT` | Connect, bond, read device names | Everything | M | No | Runtime, API ≥ 31 | Nothing can connect. The device shows `Failed(PermissionMissing)` with an "Allow Bluetooth access" button that asks again and reconnects. The background loop stops instead of retrying. The foreground service is not started (Android 14 would throw). |
| `FOREGROUND_SERVICE` | Keep the link alive in the background | Background connection | M | No: Android kills background BT apps otherwise | Install-time, API ≥ 28 | Cannot be denied |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Required service type for a Bluetooth FGS on Android 14+ | Background connection | M | No | Install-time, API ≥ 34. Android also requires `BLUETOOTH_CONNECT` to be granted at `startForeground`; WearBridge checks this first. | — |
| `POST_NOTIFICATIONS` | Status notification for the FGS; find-my-phone alert with a "Found it" action | Status, find phone | M (soft) | No. Without it the FGS still runs, but the user sees nothing. | Runtime, API ≥ 33 | Home shows a card explaining what is lost, with a grant button. Find-phone still rings, but cannot show the stop action outside the app. |
| `RECEIVE_BOOT_COMPLETED` | Reconnect after restart | "Reconnect after restart" | O | Could be omitted, but the receiver is **disabled in the manifest** and only enabled via `PackageManager` when the user opts in | Install-time | — |
| Notification listener (special access) | Read notifications to forward; detect ringing calls from the dialer's call notification; media sessions for music control | Forwarding, call alerts, music | O | No for these features | User toggle in system settings | Forwarding, call alerts and music controls are unavailable. Everything else works. |

## 3. Permissions named in the brief that WearBridge does not declare

| Permission | Decision | Reason |
|---|---|---|
| `BLUETOOTH_ADVERTISE` | Not declared | WearBridge never advertises. GB does not use it either. |
| `ACCESS_COARSE_LOCATION` | Not declared | On API 26–28 `FINE` also satisfies the scan requirement. On 29–30 `FINE` is required. On 31+ neither is needed. Declaring both would only add a second prompt option. |
| `WAKE_LOCK` | Not declared | Bluetooth callbacks and socket reads wake the process. The FGS keeps it alive. Reconnect backoff uses coroutine `delay`, which may stretch during Doze; this is acceptable for a reconnect loop. If hardware tests show missed reconnects, `WAKE_LOCK` around the reconnect attempt is the documented fallback (see KNOWN_LIMITATIONS). |
| `INTERNET` | Not declared | ADR-004. No feature needs network access. |

## 4. Permissions Gadgetbridge uses that WearBridge avoids

| Permission | GB use | WearBridge alternative |
|---|---|---|
| `READ_PHONE_STATE`, `READ_CALL_LOG`, `PROCESS_OUTGOING_CALLS` | Call state and caller number | Dialer `CATEGORY_CALL` notification (ADR-005) |
| `READ_CONTACTS` | Caller name | The notification title already has the resolved name |
| `ANSWER_PHONE_CALLS`, `CALL_PHONE` | Answer, reject or dial from the watch | Not supported (limitation) |
| `RECEIVE_SMS`, `SEND_SMS` | SMS forwarding and canned replies | SMS apps' notifications are forwarded like any other; no replies |
| `ACCESS_BACKGROUND_LOCATION` | Background scan claims, GPS forwarding | Not needed with `neverForLocation` and bonded-device reconnects |
| `QUERY_ALL_PACKAGES` | App list for notification filter | `<queries>` for launcher intents |
| `SYSTEM_ALERT_WINDOW` | Find-phone activity from background | High-priority notification on the alarm audio stream |
| `SCHEDULE_EXACT_ALARM` | DST time sync | `TIME_SET` / `TIMEZONE_CHANGED` broadcasts plus sync on connect |
| `ACCESS_NOTIFICATION_POLICY` | DND sync | Not implemented |
| `READ_CALENDAR`, `CAMERA`, third-party permissions (Catima, Termux, weather providers) | Niche features | Not implemented. They would be added only behind an opt-in feature, if ever. |
| `MEDIA_CONTENT_CONTROL` | Declared, but system-only (dead) | Media sessions through the notification-listener component |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Notification listener as FGS | The listener is bound by the system and needs no FGS |
| `READ_EXTERNAL_STORAGE` | Firmware and file access | Storage Access Framework for export and import |

## 5. Runtime request design

1. **Ask in context, never at first launch.** Scan permissions are requested when the user taps
   "Add device" (`AddDeviceScreen`). `POST_NOTIFICATIONS` is requested from a Home card that
   explains why. Notification-listener access is explained on the Notifications tab, which links
   to the system settings page. It is not requested anywhere else, and forwarding stays off until
   the user turns it on.
2. **Ask only what applies to the running OS version.** `PermissionPolicy.runtimePermissionsFor(feature, sdk)`
   returns, for example, `[BLUETOOTH_SCAN, BLUETOOTH_CONNECT]` on Android 12+ and
   `[ACCESS_FINE_LOCATION]` on Android 11. This is unit-tested in `ModelTest`.
3. **Degrade, don't nag.** A denied permission disables only the feature that needs it. The
   privacy dashboard lists every permission with its state and has a button to the app's system
   settings page.
4. **No location toggle check on 12+.** Gadgetbridge insists the system location switch is on;
   WearBridge only explains it on Android 11 and older, where scanning really needs it.

## 6. Network access

WearBridge has no `INTERNET` permission, so the OS refuses any socket the process opens. This
is stronger than an in-app "offline mode", which a library could bypass. Android has **no API for an
app to revoke its own install-time permission at runtime**, so the guarantee comes from not
declaring the permission at all. If an online feature is ever needed (firmware downloads, weather,
AGPS), ADR-004 puts it in a separate, optional companion app with its own visible permission.
Users who want to verify this can:

* Open *Settings → Apps → WearBridge → Permissions*. No network permission is listed.
* Use a firewall app based on a local VPN (for example NetGuard or RethinkDNS). It shows no
  traffic from WearBridge.
* Read the privacy dashboard, which reports `INTERNET: not declared` from the installed package.

## 7. Open items

* Verify the merged manifest from the first AGP build. No library should add permissions; the
  CI `aapt2` step enforces this for `INTERNET`. Review the full list by hand once.
* Android 14+: test on hardware what happens when `BLUETOOTH_CONNECT` is revoked while the FGS
  runs.
* Companion Device Manager association (`REQUEST_COMPANION_RUN_IN_BACKGROUND`) could make
  background operation more reliable without battery-optimisation exemptions. It is under
  evaluation and has not been adopted.
