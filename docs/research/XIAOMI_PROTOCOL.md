# Xiaomi "protobuf" wearable protocol, as implemented by Gadgetbridge

> **Provenance:** this is a static reading of the Gadgetbridge (GB) GitHub mirror snapshot at `/home/user/freeyourgadget/gadgetbridge`, HEAD `a0948ee` (2024-12-22, v0.83.0, AGPL-3.0). None of it has been checked against real hardware. The text describes GB's behaviour in our own words. WearBridge must not copy GB code. Short constants, UUIDs and field numbers are quoted as facts.
>
> **Scope:** the Xiaomi protobuf family: Mi Band 7 Pro, 8, 8 Active, 8 Pro, 9 and 9 Pro, the Redmi Watch and Redmi Smart Band models, and the Mi Watch and Xiaomi Watch models. The family is handled by `XiaomiSupport` and `XiaomiCoordinator`. The Mi Band 7 (non-Pro) is **not** in this family. It is a Huami/Zepp OS device (`model/DeviceType.java:350`, imported from `devices/huami/miband7/` at `DeviceType.java:174`). Redmi Buds 5 Pro sits in the same source folder but uses its own `RedmiBuds5ProDeviceSupport` (`D/redmibuds5pro/RedmiBuds5ProCoordinator.java:48-49`), so it is out of scope.

## 0. Legend and conventions

**Reliability tags**
- **CONFIRMED-SRC**: GB's source implements it exactly as stated. This only says what GB does. It does not prove the watch requires it.
- **INFERRED**: our deduction from the source, from protobuf wire rules or from standard crypto semantics. Where we checked it by re-implementing it (Python), we say so.
- **UNKNOWN**: the source does not determine it.

**Path abbreviations** (all relative to the GB repo root)
| Abbrev | Path |
|---|---|
| `S/` | `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/service/devices/xiaomi/` |
| `SV/` | `S/services/` |
| `SA/` | `S/activity/` |
| `SAI/` | `S/activity/impl/` |
| `D/` | `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/devices/xiaomi/` |
| `GB/` | `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/` |
| `PROTO` | `app/src/main/proto/xiaomi.proto` |

**Byte-order conventions**
- Multi-byte integers in GB's own framing are little-endian (LE) unless stated otherwise. All framing code uses `ByteOrder.LITTLE_ENDIAN` buffers, e.g. `S/XiaomiCharacteristic.java:236`, `S/XiaomiSppPacketV1.java:241` and `S/XiaomiSppPacketV2.java:445`.
- "P→W" means phone to watch. "W→P" means watch to phone.
- `(T,S)` means protobuf `Command.type = T`, `Command.subtype = S`.

---

## 1. Transports

### 1.1 How GB chooses BLE or SPP

| Step | Behaviour | Citation | Reliability |
|---|---|---|---|
| 1 | Every protobuf coordinator extends `XiaomiCoordinator`, which extends `AbstractBLEDeviceCoordinator`. The default `getConnectionType()` there is `BLE`. | `D/XiaomiCoordinator.java:72`; `GB/devices/AbstractBLEDeviceCoordinator.java:19-22` | CONFIRMED-SRC |
| 2 | A per-model coordinator may override the type to `BT_CLASSIC` or `BOTH`. The full table is in section 7. | `D/*/…Coordinator.java` | CONFIRMED-SRC |
| 3 | `XiaomiSupport.createConnectionSpecificSupport()` handles `BOTH` by reading the device pref `PREF_FORCE_CONNECTION_TYPE`. The value `ble` selects BLE, `bt_classic` selects BT_CLASSIC, and anything else stays `BOTH`. | `S/XiaomiSupport.java:126-157` | CONFIRMED-SRC |
| 4 | `BLE` and `BOTH` create `XiaomiBleSupport`. `BT_CLASSIC` creates `XiaomiSppSupport`. A `BOTH` device therefore uses **BLE unless the user forces Classic**. | `S/XiaomiSupport.java:147-153` | CONFIRMED-SRC |
| 5 | The "force connection type" setting only appears for coordinators that report `BOTH`. | `D/XiaomiCoordinator.java:386-397` | CONFIRMED-SRC |
| 6 | The SPP protocol version (v1 or v2) is **not** configured per model. GB detects it at runtime from the watch's reply to a version request (section 2.4). | `S/XiaomiSppSupport.java:273-294` | CONFIRMED-SRC |

### 1.2 SPP (Bluetooth Classic RFCOMM)

| Item | Value | Citation | Reliability |
|---|---|---|---|
| Service UUID | `00001101-0000-1000-8000-00805f9b34fb` (standard Serial Port Profile, 0x1101 on the Bluetooth base UUID) | `S/XiaomiUuids.java:26`; `GB/service/btle/AbstractBTLEDeviceSupport.java:68`; used at `S/XiaomiSppSupport.java:94-97` | CONFIRMED-SRC |
| Socket type | Secure RFCOMM socket, looked up by SDP record (`createRfcommSocketToServiceRecord`) | `GB/service/btbr/BtBRQueue.java:200-202` | CONFIRMED-SRC |
| Read path | A blocking read thread appends bytes to a stream buffer, which the active protocol (v1 or v2) re-parses | `GB/service/btbr/BtBRQueue.java:63-95`; `S/XiaomiSppSupport.java:188-229` | CONFIRMED-SRC |
| Socket error | An IO error on read ends the read thread and makes GB disconnect | `GB/service/btbr/BtBRQueue.java:79-94` | CONFIRMED-SRC |
| MTU | None at this layer. SPPv2 advertises a max frame of 0xFC00 = 64512 bytes (section 2.5) | `S/XiaomiSppPacketV2.java:144-147` | CONFIRMED-SRC |

### 1.3 BLE GATT: every UUID set in `XiaomiUuids`

GB tries the sets **in insertion order**. For each set it looks up the four characteristic UUIDs anywhere in the discovered GATT database (`getCharacteristic(uuid)`). It never checks the service UUID key directly. The first set whose read, write and activity characteristics all exist is chosen. The data-upload characteristic is optional (`S/XiaomiBleSupport.java:78-108`). If no set matches, GB shows "Failed to find known Xiaomi service" and sets the state to NOT_CONNECTED (`S/XiaomiBleSupport.java:110-115`). All rows below are CONFIRMED-SRC from `S/XiaomiUuids.java:27-79`.

| # | Service UUID (map key) | Encrypted flag | CommandRead (W→P notify) | CommandWrite (P→W write) | ActivityData (W→P notify) | DataUpload (P→W write) | Models named in source comment |
|---|---|---|---|---|---|---|---|
| 1 | `0000fe95-0000-1000-8000-00805f9b34fb` | **true** | `00000051-0000-1000-8000-00805f9b34fb` | `00000052-0000-1000-8000-00805f9b34fb` | `00000053-0000-1000-8000-00805f9b34fb` | `00000055-0000-1000-8000-00805f9b34fb` | Mi Band 8, Redmi Watch 3 Active, Xiaomi Watch S1 (Active), Redmi Smart Band 2, Redmi Watch 2 Lite (`:28-33`) |
| 2 | `16186f00-0000-1000-8000-00807f9b34fb` | false | `16186f01-…-00807f9b34fb` | `16186f02-…` | `16186f03-…` | `16186f04-…` | Mi Watch Lite, Redmi Watch (`:42-43`) |
| 3 | `16187f00-0000-1000-8000-00807f9b34fb` | false (`// FIXME check`) | `16187f02-…` (**note:** read/write are swapped compared with set 2) | `16187f01-…` | `16187f03-…` | `16187f04-…` | Mi Smart Watch 4C, Redmi Band (`:52-53`) |
| 4 | `1314f000-1000-9000-7000-301291e21220` | false | `1314f005-1000-9000-7000-301291e21220` | `1314f001-…` | `1314f002-…` | `1314f007-…` | Mi Watch Color (Sport) (`:62`) |
| 5 | `7495fe00-a7f3-424b-92dd-4a006a3aef56` | false (`// FIXME check`) | `74950002-a7f3-424b-92dd-4a006a3aef56` | `74950001-…` | `74950003-…` | **null** | Mi Watch CN (`:71`) |

Notes:
- Sets 2–4 use the base suffix `-0000-1000-8000-00807f9b34fb` (**`807f`**, not the SIG `805f`), exactly as written in the source. CONFIRMED-SRC
- 0xFE95 is the 16-bit service UUID that the Bluetooth SIG assigned to Xiaomi. INFERRED (external knowledge, not stated in GB).
- Only set 1 is "encrypted" (AES-CCM framing). Sets 2–5 use the plaintext framing and the clear-text handshake. CONFIRMED-SRC (`S/XiaomiBleSupport.java:138,142,146,149,162-178`)
- Coordinators exist for Mi Smart Watch 4C, Redmi Band (1st gen), Redmi Watch (1st gen) and Mi Watch CN: **none** (see section 7). Their sets are reachable only if another coordinator's device exposes them. INFERRED
- Set 5 has no DataUpload UUID. `XiaomiBleSupport` still builds a `XiaomiCharacteristic` for the null characteristic (`S/XiaomiBleSupport.java:148`), and that constructor dereferences it (`S/XiaomiCharacteristic.java:89`). It also queues `notify()` on it (`:159`). So set 5 would probably fail. INFERRED (looks like a latent bug).
- Which set each of Mi Band 7 Pro, 8 Active, 9 (BLE use), Redmi Smart Band Pro, Redmi Watch 2 and Redmi Watch 3 exposes is UNKNOWN. GB picks whatever set matches at runtime.

**Characteristic roles as GB wires them** (CONFIRMED-SRC unless noted)

| Characteristic | GB handler | What flows on it | Citation |
|---|---|---|---|
| CommandRead | channel handler = `XiaomiSupport.handleCommandBytes` (protobuf `Command` parser) | W→P protobuf commands arrive as notifications. GB's acks for those messages (`00 00 03 00`, chunk acks) are **written back to this same characteristic** | `S/XiaomiBleSupport.java:137-140`; `S/XiaomiCharacteristic.java:511-527` |
| CommandWrite | no channel handler; its `XiaomiCharacteristic` instance runs the P→W send state machine | P→W protobuf commands are written here. Watch acks/NACKs and chunk acks for those writes must come back as **notifications on this characteristic**, otherwise GB's send queue stalls. INFERRED from the routing at `S/XiaomiBleSupport.java:195-197` combined with the stop-and-wait logic | `S/XiaomiBleSupport.java:141-143,247-255` |
| ActivityData | channel handler = `XiaomiActivityFileFetcher.addChunk` | W→P activity file chunks, wrapped in the same chunk/encryption framing (section 2.2) | `S/XiaomiBleSupport.java:144-147` |
| DataUpload | none (send only) | P→W watchface, notification-icon and firmware upload chunks. **The nonce counter is never incremented** (`setIncrementNonce(false)`) | `S/XiaomiBleSupport.java:148-151,258-265` |

### 1.4 Descriptors

GB enables notifications on all four characteristics in this order: CommandWrite, CommandRead, ActivityData, DataUpload (`S/XiaomiBleSupport.java:156-159`). GB's generic `NotifyAction` writes the CCCD `00002902-0000-1000-8000-00805f9b34fb`. It uses ENABLE_NOTIFICATION if the characteristic has the NOTIFY property, otherwise ENABLE_INDICATION if it has INDICATE (`GB/service/btle/actions/NotifyAction.java:101-113`; `GB/service/btle/GattDescriptor.java:27`). CONFIRMED-SRC. No other descriptors are used. CONFIRMED-SRC

### 1.5 MTU handling

| Item | Behaviour | Citation | Reliability |
|---|---|---|---|
| Default chunk budget | `maxWriteSize = 244`: an MTU of 247 minus 3 bytes of ATT header. The comment calls this the "lowest MTU observed after increasing MTU to 512" | `S/XiaomiCharacteristic.java:64-65` | CONFIRMED-SRC |
| Pre-set before MTU exchange | Every characteristic is initialised with `setMtu(247)`, because the first handshake packet may leave before the MTU callback arrives | `S/XiaomiBleSupport.java:130-151` | CONFIRMED-SRC |
| Request | `requestMtu(512)` | `S/XiaomiBleSupport.java:153-154` | CONFIRMED-SRC |
| Update | On `onMtuChanged`, each characteristic sets `maxWriteSize = mtu − 3` | `S/XiaomiBleSupport.java:211-222`; `S/XiaomiCharacteristic.java:529-532` | CONFIRMED-SRC |
| Mid-message MTU change | GB snapshots `maxWriteSizeForCurrentMessage` per message. If the watch sends a resend request (subtype 5) with no chunk list while the MTU has changed, GB puts the whole message back at the head of the queue and resends it | `S/XiaomiCharacteristic.java:443-444,357-368` | CONFIRMED-SRC |

### 1.6 Discovery

- **BLE scan filters:** one `ScanFilter` per service UUID key in `XiaomiUuids.BLE_UUIDS` (`D/XiaomiCoordinator.java:76-86`). CONFIRMED-SRC
- **Name matching:** GB matches the per-coordinator `getSupportedDeviceName()` regex against the advertised or bonded name (`GB/devices/AbstractDeviceCoordinator.java:105-120`). The regexes are listed in section 7. CONFIRMED-SRC
- **Bonding style:** `BONDING_STYLE_REQUIRE_KEY`, meaning the user must enter a key (`D/XiaomiCoordinator.java:233-234`). CONFIRMED-SRC

---

## 2. Framing

### 2.1 BLE framing (`XiaomiCharacteristic`)

Every BLE packet, in both directions and on all four characteristics, starts with a **2-byte LE "chunk index"**.
- If the index is non-zero, the packet is a data chunk (1-based).
- If the index is 0, the packet is a control or single packet, and the next byte is a **type** (`S/XiaomiCharacteristic.java:235-421`).

