# Gadgetbridge generic BLE layer, Huami/Zepp OS, Huawei, Garmin: reverse-engineering notes

Source: `/home/user/freeyourgadget/gadgetbridge`, HEAD a0948ee (v0.83.0, 2024-12-22), AGPL-3.0. Read-only. Notes are in my own words.

Path shorthand: `GB/` = `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/`.
Line numbers refer to that snapshot.

Evidence tags: **CONFIRMED-SRC** (read directly in code, file:line given), **INFERRED** (deduced from code or Android behaviour, not proven by a comment/test), **UNKNOWN** (not determinable from this tree).

---------------------------------------------------------------------------------------------------

# PART 1. Gadgetbridge generic BLE layer (`GB/service/btle/`)

## 1.1 Class map

| Class | Role |
|---|---|
| `BtLEQueue` (828 lines) | One per connected device. Owns `BluetoothGatt`, optional `BluetoothGattServer`, the transaction `LinkedBlockingQueue`, and the single dispatcher thread. |
| `Transaction` / `TransactionBuilder` | An ordered list of `BtLEAction`s plus an optional per-transaction `GattCallback`. Builder is single use (`queue()` throws on reuse, `TransactionBuilder.java:153-156`). |
| `BtLEAction` + `actions/*` | Individual GATT operations. Each declares `expectsResult()`. |
| `GattCallback` / `AbstractGattCallback` | Interface mirroring `BluetoothGattCallback` but returning `boolean` for "handled". |
| `AbstractBTLEDeviceSupport` | Base class for per-family `DeviceSupport`. Implements `GattCallback`, owns the queue and the UUID -> characteristic map. |
| `AbstractBTLEOperation` | A multi-transaction procedure (e.g. activity fetch, init). Acts as the transaction's `GattCallback`. |
| `BLEScanService` | Foreground service that scans for devices in `WAITING_FOR_SCAN` state. |
| `GB/util/BondingUtil` | Bonding and CompanionDeviceManager flow. |
| `GB/service/btbr/*` | Newer BR/EDR RFCOMM queue (`BtBRQueue`). |
| `GB/service/btclassic/BtClassicIoThread`, `GB/service/serial/*` | Older RFCOMM path. |

## 1.2 BtLEQueue: serialisation and waiting

CONFIRMED-SRC:

* Single worker thread named "Gadgetbridge GATT Dispatcher" (`BtLEQueue.java:90`). It blocks on `mTransactions.take()` (`:98`).
* The queue holds `AbstractTransaction`s: either `Transaction` (client GATT) or `ServerTransaction` (GATT server role, `:119-144`).
* Per action (`:154-190`):
  1. Optional pause: while a `WriteAction` is next and `mPauseTransaction` is set, sleep in 100 ms steps (`:158-166`).
  2. Remember `mWaitCharacteristic = action.getCharacteristic()` and create `mWaitForActionResultLatch = new CountDownLatch(1)` (`:~170`).
  3. `action.run(gatt)`. If it returns `false`, log and abandon the rest of the transaction (`:~196`). The queue then moves on to the next transaction. There is no disconnect and no retry.
  4. If `run` returned true and `expectsResult()` is true, call `mWaitForActionResultLatch.await()` (`:181`).
* The latch is released from the Bluetooth callback thread. `checkWaitingCharacteristic()` (`:703-721`) counts down only if the callback's characteristic UUID equals `mWaitCharacteristic`. A mismatch is logged as an error ("mismatched characteristic") and the latch is NOT released. Descriptor callbacks match via `descriptor.getCharacteristic()`.
* Any callback with `status != GATT_SUCCESS` sets `mAbortTransaction = true` (`:706-709`). Remaining actions of the current transaction are skipped, but the next queued transaction still runs.
* `onMtuChanged` releases the latch unconditionally, ignoring status (`:599-612`).
* Connection gating: if the device state is not "connected" when a transaction is dequeued, the thread blocks on `mConnectionLatch.await()` (`:101-112`). That latch is counted down only in `onServicesDiscovered` with `GATT_SUCCESS` (`:~566-578`). On a non-success discovery status, GB only logs it (`:~577`).
* Timeouts: **there are none.** Both `await()` calls (`:111`, `:181`) are untimed. `grep -i timeout` over `btle/*.java` and `btle/actions/*.java` returns nothing. A lost callback blocks the queue until a disconnect. `handleDisconnected` (`:329-358`) clears the queue, sets abort flags and counts down both latches. Application-level timeouts exist only in some device code (not generic). UNKNOWN whether any family implements its own watchdog; I did not enumerate them.
* On `InterruptedException` the loop continues. On any other `Throwable` the thread logs "Queue Dispatch Thread died", sets `mCrashed`, and exits permanently (`:~192-203`; `mCrashed = true` at `:198`).
* `add()` appends. `insert()` rebuilds the queue so the new transaction runs next, but after the currently executing transaction (`:440-452`). `abortCurrentTransaction()` sets the abort flag and releases the latch (`:416-420`). `AbstractBTLEDeviceSupport.performImmediately()` (`:251`) wraps `insert()`; `performInitialized()` (`:198-215`) connects if needed and queues an init transaction guarded by `CheckInitializedAction`.

INFERRED:

* `RequestConnectionPriorityAction.expectsResult()` returns true, but `BtLEQueue` never overrides `onConnectionUpdated`, so nothing counts the latch down (`actions/RequestConnectionPriorityAction.java:~30`; grep for `onConnectionUpdated` finds no handler). Only `TransactionBuilder.requestConnectionPriority` references it and no device code calls it in this tree, so the bug is dormant. WearBridge must not copy this pattern.
* `WriteAction.expectsResult()` is hard-coded true, even for write-without-response characteristics. A source TODO says returning false "leads to timing issues" (`actions/WriteAction.java:49`). Android still delivers `onCharacteristicWrite` for no-response writes (INFERRED from Android API behaviour). `WriteAction` does not call `setWriteType`, so the type comes from the characteristic's default (UNKNOWN which default applies for characteristics with both properties).

## 1.3 TransactionBuilder and actions

`TransactionBuilder.java` methods: `read`, `write`, `writeChunkedData(char, data, chunkSize)`, `requestMtu`, `requestConnectionPriority`, `bond`, `notify`, `wait(ms)`, `run(FunctionAction)`, `add(BtLEAction)`, `setCallback`, `queue`. A null characteristic is logged and silently skipped (`:~48-83`).

