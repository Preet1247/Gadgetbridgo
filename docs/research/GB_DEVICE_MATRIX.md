# Gadgetbridge Device Compatibility Matrix

> **Provenance: per GB source snapshot (not hardware-verified).** Derived by static analysis (script-assisted, regex/brace parsing, not a Java compiler) of the Gadgetbridge GitHub mirror snapshot at `/home/user/freeyourgadget/gadgetbridge`, HEAD `a0948ee` (2024-12-22, v0.83.0), AGPL-3.0. Nothing here has been verified against real hardware. Gadgetbridge source is reference only; WearBridge must not copy code from it (AGPL).

## 0. Method and legend

- Entries: all **270** `DeviceType` enum entries in `model/DeviceType.java` (including `UNKNOWN` and `TEST`), each mapped to its coordinator class under `devices/`.
- Values are resolved through the inheritance chain (e.g. `MiBand9Coordinator -> XiaomiCoordinator -> AbstractBLEDeviceCoordinator -> AbstractDeviceCoordinator`); the most-derived override wins, otherwise the `AbstractDeviceCoordinator` default (all capability flags false, alarm slots 0, bonding `ASK`, transport `BOTH` unless the BLE/Classic abstract parent fixes it).
- Transport: `BLE` (AbstractBLEDeviceCoordinator or explicit override), `BT Classic` (AbstractBLClassicDeviceCoordinator or explicit override; for Xiaomi/Huawei this means an SPP/RFCOMM channel), `BLE+Classic` (ConnectionType.BOTH; Xiaomi exposes a "force connection type" device setting in that case).
- Bonding: `NONE`, `BOND`, `ASK`, `LAZY`, `REQUIRE_KEY`. **Auth key = yes iff `getBondingStyle() == BONDING_STYLE_REQUIRE_KEY`** (DiscoveryActivityV2 then prompts for a key and calls `validateAuthKey`). There is no `getAuthHelpText`/`supportsAuthKey` in this snapshot.
- Discovery: `getSupportedDeviceName()` regex matched against `candidate.getName()` by the default `AbstractDeviceCoordinator.supports(GBDeviceCandidate)`. Where a class overrides `supports(candidate)` itself, it is flagged "custom supports()". Some coordinators also publish BLE scan filters (e.g. Xiaomi: service UUIDs from `XiaomiUuids.BLE_UUIDS`). Constants inside patterns are resolved textually.
- Capability columns: `Act` supportsActivityTracking, `HR` supportsHeartRateMeasurement, `RT` supportsRealtimeData, `Alm` getAlarmSlotCount, `Wx` supportsWeather, `Mus` supportsMusicInfo, `Find` supportsFindDevice, `Slp` supportsSleepMeasurement (defaults to Act), `SpO2` supportsSpo2, `Str` supportsStressMeasurement, `Fw` supportsFlashing (firmware/resource install), `Cal` supportsCalendarEvents, `Shot` supportsScreenshots, `Lang` getSupportedLanguageSettings (count of literal entries incl. `auto`), `Exp` isExperimental. `Y` = true, `-` = false/default/null, number = literal, `dyn` = decided at runtime (device capabilities, device prefs, or method body with logic).
- Other flags not tabulated but present in source (per family): supportsSmartWakeup, supportsPai, supportsHrvMeasurement, supportsBodyEnergy, supportsTemperatureMeasurement, supportsVO2Max, supportsRespiratoryRate, supportsRemSleep, supportsAppsManagement/WatchfaceManagement, getContactsSlotCount, getReminderSlotCount, getWorldClocksSlotCount, getCannedRepliesSlotCount. The raw per-class resolved values for all of these are reproducible with the scripts in the scratchpad (`an.py`, `gen.py`, `build.py`).


## 1. Summary by vendor family

| Family | Devices (enum entries) | BLE | BT Classic | BLE+Classic | Auth key required | Notes |
|---|---|---|---|---|---|---|
| Xiaomi (protobuf) | 21 | 9 | 8 | 4 | 21 | XiaomiCoordinator base; XiaomiSupport picks XiaomiBleSupport or XiaomiSppSupport; REQUIRE_KEY |
| Huami (Mi Band/Amazfit, legacy BLE) | 34 | 34 | 0 | 0 | 27 | HuamiCoordinator base (incl. Mi Band 1 `MiBandCoordinator`); Mi Band 2-6 / Bip / GTR / GTS / T-Rex / Cor / Neo etc. |
| Zepp OS | 21 | 21 | 0 | 0 | 21 | ZeppOsCoordinator base (extends HuamiCoordinator); Mi Band 7 and newer Amazfit; all REQUIRE_KEY |
| Huawei/Honor | 33 | 16 | 17 | 0 | 0 | HuaweiLECoordinator (BLE, bonding NONE) vs HuaweiBRCoordinator (BT Classic, bonding ASK); capabilities negotiated at runtime |
| Garmin | 55 | 55 | 0 | 0 | 0 | GarminCoordinator (BLE, ASK bonding); name regex per model |
| Sensors/scales/misc | 29 | 21 | 3 | 5 | 0 |  |
| Pebble | 1 | 0 | 1 | 0 | 0 |  |
| Earbuds/headphones | 33 | 1 | 29 | 3 | 0 |  |
| Budget BLE trackers | 25 | 25 | 0 | 0 | 0 |  |
| Casio | 5 | 5 | 0 | 0 | 0 |  |
| Bangle.js | 1 | 1 | 0 | 0 | 0 |  |
| Fossil | 1 | 1 | 0 | 0 | 0 |  |
| PineTime/InfiniTime | 1 | 1 | 0 | 0 | 0 |  |
| WaspOS | 1 | 1 | 0 | 0 | 0 |  |
| Nothing CMF Watch | 2 | 2 | 0 | 0 | 1 |  |
| AsteroidOS | 1 | 0 | 0 | 1 | 0 |  |
| Withings | 1 | 0 | 0 | 1 | 0 |  |
| Colmi | 5 | 5 | 0 | 0 | 0 |  |
| **Total** | **270** | | | | | includes UNKNOWN and TEST entries |

## 2. Priority families (detailed)

### 2.1 Xiaomi protobuf family (all models)