| Index (u16 LE) | Type (u8) | Following bytes | Meaning | Citation | Reliability |
|---|---|---|---|---|---|
| ≠0 | – | `data…` | Chunk N of a chunked transfer (1-based) | `:157-166` (tx), `:238-277` (rx) | CONFIRMED-SRC |
| 0 | `0x00` | `enc u8` (1 = encrypted, 0 = plain), `numChunks u16 LE` | **Chunked start** | tx `:461-471`, rx `:283-296` | CONFIRMED-SRC |
| 0 | `0x01` | `sub u8` [+ `u16 LE` chunk ids] | **Chunked ack**. sub 0 = transfer complete (ack end); sub 1 = ready, send chunks (ack start); sub 2 = NACK; sub 5 = resend the listed chunk ids | rx `:297-373`, tx `:172-204,517-527` | CONFIRMED-SRC |
| 0 | `0x02` | `enc u8` [+ `counter u16 LE` if P→W encrypted] + `payload` | **Single (unchunked) command**. enc 1 = encrypted. P→W sends enc 2 = plaintext. On receive, any value other than 1 is treated as plaintext | tx `:473-498`, rx `:374-394` | CONFIRMED-SRC |
| 0 | `0x03` | `result u8` | **Ack** of a single command. 0 = OK, anything else = NACK | rx `:395-416`; GB's ack `PAYLOAD_ACK = 00 00 03 00` `:51,511-515` | CONFIRMED-SRC |

**Fixed control packets GB sends**

| Bytes | Meaning | Citation |
|---|---|---|
| `00 00 03 00` | Ack a received single command. Sent immediately, **before** decrypting | `:51,376` |
| `00 00 01 01` | Chunked-start ack ("ready, send chunks") | `:517-521` |
| `00 00 01 00` | Chunked-end ack ("all chunks received") | `:523-527` |
| `00 00 01 05 <id u16 LE>…` | Request missing chunks. Sent after 5 s with no new chunk. At most `(maxWriteSize−4)/2` ids per request | `:172-204,210-213` |

#### 2.1.1 P→W send algorithm (CONFIRMED-SRC, `S/XiaomiCharacteristic.java:423-509`)

1. **Stop-and-wait per characteristic.** Nothing new is sent while `waitingAck` (single) or `sendingChunked` is set. Payloads wait in a FIFO queue (`:423-433`).
2. **Encrypt first, if encrypted.** Encryption applies when the UUID set is encrypted **and** the auth service has finished the handshake. The whole payload is encrypted once with AES-CCM and `counter = incrementNonce ? encryptedIndex : 0` (`:437-441`). The AES details are in section 3.6.
3. **Chunked or single?** Plaintext (non-encrypted) UUID sets **always** use chunked mode (`:501-505`). Encrypted sets use chunked mode if `len(payload) + 6 > maxWriteSize` (`:507-508`).
4. **Chunked mode:**
   - If encrypting with an incrementing nonce, GB prepends `encryptedIndex` as u16 LE to the ciphertext and then increments it (`:447-455`).
   - GB sends `00 00 | 00 | enc | ceil(len/(maxWriteSize−2)) u16 LE` (`:461-465`).
   - When the watch replies with ack-start (`00 00 01 01`), GB writes all chunks back-to-back in one transaction, each as `index u16 LE | ≤ maxWriteSize−2 bytes` (`:319-331`). There is no per-chunk flow control.
   - The watch's `00 00 01 00` completes the message and `00 00 01 02` NACKs it (`:309-341`).
5. **Single mode:** GB sends `00 00 | 02 | (1 if encrypted, else 2) | [encryptedIndex u16 LE, then increment, or 0x0000 when incrementNonce=false] | payload`. It then waits for `00 00 03 <result>` (`:476-497`).

#### 2.1.2 W→P receive algorithm (CONFIRMED-SRC)

- **Chunked:**
  - The watch sends `00 00 00 <enc> <numChunks u16>`.
  - GB drops the start request if `enc` differs from the characteristic's encrypted flag: it expects 1 on set 1 and 0 on sets 2–5 (`:286-291`). It replies `00 00 01 01`.
  - Chunks are stored by index. Every chunk restarts a 5 s timer (`:252-255`). When the timer fires, GB requests the missing chunks.
  - Once all chunks are present, GB sends `00 00 01 00`, joins the chunks in order and, on encrypted sets, decrypts the **whole** joined payload (`:257-270`).
  - The result goes to the channel handler.
- **Single:** GB acks, then decrypts the rest of the packet if `enc == 1`, otherwise passes it through as plaintext (`:374-394`).
- W→P encrypted payloads carry **no counter prefix**. GB always decrypts with counter 0 (section 3.6). CONFIRMED-SRC for GB's expectation; whether the watch ever varies its nonce is UNKNOWN.

#### 2.1.3 Counters

| Counter | Start | Reset | Width | Citation | Reliability |
|---|---|---|---|---|---|
| `encryptedIndex` (per characteristic) | 0 at construction | Set to **1** on auth success, because 0 is used by the auth step (comment "0 is used by auth service") | int in memory, written to the wire as u16 (truncated) | `S/XiaomiCharacteristic.java:62,108-117,452,484`; `S/XiaomiBleSupport.java:235-240` | CONFIRMED-SRC |
| DataUpload characteristic | always 0 (`incrementNonce=false`) | – | – | `S/XiaomiBleSupport.java:150` | CONFIRMED-SRC |
| Counter beyond 65535 | The wire u16 wraps but the nonce int does not, so the two would diverge | – | – | `:440,452` | INFERRED (edge case) |

#### 2.1.4 Worked example: BLE auth step 1 (INFERRED from protobuf wire rules plus the framing above)

The first message is a single plaintext packet, because encryption is not yet initialised:

`00 00 02 02` + `08 01 10 1A 1A 15 F2 01 12 0A 10 <16-byte phone nonce>`

The protobuf part decodes as `type=1`, `subtype=26`, `auth` (field 3, length 0x15), `phoneNonce` (Auth field 30, tag `F2 01`, length 0x12), `nonce` (field 1, length 16). The packet is 31 bytes in total.

### 2.2 Activity-data chunk layer (on top of BLE or SPP)

Each message the channel handler receives on the activity channel (after the BLE reassembly or SPP de-framing) is laid out as follows (`SA/XiaomiActivityFileFetcher.java:75-93`). CONFIRMED-SRC

| Offset | Size | Field |
|---|---|---|
| 0 | u16 LE | `total` parts |
| 2 | u16 LE | `num` (1-based). `num == 1` clears the buffer (`:81-84`) |
| 4 | … | file bytes |

When `num == total`, the joined file is validated and parsed (section 5). An inactivity timeout of 5 s skips to the next file (`:67-73,90-92`). CONFIRMED-SRC

### 2.3 Data-upload chunk layer (P→W; watchfaces, icons, firmware)

`SV/XiaomiDataUploadService.java:120-175`. CONFIRMED-SRC

1. GB builds the blob `00 | type u8 | md5(bytes) 16 B | len(bytes) u32 LE | bytes | CRC32(all preceding) u32 LE` (`:123-141`). The CRC is standard CRC-32 (`java.util.zip.CRC32`, `GB/util/CheckSums.java:93-103`).
2. GB splits the blob into parts of `chunkSize − 4` bytes. Each part goes out as `totalParts u16 LE | partNo u16 LE (1-based) | data` (`:142-153`).
3. `chunkSize` comes from `DataUploadAck.chunkSize` and defaults to 2048 if absent (`:71-75`). The proto comment says the Redmi Watch 3 Active sends 4096 and the Mi Band 8 sends none (`PROTO:958`).
4. On BLE, each part is one `XiaomiCharacteristic.write` on DataUpload, so it may be BLE-chunked again and is encrypted with counter 0.
5. On SPP, each part is one Data-channel packet (`S/XiaomiSppSupport.java:261-271`). That code calls the "sent" callback right after queueing, so there is no flow control.

### 2.4 SPP v1 (`XiaomiSppPacketV1`, `XiaomiSppProtocolV1`)

**Packet layout** (CONFIRMED-SRC, `S/XiaomiSppPacketV1.java:235-330`, `S/XiaomiSppProtocolV1.java:57-107`)

| Offset | Size | Field | Notes |
|---|---|---|---|
| 0 | 3 | Preamble `BA DC FE` | `:37` |
| 3 | 1 | Channel | Low nibble = channel. A non-zero high nibble is "reserved": GB logs it and maps the channel to unknown (`:252-257,318`) |
| 4 | 1 | Flags | bit7 = "flag" (GB always sets it on tx; builder default `true`, `:85`); bit6 = needsResponse; bits 3..0 reserved (`:259-265,319`) |
| 5 | 2 | Length, u16 LE | = payload length **+ 3**, i.e. it counts opcode, serial and data type (`:268,320`) |
| 7 | 1 | Opcode | 0 = READ, 2 = SEND (`:59-60`) |
| 8 | 1 | Frame serial | GB's tx counter starts at 0, increments by 1, and is truncated to 8 bits (`S/XiaomiSppProtocolV1.java:37,114`) |
| 9 | 1 | Data type | 0 = PLAIN, 1 = ENCRYPTED, 2 = AUTH (`:55-57`) |
| 10 | n | Payload | |
| 10+n | 1 | Epilogue `EF` | `:38,281-289` |

- Total size is `11 + n` bytes. The receiver computes the packet size as `length + 8` (`S/XiaomiSppProtocolV1.java:81-83`). **There is no checksum or CRC in v1.** CONFIRMED-SRC
- Resync: when a packet is invalid, GB scans forward for the next `0xBA` byte (`S/XiaomiSppProtocolV1.java:45-54`). CONFIRMED-SRC
- GB **never** sends v1 acknowledgements, even when `needsResponse` is set ("TODO send response if requested by device", `S/XiaomiSppProtocolV1.java:105`). CONFIRMED-SRC

**Channels** (`:40-53,201-233`; CONFIRMED-SRC)

| Raw | Name in GB | GB channel enum | Data type GB uses on tx |
|---|---|---|---|
| 0 | VERSION | Version | PLAIN for the initial request (`S/XiaomiSppSupport.java:75-82`). The generic mapping says ENCRYPTED (`:72`), but GB never sends on it after init |
| 1 | PROTO_RX (W→P protobuf) | ProtobufCommand | – |
| 2 | PROTO_TX (P→W protobuf) | ProtobufCommand / Authentication | ENCRYPTED for normal commands; **AUTH (2)** for type-1 auth commands, which GB routes to the Authentication channel (`S/XiaomiSppSupport.java:251-259`; `:69-70`) |
| 3 | FITNESS | Activity | PLAIN by default (`:78-79`). Receive follows the packet's own data type |
| 4 | VOICE | – (unused) | – |
| 5 | MASS | Data (uploads) | ENCRYPTED (`:73-74`) |
| 7 | OTA | – (unused) | – |

**Encryption in v1** (`S/XiaomiSppPacketV1.java:304-313`, `:152-173`; CONFIRMED-SRC)
- **Tx ProtobufCommand + ENCRYPTED:** `counter = ++encryptionCounter`, so the first encrypted packet uses 1. The protocol instance never resets this counter (`S/XiaomiSppProtocolV1.java:38`). Payload = `counter u16 LE | AES-CCM(encKey, nonce(counter), plaintext)`.
- **Tx other channel + ENCRYPTED** (Data/mass): AES-CCM with counter 0 and **no** counter prefix.
- **Tx AUTH or PLAIN:** no encryption.
- **Rx:** decrypt only if the packet's data type is 1 **and** the handshake has finished. GB decrypts the **entire** payload with the W→P key and counter 0, without stripping any prefix (`:163-170`).

**Version negotiation** (CONFIRMED-SRC, `S/XiaomiSppSupport.java:65-92,273-302`)
1. After RFCOMM connects, GB sets INITIALIZING, then AUTHENTICATING, and sends a v1 READ on the Version channel. With the defaults this is the 11 bytes **`BA DC FE 00 C0 03 00 00 00 00 EF`**: channel 0, flags 0xC0 = flag|needsResponse, length 3, opcode 0, serial 0, data type 0. The exact bytes are INFERRED by evaluating the builder; the fields are CONFIRMED-SRC.
2. GB starts a 5 s timer. On timeout it behaves as if it received an empty version reply, which means it stays on v1.
3. When a Version-channel payload arrives, GB stores its hexdump as device info `SPP_PROTOCOL:`. If `payload[0] >= 2`, GB switches to `XiaomiSppProtocolV2` (`:285-288`).
4. GB calls `protocol.initializeSession()`. In v1 this returns true and GB starts the encrypted handshake at once. In v2 GB first sends a session-config request and waits (section 2.5).

So a v2-capable watch must answer the v1-framed version request with a v1-framed reply. INFERRED: GB's v1 parser is the only parser active at that point.

### 2.5 SPP v2 (`XiaomiSppPacketV2`, `XiaomiSppProtocolV2`)

**Packet layout** (CONFIRMED-SRC, `S/XiaomiSppPacketV2.java:426-513`)

| Offset | Size | Field | Notes |
|---|---|---|---|
| 0 | 2 | Preamble `A5 A5` | `:32` |
| 2 | 1 | Low nibble = packet type; high nibble = flags, not processed ("TODO process flags") | `:430,462-464` |
| 3 | 1 | Sequence number, u8 | `:431,465` |
| 4 | 2 | Payload length, u16 LE (header excluded) | `:432,466` |
| 6 | 2 | Checksum, u16 LE = **CRC-16/ARC** of the payload only | `:433,467,412-424` |
| 8 | n | Payload | |

- Packet size = `8 + length` (`S/XiaomiSppProtocolV2.java:87`). A checksum mismatch makes the packet undecodable: GB logs it and drops it (`:479-490`). CONFIRMED-SRC
- **CRC algorithm:** the source comment says "CRC-16/ARC (poly=0x8005, init=0, xorout=0, refin, refout)" (`:414`). We re-implemented GB's bit loop in Python. It produces the standard ARC check value `0xBB3D` for `"123456789"` and matches a reference ARC on other inputs. INFERRED (verified by re-implementation)
- Resync: scan forward for the next `0xA5` byte (`S/XiaomiSppProtocolV2.java:56-63`). CONFIRMED-SRC