| Action | `expectsResult` | Behaviour (CONFIRMED-SRC) |
|---|---|---|
| `ReadAction` | true | `readCharacteristic` only if `PROPERTY_READ`. |
| `WriteAction` | true | `setValue` + `writeCharacteristic` if `PROPERTY_WRITE` or `PROPERTY_WRITE_NO_RESPONSE`. |
| `NotifyAction` | true only if a descriptor was written | `setCharacteristicNotification`, then write CCCD `00002902-0000-1000-8000-00805f9b34fb` with ENABLE_NOTIFICATION if char has NOTIFY, else ENABLE_INDICATION if INDICATE, else no descriptor write. API 33+ uses `writeDescriptor(desc, value)` and checks the return code; older uses `setValue` + `writeDescriptor`. (`actions/NotifyAction.java:~60-125`; CCCD UUID `GattDescriptor.java:27`). |
| `RequestMtuAction` | true | `gatt.requestMtu(n)`. Released by `onMtuChanged`. |
| `RequestConnectionPriorityAction` | true (see bug above) | `gatt.requestConnectionPriority`. |
| `WaitAction` | false | `Thread.sleep(ms)` ON the dispatcher thread. Builder javadoc calls it "usually a bad idea" (`TransactionBuilder.java:~100`). |
| `FunctionAction`, `PlainAction` subclasses | false | Run inline: `SetProgressAction` (notification and progress broadcast), `SetDeviceStateAction`, `SetDeviceBusyAction`, `BondAction`, `AbortTransactionAction`/`CheckInitializedAction` (drop remaining actions if device already initialised). |
| `ConditionalWriteAction`, `AbstractGattListenerWriteAction` | per WriteAction | Write that can be skipped or can install a new callback as the last action (`GattListenerAction`, `BtLEQueue.java:~172`). |
| `BondAction` | false | Calls `BondingUtil.tryBondThenComplete` from inside a transaction (`actions/BondAction.java:~60`). |

Service-level generic: `AbstractBTLEDeviceSupport.getCharacteristic(uuid)` only returns characteristics from services registered with `addSupportedService` (`:301-340`). Anything else is discarded, so a missing service registration yields null characteristics (builder then silently skips them).

## 1.4 GattCallback dispatch

CONFIRMED-SRC (`BtLEQueue.java:477-730`):

* `InternalGattCallback` extends `BluetoothGattCallback`. `getCallbackToUse()` returns the current transaction callback if set, else the external one (the device support).
* The transaction callback is installed when a transaction starts: if `mImplicitGattCallbackModify` (default set from `AbstractBTLEDeviceSupport.getImplicitCallbackModify()`, default **false**, `:133`) OR the transaction explicitly called `setCallback`, then it is replaced, even with null (`BtLEQueue.java:~140-143`). Many older supports override to true; Huami does (`HuamiSupport.java:4350`).
* `reset()` nulls the transaction callback on disconnect (`:727-732`).
* Events from a stale `BluetoothGatt` instance are ignored (`checkCorrectGattInstance`, `:~455-462`), unless `mBluetoothGatt == null`, in which case the new instance is adopted (`:~518-522`).
* `AbstractBTLEDeviceSupport` forwards read/write/changed/descriptor callbacks to registered `AbstractBleProfile`s (`:~380-440`), `onMtuChanged` just stores the MTU (`:442`, default 23 at `:60`).
* On `onServicesDiscovered` success the support builds the characteristic map, then if device state is below `INITIALIZING` it builds and queues `initializeDevice(builder)` (`AbstractBTLEDeviceSupport.java:357-372`).
* `BluetoothGattServer` callbacks (`InternalGattServerCallback`, `:735-828`) are filtered by device address and answered by `sendResponse` if `getSendWriteRequestResponse()` is true (default true, `:146`; Huami overrides to false, `HuamiSupport.java:4355`).

## 1.5 Connection, autoConnect, reconnection

CONFIRMED-SRC:

* `connect()` (`BtLEQueue.java:~246-300`): ignore if already connected; if an old `BluetoothGatt` exists, `disconnect()` it first ("Tribal knowledge says you're better off not reusing existing BluetoothGatt connections", `:260`). Then `cancelDiscovery()` (`:267`), `getRemoteDevice(mac)`, and `connectGatt(context, false, callback, TRANSPORT_LE)` on API 23+ (`:286-290`). The `autoConnect` argument is hard-coded **false**; the comment says true "doesn't really work ... too often connection problems" (`:286`).
* On `STATE_CONNECTED`: if `gatt.getServices()` is non-empty (cached), skip discovery and call `onServicesDiscovered` directly; otherwise post `discoverServices()` to the **main looper** "appears to fix Samsung connection problems" (`:534-552`).
* `disconnect()` calls `gatt.disconnect()` then `gatt.close()` and nulls the field (`:307-326`).
* On `STATE_DISCONNECTED` -> `handleDisconnected(status)` (`:329-358`): reset callback, clear queue, abort flags, release latches, set `NOT_CONNECTED`. If auto-reconnect is enabled, `maybeReconnect()` (`:363-379`) either:
  * (scan mode, `scanReconnect`) sets state `WAITING_FOR_SCAN` and returns (`:365-369`), or
  * calls `mBluetoothGatt.connect()` on the retained gatt object (this is the effective "autoConnect" path) and sets `WAITING_FOR_RECONNECT` (`:371-376`). If it returns false the gatt is closed and the next attempt starts clean.
* Scan-before-reconnect (opt-in via `GBPrefs.RECONNECT_SCAN_KEY`, default false, `GBPrefs.java:63,89`):
  * `DeviceCommunicationService` starts `BLEScanService` (`:545-549`).
  * `BLEScanService.restartScan` builds one `ScanFilter.setDeviceAddress(mac)` per device in `WAITING_FOR_SCAN`, `SCAN_MODE_LOW_POWER`, and restarts scanning every 5 minutes (`DELAY_SCAN_RESTART`, `BLEScanService.java:71, 370-420`). No filters -> scan stops.
  * A found device triggers `EVENT_DEVICE_FOUND`; `DeviceCommunicationService` receiver (`:~422-470`) connects unless the coordinator is non-connectable (then RSSI, debounce and "unseen" preferences apply).