Base: `XiaomiCoordinator extends AbstractBLEDeviceCoordinator` (devices/xiaomi/XiaomiCoordinator.java). Shared defaults from the base: bonding `REQUIRE_KEY` (auth key mandatory; `validateAuthKey` accepts 32 chars, `0x`+32, or `AUTH_KEY_PATTERN`), activity tracking/HR/realtime/weather/music/find-device/SpO2/stress/firmware flashing/calendar all `true`, REM sleep true, `getAlarmSlotCount` = `getPrefs(device).getInt(PREF_ALARM_SLOTS, 0)` (**dynamic**: read from stored device prefs populated at runtime), 28 language entries, screenshots false, PAI/respiratory/resting HR etc. per base overrides, many settings gated by `supports(device, FEAT_*)` which reads per-device boolean prefs (**dynamic**). Default transport is BLE; individual model classes override `getConnectionType()` to `BT_CLASSIC` or `BOTH`. Device support class is `XiaomiSupport`, which instantiates `XiaomiBleSupport` or `XiaomiSppSupport` according to the effective connection type. Almost all models are flagged experimental.

| Enum | Coordinator | Discovery (name regex) | Transport | Bonding | Auth key | Act | HR | RT | Alm | Wx | Mus | Find | Slp | SpO2 | Str | Fw | Cal | Shot | Lang | Exp |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| MIBAND7PRO | MiBand7ProCoordinator | `"Xiaomi Smart Band 7 Pro.*"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| MIBAND8 | MiBand8Coordinator | `"^Xiaomi Smart Band 8 [A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| MIBAND8ACTIVE | MiBand8ActiveCoordinator | `"^Xiaomi( Smart)? Band 8 Active [A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| MIBAND8PRO | MiBand8ProCoordinator | `"^Xiaomi Smart Band 8 Pro [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| MIBAND9 | MiBand9Coordinator | `"^Xiaomi Smart Band 9 [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| MIBAND9PRO | MiBand9ProCoordinator | `"^Xiaomi Smart Band 9 Pro [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| MIWATCHLITE | MiWatchLiteCoordinator | `"^Mi Watch Lite_[A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | - | dyn | Y | Y | Y | Y | - | - | Y | - | - | 28 langs | Y |
| MIWATCHCOLORSPORT | MiWatchColorSportCoordinator | `"^Mi ColorS [0-9A-Z]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH3ACTIVE | RedmiWatch3ActiveCoordinator | `"^Redmi Watch 3 Active [A-Z0-9]{4}$"` | BLE+Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH3 | RedmiWatch3Coordinator | `"^Redmi Watch 3 [A-Z0-9]{4}$"` | BLE+Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMISMARTBAND2 | RedmiSmartBand2Coordinator | `"^Redmi Smart Band 2 [A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH2 | RedmiWatch2Coordinator | `"^Redmi Watch 2 [A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH2LITE | RedmiWatch2LiteCoordinator | `"^Redmi Watch 2 Lite [A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMISMARTBANDPRO | RedmiSmartBandProCoordinator | `"^Redmi Band Pro [A-Z0-9]{4}$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH4 | RedmiWatch4Coordinator | `"^Redmi Watch 4 [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH5ACTIVE | RedmiWatch5ActiveCoordinator | `"^Redmi Watch 5 Active [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |
| REDMIWATCH5LITE | RedmiWatch5LiteCoordinator | `"^Redmi Watch 5 Lite [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | - |
| XIAOMI_WATCH_S1_ACTIVE | XiaomiWatchS1ActiveCoordinator | `"^XiaomiWatchS1Active [0-9A-Z]{4}$"` | BLE+Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | - | Y | Y | Y | Y | Y | - | 28 langs | Y |
| XIAOMI_WATCH_S1_PRO | XiaomiWatchS1ProCoordinator | `"^(Xiaomi Watch S1 Pro [0-9A-F]{4}\|[Ll]61.*[0-9A-F]{4})$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | - | Y | Y | Y | Y | Y | - | 28 langs | Y |
| XIAOMI_WATCH_S1 | XiaomiWatchS1Coordinator | `"^Xiaomi Watch S1 [0-9A-F]{4}$"` | BLE+Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | - | Y | Y | Y | Y | Y | - | 28 langs | Y |
| XIAOMI_WATCH_S3 | XiaomiWatchS3Coordinator | `"^Xiaomi Watch S3( eSIM)? [0-9A-F]{4}$"` | BT Classic | REQUIRE_KEY | yes | Y | Y | Y | dyn | Y | Y | Y | Y | Y | Y | Y | Y | - | 28 langs | Y |

Per-model deviations from the base are visible in the table (e.g. Mi Watch Lite lacks SpO2/stress/calendar/realtime; Xiaomi Watch S1 / S1 Active / S1 Pro lack find-device; Redmi Watch 5 Lite is not flagged experimental). Redmi Buds 5 Pro lives in `devices/xiaomi/` but does not extend XiaomiCoordinator and is listed under earbuds.

### 2.2 Huami / Amazfit / Zepp OS

Base chain: `HuamiCoordinator extends AbstractBLEDeviceCoordinator`; `ZeppOsCoordinator extends HuamiCoordinator`. Huami: activity tracking true, alarm slots 10 (HuamiCoordinator.getAlarmSlotCount), firmware flashing true on most. Zepp OS adds: HR true, weather true, music true, SpO2/stress true, calendar true, screenshots true, `getSupportedDeviceName()` built from `getDeviceBluetoothName()` as `^<name>([- ][A-Z0-9]{4})?$`, bonding `REQUIRE_KEY`, `validateAuthKey` override, language list computed in code (`dyn`), and many per-device feature flags (GPX upload, AGPS, wifi hotspot, FTP, etc.) not tabulated. Legacy Huami: 27 of 34 classes set bonding `REQUIRE_KEY`; the 7 oldest (Mi Band 1, Mi Band 2, Mi Band 2 HRX, Mi Band 3, Amazfit Bip, Cor, Cor 2) use bonding `ASK` and no auth key. Alarm slots are 10 on all but Mi Band 1 (3); firmware flashing true on 32 of 34.

#### 2.2a Zepp OS (ZeppOsCoordinator subclasses)

| Enum | Coordinator | Discovery (name regex) | Transport | Bonding | Auth key | Act | HR | RT | Alm | Wx | Mus | Find | Slp | SpO2 | Str | Fw | Cal | Shot | Lang | Exp |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| MIBAND7 | MiBand7Coordinator | `"^Xiaomi Smart Band 7([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | - | dyn | - |
| AMAZFITGTS3 | AmazfitGTS3Coordinator | `"^Amazfit GTS 3([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITGTR3 | AmazfitGTR3Coordinator | `"^Amazfit GTR 3([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITGTR4 | AmazfitGTR4Coordinator | `"^Amazfit GTR 4([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITBAND7 | AmazfitBand7Coordinator | `"^Amazfit Band 7([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITGTS4 | AmazfitGTS4Coordinator | `"^Amazfit GTS 4([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITGTS4MINI | AmazfitGTS4MiniCoordinator | `"^Amazfit GTS 4 Mini([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITTREX2 | AmazfitTRex2Coordinator | `"^Amazfit T-Rex 2([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITTREX3 | AmazfitTRex3Coordinator | `"^Amazfit T-Rex 3([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | Y |
| AMAZFITGTR3PRO | AmazfitGTR3ProCoordinator | `"^Amazfit GTR 3 Pro([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITCHEETAHPRO | AmazfitCheetahProCoordinator | `"^Amazfit Cheetah Pro([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITCHEETAHSQUARE | AmazfitCheetahSquareCoordinator | `"^Amazfit Cheetah S([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITCHEETAHROUND | AmazfitCheetahRoundCoordinator | `"^Amazfit Cheetah R([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITBIP5 | AmazfitBip5Coordinator | `"^Amazfit Bip 5([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITBIP5UNITY | AmazfitBip5UnityCoordinator | `"^Amazfit Bip 5 Unity([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | Y |
| AMAZFITTREXULTRA | AmazfitTRexUltraCoordinator | `"^Amazfit T-Rex Ultra([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITGTRMINI | AmazfitGTRMiniCoordinator | `"^Amazfit GTR Mini([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITFALCON | AmazfitFalconCoordinator | `"^Amazfit Falcon([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | Y |
| AMAZFITBALANCE | AmazfitBalanceCoordinator | `"^Amazfit Balance([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITACTIVE | AmazfitActiveCoordinator | `"^Amazfit Active([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | - |
| AMAZFITACTIVEEDGE | AmazfitActiveEdgeCoordinator | `"^Amazfit Active Edge([- ][A-Z0-9]{4})?$"` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | Y | Y | dyn | Y |

#### 2.2b Huami legacy (Mi Band 1-6, Bip, Cor, GTR/GTS gen 1-2, T-Rex, Neo, Verge, Amazfit X, etc.)

| Enum | Coordinator | Discovery (name regex) | Transport | Bonding | Auth key | Act | HR | RT | Alm | Wx | Mus | Find | Slp | SpO2 | Str | Fw | Cal | Shot | Lang | Exp |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| MIBAND | MiBandCoordinator | custom supports(): String macAddress = candidate.getMacAddress().toUpperCase(); if (macAddress.startsWith(MiB | BLE | ASK | no | Y | dyn | Y | 3 | - | - | Y | Y | - | - | - | - | - | - | - |
| MIBAND2 | MiBand2Coordinator | `"MI Band 2" (case-insens.)` | BLE | ASK | no | Y | Y | Y | 10 | - | - | Y | Y | - | - | Y | - | - | - | - |
| MIBAND2_HRX | MiBand2HRXCoordinator | `"Mi Band HRX\|Mi Band 2i"  (case-insens.)` | BLE | ASK | no | Y | - | Y | 10 | - | - | Y | Y | - | - | - | - | - | - | - |
| AMAZFITBIP | AmazfitBipCoordinator | `"Amazfit Bip Watch" (case-insens.)` | BLE | ASK | no | Y | Y | Y | 10 | Y | - | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITCOR | AmazfitCorCoordinator | `"Amazfit Band\|Amazfit Cor" (case-insens.)` | BLE | ASK | no | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| MIBAND3 | MiBand3Coordinator | `"Mi Band 3\|Xiaomi Band 3"  (case-insens.)` | BLE | ASK | no | Y | Y | Y | 10 | Y | - | Y | Y | - | - | Y | - | - | 20 langs | - |
| AMAZFITCOR2 | AmazfitCor2Coordinator | `"Amazfit Band 2\|Amazfit Cor 2" (case-insens.)` | BLE | ASK | no | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| MIBAND4 | MiBand4Coordinator | `"Mi Smart Band 4" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 18 langs | - |
| AMAZFITBIP_LITE | AmazfitBipLiteCoordinator | `"Amazfit Bip Lite" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | - | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTR | AmazfitGTRCoordinator | `"Amazfit GTR" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTS | AmazfitGTSCoordinator | `"Amazfit GTS" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITBIPS | AmazfitBipSCoordinator | `"Amazfit Bip S" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTR_LITE | AmazfitGTRLiteCoordinator | `"Amazfit GTR L" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITTREX | AmazfitTRexCoordinator | `"Amazfit T-Rex" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| MIBAND5 | MiBand5Coordinator | `"Mi Smart Band 5" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | Y | Y | - | - | 22 langs | - |
| AMAZFITBAND5 | AmazfitBand5Coordinator | `"Amazfit Band 5" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | Y | Y | - | - | 24 langs | - |
| AMAZFITBIPS_LITE | AmazfitBipSLiteCoordinator | `"Bip S Lite" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTR2 | AmazfitGTR2Coordinator | `"Amazfit GTR 2" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTS2 | AmazfitGTS2Coordinator | `"Amazfit GTS 2" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITBIPU | AmazfitBipUCoordinator | `"Amazfit Bip U" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 21 langs | - |
| AMAZFITVERGEL | AmazfitVergeLCoordinator | `"Amazfit Verge L" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | - | - |
| AMAZFITBIPUPRO | AmazfitBipUProCoordinator | `"Amazfit Bip U Pro" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 21 langs | - |
| AMAZFITNEO | AmazfitNeoCoordinator | `"Amazfit Neo" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | - | Y | Y | - | - | Y | - | - | - | - |
| AMAZFITGTS2_MINI | AmazfitGTS2MiniCoordinator | `"Amazfit GTS2 mini" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| ZEPP_E | ZeppECoordinator | `"Zepp E" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTR2E | AmazfitGTR2eCoordinator | `"Amazfit GTR 2e" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITGTS2E | AmazfitGTS2eCoordinator | `"Amazfit GTS 2e" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITX | AmazfitXCoordinator | `"Amazfit X" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 4 langs | - |
| MIBAND6 | MiBand6Coordinator | `"Mi Smart Band 6" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | Y | Y | - | - | 22 langs | - |
| AMAZFITTREXPRO | AmazfitTRexProCoordinator | `"Amazfit T-Rex Pro" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 12 langs | - |
| AMAZFITPOP | AmazfitPopCoordinator | `"Amazfit Pop" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 21 langs | - |
| AMAZFITPOPPRO | AmazfitPopProCoordinator | `"Amazfit Pop Pro" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | - | - | Y | - | - | 21 langs | - |
| AMAZFITBIP3 | AmazfitBip3Coordinator | `"^Amazfit Bip 3$" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | - | - | 21 langs | - |
| AMAZFITBIP3PRO | AmazfitBip3ProCoordinator | `"Amazfit Bip 3 Pro" (case-insens.)` | BLE | REQUIRE_KEY | yes | Y | Y | Y | 10 | Y | Y | Y | Y | Y | Y | Y | - | - | 21 langs | - |

### 2.3 Huawei / Honor

Two abstract bases: `HuaweiLECoordinator extends AbstractBLEDeviceCoordinator` (bonding `NONE`) and `HuaweiBRCoordinator extends AbstractBLClassicDeviceCoordinator` (bonding `ASK`), both implementing `HuaweiCoordinatorSupplier`. Most capability methods delegate to a `HuaweiCoordinator` object (`huaweiCoordinator.supportsX(device)`), whose values come from **device-reported ability data stored at runtime**, hence `dyn` in the table. No auth key is requested in the UI for any of them (key negotiation is internal; bonding style is never REQUIRE_KEY). Note: HUAWEI_FREEBUDS5I (earbuds) is included in `devices/huawei/` and has no activity features.

| Enum | Coordinator | Discovery (name regex) | Transport | Bonding | Auth key | Act | HR | RT | Alm | Wx | Mus | Find | Slp | SpO2 | Str | Fw | Cal | Shot | Lang | Exp |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| HONORBAND3 | HonorBand3Coordinator | `"honor band 3-.*" (case-insens.)` | BLE | NONE | no | Y | Y | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORBAND4 | HonorBand4Coordinator | `"honor band 4-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORBAND5 | HonorBand5Coordinator | `"honor band 5-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBANDAW70 | HuaweiBandAw70Coordinator | `"(huawei band 3e-\|huawei band 4e-).*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND6 | HuaweiBand6Coordinator | `"huawei band 6-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGT | HuaweiWatchGTCoordinator | `"huawei watch gt-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND2PRO | HuaweiBand2ProCoordinator | `"(huawei band 2-\|huawei band 2 pro-).*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND3PRO | HuaweiBand3ProCoordinator | `"(huawei band 3-\|huawei band 3 pro-).*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND4PRO | HuaweiBand4ProCoordinator | `"(huawei band 4-\|huawei band 4 pro-).*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGT2 | HuaweiWatchGT2Coordinator | `"(huawei watch gt 2-\|huawei watch gt 2 pro-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGT2E | HuaweiWatchGT2eCoordinator | `"huawei watch gt 2e-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEITALKBANDB6 | HuaweiTalkBandB6Coordinator | `"huawei b6-.*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND7 | HuaweiBand7Coordinator | `"huawei band 7-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORBAND6 | HonorBand6Coordinator | `"honor band 6-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORBAND7 | HonorBand7Coordinator | `"honor band 7-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORMAGICWATCH2 | HonorMagicWatch2Coordinator | `"honor magicwatch 2-.*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORWATCHGS3 | HonorWatchGS3Coordinator | `"honor watch gs 3-.*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HONORWATCHGSPRO | HonorWatchGSProCoordinator | `"honor watch gs pro-.*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHD2 | HuaweiWatchD2Coordinator | `"(huawei watch d2-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGT3 | HuaweiWatchGT3Coordinator | `"(huawei watch gt 3-\|huawei watch gt 3 pro-\|huawei watch gt 3 se-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGT4 | HuaweiWatchGT4Coordinator | `"(huawei watch gt 4-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGT5 | HuaweiWatchGT5Coordinator | `"(huawei watch gt 5-\|huawei watch gt 5 pro-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGTRUNNER | HuaweiWatchGTRunnerCoordinator | `"(huawei watch gt runner-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHGTCYBER | HuaweiWatchGTCyberCoordinator | `"(huawei watch gt cyber-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND8 | HuaweiBand8Coordinator | `"huawei band 8-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIBAND9 | HuaweiBand9Coordinator | `"huawei band 9-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | Y |
| HUAWEIWATCHFIT | HuaweiWatchFitCoordinator | `"huawei watch fit-.*" (case-insens.)` | BLE | NONE | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHFIT2 | HuaweiWatchFit2Coordinator | `"(huawei watch fit 2-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCHFIT3 | HuaweiWatchFit3Coordinator | `"(huawei watch fit 3-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | Y |
| HUAWEIWATCHULTIMATE | HuaweiWatchUltimateCoordinator | `"(huawei watch ultimate-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCH3 | HuaweiWatch3Coordinator | `"(huawei watch 3-\|huawei watch 3 pro-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEIWATCH4PRO | HuaweiWatch4ProCoordinator | `"(huawei watch 4-\|huawei watch 4 pro-).*" (case-insens.)` | BT Classic | ASK | no | Y | dyn | - | dyn | dyn | dyn | - | Y | dyn | - | - | dyn | - | dyn | - |
| HUAWEI_FREEBUDS5I | HuaweiFreebuds5iCoordinator | `"huawei freebuds 5i.*" (case-insens.)` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - | - | - |

### 2.4 Garmin

`GarminCoordinator extends AbstractBLEDeviceCoordinator`; all 55 models are BLE, bonding `ASK`, no auth key; discovery is an exact per-model name regex (some also match a `UAT-nnnn` pre-release name). Capability flags are identical across models (activity, HR, realtime, weather, find device, SpO2, stress, firmware install true; alarms 0, calendar false, music false, screenshots false); only `isExperimental` differs per model. VIVOMOVE_HR is the older `vivomovehr` implementation but is enumerated alongside.

| Enum | Coordinator | Discovery (name regex) | Transport | Bonding | Auth key | Act | HR | RT | Alm | Wx | Mus | Find | Slp | SpO2 | Str | Fw | Cal | Shot | Lang | Exp |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| VIVOMOVE_HR | GarminVivomoveHrCoordinator | `"^vívomove HR$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_ENDURO_3 | GarminEnduro3Coordinator | `"^Enduro 3$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_EPIX_PRO | GarminEpixProCoordinator | `"^EPIX PRO - \\d+mm$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_5 | GarminFenix5Coordinator | `"^fenix 5$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_5_PLUS | GarminFenix5PlusCoordinator | `"^fenix 5 Plus$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | Y |
| GARMIN_FENIX_5X_PLUS | GarminFenix5XPlusCoordinator | `"^fenix 5X Plus$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | Y |
| GARMIN_FENIX_6 | GarminFenix6Coordinator | `"^fenix 6$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_6_SAPPHIRE | GarminFenix6SapphireCoordinator | `"^fenix 6 Sapphire$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_6S_PRO | GarminFenix6SProCoordinator | `"^fenix 6S Pro$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_6S_SAPPHIRE | GarminFenix6SSapphireCoordinator | `"^fenix 6S Sapphire$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_7 | GarminFenix7Coordinator | `"^fenix 7$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_7S | GarminFenix7SCoordinator | `"^fenix 7S$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_7X | GarminFenix7XCoordinator | `"^fenix 7X$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_7_PRO | GarminFenix7ProCoordinator | `"^fenix 7 Pro$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FENIX_8 | GarminFenix8Coordinator | `"^fenix 8( - [\\d+]+mm)?$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_55 | GarminForerunner55Coordinator | `"^Forerunner 55$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_165 | GarminForerunner165Coordinator | `"^Forerunner 165$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_235 | GarminForerunner235Coordinator | `"^Forerunner 235$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_245 | GarminForerunner245Coordinator | `"^Forerunner 245$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_245_MUSIC | GarminForerunner245MusicCoordinator | `"^Forerunner 245 Music$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | Y |
| GARMIN_FORERUNNER_255 | GarminForerunner255Coordinator | `"^Forerunner 255$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_255_MUSIC | GarminForerunner255MusicCoordinator | `"^Forerunner 255 Music$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_255S | GarminForerunner255SCoordinator | `"^Forerunner 255S$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_255S_MUSIC | GarminForerunner255SMusicCoordinator | `"^Forerunner 255S Music$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_265 | GarminForerunner265Coordinator | `"^Forerunner 265$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_265S | GarminForerunner265SCoordinator | `"^(Garmin )?Forerunner 265[sS]$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_620 | GarminForerunner620Coordinator | `"^Forerunner 620$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_955 | GarminForerunner955Coordinator | `"^Forerunner 955$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_FORERUNNER_965 | GarminForerunner965Coordinator | `"^Forerunner 965\|UAT-4315$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_SWIM_2 | GarminSwim2Coordinator | `"^Swim 2$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT | GarminInstinctCoordinator | `"^Instinct$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_SOLAR | GarminInstinctSolarCoordinator | `"^Instinct (Solar\|Dual Power)$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_2 | GarminInstinct2Coordinator | `"^Instinct 2$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_2S | GarminInstinct2SCoordinator | `"^Instinct 2S$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_2S_SOLAR | GarminInstinct2SSolarCoordinator | `"^Instinct 2S Solar$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_2X_SOLAR | GarminInstinct2XSolarCoordinator | `"^Instinct 2X Sol(ar)?$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_2_SOLAR | GarminInstinct2SolarCoordinator | `"^Instinct 2 Solar$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_2_SOLTAC | GarminInstinct2SolTacCoordinator | `"^Instinct 2 SolTac$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_INSTINCT_CROSSOVER | GarminInstinctCrossoverCoordinator | `"^Instinct Crossover$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOMOVE_STYLE | GarminVivomoveStyleCoordinator | `"^vívomove Style$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOMOVE_TREND | GarminVivomoveTrendCoordinator | `"^vívomove Trend$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU | GarminVenuCoordinator | `"^Venu$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_SQ | GarminVenuSqCoordinator | `"^Venu Sq$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_SQ_2 | GarminVenuSq2Coordinator | `"^Venu Sq 2$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_2 | GarminVenu2Coordinator | `"^Venu 2$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_2S | GarminVenu2SCoordinator | `"^Venu 2S$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_2_PLUS | GarminVenu2PlusCoordinator | `"^Venu 2 Plus$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_3 | GarminVenu3Coordinator | `"^Venu 3$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VENU_3S | GarminVenu3SCoordinator | `"^Venu 3S\|UAT-4261$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOACTIVE_3 | GarminVivoActive3Coordinator | `"^vívoactive *3$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOACTIVE_4 | GarminVivoActive4Coordinator | `"^vívoactive 4$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOACTIVE_4S | GarminVivoActive4SCoordinator | `"^vívoactive 4S$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOACTIVE_5 | GarminVivoActive5Coordinator | `"^vívoactive 5$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOSMART_5 | GarminVivosmart5Coordinator | `"^vívosmart 5$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |
| GARMIN_VIVOSPORT | GarminVivosportCoordinator | `"^vívosport$"` | BLE | ASK | no | Y | Y | Y | 0 | Y | - | Y | Y | Y | Y | Y | - | - | - | - |

## 3. All other devices (compact)

| Family | Enum | Coordinator | Discovery | Transport | Bonding | Auth | Act | HR | RT | Alm | Wx | Mus | Find | Slp | SpO2 | Str | Fw | Cal | Exp |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Sensors/scales/misc | UNKNOWN | UnknownDeviceCoordinator | custom supports(): return false; | BLE+Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | ROIDMI | Roidmi1Coordinator | custom supports(): try { final String name = candidate.getName(); if (name != null && name.contains("睿米车载蓝牙播放 | BT Classic | BOND | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | ROIDMI3 | Roidmi3Coordinator | custom supports(): try { final String name = candidate.getName(); if (name == null) { return false; } if (nam | BT Classic | BOND | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MISMARTSCALE | MiSmartScaleCoordinator | `"MI SCALE2"` | BLE | NONE | no | Y | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MICOMPOSITIONSCALE | MiCompositionScaleCoordinator | `"MIBCS\|MIBFS" (case-insens.)` | BLE | dyn(super.BONDING_STYLE_NONE) | no | Y | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MIJIA_LYWSD02 | MijiaLywsd02Coordinator | `"LYWSD02\|LYWSD02MMC"` | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MIJIA_LYWSD03 | MijiaLywsd03Coordinator | `"LYWSD03MMC"` | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MIJIA_XMWSDJ04 | MijiaXmwsdj04Coordinator | `"XMWSDJ04MMC"` | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MIJIA_MHO_C303 | MijiaMhoC303Coordinator | `"MHO-C303"` | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | ITAG | ITagCoordinator | `"itag.*" (case-insens.)` | BLE | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Sensors/scales/misc | IKEA_IDASEN | IdasenCoordinator | `"Desk 1000" (case-insens.)` | BLE | BOND | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | NUTMINI | NutCoordinator | `"nut.*" (case-insens.)` | BLE | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Sensors/scales/misc | VIBRATISSIMO | VibratissimoCoordinator | `"Vibratissimo.*"` | BLE | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Sensors/scales/misc | SONY_SWR12 | SonySWR12DeviceCoordinator | `".*swr12.*" (case-insens.)` | BLE | ASK | no | Y | Y | Y | 5 | - | - | - | Y | - | - | - | - | - |
| Sensors/scales/misc | LIVEVIEW | LiveviewCoordinator | `"LiveView.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Sensors/scales/misc | UM25 | UM25Coordinator | custom supports(): if(!"UM25C".equals(candidate.getName())) return false; for(ParcelUuid service : candidate. | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | DOMYOS_T540 | DomyosT540Coordinator | `"Domyos-TC-9610.*"` | BLE | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Sensors/scales/misc | VESC | VescCoordinator | custom supports(): if(!candidate.getName().toLowerCase().contains("vesc")){ return false; } ParcelUuid[] uuid | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | BINARY_SENSOR | BinarySensorCoordinator | custom supports(): for(ParcelUuid service : candidate.getServiceUuids()){ if(service.getUuid().toString().equ | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | FLIPPER_ZERO | FlipperZeroCoordinator | custom supports(): if(candidate.supportsService(UUID.fromString("00003082-0000-1000-8000-00805f9b34fb"))){ re | BLE | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | SUPER_CARS | SuperCarsCoordinator | `"QCAR-.*"` | BLE+Classic | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | SOFLOW_SO6 | SoFlowCoordinator | `"SoFlow-.*"` | BLE | NONE | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Sensors/scales/misc | FEMOMETER_VINCA2 | FemometerVinca2DeviceCoordinator | `"BM-Vinca2"` | BLE+Classic | NONE | no | Y | - | - | 1 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | PIXOO | PixooCoordinator | `"Pixoo(-.+)?"` | BLE | ASK | no | - | - | - | 10 | Y | - | - | - | - | - | Y | - | - |
| Sensors/scales/misc | SCANNABLE | ScannableDeviceCoordinator | custom supports(): return false; | BLE | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | CYCLING_SENSOR | CyclingSensorCoordinator | custom supports(): return candidate.supportsService(CyclingSensorSupport.UUID_CYCLING_SENSOR_SERVICE); | BLE | NONE | no | Y | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | BLE_GATT_CLIENT | BleGattClientCoordinator | custom supports(): return false; | BLE | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Sensors/scales/misc | MARSTEK_B2500 | MarstekB2500DeviceCoordinator | `"HM_B2500_.*"` | BLE+Classic | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | Y |
| Sensors/scales/misc | TEST | TestDeviceCoordinator | custom supports(): return false; | BLE+Classic | ASK | no | dyn | dyn | dyn | 5 | dyn | dyn | dyn | dyn | dyn | dyn | dyn | dyn | - |
| Pebble | PEBBLE | PebbleCoordinator | `"Pebble.*"` | BT Classic | ASK | no | Y | dyn | - | 0 | Y | Y | Y | Y | - | - | Y | Y | - |
| Earbuds/headphones | REDMIBUDS5PRO | RedmiBuds5ProCoordinator | `"Redmi Buds 5 Pro"` | BLE+Classic | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | NOTHING_EAR1 | Ear1Coordinator | `"Nothing ear (1)", Pattern.LITERAL` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | NOTHING_EAR2 | Ear2Coordinator | `"Ear (2)", Pattern.LITERAL` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | NOTHING_EAR_STICK | EarStickCoordinator | `"Ear (stick)", Pattern.LITERAL` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | NOTHING_CMF_BUDS_PRO_2 | CmfBudsPro2Coordinator | `"^CMF Buds Pro 2$"` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | GALAXY_BUDS_PRO | GalaxyBudsProDeviceCoordinator | `"Galaxy Buds Pro \\(.*"` | BT Classic | BOND | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | GALAXY_BUDS_LIVE | GalaxyBudsLiveDeviceCoordinator | `"Galaxy Buds Live \\(.*"` | BT Classic | BOND | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | GALAXY_BUDS | GalaxyBudsDeviceCoordinator | `"Galaxy Buds \\(.*"` | BT Classic | BOND | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | GALAXY_BUDS2 | GalaxyBuds2DeviceCoordinator | `"(Galaxy )?Buds2( \\(.*)?"` | BT Classic | BOND | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | GALAXY_BUDS2_PRO | GalaxyBuds2ProDeviceCoordinator | `"^(Galaxy )?Buds2 Pro.*"` | BT Classic | BOND | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WH_1000XM3 | SonyWH1000XM3Coordinator | `".*WH-1000XM3.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WF_SP800N | SonyWFSP800NCoordinator | `".*WF-SP800N.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WI_C100 | SonyWIC100Coordinator | `".*WI-C100.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WI_SP600N | SonyWISP600NCoordinator | `".*WI-SP600N.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WH_1000XM4 | SonyWH1000XM4Coordinator | `".*WH-1000XM4.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WF_1000XM3 | SonyWF1000XM3Coordinator | `".*WF-1000XM3.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WH_1000XM2 | SonyWH1000XM2Coordinator | `".*WH-1000XM2.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WF_1000XM4 | SonyWF1000XM4Coordinator | `".*WF-1000XM4.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_LINKBUDS | SonyLinkBudsCoordinator | `"^LinkBuds$"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_LINKBUDS_S | SonyLinkBudsSCoordinator | `".*LinkBuds S.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WH_1000XM5 | SonyWH1000XM5Coordinator | `".*WH-1000XM5.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WF_1000XM5 | SonyWF1000XM5Coordinator | `".*WF-1000XM5.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | Y |
| Earbuds/headphones | SONY_WF_C500 | SonyWFC500Coordinator | `".*WF-C500.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WF_C700N | SonyWFC700NCoordinator | `".*WF-C700N.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SOUNDCORE_LIBERTY3_PRO | SoundcoreLiberty3ProCoordinator | `"Soundcore Liberty 3 Pro"` | BLE+Classic | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SOUNDCORE_LIBERTY4_NC | SoundcoreLiberty4NCCoordinator | `"soundcore Liberty 4 NC"` | BLE+Classic | NONE | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SOUNDCORE_MOTION300 | SoundcoreMotion300Coordinator | `"soundcore Motion 300"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | MOONDROP_SPACE_TRAVEL | MoondropSpaceTravelCoordinator | `"Moondrop Space Travel"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | BOSE_QC35 | QC35Coordinator | `"Bose QC 35.*"` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | OPPO_ENCO_AIR | OppoEncoAirCoordinator | `"OPPO Enco Air", Pattern.LITERAL` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | OPPO_ENCO_AIR2 | OppoEncoAir2Coordinator | `"OPPO Enco Air2", Pattern.LITERAL` | BT Classic | ASK | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Earbuds/headphones | REALME_BUDS_T110 | RealmeBudsT110Coordinator | `"realme Buds T110", Pattern.LITERAL` | BT Classic | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Earbuds/headphones | SONY_WENA_3 | SonyWena3Coordinator | `"WNW-21A"` | BLE | BOND | no | Y | Y | - | SonyWena3Constants.ALARM_SLOTS | Y | Y | - | Y | - | Y | - | Y | - |
| Budget BLE trackers | HPLUS | HPlusCoordinator | `"HPLUS.*"` | BLE | NONE | no | Y | Y | Y | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | MAKIBESF68 | MakibesF68Coordinator | `"HPLUS.*"` | BLE | NONE | no | Y | Y | Y | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | EXRIZUK8 | EXRIZUK8Coordinator | `"iRun .*"` | BLE | NONE | no | Y | Y | Y | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | Q8 | Q8Coordinator | `"Q8.*"` | BLE | NONE | no | Y | Y | Y | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | SG2 | SG2Coordinator | `"HPLUS.*"` | BLE | ASK | no | Y | Y | Y | 3 | Y | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | NO1F1 | No1F1Coordinator | `"X-RUN.*\|MH30.*"` | BLE | NONE | no | Y | Y | - | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | TECLASTH30 | TeclastH30Coordinator | `"TECLAST_H[13]0.*\|H[13]-[ABCDEF0123456789]{4}"` | BLE | NONE | no | - | Y | Y | 3 | - | - | Y | - | - | - | - | - | - |
| Budget BLE trackers | Y5 | Y5Coordinator | `".*Y5.*"` | BLE | ASK | no | Y | Y | Y | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | XWATCH | XWatchCoordinator | `"XWatch.*"` | BLE | ASK | no | Y | - | - | 0 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | ZETIME | ZeTimeCoordinator | `"ZeTime.*"` | BLE | NONE | no | Y | Y | Y | 3 | Y | Y | Y | Y | - | - | - | - | - |
| Budget BLE trackers | ID115 | ID115Coordinator | custom supports(): if (candidate.supportsService(ID115Constants.UUID_SERVICE_ID115)) { return true; } return  | BLE | NONE | no | Y | - | - | 0 | - | - | - | Y | - | - | - | - | - |
| Budget BLE trackers | WATCH9 | Watch9DeviceCoordinator | custom supports(): String macAddress = candidate.getMacAddress().toUpperCase(); String deviceName = candidate | BLE | NONE | no | - | - | - | 3 | - | - | - | - | - | - | - | - | - |
| Budget BLE trackers | WATCHXPLUS | WatchXPlusDeviceCoordinator | custom supports(): String macAddress = candidate.getMacAddress().toUpperCase(); String deviceName = candidate | BLE | NONE | no | Y | Y | - | 3 | Y | - | - | Y | - | - | - | - | - |
| Budget BLE trackers | BFH16 | BFH16DeviceCoordinator | `"BFH-16.*"` | BLE | NONE | no | - | Y | Y | 3 | - | - | Y | - | - | - | - | - | - |
| Budget BLE trackers | MAKIBESHR3 | MakibesHR3Coordinator | `"Y808\|MAKIBES HR3"` | BLE | BOND | no | Y | Y | Y | 8 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | TLW64 | TLW64Coordinator | `"Smart Bee.*"` | BLE | ASK | no | Y | - | - | 3 | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | LEFUN | LefunDeviceCoordinator | custom supports(): if (ADVERTISEMENT_NAME.equals(candidate.getName())) { if (candidate.getServiceUuids().leng | BLE | NONE | no | Y | Y | Y | NUM_ALARM_SLOTS | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | VIVITAR_HR_BP_MONITOR_ACTIVITY_TRACKER | VivitarHrBpMonitorActivityTrackerCoordinator | custom supports(): return "IMP-2027".equals(candidate.getName()); | BLE | NONE | no | Y | Y | - | NUM_ALARM_SLOTS | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | BOHEMIC_SMART_BRACELET | BohemicSmartBraceletDeviceCoordinator | custom supports(): return ".bohemic".equals(candidate.getName()); | BLE | NONE | no | Y | Y | - | NUM_ALARM_SLOTS | - | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | SMAQ2OSS | SMAQ2OSSCoordinator | `"SMAQ2-.*\|SMA-Q2-OSS" (case-insens.)` | BLE | NONE | no | - | - | - | 0 | Y | Y | Y | - | - | - | - | - | - |
| Budget BLE trackers | FITPRO | FitProDeviceCoordinator | `"M6.*\|M4.*\|LH716\|Sunset 6\|Watch7\|Fit1900"` | BLE | ASK | no | Y | Y | Y | 8 | Y | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | COLACAO21 | ColaCao21Coordinator | `"ColaCao21"` | BLE | ASK | no | Y | - | Y | 8 | Y | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | COLACAO23 | ColaCao23Coordinator | `"ColaCao23"` | BLE | ASK | no | Y | - | Y | 8 | Y | - | Y | Y | - | - | - | - | - |
| Budget BLE trackers | HAMA_FIT6900 | HamaFit6900DeviceCoordinator | `"^Fit6900$"` | BLE | NONE | no | - | - | - | 5 | - | - | Y | - | - | - | - | - | - |
| Budget BLE trackers | B_AND_W_P_SERIES | BandWPSeriesDeviceCoordinator | `"LE_BWHP"` | BLE | ASK | no | - | - | - | 0 | - | - | - | - | - | - | - | - | - |
| Casio | CASIOECBS100 | CasioECBS100DeviceCoordinator | `"CASIO ECB-S100"` | BLE | BOND | no | - | - | - | 5 | - | - | - | - | - | - | - | - | - |
| Casio | CASIOGB6900 | CasioGB6900DeviceCoordinator | `"CASIO.*(6900B\|5600B\|STB-1000).*"` | BLE | LAZY | no | - | - | - | 5 | - | - | Y | - | - | - | - | - | - |
| Casio | CASIOGBX100 | CasioGBX100DeviceCoordinator | `pattern` | BLE | LAZY | no | Y | - | - | 4 | - | - | - | Y | - | - | - | - | - |
| Casio | CASIOGWB5600 | CasioGWB5600DeviceCoordinator | `"CASIO GW-B5600"` | BLE | BOND | no | - | - | - | 5 | - | - | - | - | - | - | - | - | - |
| Casio | CASIOGMWB5000 | CasioGMWB5000DeviceCoordinator | `"CASIO GMW-B5000"` | BLE | BOND | no | - | - | - | 5 | - | - | - | - | - | - | - | - | - |
| Bangle.js | BANGLEJS | BangleJSCoordinator | `"Bangle\\.js.*\|Pixl\\.js.*\|Puck\\.js.*\|MDBT42Q.*\|Espruino.*"` | BLE | ASK | no | Y | Y | Y | 10 | Y | - | Y | Y | - | - | - | Y | - |
| Fossil | FOSSILQHYBRID | QHybridCoordinator | custom supports(): for(ParcelUuid uuid : candidate.getServiceUuids()){ if(uuid.getUuid().toString().equals("3 | BLE | ASK | no | Y | dyn | - | dyn | dyn | - | Y | Y | dyn | - | - | - | - |
| PineTime/InfiniTime | PINETIME_JF | PineTimeJFCoordinator | `"Pinetime-JF.*\|InfiniTime.*"` | BLE | ASK | no | Y | Y | - | 0 | Y | Y | Y | Y | - | - | Y | - | - |
| WaspOS | WASPOS | WaspOSCoordinator | `"DS-D6.*\|K9.*\|PineTime.*\|P8.*"` | BLE | NONE | no | - | - | - | 0 | - | - | Y | - | - | - | - | - | - |
| Nothing CMF Watch | NOTHING_CMF_WATCH_PRO | CmfWatchProCoordinator | `"^Watch Pro$"` | BLE | REQUIRE_KEY | yes | Y | Y | - | 5 | Y | Y | Y | Y | Y | Y | Y | - | - |
| Nothing CMF Watch | NOTHING_CMF_WATCH_PRO_2 | CmfWatchPro2Coordinator | `"^CMF Watch Pro 2(-[A-Z0-9]{4})$"` | BLE | BOND | no | Y | Y | - | 5 | Y | Y | Y | Y | Y | Y | Y | - | - |
| AsteroidOS | ASTEROIDOS | AsteroidOSDeviceCoordinator | custom supports(): if (candidate.supportsService(AsteroidOSConstants.SERVICE_UUID)) return true; for (String  | BLE+Classic | ASK | no | - | - | - | 0 | Y | Y | Y | - | - | - | - | - | - |
| Withings | WITHINGS_STEEL_HR | WithingsSteelHRDeviceCoordinator | custom supports(): String name = candidate.getName(); if (name != null && (name.toLowerCase(Locale.ROOT).star | BLE+Classic | BOND | no | Y | Y | Y | 3 | - | - | - | Y | - | - | - | - | - |
| Colmi | COLMI_R02 | ColmiR02Coordinator | `"R02_.*"` | BLE | NONE | no | Y | Y | Y | 0 | - | - | Y | Y | Y | Y | - | - | - |
| Colmi | COLMI_R03 | ColmiR03Coordinator | `"R03_.*"` | BLE | NONE | no | Y | Y | Y | 0 | - | - | Y | Y | Y | Y | - | - | - |
| Colmi | COLMI_R06 | ColmiR06Coordinator | `"R06_.*"` | BLE | NONE | no | Y | Y | Y | 0 | - | - | Y | Y | Y | Y | - | - | - |
| Colmi | COLMI_R09 | ColmiR09Coordinator | `"R09_.*"` | BLE | NONE | no | Y | Y | Y | 0 | - | - | Y | Y | Y | Y | - | - | - |
| Colmi | COLMI_R10 | ColmiR10Coordinator | `"^COLMI R10_.*"` | BLE | NONE | no | Y | Y | Y | 0 | - | - | Y | Y | Y | Y | - | - | - |

Notes: `UNKNOWN`, `TEST` are internal. Pebble, Fossil Q Hybrid, Bangle.js, PineTime/InfiniTime, Colmi and AsteroidOS are included in the compact table above; custom `supports()` overrides (name or advertised-service logic) are shown as "custom supports()" in the Discovery column. Rows where Discovery reads `?` have neither a name regex nor an overriding `supports()` resolvable by the script and need manual inspection.

## 4. Xiaomi Smart Band 10 / 11 / 11 Pro and the closest relatives

**Search performed (per GB source snapshot, not hardware-verified):** case-insensitive grep over the entire repository (Java, XML resources in all locales, assets, changelogs, fastlane metadata, docs) for `band 10`, `band10`, `band 11`, `band11`, `miband10`, `miband11`, `smart band 10/11`, `band 11 pro`, plus model-string patterns (`M2345B1` etc.).

- **Xiaomi Smart Band 10: NOT present** anywhere in the snapshot (no enum entry, coordinator, name regex, string resource, or changelog mention).
- **Xiaomi Smart Band 11: NOT present.**
- **Xiaomi Smart Band 11 Pro: NOT present.**
- The only hits for "band 10/11"-like text are unrelated (Huawei Band names, Soundcore EQ band indices). Snapshot is v0.83.0 (2024-12-22), which predates these devices.
- Closest relatives (both `extends XiaomiCoordinator`, transport **BT Classic / SPP** via `XiaomiSppSupport`, bonding `REQUIRE_KEY` i.e. auth key required, experimental=true, same capability set as the Xiaomi base):
  - `MIBAND9` -> `MiBand9Coordinator`, discovery regex `^Xiaomi Smart Band 9 [0-9A-F]{4}$` (string `devicetype_miband9` = "Xiaomi Smart Band 9"; icon reuses `ic_device_miband6`).
  - `MIBAND9PRO` -> `MiBand9ProCoordinator`, discovery regex `^Xiaomi Smart Band 9 Pro [0-9A-F]{4}$` (string `devicetype_miband9pro` = "Xiaomi Smart Band 9 Pro").
  - Changelog: "Experimental support for Xiaomi Smart Band 9" (0.80.x), "Initial support for Xiaomi Smart Band 9 Pro" (0.81.x). A code comment in `SleepDetailsParser` references Band 9 FW 2.3.93, HW `M2345B1` (the only hardware model string for these devices in the snapshot).
  - Also related: `MIBAND8PRO` (`^Xiaomi Smart Band 8 Pro [0-9A-F]{4}$`, BT Classic) and `MIBAND8`/`MIBAND8ACTIVE` (BLE).
- Implication for WearBridge (inference, not verified): Band 10/11 would most likely follow the Band 9 pattern (name `Xiaomi Smart Band N XXXX`, SPP transport, 32-hex auth key); the Xiaomi regexes would need extending and the protocol must be tested on real hardware.