**Packet types** (`:35-38`; CONFIRMED-SRC): 1 = ACK, 2 = SESSION_CONFIG, 3 = DATA. A "TODO NACK" comment means no NACK type is implemented (`:34`).

**ACK packet:** empty payload, sequence number = the sequence being acknowledged.
- GB sends **one ACK per received DATA packet** (`S/XiaomiSppProtocolV2.java:46-53,106-115`). Bytes: `A5 A5 01 <seq> 00 00 00 00` (the CRC of an empty payload is 0; INFERRED by evaluation).
- Received ACKs are only logged. GB does not wait for them (`:116-118`). CONFIRMED-SRC

**SESSION_CONFIG packet** (CONFIRMED-SRC, `:87-254`)
- Opcodes: 1 = START_SESSION_REQUEST, 2 = START_SESSION_RESPONSE, 3 = STOP_SESSION_REQUEST, 4 = STOP_SESSION_RESPONSE (`:88-91`).
- GB sends opcode 1 with sequence 0. The payload is fixed, a TLV list (key u8, length u16 LE, value) after the opcode. The source says it was copied "from packet dump of official app" (`:133-158`):

| Key | Meaning | Length | Value GB sends |
|---|---|---|---|
| 1 | VERSION | 3 | `01 00 00` (1.0.0) |
| 2 | MAX_PACKET_SIZE | 2 | `00 FC` → 0xFC00 = 64512 bytes |
| 3 | TX_WIN | 2 | `20 00` → 32 frames |
| 4 | SEND_TIMEOUT | **one byte `02` only** | `10 27` → 10000 ms |

- The SEND_TIMEOUT entry is encoded with a **1-byte** length, unlike the u16 the decoder expects (`:154-157` vs `:176`). Whether the official app does the same, or the watch tolerates it, is UNKNOWN. It works for GB users; INFERRED.
- Full packet GB sends (evaluated, INFERRED): `A5 A5 02 00 15 00 86 CB 01 01 03 00 01 00 00 02 02 00 00 FC 03 02 00 20 00 04 02 10 27`.
- On receipt of **any** SESSION_CONFIG packet, GB starts the encrypted auth handshake without checking the opcode (`S/XiaomiSppProtocolV2.java:101-105`). The watch's TLVs are parsed and logged only ("TODO store and handle values", `:183`). CONFIRMED-SRC

**DATA packet payload** (CONFIRMED-SRC, `:256-389`)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | Channel (low nibble): 1 = PROTOBUF ("encrypted after authentication"), 2 = DATA ("not encrypted"), 5 = ACTIVITY ("encrypted") (`:257-260`) |
| 1 | 1 | Opcode: 1 = SEND_PLAINTEXT, 2 = SEND_ENCRYPTED (`:262-264`) |
| 2 | n | Payload: AES-128-CTR ciphertext if opcode 2, otherwise plaintext (`:374,382-388`) |

- Tx opcode by channel: Authentication and Data use 1 (plaintext); ProtobufCommand and Activity use 2 (`:335-347`). Authentication and ProtobufCommand both map to raw channel 1 (`:306-319`). CONFIRMED-SRC
- Tx sequence numbers come from a counter that starts at 0 (`S/XiaomiSppProtocolV2.java:39,144`). The session-config request also uses 0. CONFIRMED-SRC
- Rx: GB decrypts when the received opcode is 2. A handler exception is caught so the stream keeps going (`S/XiaomiSppProtocolV2.java:106-115`; see also CHANGELOG 0.83.0 "Xiaomi SPPv2: Fix message processing getting stuck after exception"). CONFIRMED-SRC

---

## 3. Authentication and encryption

### 3.1 The auth key

| Aspect | Behaviour | Citation | Reliability |
|---|---|---|---|
| Source | Entered by the user. The device pref key is `authkey`; GB asks for it at discovery ("long press on the device to enter it") because the bonding style is REQUIRE_KEY. GB has **no** code to obtain or extract the key. | `D/XiaomiCoordinator.java:233-234,518-519`; `app/src/main/res/xml/devicesettings_pairingkey.xml`; strings `discovery_need_to_enter_authkey` (`res/values/strings.xml:678`) | CONFIRMED-SRC |
| Where users get it | Not stated in the source (the wiki is referenced only generically). Community practice is to extract it from Xiaomi's app or cloud. | – | UNKNOWN in source |
| Accepted formats | Exactly 32 chars (expected hex), **or** `0x` + 32 hex chars (34 chars), **or** an all-digit string (the user id for plaintext devices) | `D/XiaomiCoordinator.java:73-74,94-100` | CONFIRMED-SRC |
| Conversion (encrypted) | GB trims the string. If it is 34 chars and starts with `0x`, GB strips the prefix. It hex-decodes the result and copies at most 16 bytes into a zeroed 16-byte buffer, so a shorter or blank key becomes zero-padded or all zeros. | `S/XiaomiAuthService.java:295-313` | CONFIRMED-SRC |
| Use (plaintext devices) | The raw `authkey` string is sent as `Auth.userId`. If it is blank, GB sends `"0000000000"`. | `S/XiaomiAuthService.java:315-324` | CONFIRMED-SRC |
| Quirk | The settings screen's EditText has `maxLength=16` (shared with Huami), which would truncate a 32-char key edited there | `res/xml/devicesettings_pairingkey.xml` | CONFIRMED-SRC (effect INFERRED) |

### 3.2 Encrypted handshake, step by step

This runs on BLE set 1 (`S/XiaomiBleSupport.java:162-169`), on **every** SPP v1 connection after version detection, and on SPP v2 after the session-config reply (sections 2.4 and 2.5). All auth messages use `Command.type = 1` (`S/XiaomiAuthService.java:66-70`).

**Protobuf wire tags** for the auth fields: Auth.userId = 7 (tag `3A`), status = 8 (`40`), phoneNonce = 30 (`F2 01`), watchNonce = 31 (`FA 01`), authStep3 = 32 (`82 02`), authStep4 = 33 (`8A 02`) (`PROTO:39-48`). The field numbers are CONFIRMED-SRC; the tag bytes are INFERRED.

| Step | Dir | (T,S) | Payload (proto messages, `PROTO:39-75`) | GB behaviour | Citation | Reliability |
|---|---|---|---|---|---|---|
| 1 | P→W | (1,26) `CMD_NONCE` | `Auth.phoneNonce = PhoneNonce{ nonce(1): 16 random bytes }` | `SecureRandom` creates a 16-byte phone nonce, and the 16-byte secret is loaded (`:90-97,247-259`). BLE: a single plaintext packet. SPPv1: the AUTH data type on channel 2. SPPv2: plaintext opcode on channel 1 | `S/XiaomiAuthService.java:90-97` | CONFIRMED-SRC |
| 2 | W→P | (1,26) | `Auth.watchNonce = WatchNonce{ nonce(1), hmac(2) }` | Key derivation (3.3), then verification of `hmac` (3.4) | `:126-146,201-219` | CONFIRMED-SRC. Watch nonce length UNKNOWN (GB does not check it; probably 16, INFERRED) |
| 2a | – | – | – | **On HMAC mismatch:** "Authentication failed, please check auth key" toast, then disconnect. No retry | `:132-141,216-219` | CONFIRMED-SRC |
| 3 | P→W | (1,27) `CMD_AUTH` | `Auth.authStep3 = AuthStep3{ encryptedNonces(1), encryptedDeviceInfo(2) }` | See 3.5 | `:221-244` | CONFIRMED-SRC |
| 4 | W→P | (1,27) | Any content. `AuthStep4{unknown1(1), unknown2(2)}` is defined in the proto but GB never reads it | **Any** reply with subtype 27 counts as success: `encryptionInitialized = true`, device state INITIALIZED, `onAuthSuccess()`. GB does **not** check status or AuthStep4 | `:148-158`; `PROTO:64-67` | CONFIRMED-SRC |

### 3.3 Key derivation (exact)

`computeAuthStep3Hmac(secret, phoneNonce, watchNonce)` at `S/XiaomiAuthService.java:261-293` (CONFIRMED-SRC):

1. `PRK = HMAC-SHA256(key = phoneNonce ‖ watchNonce, message = secretKey16)` (`:269-271`).
2. Output `OKM` is 64 bytes. Start with `T(0) = ""`. For `i = 1, 2, …` compute `T(i) = HMAC-SHA256(PRK, T(i−1) ‖ "miwear-auth" ‖ byte(i))` and concatenate until there are 64 bytes (`:264,278-291`). The label is the ASCII string `miwear-auth` (11 bytes, no terminator).

This is exactly **RFC 5869 HKDF-SHA256 with salt = phoneNonce‖watchNonce, IKM = authKey (16 B), info = "miwear-auth", L = 64**. INFERRED: verified in Python, `cryptography`'s HKDF produced byte-identical output to a transcription of GB's loop.

**How GB splits the 64-byte output** (`S/XiaomiAuthService.java:205-208`; CONFIRMED-SRC)

| Bytes | Length | GB name | Used for |
|---|---|---|---|
| 0–15 | 16 | `decryptionKey` | W→P AES key; key for the watch-HMAC check |
| 16–31 | 16 | `encryptionKey` | P→W AES key; key for the phone proof |
| 32–35 | 4 | `decryptionNonce` | W→P nonce prefix |
| 36–39 | 4 | `encryptionNonce` | P→W nonce prefix |
| 40–63 | 24 | – | unused |

### 3.4 Verifying the watch HMAC

GB checks `HMAC-SHA256(key = decryptionKey, watchNonce ‖ phoneNonce)`, all 32 bytes, against `WatchNonce.hmac`. Note the order: **watch nonce first** (`S/XiaomiAuthService.java:215-219`). CONFIRMED-SRC

### 3.5 AuthStep3 contents

| Field | Computation | Citation | Reliability |
|---|---|---|---|
| `encryptedNonces` (bytes) | `HMAC-SHA256(key = encryptionKey, phoneNonce ‖ watchNonce)`, 32 bytes. Despite the name it is a MAC, not ciphertext | `S/XiaomiAuthService.java:230,233` | CONFIRMED-SRC |
| `encryptedDeviceInfo` (bytes) | AES-128-CCM (see 3.6) with `encryptionKey`, P→W nonce **counter 0**, over the serialized `AuthDeviceInfo` | `:231,234` | CONFIRMED-SRC |
| `AuthDeviceInfo.unknown1` (1, required uint32) | `0`. The proto says it "needs to be serialized explicitly" | `:222`; `PROTO:70` | CONFIRMED-SRC |
| `AuthDeviceInfo.phoneApiLevel` (2, **float**) | Android `Build.VERSION.SDK_INT` | `:223`; `PROTO:71` | CONFIRMED-SRC |
| `AuthDeviceInfo.phoneName` (3, string) | `Build.MODEL` | `:224` | CONFIRMED-SRC |
| `AuthDeviceInfo.unknown3` (4, uint32) | `224` (meaning UNKNOWN) | `:225` | CONFIRMED-SRC; meaning UNKNOWN |
| `AuthDeviceInfo.region` (5, string) | The upper-cased first 2 letters of the phone's **language** code, e.g. `EN`. A TODO says it should be the device region | `:226-227` | CONFIRMED-SRC |

- The encrypted handshake sends **no user id**. Phone metadata is the only identity sent (AuthDeviceInfo). CONFIRMED-SRC
- The Redmi Watch 4 coordinator says the watch "likely supports both connection types if we indicate that we are an iOS device in the final auth step" (`D/redmiwatch4/RedmiWatch4Coordinator.java:42-43`). So some AuthDeviceInfo field presumably encodes the phone OS. INFERRED; which field is UNKNOWN.

### 3.6 Session encryption after authentication

**AES-CCM (BLE set 1, and SPP v1)**

| Parameter | Value | Citation | Reliability |
|---|---|---|---|
| Cipher | AES-128 in CCM mode (BouncyCastle `CCMBlockCipher`), no associated data | `S/XiaomiAuthService.java:336-366` (AAD `null` at `:364`) | CONFIRMED-SRC |
| Tag | 32 bits = **4 bytes**, appended after the ciphertext | `:338` (32-bit MAC); the tail position follows from `:350` stripping the last 4 bytes | CONFIRMED-SRC (size); INFERRED (position, standard CCM output) |
| Nonce | 12 bytes | `:176-179,189-192` | CONFIRMED-SRC |
| P→W nonce | `encryptionNonce[4] ‖ 00 00 00 00 ‖ counter (int32 LE)` | `:175-186` | CONFIRMED-SRC |
| W→P nonce | `decryptionNonce[4] ‖ 00 00 00 00 ‖ 00 00 00 00`, so **always counter 0** | `:188-199` | CONFIRMED-SRC |
| P→W counter value | Auth step 3 = 0. BLE commands from 1 (see 2.1.3). BLE DataUpload always 0. SPPv1 protobuf from 1 (++counter); SPPv1 Data always 0 | sections 2.1.3, 2.4 | CONFIRMED-SRC |
| Counter on the wire | BLE: u16 LE before the ciphertext (chunked) or in the single header. SPPv1 protobuf: u16 LE before the ciphertext. Not sent when the counter is the fixed 0 (BLE chunked upload, SPPv1 Data) | `S/XiaomiCharacteristic.java:447-455,482-488`; `S/XiaomiSppPacketV1.java:307-313` | CONFIRMED-SRC |
| MAC check on receive | On by default. If the coordinator returns `checkDecryptionMac() == false` (only the **Redmi Smart Band Pro**), GB drops the last 4 bytes and decrypts with a 0-bit MAC, i.e. **no integrity check** | `S/XiaomiAuthService.java:113-117,345-355`; `D/XiaomiCoordinator.java:595-597`; `D/redmismartbandpro/RedmiSmartBandProCoordinator.java:56-61` | CONFIRMED-SRC |