* Alarm-based retry for `WAITING_FOR_RECONNECT`: `AutoConnectIntervalReceiver` starts `mDelay = 4`, doubles before use (so first retry = 8 s) and caps at 64 s, using `AlarmManager.setAndAllowWhileIdle`. Reset to 4 when all devices initialised (`service/receivers/AutoConnectIntervalReceiver.java:~42-90`).
* Connect-back: `BluetoothConnectReceiver` listens for ACL connect from the device and reconnects if state is `WAITING_FOR_RECONNECT`/`WAITING_FOR_SCAN` or the per-device "connect back" pref is set (`externalevents/BluetoothConnectReceiver.java:64-76`).
* Status 133 / GATT errors: **not specially handled.** `grep` for `133` and `GATT_ERROR` in `service/` finds no BLE hit. The status code is only logged (`getStatusString`, `BtLEQueue.java:724`). Disconnect with any status goes through the same reconnect path. There is no retry-with-delay, no gatt cache refresh (no reflection `refresh()` call in btle), and no scan-then-connect on error 133 other than the user-enabled scan mode. UNKNOWN whether device-specific code works around 133; not grep-able generically.
* Huami (and Huawei, Sony, PineTime, etc.) override `useAutoConnect()` to true. This flag only enables the `DeviceCommunicationService` receivers (`DeviceCommunicationService.java:485`); it does not change the `connectGatt` argument.

## 1.6 Bonding, pairing, CompanionDeviceManager

CONFIRMED-SRC (`GB/util/BondingUtil.java`):

* Coordinator exposes a bonding style (`DeviceCoordinator.java:84-105`): NONE, BOND, ASK (default in `AbstractDeviceCoordinator.java:442`), REQUIRE_KEY (user-supplied auth key; used by almost all Huami post-Mi Band 3), LAZY.
* `initiateCorrectBonding` (`:181-209`): NONE/LAZY do nothing; ASK shows a dialog ("pair or just connect"); otherwise `tryBondThenComplete`.
* `tryBondThenComplete` (`:355-393`): registers `ACTION_BOND_STATE_CHANGED` and device-changed receivers; if already `BOND_BONDING` toast and return; if `BOND_BONDED` and API >= 26, not Pebble 2, and context is an Activity then offer CDM association, else connect; if not bonded: CDM prompt (when context is an Activity and API >= 26), Pebble 2 special-case (connect first), else `device.createBond()` (`:215`). The FIXME at `:365` records that CDM can only be used from an Activity, so `BondAction` (global context) always falls back to plain `createBond`.
* CDM: `companionDeviceManagerBond` (`:296-325`) builds a `BluetoothDeviceFilter` for the MAC with `setSingleDevice(true)`; if the MAC is already in `getAssociations()` it goes straight to `createBond`. Activity result then calls `createBond` if not yet bonded (`:253-273`). User-facing dialog string ids: `companion_pairing_request_title/description`.
* After `BOND_BONDED`, connect is delayed 1 s (`DELAY_AFTER_BONDING`, `:60,136-146`) via `attemptToFirstConnect` -> `deviceService.connect(true)` ("first time" flag; Huami sets `needsAuth`, Huawei sets `firstConnection`). LE Pebble and some others deliberately do NOT auto-connect after bonding (`:103`).
* `stopBluetoothBonding` uses reflection (`cancelBondProcess`) to unstick a hung bond ("a bit hacky", `:327-337`).
* Pairing PIN dialog is the system dialog; GB only observes state broadcasts. UNKNOWN: whether GB ever calls `setPairingConfirmation`/`setPin`; none seen in `BondingUtil`.

## 1.7 BT Classic / BR-EDR paths

Two generations:

1. **Old**: `AbstractSerialDeviceSupport` (`GB/service/serial/`) delegates to a `GBDeviceIoThread` (transport) and a `GBDeviceProtocol` (encode/decode). `BtClassicIoThread` (`GB/service/btclassic/`):
   * `connect()` reads `btDevice.getUuids()` (SDP cache), bails if null, then `createRfcommSocketToServiceRecord(getUuidToConnect(uuids))`, default = `uuids[0]` (`BtClassicIoThread.java:149-159,198`). Secure (authenticated) socket; blocking `connect()`; streams opened.
   * `run()` loops `parseIncoming(inStream)` -> `protocol.decodeResponse` -> events. `IOException` ends the thread; `SocketTimeoutException` is ignored (`:103-141`). `write()` is `synchronized`, flushes, and swallows write errors (`:77-92`).
   * Device-specific subclass defines framing (`parseIncoming`) and the UUID choice. Pebble uses its own `PebbleIoThread` with a fixed SDP UUID (`PebbleIoThread.java:207`).
2. **New**: `AbstractBTBRDeviceSupport` + `BtBRQueue` (`GB/service/btbr/`), used by Huawei BR. Fixed service UUID passed to the constructor (`BtBRQueue.java:98-104,202`). `cancelDiscovery()` before connect (`:194`). Writes go through a `HandlerThread` ("Write Thread") executing transactions of `BtBRAction`s (`:109-174`); a "Read Thread" loops `InputStream.read(buffer)` and calls `SocketCallback.onSocketRead(bytes)` with each raw chunk (`:63-96`); `nRead == -1` is treated as an error; when the read loop exits the device is disconnected. Buffer size per family (Huawei: 1032, `HuaweiBRSupport.java:~42`). No framing or timeout in the queue; framing is the protocol's job. Not connected when a transaction arrives -> state `WAITING_FOR_RECONNECT` and the transaction is dropped (`:139-143`).

## 1.8 Standard GATT services used generically

CONFIRMED-SRC constants (`GattService.java`, `GattCharacteristic.java`, all `0000xxxx-0000-1000-8000-00805f9b34fb`):

| Service | UUID | Characteristics used |
|---|---|---|
| Generic Access | 1800 | name/appearance (read) |
| Generic Attribute | 1801 | |
| Immediate Alert | 1802 | Alert Level 2A06 (Huami find-band / call alert, `HuamiSupport.java:1676-1680`) |
| Current Time | 1805 | Current Time 2A2B, Local Time Info 2A0F |
| Device Information | 180A | standard 2A2x strings (profile `deviceinfo`) |
| Battery | 180F | Battery Level 2A19 (profile `battery`) |
| Heart Rate | 180D | Measurement 2A37 (notify), Control Point 2A39 (profile `heartrate`; Huami writes `0x15 <mode> <on>` to 2A39, `HuamiSupport.java:590-593`) |
| Alert Notification | 1811 | New Alert 2A46 |
| HID | 1812 | listed as supported by Huawei LE init only |

Profiles live in `btle/profiles/{alertnotification,battery,deviceinfo,healthThermometer,heartrate}`.

## 1.9 Design pitfalls the code works around or exposes