**AES-CTR (SPP v2)**

| Parameter | Value | Citation | Reliability |
|---|---|---|---|
| Cipher | `AES/CTR/NoPadding`, AES-128 | `S/XiaomiAuthService.java:386-394` | CONFIRMED-SRC |
| P→W | key = `encryptionKey`, **IV = encryptionKey** (the same 16 bytes). The source comments "I wish I was kidding" | `:368-375` | CONFIRMED-SRC |
| W→P | key = `decryptionKey`, IV = `decryptionKey` | `:377-384` | CONFIRMED-SRC |
| Per-packet state | A fresh `Cipher` is created for every packet, so the counter restarts at the IV each time and every packet in one direction uses the same keystream | `:387-393` | CONFIRMED-SRC (consequence INFERRED) |
| Integrity | None at the crypto layer. Only the packet CRC-16 | section 2.5 | CONFIRMED-SRC |
| Applies to | v2 DATA packets with opcode 2: ProtobufCommand and Activity. Auth and Data (uploads) are plaintext | `S/XiaomiSppPacketV2.java:335-347,374,382-388` | CONFIRMED-SRC |

**Implementer pseudocode** (our own wording, summarising the above)
```
okm      = HKDF_SHA256(salt = phone_nonce || watch_nonce, ikm = key16, info = "miwear-auth", len = 64)
k_w2p, k_p2w, n_w2p, n_p2w = okm[0:16], okm[16:32], okm[32:36], okm[36:40]
check      HMAC_SHA256(k_w2p, watch_nonce || phone_nonce) == watch_hmac
proof    = HMAC_SHA256(k_p2w, phone_nonce || watch_nonce)
devinfo  = AES_CCM_enc(k_p2w, nonce = n_p2w || 0u32 || le32(0), tag = 4 bytes, AuthDeviceInfo)
then BLE / SPPv1: AES-CCM, P→W nonce counter = per-message index (u16 on wire), W→P counter = 0
     SPPv2:       AES-CTR(key = k, iv = k) per packet
```

### 3.7 Plaintext (clear-text) mode

| Step | Dir | (T,S) | Payload | GB behaviour | Citation | Reliability |
|---|---|---|---|---|---|---|
| 1 | P→W | (1,5) `CMD_SEND_USERID` | `Auth.userId(7) = <authkey string, or "0000000000">` | Used only for BLE sets 2–5 | `S/XiaomiAuthService.java:99-111`; `S/XiaomiBleSupport.java:170-177` | CONFIRMED-SRC |
| 2 | W→P | (1,5) | `Auth.status(8)` | `status == 1` means success, with `encryptionInitialized = false`: everything that follows is plaintext. Any other status: toast and disconnect | `:148-167` | CONFIRMED-SRC |

SPP never uses the plaintext handshake (`S/XiaomiSppSupport.java:291-293`; `S/XiaomiSppProtocolV2.java:104`). CONFIRMED-SRC

### 3.8 Security observations (INFERRED, important for WearBridge)

1. **W→P CCM nonce reuse:** every watch message is decrypted with the same nonce (counter 0), so CCM nonce reuse leaks the XOR of plaintexts in that direction. We cannot tell from the source whether the watch really reuses it or GB simply tolerates it. UNKNOWN which.
2. **SPPv2 two-time pad:** CTR with IV = key and a restart on every packet means one keystream per direction per session. There is no MAC.
3. The DataUpload path (BLE) and the SPPv1 Data channel always use P→W counter 0, which repeats the auth step's nonce under the same key.
4. Session keys are fresh per connection, because both nonces are fresh. The long-term secret is the user-supplied 16-byte key.
5. Auth step 4 is not validated, so GB does not authenticate the end of the handshake beyond the step-2 HMAC.

---

## 4. Command model

### 4.1 Top-level message

`message Command` (`PROTO:12-33`; CONFIRMED-SRC). proto2 is used so that default values are serialized (`PROTO:1`).

| Field # | Name | Type | Notes |
|---|---|---|---|
| 1 | `type` | uint32, required | Service id |
| 2 | `subtype` | uint32 | Operation |
| 3 | `auth` | Auth | type 1 |
| 4 | `system` | System | type 2 |
| 6 | `watchface` | Watchface | type 4 |
| 9 | `notification` | Notification | type 7 |
| 10 | `health` | Health | type 8 |
| 12 | `weather` | Weather | type 10 |
| 14 | `calendar` | Calendar | type 12 |
| 19 | `schedule` | Schedule | type 17 |
| 20 | `music` | Music | type 18 |
| 23 | `phonebook` | Phonebook | type 21 |
| 24 | `dataUpload` | DataUpload | type 22 |
| 100 | `status` | uint32 | "0 on success on some". Many acks carry only `type`, `subtype` and `status` |

**Dispatch:** each received payload is parsed as `Command` and routed by `type` through a fixed map (`S/XiaomiSupport.java:99-111,217-235`). Unknown types are logged and dropped. Requests with no payload are built as `Command{type, subtype}` only (`S/XiaomiSupport.java:440-448`). CONFIRMED-SRC

**Correlation:** there is no request id. Replies are matched by (type, subtype) alone. CONFIRMED-SRC (no correlation field exists in `PROTO:12-33`)

**Timeouts:** GB keeps no per-command timeout or retry. The only flow control is the BLE link-level ack (2.1). CONFIRMED-SRC (`S/XiaomiCharacteristic.java:73-74` "TODO timeouts")

### 4.2 Service types

| Type | GB class | Citation |
|---|---|---|
| 1 | `XiaomiAuthService` | `S/XiaomiAuthService.java:66` |
| 2 | `XiaomiSystemService` | `SV/XiaomiSystemService.java:74` |
| 4 | `XiaomiWatchfaceService` | `SV/XiaomiWatchfaceService.java:42` |
| 7 | `XiaomiNotificationService` | `SV/XiaomiNotificationService.java:63` |
| 8 | `XiaomiHealthService` | `SV/XiaomiHealthService.java:69` |
| 10 | `XiaomiWeatherService` | `SV/XiaomiWeatherService.java:54` |
| 12 | `XiaomiCalendarService` | `SV/XiaomiCalendarService.java:41` |
| 17 | `XiaomiScheduleService` | `SV/XiaomiScheduleService.java:58` |
| 18 | `XiaomiMusicService` | `SV/XiaomiMusicService.java:34` |
| 21 | `XiaomiPhonebookService` | `SV/XiaomiPhonebookService.java:40` |
| 22 | `XiaomiDataUploadService` | `SV/XiaomiDataUploadService.java:39` |

All CONFIRMED-SRC. A proto comment mentions "(7, 43)" and "(7, 48)" next to Health fields (`PROTO:462,465`), but GB sends those under type 8 (`SV/XiaomiHealthService.java:90-92`). Treat the comment as stale. INFERRED

### 4.3 Master command table (priority features)

**How to read the transport columns.**
- Service and characteristic UUIDs refer to set 1 (FE95). For other sets, substitute that set's CommandWrite (W) or CommandRead (R) characteristic.
- On SPP, P→W uses v1 channel 2 or v2 channel 1, and W→P uses v1 channel 1 or v2 channel 1.
- "Auth" means the message is only valid after the handshake and is AES-encrypted on encrypted transports (section 3).
- "Timeout" is GB's timeout. "none" means GB keeps no timer.

| Device | Protocol | Service UUID | Characteristic UUID | Direction | Command (T,S) | Payload | Authentication | Response | Timeout | Reliability |
|---|---|---|---|---|---|---|---|---|---|---|
| All encrypted | BLE / SPP | 0xFE95 / SPP 0x1101 | 0x0052 W | P→W | Auth nonce (1,26) | `Auth.phoneNonce{nonce 16B}` | pre-auth, plaintext | (1,26) WatchNonce | none | CONFIRMED-SRC |
| All encrypted | BLE / SPP | 0xFE95 | 0x0051 R | W→P | (1,26) | `Auth.watchNonce{nonce, hmac}` | pre-auth | GB sends (1,27) | none | CONFIRMED-SRC |
| All encrypted | BLE / SPP | 0xFE95 | 0x0052 W | P→W | Auth step 3 (1,27) | `Auth.authStep3{encryptedNonces, encryptedDeviceInfo}` | pre-auth (devinfo encrypted) | (1,27) | none | CONFIRMED-SRC |
| Plaintext BLE sets | BLE | 16186f00 etc. | set's write char | P→W | User id (1,5) | `Auth.userId` | none | (1,5) `Auth.status==1` | none | CONFIRMED-SRC |
| All | any | FE95 | W→R | P→W→P | Device info (2,2) | req: none; resp: `System.deviceInfo{serialNumber 1, firmware 2, unknown3 3, model 4}` | Auth | (2,2) | none | CONFIRMED-SRC |
| All | any | FE95 | W→R | P→W→P | Battery (2,1) | resp: `System.power.battery{level 1, state 2 (1 = charging, 2/3 = normal), lastCharge 3}` | Auth | (2,1) | none; GB polls (2,78)+(2,1) every N min if battery polling is on | CONFIRMED-SRC |
| All | any | FE95 | W→R | P→W→P | Device state get (2,78) | resp: `System.basicDeviceState{isCharging 1, batteryLevel 2, isWorn 3, isUserAsleep 4, activityState 5}` | Auth | (2,78). Without batteryLevel GB asks (2,1) | none | CONFIRMED-SRC |
| All | any | FE95 | R | W→P | Device state (2,79) | `System.deviceState{chargingState 1 (1 = charging, 2 = not), wearingState 2 (1/2), sleepState 3 (1/2), warningState 4, activityState 5}` | Auth | GB then sends (2,1) | – | CONFIRMED-SRC (push direction INFERRED) |
| All | any | FE95 | W | P→W | Set time (2,3) | `System.clock{date{y,m,d}, time{h,m,s,ms}, timezone{zoneOffset sint32, dstOffset sint32 (15-min units), name = TZ id}, isNot24hour}` | Auth | none handled | none | CONFIRMED-SRC |
| All | any | FE95 | W | P→W | Language (2,6) | `System.language{code}`, lowercase e.g. `en_us` | Auth | – | none | CONFIRMED-SRC |
| All | any | FE95 | R/W | both | Find phone (2,17) | W→P `System.findDevice`: 0 = start, else stop. P→W stop: findDevice = 1 | Auth | – | none | CONFIRMED-SRC |
| All except S1 / S1 Active / S1 Pro | any | FE95 | W | P→W | Find watch (2,18) | `System.findDevice`: 0 = start, 1 = stop | Auth | watch may echo (2,18); only logged | none | CONFIRMED-SRC |
| All | any | FE95 | W | P→W | Notification (7,0) | `Notification.notification2.notification3{package 1, appName 2, title 3, unknown4 "" 4, body 5, timestamp "yyyyMMdd'T'HHmmss" 6, id 7, isCall 8, repliesAllowed 11, key 12, openOnPhone 13}` | Auth | none | none | CONFIRMED-SRC |
| All | any | FE95 | W/R | both | Dismiss (7,1) | `Notification.notificationDismiss{notificationId[]{id 1, package 2, key 4}}` | Auth | W→P dismiss raises a GB DISMISS event | none | CONFIRMED-SRC |
| All | any | FE95 | W | P→W | Incoming call (7,0) | notification3 with `id=0, package="phone", appName="phone", isCall=true, repliesAllowed=<SMS permission>, title=name or "?", body=number or "?"` | Auth | – | none | CONFIRMED-SRC |
| All | any | FE95 | W | P→W | Call ended (7,1) | dismiss `{id=0, package="phone"}` (any call state other than INCOMING or OUTGOING) | Auth | – | none | CONFIRMED-SRC |
| All | any | FE95 | R | W→P | Reject (7,2) / Ignore (7,5) | none | Auth | GB call control | – | CONFIRMED-SRC |
| All | any | FE95 | R | W→P | Open on phone (7,8) | `Notification.openOnPhone = NotificationId{id…}` | Auth | GB OPEN event | – | CONFIRMED-SRC |
| All | any | FE95 | W/R | both | Canned replies get (7,9) / set (7,12) | get req: `Notification.unknown8 = 1`; resp/set: `cannedMessages{minReplies 1, reply[] 2, maxReplies 3}` | Auth | (7,9) | none | CONFIRMED-SRC |
| All | any | FE95 | R→W | W→P→W | SMS reply (7,13) → ack (7,14) | W→P `notificationReply{unknown1, message 2, unknown3, number 4}`; P→W `notificationReplyStatus` 0 = ok, 1 = fail | Auth | GB sends the SMS, rejects the call, acks | none | CONFIRMED-SRC |
| All | any | FE95 | R/W | both | Alarms get (17,0) | resp `Schedule.alarms{alarm[]{id 1-based, alarmDetails{time{h,m}, repeatMode 0 = once / 1 = daily / 5 = weekly, repeatFlags (Mon=1…Sun=64), enabled, smart 1 = smart / 2 = normal}}, maxAlarms 2, unknown3, unknown4}` | Auth | (17,0) | none | CONFIRMED-SRC |
| All except Redmi Smart Band Pro | any | FE95 | W | P→W | Alarm create (17,1) | `Schedule.createAlarm = AlarmDetails` | Auth | (17,1) ack. When all pending acks arrive GB re-reads (17,0) | none | CONFIRMED-SRC |
| same | any | FE95 | W | P→W | Alarm edit (17,2) | `Schedule.editAlarm = Alarm{id, alarmDetails}` | Auth | not handled | none | CONFIRMED-SRC (the proto comment says "17,3 → returns 17,5"; conflict, UNKNOWN) |
| same | any | FE95 | W | P→W | Alarm delete (17,4) | `Schedule.deleteAlarm{id[]}` | Auth | not handled | none | CONFIRMED-SRC |
| All | any | FE95 | W→R | P→W→P | Activity list today (8,1) | P→W `Health.activitySyncRequestToday{unknown1 = 0}`; W→P `Health.activityRequestFileIds` = N×7 bytes | Auth | (8,1). GB then sends (8,2) | none | CONFIRMED-SRC |
| All | any | FE95 | W→R | P→W→P | Activity list past (8,2) | P→W no payload; W→P `activityRequestFileIds` | Auth | (8,2) | none | CONFIRMED-SRC |
| All | any | FE95 | W, then 0x0053 | P→W, then W→P | Request file (8,3) | P→W `Health.activityRequestFileIds` = one 7-byte id; the file arrives on the **activity** char/channel (2.2) | Auth | file chunks | **5 s** per file | CONFIRMED-SRC |
| All | any | FE95 | W | P→W | Ack file (8,5) | `Health.activitySyncAckFileIds` = 7-byte id. Sent after a valid CRC unless "keep activity data on device" is on | Auth | – | – | CONFIRMED-SRC (purpose "delete on watch" INFERRED) |
| All | any | FE95 | W | P→W | User info (8,0) | `Health.userInfo{height cm 1, weight kg float 2, birthday YYYYMMDD 3, gender 1 = M / 2 = F 4, maxHeartRate 5, goalCalories 6, goalSteps 7, goalStanding h 9, goalMoving min 11}` | Auth | (8,0) status | none | CONFIRMED-SRC |
| All | any | FE95 | W/R | both | HR config get (8,10) / set (8,11) | `Health.heartRate{disabled 1, interval min 2 (0 = smart, 1, 10, 30), alarmHighEnabled 3, alarmHighThreshold 4, advancedMonitoring{enabled} 5 (= sleep-detection HR), unknown7 = 1, heartRateAlarmLow{enabled, threshold} 8, breathingScore 1 = on / 2 = off 9}` | Auth | (8,10)/(8,11) status | none | CONFIRMED-SRC |
| All except Mi Watch Lite | any | FE95 | W/R | both | Realtime start (8,45) / stop (8,46) / event (8,47) | start/stop: no payload; event: `Health.realTimeStats{steps 1, calories 2, unknown3, heartRate 4, unknown5, standingHours 6}` | Auth | stream of (8,47) | none (a one-shot HR test stops at the first HR > 10) | CONFIRMED-SRC |
| All | any | FE95 | W→R | P→W→P | Music get (18,0) → state (18,1) | W→P (18,0) no payload; P→W `Music.musicInfo{state 0 = none / 1 = playing / 2 = paused, volume 2, track 4, artist 5, position 6, duration 7}` | Auth | – | none | CONFIRMED-SRC |
| All | any | FE95 | R | W→P | Media key (18,2) | `Music.mediaKey{key 0 = play / 1 = pause / 3 = prev / 4 = next / 5 = volume, volume}`; "volume" maps to up or down by comparing with the current volume | Auth | – | – | CONFIRMED-SRC |
| All | any | FE95 | W | P→W | Weather current (10,0) | `Weather.current{metadata, weatherCondition, temperature, humidity, wind, uv, aqi, warning, pressure}` | Auth | (10,0) status | none | CONFIRMED-SRC |
| All except Mi Watch Lite | any | FE95 | W | P→W | Calendar sync (12,1) | `Calendar.calendarSync{event[]{title, description, location, start, end (epoch s), allDay, notifyMinutesBefore}, disabled}` | Auth | none handled | none | CONFIRMED-SRC |

The "Device" column marks features coordinators disable: `supportsFindDevice` false for S1, S1 Active and S1 Pro; `supportsAlarms` false for Redmi Smart Band Pro; `supportsCalendarEvents` and `supportsRealtimeData` false for Mi Watch Lite (section 7).

### 4.4 Per-service detail

#### 4.4.1 System (type 2)

Source: `SV/XiaomiSystemService.java`. Payload container `System` (`PROTO:81-150`). All rows CONFIRMED-SRC.

| Sub | GB constant | Dir | Payload field (System.#) | GB behaviour | Lines |
|---|---|---|---|---|---|
| 1 | CMD_BATTERY | P→W req / W→P resp | `power(2).battery` | level and state (1 = charging, 2/3 = normal); re-arms the poll timer | 76, 143-145, 345-380 |
| 2 | CMD_DEVICE_INFO | req/resp | `deviceInfo(3)` | firmware → fwVersion, model → hwVersion, serial → device info | 77, 140-142, 332-343 |
| 3 | CMD_CLOCK | P→W | `clock(4)` | sent on auth (if "sync time on connect", default true) and on GB `onSetTime` and time-format changes | 78, 293-330; `S/XiaomiSupport.java:251-259,427-429` |
| 5 | CMD_FIRMWARE_INSTALL | P→W req `firmwareInstallRequest(16){unknown1 0, unknown2 0, version, md5 hex lowercase}` / W→P `firmwareInstallResponse(17){status}` | status 0 → upload type 32. **Not reachable**: `XiaomiFWHelper.parseAsFirmware()` always returns false | 79, 146-157, 925-945; `D/XiaomiFWHelper.java:364-367` |
| 6 | CMD_LANGUAGE | P→W | `language(20){code}` | `<lang>_<COUNTRY>` lowercased, or the user pref | 80, 264-291 |
| 7/8 | CAMERA_REMOTE_GET/SET | both | `camera(15){enabled}` | – | 81-82, 167-172, 492-517 |
| 9/21 | PASSWORD_GET/SET | both | `password(19){state 1 = disabled / 2 = enabled, password, unknown3}` | 6-digit (4-digit on Redmi Smart Band Pro) | 83, 88, 158-160, 382-427 |
| 14 | MISC_SETTING_GET | – | `miscSettingGet(34)` | defined, unused | 84 |
| 15 | MISC_SETTING_SET | P→W | `miscSettingSet(35).wearingMode{mode 0 = band / 1 = pebble / 2 = necklace}` | – | 85, 164-166, 460-490 |
| 17 | FIND_PHONE | both | `findDevice(5)` | see table 4.3 | 86, 173-184, 896-910 |
| 18 | FIND_WATCH | P→W | `findDevice(5)` 0 = start, 1 = stop | – | 87, 185-190, 912-923 |
| 23 | DND_MODE_SET | W→P | `dndStatus(11){status 0 = enabled, 2 = disabled}` | logged only | 89, 161-163 |
| 29/30 | DISPLAY_ITEMS_GET/SET | both | `displayItems(10){displayItem[]{code, name, disabled, isSettings, unknown5 = 1, inMoreSection}}` | the "settings" item is always kept | 90-91, 191-193, 519-647 |
| 39 | WORKOUT_TYPES_GET | req/resp | `workoutTypes(14){workoutType[]{type, unknown2}}` | stored as a CSV pref | 92, 194-196, 649-661 |
| 42 | MISC_SETTING_SET_FROM_BAND | W→P | `miscSettingSet(35)` | updates the wear-mode pref | 93, 197-199, 429-458 |
| 43 | SILENT_MODE_GET | W→P | – | GB replies (2,44) | 94, 200-202, 715-718 |
| 44 | SILENT_MODE_SET_FROM_PHONE | P→W | `phoneSilentModeSet(37){phoneSilentMode{silent}}` | – | 95, 727-740 |
| 45 | SILENT_MODE_SET_FROM_WATCH | W→P | same | sets phone ringer | 96, 203-205, 720-725 |
| 51/52 | WIDGET_SCREENS_GET/SET | both | `widgetScreens(28)` | stored as a raw protobuf hex string and sent back as-is | 97-98, 206-211, 849-894 |
| 53 | WIDGET_PARTS_GET | req/resp | `widgetParts(29)` | – | 99, 212-214, 858-866 |
| 78 | DEVICE_STATE_GET | req/resp | `basicDeviceState(48)` | see 4.3 | 100, 215-219, 742-811 |
| 79 | DEVICE_STATE | W→P | `deviceState(49)` | see 4.3 | 101, 220-224, 813-847 |

- Subtypes that appear only in proto comments, with no GB constant: 34 (comment on `dndStatus`, `PROTO:95`, which conflicts with GB's handler using 23), and 46, 47, 58 and 59 (vibration-pattern messages, `PROTO:130-143`). Which subtype is right for DND is UNKNOWN.
- Init requests on connect, in order: 2, 78, 1, 9, 29, 7, 51, 53, 39 (`SV/XiaomiSystemService.java:120-135`).

#### 4.4.2 Notification (type 7)

Source: `SV/XiaomiNotificationService.java`. Payload `Notification` (`PROTO:662-735`). All CONFIRMED-SRC.

| Sub | Constant | Dir | Payload | Lines |
|---|---|---|---|---|
| 0 | NOTIFICATION_SEND | P→W | `notification2(3).notification3(1)`; `openOnPhone = true` when GB has a notification key | 65, 169-231, 292-328 |
| 1 | NOTIFICATION_DISMISS | both | `notificationDismiss(4)` | 66, 105-113, 233-266, 273-289 |
| 2 | CALL_REJECT | W→P | – | 67, 114-118 |
| 5 | CALL_IGNORE | W→P | – | 68, 119-123 |
| 6/7 | SCREEN_ON_ON_NOTIFICATIONS_GET/SET | both | `screenOnOnNotifications(7)` bool | 69-70, 124-135, 331-346 |
| 8 | OPEN_ON_PHONE | W→P | `openOnPhone(2)` NotificationId. **Quirk:** this case has no `return`, so it falls through and also runs the canned-messages handler | 71, 136-143 |
| 9 | CANNED_MESSAGES_GET | both | req `unknown8(8) = 1`; resp `cannedMessages(9)` | 72, 141-143, 394-430 |
| 12 | CANNED_MESSAGES_SET | P→W | `cannedMessages(9)` padded to minReplies with `"-"` | 73, 348-392 |
| 13 | CALL_REPLY_SEND | W→P | `notificationReply(12)` | 74, 144-146, 476-505 |
| 14 | CALL_REPLY_ACK | P→W | `notificationReplyStatus(13)` | 75, 507-517 |
| 16 | NOTIFICATION_ICON_QUERY | W→P | `notificationIconQuery(16){package}`. The package name may be truncated; GB matches it by prefix against the last 32 packages | 77, 150-152, 440-474 |
| 15 | NOTIFICATION_ICON_REQUEST | P→W reply / W→P request | P→W `notificationIconReply(14){package}`; W→P `notificationIconRequest(15){status, pixelFormat, size}` → upload type 50 | 76, 147-149, 465-473, 519-555 |

- Pixel formats for icons: 0 = RGB565 LE, 1 = RGB565 BE, 2 = XRGB8888 LE, 3 = ARGB8888 LE, 7 = ARGB8565 LE, 8 = ABGR8565 LE (`S/XiaomiBitmapUtils.java:39-44`). CONFIRMED-SRC
- The proto comment gives the notification key format as `"0|<package>|<id 2 complement>|null|12345"` (`PROTO:700`). CONFIRMED-SRC (comment)
- **Emoji:** before sending, GB replaces 89 specific emoji with private glyphs U+A002…U+A064 (Yi Syllables block) (`S/XiaomiSupport.java:462-465,579-759`). This is applied through `sanitizeNotifText` (`GB/service/DeviceCommunicationService.java:777-787`). The coordinator declares `supportsUnicodeEmojis = true` (`D/XiaomiCoordinator.java:381-382`). CONFIRMED-SRC

#### 4.4.3 Health (type 8)

Source: `SV/XiaomiHealthService.java`. Payload `Health` (`PROTO:436-608`). All CONFIRMED-SRC.

| Sub | Constant | Dir | Payload (Health.#) | Lines |
|---|---|---|---|---|
| 0 | SET_USER_INFO | P→W | `userInfo(1)`. maxHR = 220−age if age ≤ 40, else 207−0.7·age; clamped to 175 outside 100..220 | 71, 263-306 |
| 1 | ACTIVITY_FETCH_TODAY | both | P→W `activitySyncRequestToday(5){unknown1 = 0}`; W→P `activityRequestFileIds(2)` | 72, 788-800, 838-864 |
| 2 | ACTIVITY_FETCH_PAST | both | P→W none; W→P `activityRequestFileIds(2)` | 73, 802-810 |
| 3 | ACTIVITY_FETCH_REQUEST | P→W | `activityRequestFileIds(2)` = one 7-byte id | 74, 812-823 |
| 5 | ACTIVITY_FETCH_ACK | P→W | `activitySyncAckFileIds(3)` = one 7-byte id | 75, 825-836 |
| 8/9 | SPO2 get/set | both | `spo2(7){unknown1 = 1, allDayTracking 2, alarmLow 4{enabled, threshold (90/85/80)}}` | 76-77, 437-478 |
| 10/11 | HEART_RATE get/set | both | `heartRate(8)` (see 4.3); GB pref seconds/60 → minutes, −1 → smart (0) | 78-79, 480-556 |
| 12/13 | STANDING_REMINDER get/set | both | `standingReminder(9){enabled, start, end, dnd, dndStart 6, dndEnd 7}` (HourMinute) | 80-81, 558-606 |
| 14/15 | STRESS get/set | both | `stress(10){allDayTracking, relaxReminder{enabled, unknown2 = 0}}` | 82-83, 608-638 |
| 21/22 | GOAL_NOTIFICATION get/set | both | `goalNotification(13){enabled, unknown2 = 1}` | 84-85, 308-339 |
| 26 | WORKOUT_WATCH_STATUS | W→P | `workoutStatusWatch(20){timestamp, sport 3, status 4 (0 started / 1 resumed / 2 paused / 3 finished), activityFileIds 5, …}`. GB ignores `activityFileIds` | 86, 685-710 |
| 30 | WORKOUT_WATCH_OPEN | both | W→P `workoutOpenWatch(25){sport, unknown2}`; P→W `workoutOpenReply(26)`: `{3,2,10}` = GPS disabled, `{0,2,2}` = fix acquired | 87, 640-683, 712-728 |
| 35/36 | VITALITY_SCORE get/set | both | `vitalityScore(14){sevenDay, dailyProgress}` | 88-89, 401-435 |
| 42/43 | GOALS get/set | both | `goalsConfig(38){currentGoals[], supportedGoals[]}`; goal id 3 = moving time, 4 = standing time; ids 1 and 2 "TODO confirm" | 91-92, 117-120, 341-399 |
| 45/46/47 | REALTIME_STATS start/stop/event | see 4.3 | `realTimeStats(39)` | 93-95, 866-951 |
| 48 | WORKOUT_LOCATION | P→W | `workoutLocation(40){unknown1 = 2, timestamp, lon, lat, alt, speed, bearing}`; accuracy fields left out | 90, 730-756 |

- Init requests: (8,0) set user info, then gets 8, 10, 12, 14, 21, 42, 35 (`:195-204`).
- Sleep and steps have **no dedicated command**. They come only from activity files (section 5), realtime stats (8,47) steps/HR, and sleep-state pushes in (2,78)/(2,79). CONFIRMED-SRC
- Sleep-mode schedule is in the Schedule service, (17,8)/(17,9).

#### 4.4.4 Schedule (type 17)

Source: `SV/XiaomiScheduleService.java`. Payload `Schedule` (`PROTO:838-936`). All CONFIRMED-SRC unless noted.

| Sub | Constant | Payload (Schedule.#) | Notes | Lines |
|---|---|---|---|---|
| 0 | ALARMS_GET | `alarms(1)` | `maxAlarms` → alarm slot count pref; GB position = watch id − 1 | 60, 504-572 |
| 1 | ALARMS_CREATE | `createAlarm(2)` | GB counts pending acks and re-reads alarms when they reach 0 | 61, 109-116, 467-472 |
| 2 | ALARMS_EDIT | `editAlarm(3){id = position+1, details}` | the proto comment claims subtype 3 → reply 5 (UNKNOWN which is right; GB uses 2) | 62, 457-466; `PROTO:843` |
| 4 | ALARMS_DELETE | `deleteAlarm(5){id[]}` (watch ids) | one message for all deletions | 63, 484-501 |
| 8/9 | SLEEP_MODE get/set | `sleepMode(9){enabled, schedule{start, end, unknown3 = 0}}` | – | 64-65, 589-629 |
| 10/11 | WORLD_CLOCKS get/set | `worldClocks(11){worldClock[] string codes}` | Only two codes mapped: Europe/Lisbon = `C173`, Australia/Sydney = `C151`; the code table is UNKNOWN | 66-67, 85-89, 370-403 |
| 14 | REMINDERS_GET | `reminders(10){reminder[], maxReminders}` | GB reminder id = `"xiaomi_" + id` | 68, 165-254 |
| 15/17/18 | REMINDERS create/edit/delete | `createReminder(14)` ReminderDetails{date, time, repeatMode, repeatFlags, title} / `editReminder(15)` / `deleteReminder(17)` | max title length 20 (`D/XiaomiCoordinator.java:306-308`) | 69-71, 255-368 |

- Repeat-mode constants: 0 once, 1 daily, 5 weekly, 7 monthly, 8 yearly (`:73-77`). GB only produces 0, 1 and 5. GB's daily mask is 127 (all seven bits; `GB/model/Alarm.java:28-37`), which maps to mode 1.
- Init: alarms (only if `supportsAlarms()`), reminders, world clocks, sleep mode (`:143-150`).

#### 4.4.5 Weather (type 10)

Source: `SV/XiaomiWeatherService.java`. Payload `Weather` (`PROTO:741-832`). All CONFIRMED-SRC.

| Sub | Constant | Dir | Payload | Lines |
|---|---|---|---|---|
| 0 | SET_CURRENT_WEATHER | P→W | `current(1)`: metadata{publicationTimestamp ISO-8601 with a colon in the offset, cityName "", locationName, locationKey `accu:<abs(hash)%1000000>`, isCurrentLocation}; condition (Xiaomi code, `D/XiaomiWeatherConditions.java:27-…`); temp °C ("℃"); humidity "%"; wind = Beaufort with direction as the unit string; uv; aqi (unit "Unknown"); warnings (empty); pressure (hPa×100 as float) | 56, 286-310 |
| 1 | UPDATE_DAILY_FORECAST | P→W | `forecast(2){metadata, entries{entry[]{aqi, conditionRange, temperatureRange, temperatureSymbol, sunriseSunset}}}`: today plus up to 6 days | 57, 312-369 |
| 2 | UPDATE_HOURLY_FORECAST | P→W | same container: up to 23 hourly entries; range "from" = 0 | 58, 371-400 |
| 3 | REQUEST_CONDITIONS_FOR_LOCATION | W→P | `location(5){code, name}` or empty → GB sends 0/1/2 | 59, 132-135, 495-528 |
| 5 | GET_LOCATIONS | both | resp `locations(4)`; `status == 1` means multiple locations are unsupported | 60, 136-139, 550-… |
| 6 | SET_LOCATIONS | P→W | `locations(4)` | 61, 140-159 |
| 7 | ADD_LOCATION | P→W | `location(5)`; reply status 0 ok, 1 unsupported, 3 already present | 62, 160-182, 271-280 |
| 8 | REMOVE_LOCATIONS | P→W | `locations(4)` | 63, 183-202 |
| 9/10 | GET/SET_WEATHER_PREFS | P→W | `prefs(6){temperatureScale 1 = C / 2 = F, weatherWarningsEnabled}`; GB only sends set | 64-65, 469-493 |

Replies are generic `Command.status`: 0 = ok, 1 = unsupported (`:84-227`). CONFIRMED-SRC

#### 4.4.6 Music (18), Calendar (12), Phonebook (21), Watchface (4), DataUpload (22)

All CONFIRMED-SRC.

| Type,Sub | Dir | Payload | Lines |
|---|---|---|---|
| 18,0 | W→P | none; GB replies (18,1) | `SV/XiaomiMusicService.java:36,67-71` |
| 18,1 | P→W | `music.musicInfo` (see 4.3) | `:37,127-162` |
| 18,2 | W→P | `music.mediaKey` | `:38-44,72-105` |
| 12,1 | P→W | `calendar.calendarSync`. A full re-sync on every change; skipped if the set of events is unchanged; ~50 events max (`MAX_EVENTS = 50`, TODO confirm); `disabled = true` when sync is off | `SV/XiaomiCalendarService.java:43-45,84-146` |
| 21,2 | W→P | `phonebook.requestedPhoneNumber(2)` | `SV/XiaomiPhonebookService.java:43,65-72` |
| 21,3 | P→W | `phonebook.contactInfo(3){displayName, phoneNumber}`, honouring GB call-privacy modes | `:44,78-142` |
| 21,5 | – | defined, unused (ADD_CONTACT_LIST) | `:45` |
| 21,7 | P→W | `phonebook.contactList(4)`, max 10 contacts | `:46,144-164` |
| 4,0 | both | `watchface.watchfaceList(1){watchface[]{id, name, active, canDelete, …}}` | `SV/XiaomiWatchfaceService.java:44,63-65,91-127` |
| 4,1 | P→W | `watchface.watchfaceId(2)` (numeric string). GB's UUID mapping pads the id with `F` to 32 hex chars | `:45,129-150,209-227` |
| 4,2 | P→W | `watchface.watchfaceId(2)`; refused for non-deletable or active faces | `:46,156-187` |
| 4,4 | both | P→W `watchfaceInstallStart(6){id, size}`; W→P `installStatus(5)` 0 = proceed (comment: 2 = already installed) → upload type 16 | `:47,74-85,189-207`; `PROTO:400-403` |
| 22,0 | both | P→W `dataUpload.dataUploadRequest(1){type (16 watchface / 32 firmware / 50 icon), md5sum 16 raw bytes, size}`; W→P `dataUploadAck(2){md5sum, unknown2 (must be 0), resumePosition (must be 0), chunkSize}`. Any other value aborts | `SV/XiaomiDataUploadService.java:41-45,59-118` |

- Watchface file check: magic bytes `5A A5`; numeric id as a NUL-terminated string at offset 0x28; name at 0x68, or a localisation table when `FF FF FF FF` sits at 0x68 (`D/XiaomiFWHelper.java:320-362`). CONFIRMED-SRC

---

## 5. Activity file format (`activity/`)

### 5.1 File id (7 bytes)

| Offset | Size | Field | Citation |
|---|---|---|---|
| 0 | u32 LE | Start timestamp, Unix seconds | `SA/XiaomiActivityFileId.java:92,107` |
| 4 | s8 | Time zone, in 15-minute blocks | `:93,108` |
| 5 | u8 | Version | `:94,109` |
| 6 | u8 | Flags: **bit 7** = type (0 = ACTIVITY, 1 = SPORTS); **bits 6..2** = subtype (5 bits); **bits 1..0** = detail type (0 = DETAILS, 1 = SUMMARY, 2 = GPS_TRACK) | `:95,110-118,235-240` |

- All rows CONFIRMED-SRC. The in-code comments number the bits MSB-first ("bit 0 is type"); this table uses conventional LSB numbering.
- Test vector from GB's unit test: `21 F3 28 65 04 03 A0` decodes to ts 1697182497, tz 4, version 3, SPORTS, subtype 8 = FREESTYLE, DETAILS (`app/src/test/java/nodomain/freeyourgadget/gadgetbridge/service/devices/xiaomi/activity/XiaomiActivityFileIdTest.java:49-60`). CONFIRMED-SRC
- An id with timestamp 0 **and** version 0 is skipped as invalid (`SV/XiaomiHealthService.java:852-855`). CONFIRMED-SRC
- Fetch order: a priority queue sorted by timestamp, tz, type, subtype, then detail type (SUMMARY before DETAILS before GPS), then version. Duplicates are ignored (`SA/XiaomiActivityFileId.java:140-150,252-265`; `SA/XiaomiActivityFileFetcher.java:157-177`). CONFIRMED-SRC
- Raw dump file name: `xiaomi_<yyyyMMdd'T'HHmmss>_<TT>_<SS>_<DD>_v<ver>.bin` in `rawFetchOperations/` (`SA/XiaomiActivityFileId.java:152-164`; `SA/XiaomiActivityFileFetcher.java:202-217`). CONFIRMED-SRC

**Known type, subtype and detail combinations, with the GB parser for each** (`SA/XiaomiActivityFileId.java:192-211`; `SA/XiaomiActivityParser.java:75-131`; CONFIRMED-SRC)

| Type | Subtype code | GB name | Detail | Parser | Versions GB accepts |
|---|---|---|---|---|---|
| ACTIVITY | 0x00 | ACTIVITY_DAILY | DETAILS | DailyDetailsParser | 1, 2, 3, 4 |
| ACTIVITY | 0x00 | ACTIVITY_DAILY | SUMMARY | DailySummaryParser | 5 |
| ACTIVITY | 0x03 | ACTIVITY_SLEEP_STAGES | DETAILS | SleepStagesParser | 2 |
| ACTIVITY | 0x06 | ACTIVITY_MANUAL_SAMPLES | DETAILS | ManualSamplesParser | 2 |
| ACTIVITY | 0x08 | ACTIVITY_SLEEP | any (seen as DETAILS v2 and SUMMARY v4) | SleepDetailsParser | ≤ 4 |
| SPORTS | 0x01 | OUTDOOR_RUNNING | SUMMARY | WorkoutSummaryParser (walking-v1 layout) | 4 |
| SPORTS | 0x02 | OUTDOOR_WALKING_V1 | SUMMARY | same | 4 |
| SPORTS | 0x03 | TREADMILL | SUMMARY | same | 5 |
| SPORTS | 0x06 | OUTDOOR_CYCLING_V2 | SUMMARY | same | 4 |
| SPORTS | 0x07 | INDOOR_CYCLING | SUMMARY | same | 8, 9 |
| SPORTS | 0x08 | FREESTYLE | SUMMARY | same | 5 (Band 8 Active), 8, 9, 10 |
| SPORTS | 0x09 | POOL_SWIMMING | SUMMARY | same | 6 |
| SPORTS | 0x0B | ELLIPTICAL | SUMMARY | same | 3 |
| SPORTS | 0x0D | ROWING | SUMMARY | same | 4 |
| SPORTS | 0x0E | JUMP_ROPING | SUMMARY | same | 3, 5 |
| SPORTS | 0x10 | HIIT | SUMMARY | same | 5 |
| SPORTS | 0x16 | OUTDOOR_WALKING_V2 | SUMMARY | same | 1 (Band 8 Active), 4, 5, 6 |
| SPORTS | 0x17 | OUTDOOR_CYCLING | SUMMARY | same | 4, 5, 6 |
| SPORTS | any | – | GPS_TRACK | WorkoutGpsParser | 1, 2 |
| SPORTS | any | – | DETAILS | **none** (no parser; the file is dumped and acked only) | – |

Versions for workout summaries: `SAI/WorkoutSummaryParser.java:250-830` (per-sport `get…Parser` switch statements). CONFIRMED-SRC

### 5.2 File container

Layout: `fileId (7) | pad 0x00 (1) | header (version-dependent) | body | CRC32 (u32 LE)`.
- The fetcher checks that the file is at least 13 bytes. It then compares standard CRC-32 over `[0 .. len−4)` with the trailing u32 LE, and warns if byte 7 ≠ 0 (`SA/XiaomiActivityFileFetcher.java:98-124`). CONFIRMED-SRC
- A CRC failure skips the file **without acking it** (`:108-117`). CONFIRMED-SRC
- Parsers strip the CRC inconsistently. DailyDetails, ManualSamples and WorkoutGps strip the trailing 4 bytes. SleepStages, SleepDetails and DailySummary do not. WorkoutSummary checks the CRC itself, and if it fails assumes a legacy dump that lacks the pad byte (`SAI/WorkoutSummaryParser.java:160-176`). CONFIRMED-SRC. The effect on SleepStages, which loops until the buffer ends, is UNKNOWN; a stray 4-byte tail would cause an underflow. INFERRED

### 5.3 Daily details (ACTIVITY/0x00/DETAILS)

Source: `SAI/DailyDetailsParser.java`; bitfield helper `SAI/XiaomiComplexActivityParser.java`.

- **Header size by version:** v1/v2 = 4 bytes, v3 = 5, v4 = 6 (`:50-66`). CONFIRMED-SRC
- **Header semantics:** each header **nibble** (high nibble first) describes one "group" in a record (`XiaomiComplexActivityParser.java:49-68,83-90`). CONFIRMED-SRC
  - Bit 3 (0x8) set means the group is present in the record. If clear, the group is skipped and no bytes are consumed.
  - Bits 2, 1, 0 are validity flags for sub-values 0, 1, 2 (`:104-110`).
  - `get(offset, nBits)` extracts a bitfield counted from the group's MSB (`:112-115`).
- **Records:** one record per minute, starting at the file-id timestamp (`DailyDetailsParser.java:83-91,171`). CONFIRMED-SRC

| Group | Width | Known content | Citation | Reliability |
|---|---|---|---|---|
| 0 | 16 | bit 15 = UNKNOWN; bit 14 = "includeExtraEntry" (valid if sub 1); bits 13..0 = **steps** (valid if sub 2) | `:94-103` | CONFIRMED-SRC (bit 15 UNKNOWN) |
| 1 | 8 | low 6 bits = "calories" (parsed, not stored); top 2 bits UNKNOWN ("activity type?") | `:105-110` | CONFIRMED-SRC / UNKNOWN |
| 2 | 8 | UNKNOWN | `:112-114` | UNKNOWN |
| 3 | 16 | UNKNOWN ("TODO distance") | `:116-118` | UNKNOWN |
| 4 | 8 | **heart rate** (bpm, valid if sub 0) | `:120-125` | CONFIRMED-SRC |
| 5 | 8 | "energy" (not stored) | `:127-131` | CONFIRMED-SRC (meaning INFERRED) |
| 6 | 16 | UNKNOWN | `:133-135` | UNKNOWN |
| 7 (v ≥ 3) | 8 | **SpO2** | `:137-143` | CONFIRMED-SRC |
| 8 (v ≥ 3) | 8 | **stress** (255 = invalid) | `:144-152` | CONFIRMED-SRC |
| extra (if includeExtraEntry) | 8 | UNKNOWN | `:155-159` | UNKNOWN |
| v ≥ 4 | 16 + 16 | "light value", "body momentum" (not stored) | `:161-167` | CONFIRMED-SRC (names from comments) |

### 5.4 Daily summary v5 (ACTIVITY/0x00/SUMMARY)

Source: `SAI/DailySummaryParser.java:44-105`. After the id, pad and a 4-byte header, the body is (all LE). CONFIRMED-SRC
1. steps u32
2. 3 unknown bytes
3. HR: resting u8, max u8, maxTs u32, min u8, minTs u32, avg u8
4. stress: avg u8, max u8, min u8
5. standing: 3-byte bitmap, one bit per hour from 00:00
6. calories s16
7. 3 unknown bytes
8. SpO2: max u8, maxTs u32, min u8, minTs u32, avg u8
9. training load: day s16, week s16, level u8 ("TODO confirm")
10. vitality: increase light u8, moderate u8, high u8, current s16

### 5.5 Manual samples v2 (ACTIVITY/0x06/DETAILS)

Source: `SAI/ManualSamplesParser.java:48-108`. CONFIRMED-SRC
- There is no header. Records are `ts u32 | type u8 | value`.
- Types: 0x11 = HR, 0x12 = SpO2 and 0x13 = stress (1-byte value); 0x44 = temperature (4 bytes; the comment says it is really 2×u16) (`D/XiaomiManualSampleProvider.java:36-39`).
- An unknown type aborts parsing. The source comments that "the type is actually composed of 2 nibbles that define the data length + type". INFERRED rule; blood pressure is UNKNOWN.

### 5.6 Sleep stages v2 (ACTIVITY/0x03/DETAILS)

Source: `SAI/SleepStagesParser.java:50-122`. CONFIRMED-SRC
1. After the id and pad: 7 unknown bytes (the comment says they start with `FF FF`)
2. Total sleep minutes s16
3. Bed time u32
4. Wake-up time u32
5. 3 unknown bytes
6. Deep, light, REM and awake minutes, each s16
7. 1 unknown byte
8. Repeated records: `ts u32 | stage u8`

Stage values as GB interprets them: 2 = deep, 3 = light, 4 = REM, anything else = awake/unknown (`D/XiaomiSampleProvider.java:104-115`). CONFIRMED-SRC

### 5.7 Sleep details (ACTIVITY/0x08, versions ≤ 4)

Source: `SAI/SleepDetailsParser.java`. CONFIRMED-SRC unless noted.

- **Fixed part** (`:70-79`): after the id and pad, `header u8 | isAwake u8 | bedTime u32 | wakeupTime u32 | [sleepQuality u8 if v ≥ 4]`.
- **Optional blocks.** Let `k = 1` if v ≥ 4, else `k = 0`. The blocks below are present when the given header bit is set:
  - **HR block**, bit `5−k` (`:104-119`): `unit u16 | count u16 | [firstTs u32 if v ≥ 2] | count × u8`. Sample time = first + unit·i.
  - **SpO2 block**, bit `4−k`, same layout (`:122-137`).
  - **Snore block**, bit `3−k`, only when v ≥ 3; samples are `count × float32` (`:140-155`).
- **Stage packets** (repeated; `:165-269`):
  - Each starts with the LE u32 magic `0xFFFCFAFB`, i.e. wire bytes **`FB FA FC FF`**. GB scans forward byte by byte to find it (`:362-373`).
  - Then: `headerLen u8` (always 17), `ts u64 LE` (sometimes s, sometimes ns), `parity u8`, `type u8`, `dataLen u16` **big-endian**. The data that follows is big-endian.
  - Types 2, 3, 9, 12, 13, 14 and 15 carry no data.
  - **Type 1:** RR intervals, `dataLen × u8` deltas in 10 ms units (comment: observed on Band 9 FW 2.3.93, HW M2345B1).
  - **Type 16:** summary. `u8` (sleep_index high nibble, wake_count low nibble), then sleep, wake, light, REM and deep minutes as `u16` each, a flags `u8`, and an unknown `u8`.
  - **Type 17:** stages. `u16` entries: stage = top 4 bits (0 = awake, 1 = light, 2 = deep, 3 = REM, 4 = not sleeping), offset in minutes = low 12 bits (`:375-390`).
- Meanings of the type names `acc_unk`, `ppg_unk`, `switch_ts_*` (`:179-187`): UNKNOWN.

### 5.8 Workout summary (SPORTS/*/SUMMARY)

Source: `SAI/WorkoutSummaryParser.java`; field engine `SAI/XiaomiSimpleActivityParser.java`. CONFIRMED-SRC
- After the id and pad comes a version-dependent **header bitmap**, 3–9 bytes depending on sport and version.
- Bit `7 − (i % 8)` of `header[i/8]` marks field *i* as valid. GB does **not** enforce this yet, because the sizes of unknown fields are not fully mapped (`XiaomiSimpleActivityParser.java:67-74`).
- Fields are read sequentially as byte (u8), short (s16), int (s32) or float (f32), all LE (`:219-246`).

**Example layout** (outdoor running and walking v1, version 4, 4-byte header; `:382-423`):
1. start u32, end u32, activeSeconds u32
2. distance m u32, calories u32
3. paceMax u32, paceMin u32 (s/m)
4. 4 unknown bytes
5. steps u32
6. 2 unknown bytes
7. HR avg u8, max u8, min u8
8. 20 unknown bytes
9. recoveryValue f32
10. 9 unknown bytes
11. recoveryTime u8
12. 2 unknown bytes
13. HR-zone seconds as u32 ×5: extreme, anaerobic, aerobic, fat burn, warm-up
14. configured time goal u32

Other sports follow the same pattern with different field lists (freestyle `:251-311`, etc.). The `xiaomiWorkoutType` short field maps to the activity kind (`XiaomiSimpleActivityParser.java:101-…`).

### 5.9 Workout GPS track (SPORTS/*/GPS_TRACK)

Source: `SAI/WorkoutGpsParser.java:56-116`. CONFIRMED-SRC
- A 1-byte header, then fixed-size samples.
- **v1 (12 bytes):** `ts u32 | lon f32 | lat f32`.
- **v2 (18 bytes):** `ts u32 | lon f32 | lat f32 | unk u32 (0) | speed s16`, where speed = (raw >> 2) / 10.0.

---

## 6. Connection lifecycle

### 6.1 BLE

All steps CONFIRMED-SRC (`S/XiaomiBleSupport.java:71-181`).

1. GB connects with autoConnect (`XiaomiSupport.useAutoConnect() = true`, `S/XiaomiSupport.java:113-116`) and discovers services; GB's generic BtLEQueue then calls `initializeDevice`.
2. GB looks for a UUID set (1.3). If none matches: NOT_CONNECTED and a toast. If the read or write characteristic is null: WAITING_FOR_RECONNECT (`:124-128`).
3. If the GB firmware field is empty, GB restores it from cache (`:117-122`).
4. GB creates four `XiaomiCharacteristic` objects, sets MTU 247 on them, and sets incrementNonce = false on upload (`:136-151`).
5. `requestMtu(512)` (`:154`).
6. State → INITIALIZING (`:155`).
7. Enable notifications on Write, Read, Activity and Upload (`:156-159`).
8. State → AUTHENTICATING (`:160`).
9. Start the handshake: encrypted (3.2) for set 1, clear-text (3.7) otherwise (`:162-178`).
10. On auth success, see 6.3.

### 6.2 SPP

All steps CONFIRMED-SRC.

1. Secure RFCOMM connect to SPP UUID 0x1101. Success → CONNECTED, the read thread starts, then `initializeDevice` runs (`GB/service/btbr/BtBRQueue.java:114-133,185-213`).
2. INITIALIZING → AUTHENTICATING. Send the v1 version request and start a 5 s timer (`S/XiaomiSppSupport.java:65-92`).
3. Handle the version reply or timeout. v1: start the encrypted handshake immediately. v2: send SESSION_CONFIG(START_REQUEST) and start the handshake on **any** session-config reply (`S/XiaomiSppSupport.java:273-294`; `S/XiaomiSppProtocolV2.java:101-105,129-138`).
4. Handshake (3.2), then 6.3.

### 6.3 After authentication: init sequence

All steps CONFIRMED-SRC.

1. The auth service sets the GB device state to **INITIALIZED** (`S/XiaomiAuthService.java:155-156`).
2. BLE: the characteristics are reset, so `encryptedIndex` becomes 1 and queues and timers are cleared (`S/XiaomiBleSupport.java:235-240`).
3. If the global pref `datetime_synconconnect` is on (default true), GB sends (2,3) set time (`S/XiaomiSupport.java:427-429`).
4. `initialize()` runs per service in map order: auth, music, health, notification, schedule, weather, system, calendar, watchface, dataUpload, phonebook (`S/XiaomiSupport.java:99-111,431-433`). Only these services send anything:
   - **Health:** (8,0) user info, then gets 8, 10, 12, 14, 21, 42, 35.
   - **Notification:** (7,6), (7,9).
   - **Schedule:** (17,0) if alarms are supported, (17,14), (17,10), (17,8).
   - **Weather:** (10,10) temperature scale, (10,5).
   - **System:** (2,2), (2,78), (2,1), (2,9), (2,29), (2,7), (2,51), (2,53), (2,39). It also arms the battery-poll timer.
   - **Calendar:** (12,1).
5. Activity sync is **not** automatic in the Xiaomi code. GB's `onFetchRecordedData` (user or GB-scheduled sync) starts (8,1) (`SV/XiaomiHealthService.java:782-786`).

### 6.4 Timeouts and timers

| Timer | Value | Action on expiry | Citation | Reliability |
|---|---|---|---|---|
| BLE missing-chunk timer | 5 s after the last received chunk | Send the `00 00 01 05 …` resend request | `S/XiaomiCharacteristic.java:49,210-213` | CONFIRMED-SRC |
| SPP version reply | 5 s | Assume v1 and continue | `S/XiaomiSppSupport.java:86,296-302` | CONFIRMED-SRC |
| Activity file | 5 s with no chunk | Skip to the next file (not acked) | `SA/XiaomiActivityFileFetcher.java:67-73` | CONFIRMED-SRC |
| GPS for a watch workout | 5 s after the last (8,30) | Stop phone GPS | `SV/XiaomiHealthService.java:675-682` | CONFIRMED-SRC |
| Battery poll | user pref (minutes) | Send (2,78) and (2,1) | `SV/XiaomiSystemService.java:106-109,993-999` | CONFIRMED-SRC |
| SPPv2 SEND_TIMEOUT advertised | 10000 ms | Advertised only; GB does not enforce it | `S/XiaomiSppPacketV2.java:154-157` | CONFIRMED-SRC |
| Command reply | none | – | 4.1 | CONFIRMED-SRC |
| Auth step reply | none | GB stays AUTHENTICATING until the link drops | `S/XiaomiAuthService.java` (no timer) | CONFIRMED-SRC |

### 6.5 Retries and reconnection

| Item | Behaviour | Citation | Reliability |
|---|---|---|---|
| Xiaomi-layer retries | None, apart from BLE chunk resend and MTU-change requeue | 2.1 | CONFIRMED-SRC |
| BLE reconnection | Delegated to GB's generic BLE layer (autoConnect = true; `getAutoReconnect` passes through) | `S/XiaomiBleSupport.java:55-68`; `S/XiaomiSupport.java:113-124` | CONFIRMED-SRC |
| SPP reconnection | Generic GB behaviour (`AbstractBTBRDeviceSupport`) | `GB/service/btbr/AbstractBTBRDeviceSupport.java:52-61,98` | CONFIRMED-SRC |
| On disconnect | Each service's `onDisconnect()` runs; e.g. System cancels the battery timer | `S/XiaomiSupport.java:210-215`; `SV/XiaomiSystemService.java:1001-1004` | CONFIRMED-SRC |
| Firmware version | Cached across reconnects ("FIXME unsetDynamicState") | `S/XiaomiSupport.java:185-191,202-208` | CONFIRMED-SRC |

### 6.6 Authentication failure

- **Causes:** a watch-HMAC mismatch in step 2, or a clear-text reply with `status != 1`. CONFIRMED-SRC
- **Effect:** GB shows the toast "Authentication failed, please check auth key" (`res/values/strings.xml:1224`) and calls `deviceService.disconnect()` (`S/XiaomiAuthService.java:132-141,159-166`). CONFIRMED-SRC
- There is no retry and no key re-prompt. Whether GB's auto-reconnect then retries in a loop is UNKNOWN; it depends on the generic layer.

---

## 7. Per-model table

Columns:
- **Transport** is what GB uses by default. BOTH devices default to BLE.
- **SPP ver** is always detected at runtime (2.4). GB has no per-model knowledge, so it is UNKNOWN per model.
- **BLE set** is only known where `XiaomiUuids` names the model.
- Coordinator paths are relative to `D/`.

All rows are CONFIRMED-SRC except entries marked UNKNOWN.

| Model | Coordinator | Discovery name regex | ConnectionType (line) | Default transport | SPP ver | BLE UUID set | Quirks / overrides | Experimental |
|---|---|---|---|---|---|---|---|---|
| Xiaomi Smart Band 7 Pro | `miband7pro/MiBand7ProCoordinator.java` | `Xiaomi Smart Band 7 Pro.*` (`:33`; constant `GB/devices/huami/HuamiConst.java:81`) | BLE (inherited) | BLE | n/a | UNKNOWN | `supportsPai = false` (`:52-55`) | yes (`:27-28`) |
| Xiaomi Smart Band 8 | `miband8/MiBand8Coordinator.java` | `^Xiaomi Smart Band 8 [A-Z0-9]{4}$` (`:32`) | BLE | BLE | n/a | 1 (FE95, encrypted) | – | yes (`:26-27`) |
| Xiaomi Smart Band 8 Active | `miband8active/MiBand8ActiveCoordinator.java` | `^Xiaomi( Smart)? Band 8 Active [A-Z0-9]{4}$` (`:32`) | BLE | BLE | n/a | UNKNOWN | Workout summary variants tagged "for Smart Band 8 Active" (freestyle v5, walking-v2 v1) | yes (`:26-27`) |
| Xiaomi Smart Band 8 Pro | `miband8pro/MiBand8ProCoordinator.java` | `^Xiaomi Smart Band 8 Pro [0-9A-F]{4}$` (`:32`) | BT_CLASSIC (`:41-42`) | SPP | UNKNOWN | – | Weather comments reference "MB8P" | yes (`:36-37`) |
| Xiaomi Smart Band 9 | `miband9/MiBand9Coordinator.java` | `^Xiaomi Smart Band 9 [0-9A-F]{4}$` (`:32`) | BT_CLASSIC (`:46-47`) | SPP | UNKNOWN | – | RR-interval note for FW 2.3.93 / HW M2345B1 (`SAI/SleepDetailsParser.java:81-91`) | yes (`:51-52`) |
| Xiaomi Smart Band 9 Pro | `miband9pro/MiBand9ProCoordinator.java` | `^Xiaomi Smart Band 9 Pro [0-9A-F]{4}$` (`:32`) | BT_CLASSIC (`:41-42`) | SPP | UNKNOWN | – | – | yes (`:36-37`) |
| Mi Watch Lite | `miwatch/MiWatchLiteCoordinator.java` | `^Mi Watch Lite_[A-Z0-9]{4}$` (`:33`) | BLE | BLE | n/a | 2 (16186f00, plaintext) | No calendar, stress, SpO2 or realtime (`:52-68`) | yes (`:27-28`) |
| Mi Watch Color Sport | `miwatchcolorsport/MiWatchColorSportCoordinator.java` | `^Mi ColorS [0-9A-Z]{4}$` (`:33`) | BLE | BLE | n/a | 4 (1314f000, plaintext) | – | yes (`:37-38`) |
| Redmi Smart Band 2 | `redmismartband2/RedmiSmartBand2Coordinator.java` | `^Redmi Smart Band 2 [A-Z0-9]{4}$` (`:32`) | BLE | BLE | n/a | 1 | – | yes (`:26-27`) |
| Redmi Smart Band Pro | `redmismartbandpro/RedmiSmartBandProCoordinator.java` | `^Redmi Band Pro [A-Z0-9]{4}$` (`:33`) | BLE | BLE | n/a | UNKNOWN | **checkDecryptionMac = false** (`:56-61`, issue #3766); **supportsAlarms = false**, because it crashes when alarms are requested (`:63-67`); 4-digit password (`:51-54`) | yes (`:27-28`) |
| Redmi Watch 2 | `redmiwatch2/RedmiWatch2Coordinator.java` | `^Redmi Watch 2 [A-Z0-9]{4}$` (`:32`) | BLE | BLE | n/a | UNKNOWN | – | yes (`:26-27`) |
| Redmi Watch 2 Lite | `redmiwatch2lite/RedmiWatch2LiteCoordinator.java` | `^Redmi Watch 2 Lite [A-Z0-9]{4}$` (`:32`) | BLE | BLE | n/a | 1 | – | yes (`:26-27`) |
| Redmi Watch 3 | `redmiwatch3/RedmiWatch3Coordinator.java` | `^Redmi Watch 3 [A-Z0-9]{4}$` (`:38`) | BOTH (`:32-33`) | BLE (SPP if forced) | UNKNOWN | UNKNOWN | 10 contacts (`:57-58`) | yes (`:27-28`) |
| Redmi Watch 3 Active | `redmiwatch3active/RedmiWatch3ActiveCoordinator.java` | `^Redmi Watch 3 Active [A-Z0-9]{4}$` (`:38`) | BOTH (`:32-33`) | BLE (SPP if forced) | UNKNOWN | 1 | 10 contacts (`:57-58`); upload chunkSize 4096 (`PROTO:958`) | yes (`:27-28`) |
| Redmi Watch 4 | `redmiwatch4/RedmiWatch4Coordinator.java` | `^Redmi Watch 4 [0-9A-F]{4}$` (`:32`) | BT_CLASSIC (`:41-44`) | SPP | UNKNOWN | – | 20 world-clock slots (`:58-59`); "iOS" comment (`:42-43`) | yes (`:36-37`) |
| Redmi Watch 5 Active | `redmiwatch5active/RedmiWatch5ActiveCoordinator.java` | `^Redmi Watch 5 Active [0-9A-F]{4}$` (`:43`) | BT_CLASSIC (`:27-28`) | SPP | UNKNOWN | – | – | yes (`:32-33`) |
| Redmi Watch 5 Lite | `redmiwatch5lite/RedmiWatch5LiteCoordinator.java` | `^Redmi Watch 5 Lite [0-9A-F]{4}$` (`:38`) | BT_CLASSIC (`:27-28`) | SPP | UNKNOWN | – | – | **no** (no override) |
| Xiaomi Watch S1 | `watchs1/XiaomiWatchS1Coordinator.java` | `^Xiaomi Watch S1 [0-9A-F]{4}$` (`:48-49`) | BOTH (`:42-44`) | BLE (SPP if forced) | UNKNOWN | 1 ("Watch S1 (Active)") | supportsFindDevice = false (`:58-59`) | yes (`:53-54`) |
| Xiaomi Watch S1 Active | `watchs1active/XiaomiWatchS1ActiveCoordinator.java` | `^XiaomiWatchS1Active [0-9A-Z]{4}$` (`:38-39`) | BOTH (`:48-49`) | BLE (SPP if forced) | UNKNOWN | 1 | supportsFindDevice = false (`:53-54`) | yes (`:43-44`) |
| Xiaomi Watch S1 Pro | `watchs1pro/XiaomiWatchS1ProCoordinator.java` | `^(Xiaomi Watch S1 Pro [0-9A-F]{4}\|[Ll]61.*[0-9A-F]{4})$` (`:27-29`) | BT_CLASSIC (`:33-34`) | SPP | UNKNOWN | – | supportsFindDevice = false (`:58-59`); temperature support (`:63-64`) | yes (`:43-44`) |
| Xiaomi Watch S3 | `watchs3/XiaomiWatchS3Coordinator.java` | `^Xiaomi Watch S3( eSIM)? [0-9A-F]{4}$` (`:46-48`) | BT_CLASSIC (`:41-42`) | SPP | UNKNOWN | – | – | yes (`:52-53`) |

**Totals:** 21 coordinators in `DeviceType` (`GB/model/DeviceType.java:351-372`, excluding MIBAND7 and REDMIBUDS5PRO): 9 BLE, 8 BT_CLASSIC, 4 BOTH. This matches `GB_DEVICE_MATRIX.md`. CONFIRMED-SRC

**Defaults shared by all models** (`D/XiaomiCoordinator.java`):
- Alarm and reminder slot counts come from the watch at runtime (`:189-191,312-314`).
- Smart wakeup is supported (`:194-195`).
- Password capability is NUMBERS_6 (`:562-563`).
- HR intervals offered: OFF, SMART, 1, 10 and 30 minutes (`:567-575`).
- All CONFIRMED-SRC.

### 7.1 Xiaomi Smart Band 10, 11 and 11 Pro: not in this snapshot

- `grep -rniE "band ?10|band ?11|miband10|miband11|Smart Band 1[01]" app/src/main/java app/src/main/res/values/strings.xml` returns **no matches**.
- A repo-wide grep over `*.java`, `*.xml`, `*.md`, `*.json` and `*.txt` for `band ?10|band ?11|miband10|miband11` returns no files.
- The newest Xiaomi addition in `CHANGELOG.md` 0.83.0 is "Initial support for Xiaomi Smart Band 9 Pro" (`CHANGELOG.md:14`).
- The Xiaomi entries in `DeviceType` end with Band 9 Pro, Redmi Watch 5 Active/Lite and Watch S3 (`GB/model/DeviceType.java:350-372`).

CONFIRMED-SRC (absence). Whether those bands use this protocol is UNKNOWN. The newer Codeberg source was not reachable.

**Evidence needed to support them**, all to be gathered from our own devices or captures:
1. The advertised Bluetooth name format, to derive a discovery regex.
2. A GATT dump, to see whether the FE95 set, another set or none is exposed, and an SDP dump, to see whether an SPP 0x1101 record exists.
3. The raw reply to the v1 version request `BA DC FE 00 C0 03 00 00 00 00 EF`, giving the SPP major version, plus the SESSION_CONFIG response TLVs if v2.
4. A full handshake capture (HCI snoop log of the official app) with a known auth key. This confirms the HKDF label `miwear-auth`, the 64-byte split, the AES-CCM 4-byte tag, CTR with IV = key, and the `AuthDeviceInfo` fields, especially any OS or `unknown3` changes.
5. Decrypted command traffic, to confirm that `Command` type/subtype numbers and proto field numbers are unchanged, and to find new types.
6. Activity file ids (type, subtype, detail, version) for daily, sleep and workout files, plus raw files, to extend the parser version tables.
7. The auth-key provisioning path for those models. It is out of GB's scope and UNKNOWN.

---

## 8. Open unknowns (consolidated)

1. **SPP version per model:** GB detects it at runtime, and nothing in the source says which models speak v1 or v2.
2. **SPPv2:** the meaning of the header flags nibble; whether a NACK exists; how the watch uses MAX_PACKET_SIZE, TX_WIN and SEND_TIMEOUT; whether the 1-byte-length SEND_TIMEOUT TLV is an official-app quirk.
3. **SPPv1:** the responses the watch expects when `needsResponse` is set (GB never sends any); the meaning of flag bit 7; use of the VOICE (4) and OTA (7) channels.
4. **Crypto:** whether the watch really uses W→P counter 0 for every message, or GB merely tolerates it; the watch nonce length; the meaning of `AuthDeviceInfo.unknown1` and `unknown3` (224); the content of `AuthStep4`; how an "iOS" identity would be signalled.
5. **BLE:** which UUID set Mi Band 7 Pro, 8 Active, Redmi Smart Band Pro, Redmi Watch 2 and Redmi Watch 3 expose; whether sets 3 and 5 really are unencrypted (FIXME in source); behaviour when chunk-start encrypted flags mismatch.
6. **Alarm edit subtype:** GB uses 2 but the proto comment says 3 with reply 5. Alarm-edit and delete replies are unhandled.
7. **Activity:** unknown bits and groups in daily details; the time base of the sleep-details stage packet timestamp; SleepStages' CRC tail handling; no parser for SPORTS DETAILS files; the full manual-sample type nibble scheme; unknown fields in workout summaries; goal ids 1 and 2.
8. **Weather:** the full condition-code table semantics beyond GB's mapping; warning payload structure; the world-clock code table (only `C173` and `C151` known).
9. **Firmware install (2,5):** the payload is defined, but GB's firmware detection is a stub, so it is untested in GB.
10. **Auth key acquisition:** outside GB.
11. **Mi Watch CN (set 5):** probably fails because of the missing upload characteristic (INFERRED bug). There is no coordinator for Mi Smart Watch 4C, Redmi Band (1st gen) or Redmi Watch (1st gen).
12. **Smart Band 10, 11 and 11 Pro:** entirely absent (7.1).