1. **One GATT op at a time.** Class javadoc of `BtLEAction` states the Bluedroid stack handles a single request at a time. Hence the single dispatcher plus latch (`BtLEAction.java:~8-15`). CONFIRMED-SRC.
2. **No timeouts / lost callbacks hang the queue.** See 1.2. CONFIRMED-SRC (absence). WearBridge needs per-op timeouts and a recovery policy.
3. **Do not reuse `BluetoothGatt`** after disconnect/reconnect problems: close and create a new one (`BtLEQueue.java:260`). Yet GB deliberately retains the gatt after a drop and calls `gatt.connect()`. Mixed strategy, with a "may not work" comment (`:339-343`).
4. **`autoConnect=true` is unreliable** (`:286`); the effective auto-reconnect is `gatt.connect()` on a kept object, backoff alarms, or scan-based.
5. **Samsung**: `discoverServices()` must be posted on the main looper (`:542`).
6. **Cached services**: skip discovery when `getServices()` is non-empty (`:536`). Risk: stale cache after firmware changes; GB has no cache clear. INFERRED.
7. **Stale callbacks**: events from old `BluetoothGatt` instances must be dropped (`:455-462`).
8. **Callback attribution**: waiting is keyed on characteristic UUID, not on operation id. If two characteristics collide or a callback arrives for another characteristic the wait hangs (`:703-721`). Use an op token.
9. **Notification enable**: CCCD must be written (not just `setCharacteristicNotification`); write NOTIFY vs INDICATE value according to properties; API 33 return codes differ (`NotifyAction`).
10. **Write ack even for no-response writes**, which forced `expectsResult=true` (`WriteAction.java:49`).
11. **MTU**: default 23; keep `mMTU` from `onMtuChanged`; Huami resets MTU to 23 bookkeeping before re-init "otherwise initialization will sometimes fail" and re-requests the previous MTU after reconnect (`HuamiSupport.java:380-384, 4188-4191`); Garmin uses `mtu-3` payload and requests 515 (`GarminSupport.java:148`).
12. **GATT server write responses**: standard requires a response; GB originally did not send one, so it is a per-device flag (`AbstractBTLEDeviceSupport.java:140-147`). Callback ownership likewise flagged (`getImplicitCallbackModify`, links to codeberg PR #2912/#2831 in javadoc `:121-146`).
13. **Bonding from a Service context cannot use CDM** (FIXME `BondingUtil.java:365`). Some devices must not be auto-connected after bond (LE Pebble/Pebble 2, `:103,387-389`).
14. **Bond state transitions**: handle BOND_NONE after BONDING failing, "already bonded" after `createBond` returns false, and stuck BONDING (`:216-247`, `:327-337`).
15. **Discovery must be cancelled before connect** (`:267`, `BtBRQueue.java:194`).
16. **Threads**: `WaitAction` sleeps on the dispatcher thread, blocking all callbacks' consumers; `onCharacteristicChanged` callbacks run on the Binder thread and call straight into device code (`InternalGattCallback`, no hop). INFERRED.
17. **Dispatcher thread death is terminal** (`mCrashed`, `:192-203`); the queue silently stops processing. WearBridge should supervise.
18. **Non-success `onServicesDiscovered` does not release the connection latch nor retry** (`:566-578`). The device would sit in CONNECTED state with queued work stalled. CONFIRMED-SRC (absence of handling).

---------------------------------------------------------------------------------------------------

# PART 2. Huami / Amazfit / Zepp OS

Files: `GB/devices/huami/` (coordinators, `HuamiService`, `Huami2021Service`), `GB/service/devices/huami/` (`HuamiSupport` 4358 lines, `Huami2021ChunkedEncoder/Decoder`, `operations/init/*`, `operations/fetch/*`), `GB/service/devices/huami/zeppos/` (`ZeppOsSupport`, `services/*`).

## 2.1 Discovery

* Coordinators match on the advertised device name via regex (`AbstractDeviceCoordinator.getSupportedDeviceName`, `:105-115`), e.g. `^Amazfit Bip 3$` (`devices/huami/amazfitbip3/AmazfitBip3Coordinator.java:45`), `Amazfit GTR 2` (`amazfitgtr2/AmazfitGTR2Coordinator.java:46`), Mi Band 6 `HuamiConst.MI_BAND6_NAME` (`miband6/MiBand6Coordinator.java:50`). No service-UUID scan filter for Huami was checked. UNKNOWN whether advertisement carries FEE0.
* Bonding style: `BONDING_STYLE_REQUIRE_KEY` in 24 coordinators under `devices/huami/` (every Huami post Mi Band 3: Mi Band 4/5/6, Bip S/U/U Pro/3/3 Pro/Lite, GTR/GTR 2/2e/Lite, GTS/GTS 2/2e, T-Rex/Pro, Verge Lite, Band 5, Neo, Zepp E, X, `ZeppOsCoordinator`). `HuamiCoordinator` exposes a pairing-key settings screen (`devicesettings_pairingkey`, `HuamiCoordinator.java:129`). Original Bip, Cor, Mi Band 2/3 do not appear in that list (use bond style default). CONFIRMED-SRC (grep). Zepp OS watches' key is user supplied (obtained out-of-band, e.g. from Zepp cloud; UNKNOWN in this repo how users obtain it).

## 2.2 GATT services and characteristics

CONFIRMED-SRC (`GB/devices/huami/HuamiService.java:28-61`, base `0000xxxx-0000-3512-2118-0009af100700`, i.e. a Huami 128-bit base; short ids in the xxxx field):

| Name | UUID |
|---|---|
| Mi Band service | `0000FEE0-0000-1000-8000-00805f9b34fb` |
| Mi Band 2 service | `0000FEE1-0000-1000-8000-00805f9b34fb` |
| Heart rate (standard) | 180D |
| Firmware service | `00001530-0000-3512-2118-0009af100700` |
| FW control / data | `00001531-...` / `00001532-...` |
| Notification (Mi Band svc) | `0000FF03-0000-1000-8000-00805f9b34fb` (`MiBandService.java:44`) |
| raw sensor control / data | `00000001-...` / `00000002-...` |
| 3 Configuration | `00000003-...` |
| 4 Activity fetch control | `00000004-...` (named UNKNOWN_CHARACTERISTIC4; used as fetch control in `AbstractFetchOperation`) |
| 5 Activity data | `00000005-...` |
| 6 Battery | `00000006-...` |
| 7 Realtime steps | `00000007-...` |
| 8 User settings | `00000008-...` |
| 9 Auth (comment: "service uuid fee1") | `00000009-...` |
| Workout | `0000000f-...` |
| Device event | `00000010-...` |
| Audio / audio data | `00000012-...` / `00000013-...` |
| Chunked transfer (legacy) | `00000020-...` |
| Chunked 2021 write / read | `00000016-...` / `00000017-...` |
| Zepp OS file transfer v3 | `00000023-...` |

Which service holds which characteristic is not recorded in code beyond the "fee1" comment (INFERRED: 0009 auth under FEE1; others under FEE0). `HuamiSupport` registers GAP, GATT, HR, Immediate Alert, Device Info, Alert Notification, FEE0, FEE1 and the firmware service (`HuamiSupport.java:355-364`).

## 2.3 Legacy authentication (CONFIRMED-SRC, `operations/init/InitOperation.java`)

Constants (`HuamiService.java:82-115`): send key 0x01; request random 0x02; send encrypted number 0x03; response marker 0x10; success 0x01; fail 0x04; default `AUTH_BYTE` 0x08.

Per-device flags (`HuamiSupport.java:421-427`): `getAuthFlags()` default 0x08 (`AUTH_BYTE`), `getCryptFlags()` default 0x00. Overrides: Mi Band 3 authFlags 0x00 (`miband3/MiBand3Support.java:40`); `cryptFlags = 0x80` for Mi Band 4, Bip S, Bip Lite, Bip 3/3 Pro, GTS, Verge Lite, and Zepp OS (`ZeppOsSupport.java:232-239`), with authFlags 0x00.

Flow:

1. Enable notifications on Notification FF03, Auth 0009, and chunked-2021 read if present (`HuamiSupport.java:531-540`; `InitOperation.java:71`).
2. Key step only if `needsAuth && cryptFlags == 0` (`HuamiSupport.java:390`). `needsAuth` is set true only by `connectFirstTime()` (`:561-565`) and cleared after the first init. State -> AUTHENTICATING, then write to 0009: `[0x01, authFlags, key[16]]` (`InitOperation.java:72-76`).
3. Otherwise state INITIALIZING and write `[0x02, authFlags]`; if cryptFlags != 0: `[cryptFlags|0x02, authFlags, 0x02, 0x01, 0x00]` (`:77-90`).
4. Notification `[0x10, 0x01, 0x01]` (send-key success) -> write the step-3 request-random packet (`:131-134`).
5. Notification with `(b1 & 0x0F) == 0x02` and `b2 == 0x01` -> random = bytes 3..18 (16 bytes). Encrypt with **AES/ECB/NoPadding**, key = the 16-byte secret (`handleAESAuth`, `:174-180`). Write `[0x03|cryptFlags, authFlags, enc16]` and set current time in the same transaction (`:135-143`).
6. Notification with `(b1 & 0x0F) == 0x03`: `b2 == 0x01` success -> enable further notifications (3 Config, 6 Battery, Audio, AudioData, DeviceEvent, Workout; `HuamiSupport.java:545-555`), request device info, phase 2/3 init, set INITIALIZED (`:144-154`). `b2 == 0x04` fail -> toast and disconnect (`:155-161`). Wrong key therefore shows as step 5/6 failure; there is no separate step-4 failure path.
7. Key bytes (`getSecretKey`, `:92-107`): pref `authkey`, either 16 raw ASCII bytes or `0x` + 32 hex chars (length 34); shorter strings are copied over a built-in default array (ASCII "0123456789" then 0x40..0x45). Key length mismatches are not rejected.

Which devices need a key: all in 2.1 list. Mi Band 2 / Bip use the same sequence with key sent only on first connect (the default key is used if none configured). INFERRED for Mi Band 2 specifics.

## 2.4 Huami 2021 ("new protocol") authentication

Used when `force2021Protocol()` (pref `force_new_protocol`, `HuamiSupport.java:4282`) and both chunked-2021 characteristics exist (`:400-409`). CONFIRMED-SRC (`InitOperation2021.java`):

1. Enable notifications as above. Generate a random private key; compute public key with `ECDH_B163` (163-bit binary curve helper, 48-byte public key buffers).
2. Send on endpoint 0x0082 (AUTH) via the chunked encoder, unencrypted: `04 02 00 02 || publicKey[48]` (`:97-104`).
3. Device replies on 0x0082: `[RESPONSE=0x10, 0x04, SUCCESS=0x01]` then remote random[16] at offset 3 and remote public key[48] at offset 19 (`:148-153`). (RESPONSE/SUCCESS are static imports from `HuamiService`, `InitOperation2021.java:19-20`; 0x10/0x01.)
4. Shared secret = ECDH(private, remotePublic). Session key (16 B) = `shared[8..23] XOR secretKey[0..15]` (`:158-160`). `encryptedSequenceNumber` = little-endian u32 of `shared[0..3]` (`:155`).
5. Send `0x05 || AES-ECB(random, secretKey) || AES-ECB(random, sessionKey)` (33 bytes) on 0x0082 (`:167-177`).
6. Device reply `[RESPONSE, 0x05, 0x01]` = success -> enable more notifications, set time, device info, phase 2/3, INITIALIZED (`:181-197`). `[RESPONSE, 0x05, 0x25]` = failure -> disconnect (`:198-204`).

Session key and sequence number then drive encryption of subsequent chunked messages (2.5). Reconnect re-runs this, which changes the session key, so no cached-key reuse (comment in `ZeppOsSupport.java:~1185-1190`).

## 2.5 Chunked 2021 transport (`Huami2021ChunkedEncoder/Decoder`, characteristics 0016 write / 0017 read)

CONFIRMED-SRC encoder (`Huami2021ChunkedEncoder.java:61-162`) and decoder (`...Decoder.java:67-147`). All multi-byte integers little-endian.

Header per chunk: `0x03` (chunk marker) | `flags` | [if "extended": `0x00`] | `handle` | `count` | [first chunk only: `totalLength u32`, `endpoint u16`] | payload.

* `extended_flags` = `force2021Protocol()` (Zepp OS and new-protocol devices). Header = 11 bytes first chunk, 5 afterwards; non-extended = 10 and 4 (`:76-80, 154-158`).
* flags bits: `0x01` first chunk, `0x02` last chunk, `0x04` "needs ack" (the encoder ORs `0x06` on the last chunk, `:137-139`), `0x08` encrypted (`:121-123`).
* `handle`: per-message counter, incremented once per `write()` (`writeHandle++`, `:71`), wraps as a byte. `count`: chunk index within the message, starting at 0.
* Chunk payload size = `MTU - 3 - headerSize` (`:116`).
* Endpoint = service id (2.6). `totalLength` is the plaintext length even when encrypted.
* Encryption (encrypt = true, extended only): plaintext || `seqNo u32` || `CRC32(plaintext||seqNo) u32`, zero-padded to a multiple of 16, AES-ECB/NoPadding with key = `sessionKey[i] XOR handle` for every byte i (`:82-111`). `seqNo` increments per encrypted message (`:99`). Decoder reverses: key XOR handle, decrypt, truncate to `totalLength` (`Decoder:105-129`). The CRC and seq are **not verified** on decode (INFERRED from absence).
* Ack: when decoded chunk has `needsAck` (0x04), the receiver writes to the **read characteristic** `04 00 <handle> 01 <count>` (`HuamiSupport.sendChunkedAck`, `:2519-2535`). Incoming `0x04` type packets on 0017 are only logged ("TODO update handle and count on the encoder", `:2508-2513`). So GB does not wait for acks when sending (CONFIRMED-SRC); flow control relies on GATT write acks only.
* The decoder drops chunks whose handle differs from the in-progress one (`Decoder:83-86`). No reorder or retransmit logic. UNKNOWN device-side behaviour on loss.
* Legacy chunked (characteristic 0020, `writeToChunkedOld`, `HuamiSupport.java:4076-4103`): 3-byte header `00 | (flags|type) | counter`, flags `0x80` last, `0x40` consecutive/first-and-only quirk, payload = `MTU - 6`.
* Compatibility layer: on 2021 devices old "config" writes are wrapped: `writeToConfiguration` prefixes `0x01` and sends on endpoint `0x0090` (COMPAT) encrypted (`:4128-4135`); `writeToChunked(type,...)` wraps as `00 00 (0xC0|type) 00 || data` on endpoint 0x0090 (`:4062-4073`).

## 2.6 Huami 2021 endpoints (`devices/huami/Huami2021Service.java:23-34`)

| Endpoint | Purpose |
|---|---|
| 0x000e | Weather |
| 0x0015 | Connection |
| 0x0016 | Steps (realtime toggle) |
| 0x0017 | User info |
| 0x0018 | Vibration patterns |
| 0x0019 | Workout (phone GPS, status) |
| 0x001a | Find device / find phone |
| 0x001d | Heart rate (realtime set 0x04, ack 0x05, sleep 0x06; modes stop/start/continue = 0/1/2, `Huami2021Service.java:97-104`) |
| 0x0029 | Battery |
| 0x003b | Silent mode |
| 0x0082 | Auth |
| 0x0090 | Compat (legacy config/chunked commands wrapped) |

## 2.7 Zepp OS service endpoints (CONFIRMED-SRC, `zeppos/services/*.java`, ids as `ENDPOINT`)

`ZeppOsSupport` keeps a map endpoint -> service (`:197-221`). After auth, it sends `ZeppOsServicesService` command 0x03 (get list) on endpoint 0x0000; the response (cmd 0x04) is: u16 count, then per service `u16 endpoint, u8 encrypted flag` (`ZeppOsServicesService.java:~50-85`). Each service's `encrypted` flag is overwritten by this list; only supported services are initialised (`ZeppOsSupport.java:1209-1250`).

| Endpoint | Class | Purpose |
|---|---|---|
| 0x0000 | ServicesService | List supported services + encryption flags |
| 0x0001 | HttpService | Device HTTP requests proxied through phone |
| 0x0003 | WifiService | Wi-Fi config |
| 0x0006 | FtpServerService | FTP server toggle |
| 0x0007 | CalendarService | Calendar events |
| 0x0009 | ShortcutCardsService | Shortcut cards |
| 0x000a | ConfigService | Settings key/value store |
| 0x000b | PhoneService | Bluetooth phone call capabilities |
| 0x000d | FileTransferService | File transfer v2 (v3 uses char 0x0023) |
| 0x000f | AlarmsService | Alarms (cmds create 0x03, delete 0x05, update 0x07, request 0x09, notify-change 0x0f) |
| 0x0011 | AlexaService | Alexa |
| 0x0013 | CannedMessagesService | Quick replies |
| 0x0014 | ContactsService | Contacts |
| 0x001b | MusicService | Music |
| 0x001e | NotificationService | Notifications (cmds: capabilities 0x01/0x02, send 0x03, reply 0x04, dismiss 0x05, icon/picture requests 0x10, 0x19) |
| 0x0023 | WatchfaceService | Watchfaces |
| 0x0026 | DisplayItemsService | Menu/display items |
| 0x0038 | RemindersService | Reminders |
| 0x003a | LogsService | Logs |
| 0x003c | LoyaltyCardService | Loyalty cards |
| 0x003f | MorningUpdatesService | Morning updates |
| 0x0042 | AgpsService | A-GPS upload |
| 0x00a0 | AppsService | Apps |

Plus the Huami2021 endpoints in 2.6 handled by `ZeppOsSupport.handle2021Payload` (`:1355-1410`). Field-level payload layouts for most services: UNKNOWN (not extracted here).

## 2.8 Notifications, alarms, activity fetch, heart rate (high level)

**Notifications**
* Legacy: write Alert Level 0x2A06 (`HuamiService.ALERT_LEVEL_*` = 0 none, 1 message, 2 phone call, 3 vibrate only, `HuamiService.java:63-66`) via `NotificationStrategy` classes (`miband2/Mi2NotificationStrategy`, `Mi2TextNotificationStrategy`, `HuamiSupport.java:576-588`); text notifications use Alert Notification profile (0x1811/2A46, `:1027`). CONFIRMED-SRC that these classes exist; byte layouts INFERRED/UNKNOWN here.
* Zepp OS: `ZeppOsNotificationService` on 0x001e (see table). Icons/pictures are fetched by the watch through requests 0x10/0x19 and served via file transfer. Full payload layout: UNKNOWN.

**Alarms**
* Legacy/2021 compat: `queueAlarm` writes to the config characteristic (via `writeToConfiguration`) a 5+ byte payload `[0x02, actionMask|slot, hour, minute, daysMask, ...]` (`HuamiSupport.java:2703-2711`). Slots = `coordinator.getAlarmSlotCount` (`:873-890`). Alarm read-back commands `COMMAND_REQUEST_ALARMS` etc. exist (`HuamiService.java:~176-181`).
* Zepp OS: `ZeppOsAlarmsService` endpoint 0x000f.

**Activity fetch** (`operations/fetch/AbstractFetchOperation.java`) CONFIRMED-SRC
1. Enable notify on 0004 (control), disable notify on 0005 (data) (`:~100-110`).
2. Write to 0004: `[0x01, dataType, timestamp...]` (start-date command 0x01; timestamp bytes from `getTimeBytes`, minute or second resolution per pref).
3. Device notifies on 0004 `[0x10, 0x01, 0x01, len u32 (bytes 3..6), startTimestamp (from byte 7)]` (length 15/16 bytes). `0` length -> ack and finish.
4. Enable notify on 0005, write `[0x02]` (fetch data) to 0004.
5. Data arrives on 0005: byte 0 is a packet counter (must equal previous+1 mod 256, else operation marked invalid), rest appended to a buffer.
6. Device notifies on 0004 `[0x10, 0x02, 0x01]` (+ CRC32 u32 at bytes 3..6 on Zepp OS; checked against CRC32 of the buffer, `validChecksum`). GB parses, then acks `[0x03]` (legacy: only if it wants the device to drop data) or `[0x03, 0x01|0x09]` on Zepp OS (0x09 = keep data on device, 0x01 = mark saved/drop) (`:~296-335`).
7. Data type bytes (`HuamiFetchDataType.java:20-34`): activity 0x01, manual HR 0x02, sports summaries 0x05, sports details 0x06, debug logs 0x07, PAI 0x0d, stress manual 0x12, stress auto 0x13, SpO2 normal 0x25, SpO2 sleep 0x26, statistics 0x2c, temperature 0x2e, sleep respiratory rate 0x38, resting HR 0x3a, max HR 0x3d. Operations are chained through a queue (`onOperationFinished` -> next).
   Sample record formats (e.g. 4 bytes legacy per minute; `getActivitySampleSize()` returns 8 for Zepp OS, `ZeppOsSupport.java:1260`): details beyond that UNKNOWN here.

**Heart rate**
* Legacy: enable notify 2A37; write to HR Control Point 2A39: continuous start `[0x15, 0x01, 0x01]`, stop `[0x15,0x01,0x00]`, manual start/stop `[0x15, 0x02, 1/0]` (`HuamiSupport.java:590-593, 1588-1617`; mode constants in `MiBandService`). A periodic timer keeps "realtime" alive (`enableRealtimeSamplesTimer`).
* Zepp OS: realtime via endpoint 0x001d with `[0x04, mode]` unencrypted (`ZeppOsSupport.java:405-412`) with a scheduler sending CONTINUE; measurements still arrive via 2A37 (`enableNotifyHeartRateMeasurements`). Background HR comes from activity fetch.

**Device events** (button, find phone, music, MTU announce) arrive on 0010 / `HuamiDeviceEvent`; MTU announce triggers `requestMTU` (`HuamiSupport.java:1965-1975`). Battery on 0006 or endpoint 0x0029.

---------------------------------------------------------------------------------------------------

# PART 3. Overviews

## 3.1 Huawei (`GB/devices/huawei/`, `GB/service/devices/huawei/`)

**Identify**
* LE family: coordinator `HuaweiLECoordinator.createBLEScanFilters()` filters on service `0000FE86-0000-1000-8000-00805f9b34fb` (`HuaweiLECoordinator.java:~38-42`, `HuaweiConstants.java:25`). Write char `FE01`, read/notify char `FE02` (`HuaweiConstants.java:26-27`). LE support registers GAP, GATT, DevInfo, HID, FE86 (`HuaweiLESupport.java:~42-47`).
* BR (Classic RFCOMM) family: `HuaweiBRCoordinator`; SDP UUID `82FF3820-8411-400C-B85A-55BDB32CF060` (`HuaweiConstants.java:28`), socket read buffer 1032 (`HuaweiBRSupport.java`).
* Device model matched by name regex per coordinator (e.g. `HuaweiBand2ProCoordinator`, `HuaweiWatchGT2Coordinator`, name prefix + `.*`, case-insensitive). Which models are LE vs BR is encoded by the coordinator class they extend (GT2 extends BR; Band 2 Pro is LE-style; Freebuds separate). I did not tabulate all.

**Transport**
* Same `HuaweiSupportProvider` serves both transports. LE: CCCD notify on FE02 then Link Params (`HuaweiSupportProvider.java:~385-402`). BR: RFCOMM stream through `BtBRQueue`; `onSocketRead` feeds raw chunks to the packet parser.

**Link-layer packet** (CONFIRMED-SRC, `HuaweiPacket.java:322-430, 765-960`)
* Big-endian (Java `ByteBuffer` default) fields. Layout (unsliced): `0x5A` magic | `u16 length` (= body length + 1) | `0x00` | `serviceId u8` | `commandId u8` | TLV bytes | `CRC16 u16`. CRC16 = `CheckSums.getCRC16(data, seed 0x0000)` over everything before the CRC (`CheckSums.java:63-73`, a CCITT-like routine with byte swapping; reproduce from that function, not from a standard table).
* Sliced packets (payload larger than slice size, default 0xF4 = 244 bytes, `HuaweiPacket.java:~64`): header adds a slice byte (1 first, 2 middle, 3 last) and a rolling flag byte. Only the first slice carries serviceId/commandId. Reassembly concatenates payloads until slice 3 (`:365-396`).
* Reassembly across BLE notifications/stream reads: partial buffer kept until `length+2` bytes present (`:350-358`).
* A few (serviceId, commandId) pairs are NOT TLV (0x0a/0x05, 0x28/0x06, 0x2c/0x05, 0x1c/0x05; file transfer chunks), payload is raw (`:408-418`).
* TLV (`HuaweiTLV.java`): `tag u8 | varint length | value`. Nested TLVs are used. Tag 0x7C = "encrypted" boolean; when true the remaining TLV is AES-encrypted (`HuaweiPacket.attemptDecrypt`, `:~195-215`).

**Services** (`serviceId`; `packets/*.java`): 0x01 DeviceConfig (link params 0x01, supported services 0x02, supported commands 0x03, date format 0x04, time 0x05, product info 0x07, battery 0x08, bond 0x0E, bond params 0x0F, auth 0x13, ...), others for notifications, fitness, workout, alarms, weather, music, file upload/download, P2P, etc. Full list UNKNOWN (not tabulated).

**Auth / encryption** (CONFIRMED-SRC `HuaweiSupportProvider.java:355-520`, `HuaweiCrypto.java`, `DeviceConfig.java`)
1. `GetLinkParams` returns auth version, device support type, server nonce, etc.
2. Branch on "device support type": HiChain (1, 3, 4), HiChain-Lite (2), or legacy (0 / others) (`isHiChain`, `isHiChainLite`, `:470-490`). For BLE the HiChain decision is made immediately; for others a device-status request decides first.
3. Legacy/HiChain-Lite path: optional PIN code request, then `GetAuth` (DeviceConfig 0x13, TLV 0x01 challenge, 0x02 nonce, and 0x03 auth algo when authMode 2), `GetBondParams`, `GetBond` (`HuaweiSupportProvider.java:~570-600`). Challenge/response uses HMAC-SHA256 with compiled-in digest secrets (versions v1-v3) and, for newer, PBKDF2-SHA256 (1000 iterations) keyed from the secret key (`HuaweiCrypto.java:107-175`). The constants are in source; not reproduced here.
4. HiChain / HiChain3 path: `GetSecurityNegotiation`, then `GetHiChain` (+ PIN request on first connection) -- a Huawei key-agreement with an in-app implementation; details UNKNOWN (not read).
5. Session encryption: AES-CBC with PKCS5 padding or AES-GCM/NoPadding depending on negotiated mode; per-message IV (counter-derived or random nonce, `HuaweiPacket.ParamsProvider.getIv`, `:~110-120`; `HuaweiCrypto.java:230-270`). Encryption applies to TLV content; tag 0x7C marks it.
6. First connection triggers the bond/PIN flow; the secret key is stored per device. Whether a user-supplied key is needed: for some modes, the settings include authentication preferences (`getSupportedDeviceSpecificAuthenticationSettings`). UNKNOWN details.

## 3.2 Garmin (`GB/devices/garmin/`, `GB/service/devices/garmin/`)

**Identify**
* `GarminCoordinator extends AbstractBLEDeviceCoordinator`; each model matches an exact name regex (e.g. `^Venu 2$`, `^Forerunner 165$`; `devices/garmin/watches/...`). `GarminSupport` registers three candidate services: V0 `9B012401-BC30-CE9A-E111-0F67E491ABDE`, V1 `6A4E2401-667B-11E3-949A-0800200C9A66`, ML `6A4E2800-667B-11E3-949A-0800200C9A66` (`GarminSupport.java:108-110`; `CommunicatorV1.java:~25-30`; `CommunicatorV2.java:~40-41`). UNKNOWN whether scan filters include these.

**Transport**
* `CommunicatorV1` (legacy GFDI): V1 send `6A4E4C80-...`, receive `6A4ECD28-...` (V0 uses `DF334C80-...` / `4ACBCD28-...`). Enable notify on receive; write whole COBS frame to send, fragmenting to `MTU-3`.
* `CommunicatorV2` ("ML", multi-link): characteristics derived `6A4E28x0`: for i in 0x2810..0x2814 receive = `...i`, send = `...i+0x10` (`CommunicatorV2.java:~70-85`). Each GATT write/notify starts with a **handle byte**. Handle 0 = handle management: requests `REGISTER_ML_REQ(0), CLOSE_HANDLE_REQ(2), CLOSE_ALL_REQ(5)` etc. (ordinals of `RequestType`, `:~436-451`), little-endian, 13 bytes `handle0 | type | clientId u64 (GB uses 2) | service u16 | reliable-flag`. Flow: write CLOSE_ALL, on CLOSE_ALL_RESP register service GFDI (code 1); response gives the GFDI handle (and reliability) (`:~296-312`). Optional realtime services (codes): HR 6, steps 7, calories 8, intensity 10, HRV 12, stress 13, accelerometer 16, SpO2 19, body battery 20, respiration 21; each registered on demand and gets its own handle (`:~455-480`).
* MTU: `GarminSupport.initializeDevice` requests MTU 515 (unless disabled) then tries V2, falls back to V1 (`:144-170`). `useAutoConnect()` is false (`:139`).

**Framing: COBS** (`CobsCoDec.java`)
* Variant with a leading and trailing 0x00: `00 <COBS bytes> 00`. Standard COBS code blocks (max 0xFF blocks); decoder buffers until the trailing 0 appears, with a time-based buffer reset after 1500 ms of silence (`BUFFER_TIMEOUT`, `CobsCoDec.java:6`) (`:~17-95`). On ML, the decoder is fed after stripping the handle byte (`CommunicatorV2.processGfdi`, `:317-323`).

**GFDI message** (after COBS decode) (`messages/GFDIMessage.java:36-190`) all little-endian:
`u16 packetSize` (includes CRC) | `u16 messageType` | payload | `u16 CRC` (custom nibble-table CRC16, `ChecksumCalculator.java`, init 0, over everything before the CRC). Message ids (examples): RESPONSE/status 5000, DOWNLOAD_REQUEST 5002, UPLOAD_REQUEST 5003, FILE_TRANSFER_DATA 5004, CREATE_FILE 5005, DEVICE_INFORMATION 5024, DEVICE_SETTINGS 5026, SYSTEM_EVENT 5030, NOTIFICATION_UPDATE/CONTROL/DATA/SUBSCRIPTION 5033-5036, FIND_MY_PHONE 5039/5040, MUSIC_CONTROL 5041/5042/5049, PROTOBUF_REQUEST/RESPONSE 5043/5044, CONFIGURATION 5050, CURRENT_TIME_REQUEST 5052, AUTH_NEGOTIATION 5101 (`GFDIMessage.java:92-119`). Most inbound messages are ACKed via a status message (RESPONSE 5000).

**Protobuf**: message types 5043/5044 carry fragments of a protobuf (`GdiSmartProto.Smart`): header `requestId u16 | dataOffset u32 | totalProtobufLength u32 | protobufDataLength u32 | bytes` (`ProtobufMessage.java:~44-95`); used for realtime settings, battery, find-my-watch, location, settings screens (`GarminSupport.java:277, 498, 603, 640, 760, 821`). Reassembly in `ProtocolBufferHandler`.

**Auth / encryption**: none in GB. `AuthNegotiationMessage` is sent with all flags zero (`AuthNegotiationMessage.java:~35-45`); no application-layer crypto exists in the files read. Security relies on the BLE bond (`suggestUnbindBeforePair()` false). Bonding style: default (ASK) since `GarminCoordinator` does not override `getBondingStyle` (grep found no override). Files transfer (FIT, etc.) uses GFDI upload/download messages; FIT parsers live in `service/devices/garmin/fit`.

---------------------------------------------------------------------------------------------------

# Appendix: highest-value take-aways for a WearBridge engine

1. Own the serialisation: one op in flight, op-token matched callbacks, hard per-op timeouts, abort-transaction semantics, supervised worker.
2. Treat reconnect as a policy layer: close and recreate gatt, back-off (GB: 8-64 s alarms), optional scan-gated reconnect (low-power address-filtered scan), connect-back via ACL broadcast.
3. Model pairing separately from connect (bond state machine, CDM association from an Activity, post-bond delay).
4. Provide per-device knobs for implicit callback replacement and GATT-server write responses; expose negotiated MTU to protocol codecs.
5. Protocol codecs (Huami chunking, Huawei slicing, Garmin COBS/ML) must be pure functions over byte arrays so they can be unit-tested away from Android.
