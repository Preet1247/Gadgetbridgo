# Bluetooth protocols

Protocol specification for the wearable families WearBridge implements or has studied. It is
written from a read-only Gadgetbridge (GB) source snapshot (v0.83.0, commit `a0948ee`, AGPL-3.0)
and checked against the WearBridge code.

> **Nothing in this document is hardware-verified.** No WearBridge build has talked to a physical
> watch. Every statement comes from reading GB's phone-side source code or from WearBridge's own
> tests against a simulator that the same team wrote from that same source. A simulator test
> therefore shows that WearBridge agrees with *our reading* of GB. It does not show that a real
> device behaves this way. WearBridge's Android modules have also not yet been built with the
> Android Gradle Plugin (they are only type-checked; see [TESTING_REPORT.md](TESTING_REPORT.md)).

More detail, with line-level citations for everything here, is in the research notes:
[XIAOMI_PROTOCOL.md](docs/research/XIAOMI_PROTOCOL.md) (Xiaomi, the authoritative long form),
[OTHER_PROTOCOLS.md](docs/research/OTHER_PROTOCOLS.md) (GB's BLE layer, Huami/Zepp OS, Huawei,
Garmin) and [GB_DEVICE_MATRIX.md](docs/research/GB_DEVICE_MATRIX.md).

## 0. Conventions

**Reliability labels.** Every table row carries one or more of these.

| Label | Meaning |
|---|---|
| CONFIRMED-SOURCE | Read in the GB source snapshot at the cited place. It describes what GB's phone side *sends and expects*, not proven device behaviour. |
| CONFIRMED-TEST | A WearBridge known-answer test or simulator test asserts it (`device/xiaomi/src/test/...`, vectors from `docs/research/vectors/gen.py`). |
| INFERRED | Reasoned from the source (for example, from the absence of code, or by evaluating GB's algorithm), but not written there explicitly. |
| UNKNOWN | Not determinable from the source. Needs a hardware capture. |

**Rules for constants.** Every UUID, command number and field number below appears verbatim in the
GB source or the WearBridge code. A short UUID such as `FEE0` is written short when GB builds it with
`String.format(BASE_UUID, "FEE0")`. That template is
`BASE_UUID = "0000%s-0000-1000-8000-00805f9b34fb"` (`AbstractBTLEDeviceSupport.java:68`).

**Path abbreviations.**

| Abbreviation | Path |
|---|---|
| `J/` | GB `app/src/main/java/nodomain/freeyourgadget/gadgetbridge/` |
| `S/` | GB `J/service/devices/xiaomi/` |
| `D/` | GB `J/devices/xiaomi/` |
| `PROTO` | GB `app/src/main/proto/xiaomi.proto` |
| `WB:` | WearBridge `device/xiaomi/src/main/kotlin/dev/wearbridge/device/xiaomi/` |
| `WBT:` | WearBridge `device/xiaomi/src/test/kotlin/dev/wearbridge/device/xiaomi/` |

**Other conventions.** P→W means phone to watch and W→P means watch to phone. Multi-byte integers
are little-endian unless stated otherwise. `(t,s)` means a command with type `t` and subtype `s`.

---

# Part A. Xiaomi "protobuf" protocol (implemented)

WearBridge implements the **SPP (Bluetooth Classic RFCOMM)** transport with framing v1 and v2. It
does **not** implement BLE. The BLE description below exists only so that the BLE-only models can
be supported later.

## A1. Transport selection

| # | Statement | Source | Reliability |
|---|---|---|---|
| 1 | GB has one `XiaomiSupport` that delegates to `XiaomiBleSupport` or `XiaomiSppSupport`. | `S/XiaomiSupport.java:140-157` | CONFIRMED-SOURCE |
| 2 | Each coordinator reports `BLE`, `BT_CLASSIC` or `BOTH`. `BOTH` uses **BLE** unless the user forces Classic in the device setting `PREF_FORCE_CONNECTION_TYPE`. | `S/XiaomiSupport.java:126-153` | CONFIRMED-SOURCE |
| 3 | The SPP framing version (v1 or v2) is detected at runtime per connection. No per-model knowledge exists. | `S/XiaomiSppSupport.java:75-86, 273-294` | CONFIRMED-SOURCE |
| 4 | WearBridge always uses SPP, including for `BOTH` models (Redmi Watch 3, 3 Active, Watch S1, S1 Active). For those models this is the GB *non-default* path. | `WB:XiaomiModels.kt` | CONFIRMED-SOURCE (WearBridge code); behaviour on device UNKNOWN |
| 5 | Which models speak v1 and which speak v2 | – | UNKNOWN |

## A2. Transport: SPP v1

| Field | Description |
|---|---|
| Device | Xiaomi models whose GB coordinator is `BT_CLASSIC`, or `BOTH` forced to Classic, when the watch answers the version probe with a major version below 2, or does not answer within 5000 ms. CONFIRMED-SOURCE (`S/XiaomiSppSupport.java:75-86, 273-294`). Which real models do this: UNKNOWN. |
| Protocol | Xiaomi protobuf commands (`PROTO` `Command`) inside "SPP v1" frames. CONFIRMED-SOURCE (`S/XiaomiSppPacketV1.java`). |
| Service UUID | Serial Port Profile `00001101-0000-1000-8000-00805f9b34fb`. GB: `String.format(BASE_UUID, "1101")` (`S/XiaomiUuids.java:26`). WearBridge: `BluetoothUuids.SPP` (`core/protocol/.../transport/Links.kt`). The socket is opened with `createRfcommSocketToServiceRecord` (GB `BtBRQueue`). CONFIRMED-SOURCE. |
| Characteristic UUID | Not applicable: RFCOMM is a byte stream. |
| Direction | Bidirectional. P→W authentication and protobuf commands use raw channel 2 (`CHANNEL_PROTO_TX`, comment "sent to device"). W→P protobuf commands may arrive on channel 1 or 2, because GB's `getChannel` maps both to `ProtobufCommand`. CONFIRMED-SOURCE (`S/XiaomiSppPacketV1.java:40-53, 201-226`). WearBridge does the same (`WB:XiaomiSppChannel.kt`). |
| Command | First a version probe: channel 0, opcode `OPCODE_READ` 0, needsResponse set, data type PLAIN 0, serial 0. After that, protobuf `Command` messages with opcode `OPCODE_SEND` 2. CONFIRMED-SOURCE + CONFIRMED-TEST (`WBT:FramingTest` asserts the probe bytes `badcfe00c00300000000ef`). |
| Payload | `BA DC FE` \| channel (low nibble) \| flags (`0x80` flag, `0x40` needsResponse) \| length u16 = payload + 3 \| opcode \| frame serial \| data type \| payload \| `EF`. The packet size is length + 8. See A5.1. CONFIRMED-SOURCE (`S/XiaomiSppPacketV1.java:303-330`, `S/XiaomiSppProtocolV1.java:83`) + CONFIRMED-TEST (`FramingTest` round trip). |
| Authentication | The handshake in A6 is sent as data type `AUTH` 2 (plaintext frame). After authentication, protobuf commands use data type `ENCRYPTED` 1: AES-CCM with a 4-byte tag. P→W protobuf payloads are prefixed with a u16 counter (A6.4). CONFIRMED-SOURCE (`S/XiaomiSppPacketV1.java:303-313`) + CONFIRMED-TEST (simulator, `XiaomiEndToEndTest` v1 cases). |
| Response | No transport-level acknowledgement: GB has "TODO send response if requested by device" (`S/XiaomiSppProtocolV1.java:105`). Replies are protobuf commands whose (type, subtype) match the request. CONFIRMED-SOURCE. |
| Timeout | Version probe: 5000 ms, then fall back to v1 (`S/XiaomiSppSupport.java:86`). GB has no per-command reply timeout. WearBridge: `versionTimeoutMs = 5_000` and a command reply timeout `responseTimeoutMs = 10_000` (WearBridge choice). CONFIRMED-SOURCE + CONFIRMED-TEST (fallback tested with `answersVersion = false`). |
| Reliability | Framing CONFIRMED-SOURCE + CONFIRMED-TEST. Device behaviour UNKNOWN. |

## A3. Transport: SPP v2

| Field | Description |
|---|---|
| Device | As for v1, but chosen when the version reply's first payload byte is ≥ 2. CONFIRMED-SOURCE (`S/XiaomiSppSupport.java:273-294`). Note: GB compares a *signed* Java byte, so a value ≥ 0x80 would select v1. WearBridge compares unsigned. INFERRED difference, irrelevant unless a version ≥ 128 appears. |
| Protocol | Xiaomi protobuf commands inside "SPP v2" packets with CRC and acknowledgements. CONFIRMED-SOURCE (`S/XiaomiSppPacketV2.java`, `S/XiaomiSppProtocolV2.java`). |
| Service UUID | Same SPP UUID as v1. CONFIRMED-SOURCE. |
| Characteristic UUID | Not applicable (RFCOMM). |
| Direction | Bidirectional. Packet types (low nibble): ACK 1, SESSION_CONFIG 2, DATA 3. DATA channels: PROTOBUF 1 (comment "encrypted after authentication"), DATA 2 ("not encrypted"), ACTIVITY 5 ("encrypted"). Authentication and protobuf commands both use channel 1. CONFIRMED-SOURCE (`S/XiaomiSppPacketV2.java:32-38, 255-300`). |
| Command | 1) P→W session START request (opcode 1, sequence 0). 2) When any SESSION_CONFIG packet arrives, GB starts the auth handshake (it does not check the opcode). 3) DATA packets carry protobuf commands. CONFIRMED-SOURCE (`S/XiaomiSppProtocolV2.java:101-105, 129-138`) + CONFIRMED-TEST (simulator). |
| Payload | `A5 A5` \| type (low nibble) \| sequence u8 \| payload length u16 \| CRC-16/ARC of payload u16 \| payload. DATA payload = channel \| opcode (1 plaintext, 2 encrypted) \| bytes. See A5.2. CONFIRMED-SOURCE (`S/XiaomiSppPacketV2.java:412-436`) + CONFIRMED-TEST (`FramingTest`: header `a5a50305` / `1f00b26f` for a known payload, CRC `0x6FB2`). |
| Authentication | Handshake (A6) is sent with opcode `OPCODE_SEND_PLAINTEXT` 1. Afterwards, protobuf and activity channels use `OPCODE_SEND_ENCRYPTED` 2: AES-CTR with IV = key, no authentication tag (A6.4). CONFIRMED-SOURCE (`S/XiaomiAuthService.java:368-394`) + CONFIRMED-TEST (`CryptoKnownAnswerTest` "aes ctr with key as iv matches"). |
| Response | The receiver ACKs every DATA packet with an ACK packet carrying the same sequence number and an empty payload. GB acks *after* handling the packet, even when handling throws; WearBridge does the same since 2026-12-14 (it acked *before* handling until then). Received ACKs are only logged: GB never retransmits. A packet whose CRC is wrong is skipped without an ACK. CONFIRMED-SOURCE (`S/XiaomiSppProtocolV2.java:95-125`) + CONFIRMED-TEST (corrupt-packet skip). |
| Timeout | The session config advertises `SEND_TIMEOUT` 10000 ms, but GB does not enforce it. GB has no session-reply timeout; WearBridge waits `sessionTimeoutMs = 5_000` (WearBridge choice). Command replies: GB none, WearBridge 10000 ms. CONFIRMED-SOURCE + CONFIRMED-TEST (`unresponsive device times out`). |
| Reliability | Framing CONFIRMED-SOURCE + CONFIRMED-TEST. Window and retransmission semantics UNKNOWN (GB has "TODO NACK" and does not implement them). |

## A4. Transport: BLE GATT (implemented: `XiaomiBleChannel`; simulator-tested only)

*Superseded heading (kept for history): "documented in GB; not implemented in WearBridge".*

| Field | Description |
|---|---|
| Device | Models whose coordinator is `BLE` (Band 7 Pro, Band 8, Band 8 Active, Redmi Smart Band 2, Redmi Smart Band Pro, Redmi Watch 2, Redmi Watch 2 Lite, Mi Watch Lite, Mi Watch Color Sport), and `BOTH` models by default. CONFIRMED-SOURCE (coordinators under `D/`). WearBridge drives the BLE-only models over BLE (`SIMULATOR_TESTED` since 2026-12-14; until then `DETECTION_ONLY`); `BOTH` models stay on SPP. |
| Protocol | Xiaomi protobuf commands in the `XiaomiCharacteristic` chunk format (A5.3). CONFIRMED-SOURCE (`S/XiaomiCharacteristic.java`). |
| Service UUID | GB tries five service sets in order and uses the first one found (`S/XiaomiUuids.java:27-79`); see the table below. Only characteristics of the five listed services are considered (`AbstractBTLEDeviceSupport.java:292-334` keeps only services in `getSupportedServices()`, which is the map's keys, `S/XiaomiBleSupport.java:60-63`); within them the lookup is by characteristic UUID, and a set needs read, write and activity, upload is optional (`S/XiaomiBleSupport.java:78-115`). If none is found, GB shows "Failed to find known Xiaomi service" (`S/XiaomiBleSupport.java:111`). CONFIRMED-SOURCE + CONFIRMED-TEST (simulator, including a decoy service). |
| Characteristic UUID | Each set has command-read, command-write, activity-data and data-upload characteristics; see the table below. Notifications are enabled on all four (`S/XiaomiBleSupport.java:156-159`). CONFIRMED-SOURCE. |
| Direction | Commands go P→W on command-write and W→P on command-read. Activity files are W→P on activity-data. Watchfaces, icons and firmware are P→W on data-upload. CONFIRMED-SOURCE. |
| Command | Same protobuf `Command` as SPP. CONFIRMED-SOURCE. |
| Payload | Single packet `00 00 02 <1 enc / 2 plain> [index u16 if encrypted] payload`. Chunked: start packet `00 00 00 <enc> <numChunks u16>`, then chunks `<index u16, from 1> <bytes>`. CONFIRMED-SOURCE (`S/XiaomiCharacteristic.java:423-509`). |
| Authentication | Set 1 (`fe95`) is encrypted and uses the handshake in A6 with AES-CCM. Sets 2–5 are unencrypted (two are marked "FIXME check") and use the cleartext user-id handshake (A6.5). CONFIRMED-SOURCE. WearBridge stores the key under `xiaomi_auth_key` and the user ID as ASCII digits under `xiaomi_user_id`, and never sends GB's default `0000000000` (`S/XiaomiAuthService.java:315-324`). |
| Response | Single command → `PAYLOAD_ACK` `{0, 0, 3, 0}`. Chunk start → `00 00 01 01`; all chunks received → `00 00 01 00`; missing chunks → `00 00 01 05 <missing indexes u16…>`. CONFIRMED-SOURCE (`S/XiaomiCharacteristic.java:51, 172-205, 511-527`). |
| Timeout | `TIMEOUT_TASK_DELAY = 5000L`: if chunks stop arriving, GB requests the missing ones. There is also a "TODO timeouts" for sending. CONFIRMED-SOURCE (`S/XiaomiCharacteristic.java:49, 74`). |
| MTU | GB presets 247 and requests 512 (`S/XiaomiBleSupport.java:130-154`); writes carry at most MTU − 3 bytes (`S/XiaomiCharacteristic.java:529-532`). WearBridge requests 512 and sizes writes from the negotiated MTU, falling back to 23 if the exchange fails. CONFIRMED-SOURCE. |
| Reliability | Per-characteristic stop-and-wait with a 5 s ack timeout (WearBridge choice; GB has "TODO timeouts"). A NACK is reported as an error. Missing-chunk request after 5 s (GB). Chunks the watch asks for again are sent (GB builds that transaction but never queues it, `S/XiaomiCharacteristic.java:342-356`). A message restarted after an MTU change is re-encrypted from the plaintext with a fresh counter (GB re-encrypts the ciphertext, `:362` then `:437-441`). CONFIRMED-TEST against `SimulatedXiaomiBleWatch` only (`XiaomiBleEndToEndTest`, `XiaomiBleTransportTest`, `XiaomiBleRobustnessTest`). *Superseded (kept for history): "CONFIRMED-SOURCE only. Nothing tested in WearBridge."* |
| Known limitation | On set 1, if the MTU stays below about 90, a chunked handshake reply carries encrypted flag 0 and is dropped (GB and WearBridge alike, `S/XiaomiCharacteristic.java:283-296`), so the connection ends with `Timeout`. Real firmware behaviour is UNKNOWN (KNOWN_LIMITATIONS BLE-2). |
| Bonding | `XiaomiCoordinator.getBondingStyle()` is `REQUIRE_KEY` (`D/XiaomiCoordinator.java:232-235`); GB's pairing then creates an OS bond (or a CompanionDeviceManager association) and a failed bond fails pairing (`util/BondingUtil.java:98-122, 181-207`). WearBridge bonds BLE Xiaomi models before the first connection too (`DeviceModel.bondBeforeConnect`). Whether the watches need the bond is UNKNOWN (KNOWN_LIMITATIONS BLE-6). CONFIRMED-SOURCE. |

**BLE UUID sets** (`S/XiaomiUuids.java:27-79`, constructor order: encrypted, command read,
command write, activity data, data upload). All CONFIRMED-SOURCE.

| Set | Service | Encrypted | Command read | Command write | Activity data | Data upload | GB comment (models) |
|---|---|---|---|---|---|---|---|
| 1 | `0000fe95-0000-1000-8000-00805f9b34fb` | true | `00000051-0000-1000-8000-00805f9b34fb` | `00000052-0000-1000-8000-00805f9b34fb` | `00000053-0000-1000-8000-00805f9b34fb` | `00000055-0000-1000-8000-00805f9b34fb` | Mi Band 8, Redmi Watch 3 Active, Watch S1 (Active), Redmi Smart Band 2, Redmi Watch 2 Lite |
| 2 | `16186f00-0000-1000-8000-00807f9b34fb` | false | `16186f01-0000-1000-8000-00807f9b34fb` | `16186f02-0000-1000-8000-00807f9b34fb` | `16186f03-0000-1000-8000-00807f9b34fb` | `16186f04-0000-1000-8000-00807f9b34fb` | Mi Watch Lite, Redmi Watch |
| 3 | `16187f00-0000-1000-8000-00807f9b34fb` | false ("FIXME check") | `16187f02-0000-1000-8000-00807f9b34fb` | `16187f01-0000-1000-8000-00807f9b34fb` | `16187f03-0000-1000-8000-00807f9b34fb` | `16187f04-0000-1000-8000-00807f9b34fb` | Mi Smart Watch 4C, Redmi Band |
| 4 | `1314f000-1000-9000-7000-301291e21220` | false | `1314f005-1000-9000-7000-301291e21220` | `1314f001-1000-9000-7000-301291e21220` | `1314f002-1000-9000-7000-301291e21220` | `1314f007-1000-9000-7000-301291e21220` | Mi Watch (Color (Sport)) |
| 5 | `7495fe00-a7f3-424b-92dd-4a006a3aef56` | false ("FIXME check") | `74950002-a7f3-424b-92dd-4a006a3aef56` | `74950001-a7f3-424b-92dd-4a006a3aef56` | `74950003-a7f3-424b-92dd-4a006a3aef56` | none (`null`) | Mi Watch CN |

Sets 2 and 3 use the base `…-00807f9b34fb`, not the Bluetooth SIG base `…-00805f9b34fb`. This is
verbatim in GB. Whether it is a GB typo or what the devices really advertise is UNKNOWN.

## A5. Framing, fragmentation and MTU

### A5.1 SPP v1 frame

| Offset | Size | Field | Values | Reliability |
|---|---|---|---|---|
| 0 | 3 | Preamble | `BA DC FE` | CONFIRMED-SOURCE (`S/XiaomiSppPacketV1.java:37`) + CONFIRMED-TEST |
| 3 | 1 | Channel (low nibble) | 0 version, 1 proto RX, 2 proto TX, 3 fitness, 4 voice, 5 mass, 7 OTA. On decode, a byte with high-nibble bits set maps to `0x0f`. | CONFIRMED-SOURCE (`:40-53`) |
| 4 | 1 | Flags | `0x80` "flag" (GB builder default true), `0x40` needsResponse | CONFIRMED-SOURCE (`:319`) |
| 5 | 2 | Length (LE) | payload length + 3 | CONFIRMED-SOURCE (`:320`) + CONFIRMED-TEST |
| 7 | 1 | Opcode | 0 READ, 2 SEND | CONFIRMED-SOURCE (`:59-60`) |
| 8 | 1 | Frame serial | GB `frameCounter` starts at 0 and increments per frame; the version probe uses 0 | CONFIRMED-SOURCE (`S/XiaomiSppProtocolV1.java:37, 114`) |
| 9 | 1 | Data type | 0 PLAIN, 1 ENCRYPTED, 2 AUTH. By channel: Authentication → AUTH; ProtobufCommand, Version, Data → ENCRYPTED; Activity → PLAIN. | CONFIRMED-SOURCE (`:55-57, 66-80`) |
| 10 | n | Payload | For ENCRYPTED protobuf P→W: `counter u16` + CCM ciphertext+tag. For other ENCRYPTED channels: CCM with counter 0 and no prefix. | CONFIRMED-SOURCE (`:303-313`) + CONFIRMED-TEST (simulator) |
| 10+n | 1 | Epilogue | `EF` | CONFIRMED-SOURCE (`:38`) + CONFIRMED-TEST |

Stream reassembly: GB scans for `0xBA`, waits for length + 8 bytes, and resyncs on garbage.
WearBridge's `StreamDeframer` does the same; `FramingTest` "deframer reassembles arbitrary splits
and skips garbage" covers random splits. CONFIRMED-SOURCE + CONFIRMED-TEST.

### A5.2 SPP v2 packet

| Offset | Size | Field | Values | Reliability |
|---|---|---|---|---|
| 0 | 2 | Preamble | `A5 A5` | CONFIRMED-SOURCE (`S/XiaomiSppPacketV2.java:32`) + CONFIRMED-TEST |
| 2 | 1 | Type (low nibble) | 1 ACK, 2 SESSION_CONFIG, 3 DATA | CONFIRMED-SOURCE (`:36-38`) + CONFIRMED-TEST |
| 3 | 1 | Sequence | GB `packetSequenceCounter` starts at 0. The session START request also uses 0, so the first DATA packet repeats 0. ACKs echo the acknowledged sequence. | CONFIRMED-SOURCE (`S/XiaomiSppProtocolV2.java:39, 129-144`) |
| 4 | 2 | Payload length (LE) | – | CONFIRMED-SOURCE + CONFIRMED-TEST |
| 6 | 2 | Checksum (LE) | CRC-16/ARC over the payload. GB comment: "CRC-16/ARC (poly=0x8005, init=0, xorout=0. refin, refout)". | CONFIRMED-SOURCE (`:414`) + CONFIRMED-TEST (`0x6FB2` vector; `BytesTest` check value `0xBB3D`) |
| 8 | n | Payload | DATA: `channel \| opcode \| bytes`. SESSION_CONFIG: `opcode \| TLVs`. ACK: empty. | CONFIRMED-SOURCE |

**Session config.** Opcodes: 1 START request, 2 START response, 3 STOP request, 4 STOP response.
TLV keys: 1 VERSION, 2 MAX_PACKET_SIZE, 3 TX_WIN, 4 SEND_TIMEOUT. GB's START request payload, with
the comment "from packet dump of official app", is exactly:

```
01 | 01 03 00 01 00 00 | 02 02 00 00 fc | 03 02 00 20 00 | 04 02 10 27
op   VERSION 1.0.0       MAX 0xfc00       TX_WIN 32        SEND_TIMEOUT 10000 ms
```

The last entry has a **one-byte length**, so the payload is not a well-formed TLV list. GB's decoder
also does not advance past unknown keys. CONFIRMED-SOURCE (`S/XiaomiSppPacketV2.java:135-158`) +
CONFIRMED-TEST (`FramingTest`: bytes `0101030001000002020000fc030200200004021027` reproduced exactly,
and decoding tolerates the quirk). What the watch replies with: UNKNOWN (GB has "TODO handle
device's session config").

### A5.3 BLE chunking (`XiaomiCharacteristic`)

| Rule | Detail | Reliability |
|---|---|---|
| Max write | `maxWriteSize = 244` by default; `setMtu` sets it to `newMtu - 3`. GB assumes MTU 247 (`expectedMtu`) and requests 512. | CONFIRMED-SOURCE (`S/XiaomiCharacteristic.java:65, 531`; `S/XiaomiBleSupport.java:136, 154`) |
| When to chunk | Unencrypted sets: always. Encrypted sets: when payload length + 6 > max write. | CONFIRMED-SOURCE (`:501-509`) |
| Chunk size | Each chunk carries `maxWriteSize - 2` payload bytes after a 2-byte index. Indexes start at 1. | CONFIRMED-SOURCE (`:157-165, 465`) |
| Encrypted chunked | Ciphertext is prefixed with the u16 encrypted index before splitting. | CONFIRMED-SOURCE (`:446-455`) |
| Data upload | `setIncrementNonce(false)`: every upload chunk is encrypted with counter 0. | CONFIRMED-SOURCE (`S/XiaomiBleSupport.java:150`) |
| Reassembly | Chunks are stored by index; when all have arrived, GB acks `00 00 01 00`, concatenates them and decrypts the result. | CONFIRMED-SOURCE (`:235-275`) |

### A5.4 Summary: fragmentation, MTU and limits

| Transport | Fragmentation | Limit | Reliability |
|---|---|---|---|
| SPP v1 | None at frame level; one frame per command. The RFCOMM stream may split frames arbitrarily; the deframer reassembles. | u16 length field | CONFIRMED-SOURCE + CONFIRMED-TEST |
| SPP v2 | None at packet level. Activity and upload data use their own chunk layers above (see [XIAOMI_PROTOCOL.md §2.2–2.3](docs/research/XIAOMI_PROTOCOL.md)). | Advertised MAX_PACKET_SIZE 0xfc00; the watch's own limit is UNKNOWN | CONFIRMED-SOURCE |
| BLE | `XiaomiCharacteristic` chunking (A5.3) | MTU − 3 per write | CONFIRMED-SOURCE |
| Data upload (all transports) | `DataUploadAck.chunkSize` from the watch (proto comment: "4096 on Redmi Watch 3 Active, Nonexistent on Mi Band 8") | Per device | CONFIRMED-SOURCE (`PROTO`); not implemented in WearBridge |

## A6. Authentication and encryption

### A6.1 The pairing key

| Statement | Reliability |
|---|---|
| Every Xiaomi model needs a per-device 16-byte secret ("auth key"). GB coordinators use `BONDING_STYLE_REQUIRE_KEY` (`D/XiaomiCoordinator.java:234`), and discovery refuses to pair until a valid key is entered (`J/activities/discovery/DiscoveryActivityV2.java:625-633`). | CONFIRMED-SOURCE |
| GB accepts 32 hex characters, `0x` + 32 hex characters, or a digits-only key (`AUTH_KEY_PATTERN ^[0-9]+$`, `D/XiaomiCoordinator.java:74, 95`), and pads short keys (`S/XiaomiAuthService.java:295-313`). WearBridge is stricter: exactly 32 hex characters with an optional `0x`, otherwise rejected (`WB:crypto/XiaomiCrypto.kt` `parseAuthKey`). | CONFIRMED-SOURCE + CONFIRMED-TEST ("auth key parsing is strict") |
| The key is created when the watch is paired with the vendor app. GB contains no code that obtains it; the user supplies it. WearBridge never fetches keys from a cloud and never extracts them from other devices (see [DEVICE_COMPATIBILITY.md](DEVICE_COMPATIBILITY.md#7-how-to-contribute-a-hardware-test)). | CONFIRMED-SOURCE (absence) |

### A6.2 Encrypted handshake

All messages are `Command{type = 1}` sent unencrypted at transport level: SPP v1 data type `AUTH`,
SPP v2 opcode `SEND_PLAINTEXT`.

| Step | Direction | Command | Content | Reliability |
|---|---|---|---|---|
| 1 | P→W | (1, 26) `CMD_NONCE` | `auth.phoneNonce(30).nonce(1)` = 16 random bytes (`SecureRandom`) | CONFIRMED-SOURCE (`S/XiaomiAuthService.java:66-80, 90-97, 247-258`) + CONFIRMED-TEST |
| 2 | W→P | (1, 26) | `auth.watchNonce(31)` = `{nonce(1), hmac(2)}` | CONFIRMED-SOURCE (`PROTO` `WatchNonce`); watch nonce length: GB copies whatever arrives (16 in the simulator); real length UNKNOWN |
| 3 | phone | – | Derive 64 bytes with HKDF (A6.3). Split: `[0:16]` decryption key, `[16:32]` encryption key, `[32:36]` decryption nonce, `[36:40]` encryption nonce. | CONFIRMED-SOURCE (`:201-208`) + CONFIRMED-TEST ("session keys match the HKDF vector") |
| 4 | phone | – | Verify the watch: `HMAC-SHA256(decKey, watchNonce ‖ phoneNonce)` must equal `watchNonce.hmac`. On mismatch GB stops (`return null`). GB compares with `Arrays.equals`; WearBridge compares in constant time. | CONFIRMED-SOURCE (`:215-219`) + CONFIRMED-TEST ("handshake hmacs match"; wrong key → `AuthFailed`) |
| 5 | P→W | (1, 27) `CMD_AUTH` | `auth.authStep3(32)` = `{encryptedNonces(1) = HMAC-SHA256(encKey, phoneNonce ‖ watchNonce), encryptedDeviceInfo(2) = AES-CCM(encKey, counter 0, AuthDeviceInfo)}` | CONFIRMED-SOURCE (`:221-244`) + CONFIRMED-TEST |
| 5a | – | – | `AuthDeviceInfo` = `{unknown1(1) = 0, phoneApiLevel(2) float, phoneName(3), unknown3(4) = 224, region(5) two upper-case letters}`. GB sends `Build.MODEL` and a region derived from the *language*. What WearBridge sends: `WB:proto/XiaomiMessages.kt` `Auth.deviceInfo`. Meaning of 0 and 224: UNKNOWN. | CONFIRMED-SOURCE (`PROTO` `AuthDeviceInfo`) |
| 6 | W→P | (1, 27) | GB treats **any** (1, 27) reply as success and does not inspect `status` or `authStep4(33)`. | CONFIRMED-SOURCE (`:148-158`). Failure reply format UNKNOWN. |
| 7 | phone | – | GB then runs `onAuthSuccess`: optional time sync (`datetime_synconconnect`), then each service's `initialize()` (`S/XiaomiSupport.java:422-433`). WearBridge sends set clock (2,3), device info (2,2) and battery (2,1). | CONFIRMED-SOURCE + CONFIRMED-TEST |

### A6.3 Key derivation

GB's `computeAuthStep3Hmac` (`S/XiaomiAuthService.java:261-293`) is a hand-written loop.
WearBridge's known-answer test shows that it equals standard **HKDF-SHA256** (RFC 5869):

```
salt = phoneNonce ‖ watchNonce      (HMAC key of the extract step)
ikm  = authKey (16 bytes)
info = "miwear-auth"
L    = 64 bytes
```

CONFIRMED-SOURCE (`"miwear-auth"` at `:264`, `HmacSHA256` at `:268-272`, 64-byte output at `:278`) +
CONFIRMED-TEST (`CryptoKnownAnswerTest`, vectors generated independently by
`docs/research/vectors/gen.py` with the Python `cryptography` library).

### A6.4 Session encryption

| Transport | Algorithm | Nonce / IV | Tag | Reliability |
|---|---|---|---|---|
| SPP v1, BLE | AES-CCM, AES-128 | 12 bytes. P→W: `encNonce(4) ‖ 0 (u32) ‖ counter (u32 LE)`. W→P: `decNonce(4) ‖ 0 ‖ 0`, so GB always decrypts with counter 0. | 4 bytes (`createBlockCipher(…, 32, …)`, 32-bit MAC) | CONFIRMED-SOURCE (`S/XiaomiAuthService.java:175-199, 338`) + CONFIRMED-TEST (matches `cryptography` AESCCM for empty, short and 100-byte inputs; tampering rejected) |
| SPP v1 counter | P→W protobuf: `encryptionCounter.incrementAndGet()`, so the first value is 1; the counter is also written as a u16 prefix before the ciphertext. Other encrypted channels use counter 0. | – | – | CONFIRMED-SOURCE (`S/XiaomiSppPacketV1.java:306-313`) |
| BLE counter | `encryptedIndex` is 0 at construction and set to **1** by `reset()` on authentication success ("0 is used by auth service"), so the first counter on the wire is 1. It is written as u16 LE before the ciphertext of P→W messages only; data upload always uses 0. W→P messages carry no counter and are decrypted with counter 0. The u16 wraps after 65 535 messages; WearBridge refuses to send then and asks for a reconnect. *Superseded (kept for history): "starts at 0 and is written as u16 before the ciphertext".* | – | – | CONFIRMED-SOURCE (`S/XiaomiCharacteristic.java:108-117, 440-490`; `S/XiaomiAuthService.java:188-199`) + CONFIRMED-TEST |
| SPP v2 | AES-CTR/NoPadding | IV = the key itself (encKey for P→W, decKey for W→P). GB comment: "I wish I was kidding". | none | CONFIRMED-SOURCE (`S/XiaomiAuthService.java:368-394`) + CONFIRMED-TEST |
| MAC check off | `RedmiSmartBandProCoordinator.checkDecryptionMac()` returns false ("Sometimes it fails to decrypt with an invalid mac", issue 3766). GB then strips the 4 tag bytes without checking them. | – | – | CONFIRMED-SOURCE (`D/redmismartbandpro/RedmiSmartBandProCoordinator.java:56-60`; `S/XiaomiAuthService.java:349-350`) + CONFIRMED-TEST (`verifyTag = false` path; model in `skipMacCheck`) |

Security notes (INFERRED from the algorithms, not tested on devices): SPP v2 encryption is
unauthenticated and reuses the same key stream for every packet in a direction, so it gives
little confidentiality against a passive attacker who can capture Bluetooth Classic traffic. W→P
CCM with a fixed counter has the same keystream-reuse problem. WearBridge reproduces these schemes
for compatibility and cannot fix them on the phone side. See
[XIAOMI_PROTOCOL.md §3.8](docs/research/XIAOMI_PROTOCOL.md).

### A6.5 Cleartext handshake (BLE unencrypted sets only)

On UUID sets 2–5, GB sends (1, 5) `CMD_SEND_USERID` with `auth.userId(7)` (default `"0000000000"`).
A reply with `status(8) == 1` means success, and later traffic is plaintext.
CONFIRMED-SOURCE (`S/XiaomiAuthService.java:99-110, 148-158, 315-324`). Not implemented in
WearBridge.

## A7. Command model

`Command` (`PROTO:12-33`): `type(1)` required, `subtype(2)`, exactly one service sub-message, and
`status(100)` (comment "0 on success on some"). CONFIRMED-SOURCE.

| Type | Sub-message field | GB service class | WearBridge `CommandType` | Reliability |
|---|---|---|---|---|
| 1 | `auth` 3 | `XiaomiAuthService` | `AUTH` | CONFIRMED-SOURCE |
| 2 | `system` 4 | `XiaomiSystemService` | `SYSTEM` | CONFIRMED-SOURCE |
| 4 | `watchface` 6 | `XiaomiWatchfaceService` | `WATCHFACE` (constant only) | CONFIRMED-SOURCE |
| 7 | `notification` 9 | `XiaomiNotificationService` | `NOTIFICATION` | CONFIRMED-SOURCE |
| 8 | `health` 10 | `XiaomiHealthService` | `HEALTH` | CONFIRMED-SOURCE |
| 10 | `weather` 12 | `XiaomiWeatherService` | `WEATHER` (constant only) | CONFIRMED-SOURCE |
| 12 | `calendar` 14 | `XiaomiCalendarService` | `CALENDAR` (constant only) | CONFIRMED-SOURCE |
| 17 | `schedule` 19 | `XiaomiScheduleService` | `SCHEDULE` | CONFIRMED-SOURCE |
| 18 | `music` 20 | `XiaomiMusicService` | `MUSIC` | CONFIRMED-SOURCE |
| 21 | `phonebook` 23 | `XiaomiPhonebookService` | `PHONEBOOK` (constant only) | CONFIRMED-SOURCE |
| 22 | `dataUpload` 24 | `XiaomiDataUploadService` | `DATA_UPLOAD` (constant only) | CONFIRMED-SOURCE |

GB has no request IDs. Replies are matched by (type, subtype). WearBridge correlates the same way
(`PendingRequests` keyed by (type, subtype)), so two outstanding requests with the same key cannot
be told apart. INFERRED limitation.

## A8. Command tables

"WB" in the Status column means implemented in WearBridge. "CONFIRMED-TEST" there means a
simulator test exercises that command.

### A8.1 Auth (type 1), `S/XiaomiAuthService.java`

| Type | Subtype | Direction | Payload | Response | Status |
|---|---|---|---|---|---|
| 1 | 26 | P→W | `phoneNonce(30){nonce(1)}` | (1,26) `watchNonce(31)` | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 1 | 27 | P→W | `authStep3(32){encryptedNonces(1), encryptedDeviceInfo(2)}` | (1,27), any content = success | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 1 | 5 | P→W | `userId(7)` | (1,5) `status(8)` 1 = OK | CONFIRMED-SOURCE (BLE cleartext only); not in WB |

### A8.2 System (type 2), `S/services/XiaomiSystemService.java:74-101`

| Type | Subtype | Direction | Payload | Response | Status |
|---|---|---|---|---|---|
| 2 | 1 | P→W request; W→P also pushed | request: none | `system.power(2).battery(1){level(1), state(2), lastCharge(3)}`. State 1 = charging, 2 or 3 = normal (`:345-354`). | CONFIRMED-SOURCE; WB, CONFIRMED-TEST (request and push) |
| 2 | 2 | P→W | none | `system.deviceInfo(3){serialNumber(1), firmware(2), unknown3(3), model(4)}` | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 2 | 3 | P→W | `system.clock(4){date(1){year, month, day}, time(2){hour, minute, second, millisecond}, timezone(3){zoneOffset(1) sint32, dstOffset(2) sint32, name(3)}, isNot24hour(4)}`. Offsets are in 15-minute blocks. | none handled | CONFIRMED-SOURCE; WB, CONFIRMED-TEST (Berlin → `zoneOffset` 4) |
| 2 | 17 | W→P | `system.findDevice(5)`: 0 = start ringing the phone, otherwise stop | – | CONFIRMED-SOURCE (`:173-183`); WB, CONFIRMED-TEST |
| 2 | 17 | P→W | `findDevice(5) = 1` (phone was found) | – | CONFIRMED-SOURCE (`:896-909`); WB, CONFIRMED-TEST |
| 2 | 18 | P→W | `findDevice(5)`: 0 start, 1 stop | reply only logged | CONFIRMED-SOURCE (`:912-923`); WB, CONFIRMED-TEST. GB disables it for Watch S1, S1 Active and S1 Pro. |
| 2 | 5 | P→W | firmware install | – | CONFIRMED-SOURCE; not in WB |
| 2 | 6, 7/8, 9/21, 14/15, 23, 29/30, 39, 42, 43/44/45, 51/52/53, 78/79 | both | language, camera remote, password, misc settings, DND, display items, workout types, silent mode, widgets, device state | various | CONFIRMED-SOURCE (constants); payloads in [XIAOMI_PROTOCOL.md §4.4.1](docs/research/XIAOMI_PROTOCOL.md); not in WB |

### A8.3 Notification (type 7), `S/services/XiaomiNotificationService.java:63-77`

| Type | Subtype | Direction | Payload | Response | Status |
|---|---|---|---|---|---|
| 7 | 0 | P→W | `notification.notification2(3).notification3(1){package(1), appName(2), title(3), unknown4(4), body(5), timestamp(6) "yyyyMMdd'T'HHmmss", id(7), isCall(8), repliesAllowed(11), key(12), openOnPhone(13)}` | none | CONFIRMED-SOURCE; WB (fields 1–8, and 11 for calls), CONFIRMED-TEST |
| 7 | 0 | P→W (call) | as above with `package = appName = "phone"`, `isCall = true`. WearBridge sends `repliesAllowed = false`. | none | CONFIRMED-SOURCE (`:275-300`); WB, CONFIRMED-TEST |
| 7 | 1 | P→W | `notificationDismiss(4){notificationId(1)[]{id(1), package(2), key(4)}}`. Call end = `{id 0, package "phone"}`. | none | CONFIRMED-SOURCE; WB, CONFIRMED-TEST (dismiss); call end not asserted |
| 7 | 1 | W→P | same message: the watch dismissed notifications | – | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 7 | 2 / 5 | W→P | call reject / call ignore | – | CONFIRMED-SOURCE; WB surfaces the event, CONFIRMED-TEST (reject). The app cannot act on it because it holds no phone-call permission. |
| 7 | 6/7, 8, 9/12, 13/14, 15/16 | both | screen-on, open on phone, canned replies, call reply, notification icons | various | CONFIRMED-SOURCE (constants); not in WB |

### A8.4 Health (type 8), `S/services/XiaomiHealthService.java:69-95`

| Type | Subtype | Direction | Payload | Response | Status |
|---|---|---|---|---|---|
| 8 | 45 | P→W | none (start realtime stats) | periodic (8,47) | CONFIRMED-SOURCE (`PROTO:468` comment "8,45 enable \| 8, 46 disable \| 8, 47 periodic"); WB, CONFIRMED-TEST |
| 8 | 46 | P→W | none (stop) | – | CONFIRMED-SOURCE; WB |
| 8 | 47 | W→P | `health.realTimeStats(39){steps(1), calories(2), unknown3(3), heartRate(4), unknown5(5), standingHours(6)}` | – | CONFIRMED-SOURCE; WB (HR accepted in 25..250; steps as today's total), CONFIRMED-TEST |
| 8 | 1 | P→W | `CMD_ACTIVITY_FETCH_TODAY`: `health.activitySyncRequestToday(5){unknown1(1) = 0}` (GB comment: "official app sends 0, but sometimes 1?") | (8,1) with `health.activityRequestFileIds(2)` = n × 7-byte file ids | CONFIRMED-SOURCE (`:72, 787-799, 134-136`); WB, CONFIRMED-TEST (simulator, A8.4a) |
| 8 | 2 | P→W | `CMD_ACTIVITY_FETCH_PAST`: none. GB sends it after handling the (8,1) reply. | (8,2) with `activityRequestFileIds(2)` | CONFIRMED-SOURCE (`:73, 801-810, 860-863`); WB, CONFIRMED-TEST (simulator) |
| 8 | 3 | P→W | `CMD_ACTIVITY_FETCH_REQUEST`: `health.activityRequestFileIds(2)` = one 7-byte file id | the file, on the **activity channel** (not as a protobuf reply) | CONFIRMED-SOURCE (`:74, 812-823`); WB, CONFIRMED-TEST (simulator) |
| 8 | 5 | P→W | `CMD_ACTIVITY_FETCH_ACK`: `health.activitySyncAckFileIds(3)` = the 7-byte file id. The watch may then delete the file. | none handled | CONFIRMED-SOURCE (`:75, 825-836`); effect on the watch INFERRED from the GB pref name `keepActivityDataOnDevice`; WB, CONFIRMED-TEST (simulator) |
| 8 | 0, 8–15, 21/22, 26, 30, 35/36, 42/43, 48 | both | user info, SpO2/HR/standing/stress/goal configs, workout status/open/location | various | CONFIRMED-SOURCE (constants); not in WB |

**Source conflict.** The `PROTO:439` comment on `activityRequestFileIds` says "8, 2 get today | 8, 3
get past". The code uses 1 for today, 2 for past and 3 for a file request
(`XiaomiHealthService.java:72-75`). This document follows the code. Which numbering the watch
really uses is UNKNOWN until a capture exists.

### A8.4a Activity and sleep sync (GB flow; implemented in WearBridge for two file types)

*Superseded heading (kept for history): "GB flow; not implemented in WearBridge", true until
2026-12-14.* WearBridge now follows this flow in `device/xiaomi/.../activity/XiaomiActivityFetcher.kt`
and imports three file types: daily details (versions 1–4), sleep stages (version 2) and, since
2026-12-14, sleep details (versions 0–4; `SleepDetailsParser.kt`, layout in
docs/research/XIAOMI_PROTOCOL.md §5.7 with REVERSE_ENGINEERING_REPORT §5 #20). It is tested only
against the simulator. *Superseded: "imports two file types".* Its deliberate differences from GB are listed after the table.

Daily steps and HR, sleep, sleep stages, manual samples and workouts are not protobuf fields. They
are binary **activity files** that the watch keeps and the phone fetches one at a time. Paths in
this section are relative to `S/`.

| Step | What happens | Source | Reliability |
|---|---|---|---|
| 1 | Trigger: `onFetchRecordedData` sends (8,1). It is called by a manual sync in the UI or by GB's generic auto-fetch (`J/service/receivers/GBAutoFetchReceiver.java`). The Xiaomi code itself starts no fetch after authentication. | `services/XiaomiHealthService.java:782-785`; `XiaomiSupport.java:368-369` | CONFIRMED-SOURCE |
| 2 | The reply's `activityRequestFileIds` must be a multiple of 7 bytes, otherwise it is dropped. Ids with timestamp 0 **and** version 0 are skipped. The rest go into a de-duplicated priority queue. After a (8,1) reply GB also sends (8,2). | `services/XiaomiHealthService.java:838-863`; `activity/XiaomiActivityFileFetcher.java:157-177` | CONFIRMED-SOURCE |
| 3 | File id (7 bytes): start time u32 (Unix s) \| time zone s8 (15-minute blocks) \| version u8 \| flags u8 (type ACTIVITY/SPORTS, 5-bit subtype, detail type DETAILS/SUMMARY/GPS_TRACK). Exact bit layout and the GB unit-test vector are in [XIAOMI_PROTOCOL.md §5.1](docs/research/XIAOMI_PROTOCOL.md). | `activity/XiaomiActivityFileId.java` | CONFIRMED-SOURCE |
| 4 | For each id, GB sends (8,3) with that id and starts a 5000 ms timer. | `activity/XiaomiActivityFileFetcher.java:66-73, 179-199` | CONFIRMED-SOURCE |
| 5 | The file arrives on the activity channel: SPP v1 channel 3 (`CHANNEL_FITNESS`), SPP v2 channel 5 (`CHANNEL_ACTIVITY`, opcode 2 = AES-CTR), BLE the activity-data characteristic. On SPP, GB routes `Channel.Activity` straight to `addChunk`. | `XiaomiSppSupport.java:117`; `XiaomiSppPacketV1.java:50`; `XiaomiSppPacketV2.java:260` | CONFIRMED-SOURCE |
| 6 | Activity chunk layer: each message is `total parts u16 \| part number u16 (from 1) \| bytes`. Part 1 clears the buffer. Each part re-arms the 5000 ms timer. On timeout GB moves on to the next file. | `activity/XiaomiActivityFileFetcher.java:75-93` | CONFIRMED-SOURCE |
| 7 | Validation: the file must be at least 13 bytes, and standard CRC-32 over all but the last 4 bytes must equal the trailing u32. Otherwise GB skips the file **without acking it**. Byte 7 should be 0 (only a warning). | `:98-124` | CONFIRMED-SOURCE |
| 8 | Ack: unless the user enabled "keep activity data on device", GB sends (8,5) **before** parsing (GB comment: "TODO is this too early?"). A file that fails to parse is therefore already acked. | `:131-135` | CONFIRMED-SOURCE |
| 9 | Parse with the parser for (type, subtype, detail, version): `DailyDetailsParser`, `DailySummaryParser`, `SleepDetailsParser`, `SleepStagesParser`, `ManualSamplesParser`, `WorkoutSummaryParser`, `WorkoutGpsParser`. Unknown combinations are skipped (already acked). | `activity/XiaomiActivityParser.java`; `activity/impl/*` | CONFIRMED-SOURCE |
| 10 | Store in greenDAO through `GBApplication.acquireDB()` and the coordinator's sample providers. When the queue is empty, GB calls `GB.signalActivityDataFinish`. | e.g. `activity/impl/DailyDetailsParser.java:175-189`; `activity/XiaomiActivityFileFetcher.java:189` | CONFIRMED-SOURCE |

Record layouts per parser (daily details, summary, sleep, sleep stages, manual samples, workouts):
[XIAOMI_PROTOCOL.md §5.2–5.9](docs/research/XIAOMI_PROTOCOL.md). They are version-dependent and
partly UNKNOWN. GB notes say several field meanings are guesses, and its parsers strip the
trailing CRC inconsistently. Whether a watch resends un-acked files on the next sync: UNKNOWN.

**WearBridge differences** (none changes the order of messages on the wire):

| Step | GB | WearBridge | Why |
|---|---|---|---|
| 2 | Starts fetching today's files and sends (8,2) after its first (8,3) | Waits for the (8,2) answer, then fetches in GB's priority order | One list, one order; the fetch order is the same |
| 2 | Duplicate check relies on `equals`, which `XiaomiActivityFileId` does not override, so only identical objects are dropped | De-duplicates by value | GB's comment "#4305 - ensure unique files" states the intent |
| 2 | No timeout on the id lists | Fails the sync if (8,1) gets no answer within the request timeout; goes on with today's ids if (8,2) gets none | A silent watch must not hang the sync |
| 8 | Acks before parsing | Parses and stores, then acks. A file the phone fails to store is not acked, so the watch keeps it | No data loss if storage fails. Files without a parser are still acked, as in GB |
| 9 | Seven parsers | Three: daily details v1–4, sleep stages v2, sleep details v0–4 (stages only; its heart-rate, SpO2, snore and RR samples are skipped) | Reliability over coverage; the rest is listed in KNOWN_LIMITATIONS F1. *Superseded: "Two".* |
| 9 | Daily details v≥3: SpO2 byte stored as read; stress 255 dropped (`activity/impl/DailyDetailsParser.java:137-152`). Its providers later drop 0 for both (`J/devices/xiaomi/XiaomiSpo2SampleProvider.java:32-34`, `XiaomiStressSampleProvider.java:32-34`) | Since 2026-12-15: both read; only 1–100 kept, so 0 and 255 never reach the database. `automatic` is unknown (null): the minute record has no such flag | Values outside the scale are not readings; dropping them at parse time keeps the table clean |

**SpO2 and stress in daily details (since 2026-12-15).** Versions 3 and later end each minute's
record with two optional 8-bit groups, SpO2 then stress (GB: `activity/impl/DailyDetailsParser.java:137-152`,
CONFIRMED-SOURCE). WearBridge stores them as `HealthMeasurement`s, one per minute that has a value
in 1–100. GB claims both features for every Xiaomi model (`J/devices/xiaomi/XiaomiCoordinator.java:258-265`)
except the Mi Watch Lite (`J/devices/xiaomi/miwatch/MiWatchLiteCoordinator.java:56-64`); WearBridge
follows that. Manual-sample files (spot SpO2 and stress readings started on the watch) are still not
parsed (KNOWN_LIMITATIONS F1). Simulator-tested only (`ActivityParsersTest`, `XiaomiActivitySyncTest`).

### A8.5 Schedule / alarms (type 17), `S/services/XiaomiScheduleService.java:58-71`

| Type | Subtype | Direction | Payload | Response | Status |
|---|---|---|---|---|---|
| 17 | 0 | P→W | none | `schedule.alarms(1){alarm(1)[]{id(1), alarmDetails(2)}, maxAlarms(2)}` | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 17 | 1 | P→W | `schedule.createAlarm(2)` = `AlarmDetails{time(2){hour(1), minute(2)}, repeatMode(3) 0 once / 1 daily / 5 weekly, repeatFlags(4), enabled(5), smart(7) 1 smart / 2 normal}` | (17,1) with `ackId(4)` = new alarm id | CONFIRMED-SOURCE; WB, CONFIRMED-TEST (v1 and v2) |
| 17 | 2 | P→W | `schedule.editAlarm(3)` = `Alarm{id(1), alarmDetails(2)}` | not handled by GB | CONFIRMED-SOURCE for subtype 2 (`:62`). **Conflict:** the `PROTO:843` comment says "17, 3 -> returns 17, 5". Which is right: UNKNOWN. WB uses 2 and verifies by reading the alarms back. CONFIRMED-TEST against the simulator only. |
| 17 | 4 | P→W | `schedule.deleteAlarm(5){id(1)[]}` | not handled by GB | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 17 | 8/9, 10/11, 14/15/17/18 | both | sleep mode, world clocks, reminders | various | CONFIRMED-SOURCE (constants); not in WB |

GB disables alarms for the Redmi Smart Band Pro because the watch "Crashes when requesting alarms"
(`D/redmismartbandpro/RedmiSmartBandProCoordinator.java:63-67`). CONFIRMED-SOURCE.

### A8.6 Music (type 18), `S/services/XiaomiMusicService.java:34-38`

| Type | Subtype | Direction | Payload | Response | Status |
|---|---|---|---|---|---|
| 18 | 0 | W→P | none (watch asks for the current state) | phone sends (18,1) | CONFIRMED-SOURCE; WB |
| 18 | 1 | P→W | `music.musicInfo(1){state(1) 0 not playing / 1 playing / 2 paused, volume(2), track(4), artist(5), position(6), duration(7)}` | none | CONFIRMED-SOURCE; WB, CONFIRMED-TEST |
| 18 | 2 | W→P | `music.mediaKey(2){key(1) 0 play / 1 pause / 3 prev / 4 next / 5 vol, volume(2)}`. Proto comment: "100 vol+, 0 vol-". | phone resends (18,1) | CONFIRMED-SOURCE; WB, CONFIRMED-TEST. GB decides up or down by comparing `volume` with the current phone volume (`XiaomiMusicService.java:88-97`, rounding as `MediaManager.getPhoneVolume`); WearBridge does the same since 2026-12-14. *Superseded:* until then WearBridge treated ≥ 50 as up (an INFERRED heuristic, audit M6). |

### A8.7 Not implemented in WearBridge (GB only)

| Type | Subtypes | Purpose | Status |
|---|---|---|---|
| 10 | 0, 1, 2, 3, 5, 6, 7, 8, 9, 10 | Weather: current, daily and hourly forecast, conditions request, locations, preferences | CONFIRMED-SOURCE (`S/services/XiaomiWeatherService.java:54-65`) |
| 12 | 1 | Calendar sync | CONFIRMED-SOURCE (`XiaomiCalendarService.java:41-43`) |
| 21 | 2, 3, 5, 7 | Phonebook (contact lookup and lists) | CONFIRMED-SOURCE (`XiaomiPhonebookService.java:40-46`) |
| 4 | 0, 1, 2, 4 | Watchface list, set, delete, install | CONFIRMED-SOURCE (`XiaomiWatchfaceService.java:42-47`) |
| 22 | 0 | Data upload start (`DataUploadRequest{type(1), md5(2), size(3)}` → `DataUploadAck{…, chunkSize(5)}`) | CONFIRMED-SOURCE (`XiaomiDataUploadService.java:39-41`, `PROTO`) |

## A9. Timeouts and reliability behaviour

| Item | GB | WearBridge | Reliability |
|---|---|---|---|
| SPP version probe | 5000 ms, then assume v1 | 5000 ms, then v1 | CONFIRMED-SOURCE + CONFIRMED-TEST |
| SPP v2 session reply | none | 5000 ms → `Timeout` | CONFIRMED-SOURCE (GB); WearBridge choice, CONFIRMED-TEST |
| Command reply | none (fire and forget) | 10000 ms per correlated request | WearBridge choice, CONFIRMED-TEST (`unresponsive device times out instead of hanging`) |
| v2 retransmission | none; ACKs only logged | none | CONFIRMED-SOURCE; device-side retransmission UNKNOWN |
| v2 corrupt packet | skipped, not acked | skipped, counted, not acked | CONFIRMED-SOURCE + CONFIRMED-TEST |
| BLE missing chunks | after 5000 ms, request missing indexes | n/a | CONFIRMED-SOURCE |
| SPP data chunk callback | GB calls the "sent" callback immediately (`S/XiaomiSppSupport.java:261-271`) | n/a | CONFIRMED-SOURCE |
| Reconnect | GB generic layer; `XiaomiSupport.useAutoConnect()` returns true, but `BtLEQueue` always calls `connectGatt(…, false, …)` (`J/service/btle/BtLEQueue.java:288`) | `ReconnectPolicy` with growing, capped backoff | CONFIRMED-SOURCE; WearBridge CONFIRMED-TEST (app `DeviceManagerTest`) |

## A10. Protobuf field numbers used by WearBridge

All are from `PROTO` (CONFIRMED-SOURCE). WearBridge encodes them by hand (ADR-003 in
[ARCHITECTURE.md](ARCHITECTURE.md)) in `WB:proto/XiaomiMessages.kt` and `WB:proto/XiaomiCommand.kt`.

| Message | Fields (name = number) |
|---|---|
| `Command` | type 1, subtype 2, auth 3, system 4, watchface 6, notification 9, health 10, weather 12, calendar 14, schedule 19, music 20, phonebook 23, dataUpload 24, status 100 |
| `Auth` | userId 7, status 8, phoneNonce 30, watchNonce 31, authStep3 32, authStep4 33 |
| `PhoneNonce` / `WatchNonce` / `AuthStep3` | nonce 1 / nonce 1, hmac 2 / encryptedNonces 1, encryptedDeviceInfo 2 |
| `AuthDeviceInfo` | unknown1 1, phoneApiLevel 2 (float), phoneName 3, unknown3 4, region 5 |
| `System` | power 2, deviceInfo 3, clock 4, findDevice 5 |
| `Power` / `Battery` | battery 1 / level 1, state 2, lastCharge 3 |
| `DeviceInfo` | serialNumber 1, firmware 2, unknown3 3, model 4 |
| `Clock` / `Date` / `Time` / `TimeZone` | date 1, time 2, timezone 3, isNot24hour 4 / year 1, month 2, day 3 / hour 1, minute 2, second 3, millisecond 4 / zoneOffset 1 (sint32), dstOffset 2 (sint32), name 3 |
| `Notification` / `Notification2` | notification2 3, notificationDismiss 4 / notification3 1 |
| `Notification3` | package 1, appName 2, title 3, unknown4 4, body 5, timestamp 6, id 7, isCall 8, repliesAllowed 11 |
| `NotificationDismiss` / `NotificationId` | notificationId 1 / id 1, package 2, key 4 |
| `Schedule` | alarms 1, createAlarm 2, editAlarm 3, ackId 4, deleteAlarm 5 |
| `Alarms` / `Alarm` / `AlarmDetails` / `HourMinute` / `AlarmDelete` | alarm 1, maxAlarms 2 / id 1, alarmDetails 2 / time 2, repeatMode 3, repeatFlags 4, enabled 5, smart 7 / hour 1, minute 2 / id 1 |
| `Music` / `MusicInfo` / `MediaKey` | musicInfo 1, mediaKey 2 / state 1, volume 2, track 4, artist 5, position 6, duration 7 / key 1, volume 2 |
| `Health` / `RealTimeStats` | realTimeStats 39 / steps 1, calories 2, heartRate 4 |

---

# Part B. Other families (not implemented in WearBridge)

These summaries come from [OTHER_PROTOCOLS.md](docs/research/OTHER_PROTOCOLS.md). They are
CONFIRMED-SOURCE only where stated. WearBridge has **no driver and no simulator** for any of them.
The one exception to "no tests" is the Zepp OS protocol core (B1.1).

## B1. Huami / Amazfit / Zepp OS

| Field | Description |
|---|---|
| Device | Mi Band 2–7, Amazfit Bip/GTR/GTS/T-Rex/Balance and other models. Coordinators extend `HuamiCoordinator`; Zepp OS models extend `ZeppOsCoordinator`. CONFIRMED-SOURCE (`J/devices/huami/`). |
| Protocol | Legacy Huami GATT protocol, or the "2021" chunked protocol (Zepp OS and models with `force_new_protocol`). CONFIRMED-SOURCE. |
| Service UUID | `FEE0` and `FEE1` (via `BASE_UUID`); heart rate `180D`; firmware service `00001530-0000-3512-2118-0009af100700`. CONFIRMED-SOURCE (`J/devices/huami/HuamiService.java:26-29`). |
| Characteristic UUID | UUIDs ending `-0000-3512-2118-0009af100700`, for example: configuration `00000003-0000-3512-2118-0009af100700`, activity data `00000005-0000-3512-2118-0009af100700`, battery `00000006-0000-3512-2118-0009af100700`, auth `00000009-0000-3512-2118-0009af100700` (comment "service uuid fee1"), chunked 2021 write `00000016-0000-3512-2118-0009af100700` and read `00000017-0000-3512-2118-0009af100700`. Which service holds each characteristic: INFERRED except auth. CONFIRMED-SOURCE (`HuamiService.java:31-61`). |
| Direction | Commands are written to characteristics; events arrive as notifications (device event `00000010-0000-3512-2118-0009af100700`). CONFIRMED-SOURCE. |
| Command | Legacy: per-characteristic byte commands. 2021: endpoint ids, e.g. weather `0x000e`, steps `0x0016`, find device `0x001a`, heart rate `0x001d`, battery `0x0029`, auth `0x0082`, compat `0x0090` (`J/devices/huami/Huami2021Service.java:23-34`). Zepp OS discovers its service list at runtime. CONFIRMED-SOURCE. |
| Payload | 2021 chunk: marker `0x03`, flags (`0x01` first, `0x08` encrypted, `0x06` ORed on the last chunk), handle, count, and on the first chunk the total length and endpoint. CONFIRMED-SOURCE (`Huami2021ChunkedEncoder.java:120-140`). Most service payloads: UNKNOWN (not extracted). |
| Authentication | User-supplied 16-byte key (`BONDING_STYLE_REQUIRE_KEY` on most models). Legacy: write `AUTH_SEND_KEY 0x01`, `AUTH_REQUEST_RANDOM_AUTH_NUMBER 0x02`, then `AUTH_SEND_ENCRYPTED_AUTH_NUMBER 0x03` with the random number encrypted by AES/ECB (`InitOperation.java:176`); result `AUTH_RESPONSE 0x10` + `AUTH_SUCCESS 0x01` / `AUTH_FAIL 0x04`. 2021: ECDH on the B-163 curve (`ECDH_B163`), then AES-ECB proofs, giving a session key. CONFIRMED-SOURCE. |
| Response | 2021 chunks may request an ACK; GB sends ACKs but does not wait for them. CONFIRMED-SOURCE. |
| Timeout | GB generic BLE queue; no protocol-level timeout found. INFERRED. |
| Reliability | CONFIRMED-SOURCE for the constants above; payload layouts largely UNKNOWN. The 2021 transport and authentication are implemented and tested in WearBridge (B1.1); nothing is tested on a device. |

### B1.1 Zepp OS protocol core in WearBridge (`device/zeppos`, 2026-12-14)

What the tests show, and what they do not:

| Part | Evidence | Label |
|---|---|---|
| Curve: NIST B-163 (`sect163r2`), coordinates as 24-byte little-endian values, public key x ‖ y | GB's helper holds B-163's polynomial, `b`, base point and order (`J/util/ECDH_B163.java:54-58`). OpenSSL accepts the device key in GB's test routine (`J/service/devices/huami/operations/init/InitOperation2021.java:77`) as a `sect163r2` point. A wrong curve or byte order would almost certainly fail that check. | CONFIRMED-SOURCE + CONFIRMED-TEST |
| WearBridge's ECDH arithmetic | Public keys and shared secrets equal OpenSSL's for 5 key pairs, including GB's device key (`B163Test`). Invalid peer keys are refused: off-curve, 163 bits or more, order 2, wrong size. | CONFIRMED-TEST |
| Auth messages, session key, first sequence number, proof | Byte-equal to vectors that Python computes from the layout in OTHER_PROTOCOLS.md §2.4 (`ZeppOsAuthTest`). This shows WearBridge follows the documented layout; that a watch accepts it is UNKNOWN. | CONFIRMED-SOURCE (layout), CONFIRMED-TEST (implementation) |
| Chunk layout, flags, ack, encryption (key XOR handle, sequence, CRC-32, padding) | Byte-equal to vectors that Python computes from §2.5 (`Chunked2021Test`). Round trips over 300 sizes, MTUs and handles. | CONFIRMED-SOURCE (layout), CONFIRMED-TEST (implementation) |
| Whether watches fill in the sequence number and CRC of their own encrypted messages | GB never reads them. WearBridge reports a mismatch but does not refuse the message. | UNKNOWN |

Deliberate differences from GB's decoder. Each one only turns damaged input into a dropped
message instead of a corrupted one, or a stall:
* A first chunk with a new handle replaces an unfinished message. In GB, one lost last chunk makes
  the decoder ignore every later message until that handle comes round again
  (`J/service/devices/huami/Huami2021ChunkedDecoder.java:83-86`).
* Chunk counts must follow each other (GB does not check them).
* The received size must equal the declared size, and declared sizes are capped at 1 MiB.

*Superseded (2026-12-14, see B1.3):* "Not done: GATT service discovery and characteristic setup,
MTU handling, the connection sequence, any Zepp OS service (notifications, alarms and so on), a
simulator, and a driver."

### B1.2 Zepp OS connection and first services (source reading for the driver, 2026-12-14)

All CONFIRMED-SOURCE from the GB snapshot unless marked. `Z/` = `J/service/devices/huami/zeppos/`,
`H/` = `J/service/devices/huami/`. Endpoint payloads are the decrypted message bodies; byte
values in hex; integers little-endian.

**Connection sequence** (`H/HuamiSupport.java:379-419`, `H/operations/init/InitOperation2021.java`,
`Z/ZeppOsSupport.java`):

| Step | What GB does | Source |
|---|---|---|
| 1 | Subscribe to notifications on `00000017-0000-3512-2118-0009af100700` (chunked read) only. | `Z/ZeppOsSupport.java:801-811` |
| 2 | Authenticate (B1, §2.4), unencrypted on `0x0082`. | `InitOperation2021.java:91-105` |
| 3 | After `10 05 01`: write the time to the standard Current Time characteristic `0x2A2B`, read the standard Device Information Service, then phases 2 and 3. | `InitOperation2021.java:181-197` |
| 4 | Time value, 11 bytes: year u16, month, day, hour, minute, second, day of week with **Sunday = 0** (GATT uses Monday = 1), `00`, `08`, then the UTC offset in quarter hours including DST. GB's comment says the watch rejects the 10-byte GATT form with "Out of Range". | `Z/ZeppOsSupport.java:770-797`; `J/service/btle/BLETypeConversions.java:346-353` |
| 5 | Phase 2: MTU request `01` on CONNECTION `0x0015`, battery request `03` on `0x0029`. | `Z/ZeppOsSupport.java:1157-1171` |
| 6 | Phase 3: services list request `03` on endpoint `0x0000`. | `Z/ZeppOsSupport.java:1181-1197`; `Z/services/ZeppOsServicesService.java:32-35, 57-59` |
| 7 | Services reply: `04 \| count u16 \| count × (endpoint u16, encrypted u8)`. Each listed service is then initialised; services the watch does not list are not used. | `ZeppOsServicesService.java:61-95`; `Z/ZeppOsSupport.java:1209-1250` |

**Encryption per endpoint:** a message is encrypted when the services list marked its endpoint
encrypted (`Z/ZeppOsSupport.java:1127-1131`; "not all watches have the same services encrypted").
GB sends the phase-2 requests before the list arrives. On a first connection they therefore go
unencrypted, and on a reconnect they use the previous connection's flags. That the watch accepts
both is INFERRED from this; a capture would settle it. Incoming chunks carry their own flag.

**Connection endpoint `0x0015`:** `02 | mtu-3 u16` = the watch's MTU announcement (GB uses value + 3);
`03` from the watch is answered with `04` (GB: "some ping?").
`Z/ZeppOsSupport.java:1536-1551`; constants `J/devices/huami/Huami2021Service.java:89-92`.

**Battery `0x0029`:** request `03`; reply `04 | 20 bytes`, where byte 1 of the 20 = level in %,
byte 2 = `00` normal / `01` charging (GB warns when the reply is not 21 bytes in total).
`Z/ZeppOsSupport.java:420-424, 1601-1613`; `H/HuamiBatteryInfo.java` (field comments and getters).

**Find device `0x001a`:** phone `03` start / `06` stop; watch `04` ack, `07` stopped on the watch.
Find phone: watch `11` start, phone answers `12 01` (the watch sends the mode only after it); watch
`13` stop; phone `14` when the phone was found; watch `15 | mode` (0 vibrate, 1 ring).
`Z/ZeppOsSupport.java:287-323, 1455-1497`; constants `Huami2021Service.java:39-47`.

**Notifications `0x001e`** (`Z/services/ZeppOsNotificationService.java`):
* Capabilities: phone `01`; watch `02 | version u8 | …`. For version ≥ 4: u16, u8, u8, `n` u16,
  `n` bytes; for version ≥ 5: supports-pictures u8, supports-key u8. GB warns for versions other
  than 4 and 5. (:104-140)
* Show: `03 | id u32 | type (FA normal, 05 SMS) | 00 | package\0 | sender or title\0 | body\0 |
  app name\0 | has-reply u8` then `00` (silent) if version ≥ 5, picture flag if supported, key\0
  if supported. Strings UTF-8. GB truncates the body to 512 characters, "TODO Check real limit".
  (:242-244, 288-380)
* Remove from phone: `03 | id u32 | FA | 02 | 00 00 00 00 00` (:382-399).
* Call: `03 | 00000000 | 03 | state (00 incoming, 02 ended) | 00 | name\0 | 00 00 | number\0 |
  reply-allowed u8` (:246-286). Without a phone permission WearBridge has no number (ADR-005).
* From the watch: `05 03 | id u32` dismissed; `05 02` mute call; `05 01` reject call (:167-189).

**Alarms `0x000f`** (`Z/services/ZeppOsAlarmsService.java`):
* Create or replace: `03 01 | flags | position | hour | minute | repeat | 00 00 00 00 00`; flags
  `01` smart wake-up, `04` enabled (:47, 65, 117-146).
* Delete: `05 01 | position` (:148-152).
* Request `09`; reply `0a | count | count × 10 bytes` laid out as flags, position, hour, minute,
  repeat, … (:157-216). Watch `0f` = alarms changed on the watch (GB re-requests).
* `repeat` uses GB's alarm bits: Monday = 0x01 … Sunday = 0x40, 0 = once
  (`J/model/Alarm.java:28-37`), the same layout as WearBridge's `Alarm.repeatDays`.
* Slots: GB gives every Huami and Zepp OS model 10 (`J/devices/huami/HuamiCoordinator.java:109-111`)
  and allows smart wake-up on all of them (`J/devices/huami/zeppos/ZeppOsCoordinator.java:334-336`).
* Encryption per endpoint comes **only** from the services list: GB encrypts when
  `mIsEncrypted.contains(endpoint)` (`Z/ZeppOsSupport.java:1126-1131`, parameter `encryptIgnored`).
  That set starts empty (`:196`) and is cleared and refilled from each services list
  (`:1188-1206`), so before the list arrives everything is sent **unencrypted**. The services'
  constructors do pass a default (`super(support, false)` for alarms, `super(support, true)` for
  notifications), but `writeToChunked2021` ignores it. CONFIRMED-SOURCE. *Corrected 2026-12-14; the
  bullet said "Default encryption before the services list arrives: alarms off, notifications on
  (each service's constructor); the list overrides it", which misread the ignored parameter.*

**Live heart rate `0x001d`** (`J/devices/huami/Huami2021Service.java:94-104`; `Z/ZeppOsSupport.java:394-417, 1499-1523`):
* Phone `04 | mode`: `01` start, `02` continue, `00` stop. GB sends "continue" when realtime is
  already on; its live screen re-enables every second, "have to enable it again and again to keep
  it measuring" (`J/activities/charts/LiveActivityFragment.java:350-351`). How long a watch keeps
  measuring without it: UNKNOWN.
* Values arrive on the standard Heart Rate Measurement characteristic `0x2A37`, which GB subscribes
  to with the start command (`H/HuamiSupport.java:1620-1628`). GB accepts only `00 | bpm`
  (`H/HuamiSupport.java:2404-2417`).
* Watch `05 | status` = acknowledgement (GB: "Seems to be 0 on success"); `06 01` fell asleep,
  `06 00` woke up.

**Live steps `0x0016`** (constants `J/devices/huami/Huami2021Service.java:49-56`;
`Z/ZeppOsSupport.java:604-609, 1564-1588`; record `H/HuamiSupport.java:2419-2435`):
* Phone `03` = today's steps; reply `04 | status | 13-byte record` (15 bytes in all).
* Phone `05 | 01/00` = live updates on/off; watch `06 | status | enabled`.
* Watch `07 | 13-byte record` (14 bytes in all) = live update.
* Record: byte 0 unknown, bytes 1-2 steps (u16 LE), 10 bytes unread. GB treats the value as the
  day's running count.

**Music `0x001b`** (`Z/services/ZeppOsMusicService.java:33-45, 56-136`; layout
`H/HuamiSupport.java:1469-1555`; flags `J/devices/huami/HuamiService.java:213-219`):
* Phone `03 | flags | fields`, each field present only with its flag: `01` state (playing u8,
  `00`, position u16 s), `02` artist\0, `04` album\0, `08` track\0 (UTF-8, GB truncates to 80
  characters and leaves out empty strings), `10` duration u16 s, `40` volume u8 %. GB sends the
  volume alone (`03 40 | volume`). `20` "nothing playing" is defined but not sent.
* Watch `04 01` music screen opened (GB answers after about 100 ms: "If we send it right as the
  app notifies us that it opened, it won't be recognized", `H/HuamiSupport.java:1417-1428`),
  `04 02` closed, `05 | button` with `00` play, `01` pause, `03` next, `04` previous, `05` volume up,
  `06` volume down.

**Implementation status (2026-12-14):** every message above has an encoder or parser in
`device/zeppos/src/main/kotlin/dev/wearbridge/device/zeppos/services/`, tested in
`ZeppOsServicesTest` against bytes assembled by hand from the cited code (CONFIRMED-TEST for the
encoding, not for watch behaviour). Deliberate differences from GB: replies that are short or carry
impossible values (battery level outside 0-100, alarm hour 24, slot 10, repeat bit 7) are refused
instead of stored or defaulted (GB reports 50 % for a short battery record); NUL is removed from
notification strings; the body is cut without splitting a surrogate pair; all notifications use
type `FA` and offer no reply; the watch's "mute call" maps to WearBridge's MUTE (GB: IGNORE);
steps messages of the wrong length are refused (GB logs and drops them); music sends an unknown
position as 0 and leaves out an unknown duration (GB sends 0xFFFF for both) and caps values past
16 bits instead of wrapping.

Not read yet: weather, device settings (config service). *Superseded (until 2026-12-15): "Not
read yet: weather, activity fetch, device settings"; the activity fetch is in B1.4.* Model detection: GB matches Zepp OS models by Bluetooth name per coordinator.
*Superseded: "the list was not extracted"; it is in `ZeppOsModels.kt` (21 models).*

### B1.3 Zepp OS driver in WearBridge (`ZeppOsDevice`, 2026-12-14)

`ZeppOsChannel` runs the chunked transport over a `GattLink`; `ZeppOsDevice` runs the connection
sequence of B1.2 and the services. Tested against `SimulatedZeppOsWatch` only (28 tests in
`ZeppOsEndToEndTest`); nothing here has met a real watch.

| Topic | What WearBridge does | GB evidence | Label |
|---|---|---|---|
| Service discovery | Looks only in GB's nine registered services (1800, 1801, 180D, 1802, 180A, 1811, FEE0, FEE1, firmware `…1530…`) and takes the first characteristic of each UUID there. Without `0x0016`/`0x0017` the watch is refused. | `H/HuamiSupport.java:352-364`; `J/service/btle/AbstractBTLEDeviceSupport.java:292-334` | CONFIRMED-SOURCE |
| Notifications | Only `0x0017` at connection; `0x2A37` while live heart rate runs. | `Z/ZeppOsSupport.java:801-811`; `H/HuamiSupport.java:1620-1628` | CONFIRMED-SOURCE |
| Order | Key exchange, proof, time (`0x2A2B`), device information reads, MTU request, battery request, services list, then the notification capabilities request. | `InitOperation2021.java:181-197`; `Z/ZeppOsSupport.java:1157-1197, 1209-1250`; `Z/services/ZeppOsNotificationService.java:105-107` | CONFIRMED-SOURCE |
| Ready | After the services list arrives (10 s timeout). GB is ready once it has *requested* the list. | `InitOperation2021.java:192-193` | deliberate difference (ZEPP-5) |
| Capabilities | Model capabilities that the watch's list (and its characteristics) back: battery `0x0029`, notifications and calls `0x001e`, alarms `0x000f`, live heart rate `0x001d` and `0x2A37`, steps `0x0016`, music `0x001b`, find device and phone `0x001a`, time `0x2A2B`; activity and sleep history the fetch characteristics `…0004` and `…0005` (B1.4, since 2026-12-15). | "services the watch does not list are not used" (B1.2) | CONFIRMED-SOURCE (GB's per-service initialisation); the mapping is WearBridge's |
| Encryption | Per the list; flag values other than 0 and 1 count as unencrypted. Before the list everything is in clear; every connection starts with an empty set (GB keeps the previous connection's flags). | `Z/ZeppOsSupport.java:1127-1131`; `ZeppOsServicesService.java:86` | CONFIRMED-SOURCE; reset per connection is WearBridge's (ZEPP-3) |
| Chunk size | The smaller of the MTU the watch announces (`02 \| mtu-3` on `0x0015`, values under 23 ignored) and the one Android reports. GB takes whichever came last, and on reconnection requests the previous MTU. | `Z/ZeppOsSupport.java:1536-1551`; `H/HuamiSupport.java:2174-2179, 4186-4192, 4249-4263` | CONFIRMED-SOURCE; the minimum is WearBridge's (ZEPP-4) |
| Acks | A chunk that asks for one is acknowledged on `0x0017`; the watch's acks are logged and ignored. | `H/HuamiSupport.java:2519-2535` | CONFIRMED-SOURCE |
| Ping | `03` on `0x0015` is answered with `04`. | `Z/ZeppOsSupport.java:1543-1547` | CONFIRMED-SOURCE |
| Live heart rate | Steps live on (if listed), `0x2A37` notifications on, `04 01`, then `04 02` every second until stopped (`04 00`, notifications off). Readings outside 25-250 bpm are dropped. | `LiveActivityFragment.java:350-355, 368-377`; `Z/ZeppOsSupport.java:394-417, 605-609` | CONFIRMED-SOURCE; the range is WearBridge's |
| Find phone | `11` from the watch: ack `12 01` at once, then the find-phone event; `13` stops it; the mode `15 xx` is logged. | `Z/ZeppOsSupport.java:1455-1497` | CONFIRMED-SOURCE; no mode, no 1.5 s wait (ZEPP-6) |
| Alarms | Read on demand (`09` → `0a` list); a new alarm takes the lowest slot free in the watch's list; edits reuse the slot with the create command, as GB does. | `Z/services/ZeppOsAlarmsService.java` | CONFIRMED-SOURCE |
| Logging | Auth endpoint SECRET; services list, connection and battery PUBLIC; every other endpoint and `0x2A37` PERSONAL. | – | WearBridge policy |
| Time characteristic location | Found in whichever of GB's services has `0x2A2B`; the simulator puts it in FEE0 and a decoy in 1805 that must not be used. | GB looks only in its registered services | placement INFERRED (ZEPP-4) |


### B1.4 Zepp OS activity history fetch (`ZeppOsActivityFetcher`, 2026-12-15)

Sources: `S/huami/operations/fetch/AbstractFetchOperation.java` (AFO),
`AbstractRepeatingFetchOperation.java` (ARFO), `FetchActivityOperation.java` (FAO), with
`J/devices/huami/HuamiService.java` (HS) and `Z/ZeppOsSupport.java` (ZS). Implemented in
`device/zeppos/.../activity/` from these, not translated. Tested against `SimulatedZeppOsWatch`
only.

| Field | Description |
|---|---|
| Device | The 21 Zepp OS models (`ZeppOsSupport` extends `HuamiSupport`, so it uses the Huami fetch operations). CONFIRMED-SOURCE |
| Protocol | BLE GATT, outside the chunked transport. CONFIRMED-SOURCE |
| Service UUID | Not named by GB: it finds both characteristics by UUID among its registered services (AFO:100-103). WearBridge does the same; the simulator puts them in `FEE0` (INFERRED). |
| Characteristic UUID | Control `00000004-0000-3512-2118-0009af100700` (write, notify; HS:44); data `00000005-0000-3512-2118-0009af100700` (notify; HS:45). CONFIRMED-SOURCE |
| Direction | Commands to `…0004`; answers on `…0004`; data on `…0005`. CONFIRMED-SOURCE |
| Command | `01` start date (HS:224), `02` fetch data (HS:118), `03` acknowledge (HS:122); type `01` activity (`S/huami/operations/fetch/HuamiFetchDataType.java:20`). CONFIRMED-SOURCE |
| Payload | Start: `01 \| type \| u16 LE year \| month \| day \| hour \| minute \| second \| tz`, local time, seconds 0 by default (GB's "truncate" preference, `HuamiSupport.java:4274-4279`; ZS:760-769), tz = UTC offset incl. DST in quarter hours, signed (`BLETypeConversions.java:159-178, 346-352`). Data packets: `counter \| data`, counter from 0, +1 per packet (AFO:185-193). Data: 8 bytes per minute from the start answer's time, one minute apart: kind, intensity, steps, heart rate, unknown, sleep, deep sleep, REM (FAO:149-160; ZS:1258-1260). CONFIRMED-SOURCE |
| Authentication | None of its own; runs on the authenticated connection. CONFIRMED-SOURCE (no auth step in AFO) |
| Response | Start answer `10 01 \| status \| u32 LE length \| time (8 bytes)`, 15 bytes, or 16 ending in 0 on the Mi Band 7 (AFO:238-250); length 0 = nothing new, acknowledged with keep (AFO:259-264). End `10 02 \| status [\| u32 LE CRC-32]`, 3 or 7 bytes (AFO:285-296). Acknowledgement `03 01` (drop) or `03 09` (keep), answered by `10 03 …` (AFO:322-331, 228-231). CONFIRMED-SOURCE |
| Timeout | GB: none. WearBridge: 15 s per answer or packet, then the sync fails (`ConnectionError.Timeout`) without an acknowledgement. WearBridge choice |
| Reliability | CONFIRMED-SOURCE for the messages; simulator-tested; no capture. Experimental until a hardware test. |

| Topic | WearBridge | GB evidence | Label |
|---|---|---|---|
| Where a sync starts | Cursor per device (`zeppos_activity_cursor` in `DeviceStateStore`, ADR-016); 100 days back on the first sync | ARFO:87-88 (cursor = last minute + 1 min); AFO:355-371 (per-device preference, 100 days) | CONFIRMED-SOURCE |
| Rounds | Up to 6 per sync; stop when a round reaches the present or covered no time | ARFO:99-118 | CONFIRMED-SOURCE |
| Order | Store the minutes, move the cursor, then acknowledge | ARFO:81-88 before AFO:310-314 | CONFIRMED-SOURCE |
| Notifications | Control on and data off before the start; data on before `02`; both off at the end | AFO:101-104, 274-276, 76-82 | CONFIRMED-SOURCE |
| CRC | Logged (matches / does not match), not enforced | FAO:133-138: "Checksum not implemented for activity data, assuming it's valid" | CONFIRMED-SOURCE (ZEPP-11) |
| Bad counter | Round refused, acknowledged with keep | AFO:185-193 sets `operationValid = false`; AFO:310-314 then acknowledges with keep | CONFIRMED-SOURCE |
| Size not whole minutes | Round refused, acknowledged with keep | FAO:68-71 fails the round | CONFIRMED-SOURCE |
| Announced but empty | Acknowledged with keep, counted failed | GB: ARFO:71-73 returns success, so it acknowledges with drop | deliberate difference |
| Start answer length | Exactly 15, or 16 ending in 0 | AFO:246 reads `value[15]` of a shorter answer and accepts 17+ bytes whose byte 15 is 0, against its own comment | deliberate difference (GB bug) |
| Refused start or end | Round failed, no acknowledgement | AFO:239-243, 286-290 end the operation | CONFIRMED-SOURCE |
| Heart rate | Kept when 10-250 | `HeartRateUtils.java:24-25, 66-68` | CONFIRMED-SOURCE |
| Sleep | Kind 120 = asleep; runs of consecutive minutes become a session without stages | `HuamiExtendedSampleProvider.java:37`; stages guessed at :91-106 with "arbitrary" thresholds, not copied | CONFIRMED-SOURCE; no stages is WearBridge's choice (ZEPP-10) |
| Logging | Start command, answers and data `PERSONAL`; data packets by size only | – | WearBridge policy |

### B1.5 Zepp OS stress and SpO2 history (`ZeppOsHistory.kt`, 2026-12-15)

The same fetch messages as B1.4, with other type codes. Paths relative to
`S/huami/operations/fetch/` unless they start with `S/` or `J/`. Simulator-tested only.

| Field | Description |
|---|---|
| Device | Zepp OS models; `ZeppOsCoordinator` returns true for `supportsSpo2` and `supportsStressMeasurement`. CONFIRMED-SOURCE |
| Protocol / UUIDs / Direction | As B1.4 (`…0004` control, `…0005` data). CONFIRMED-SOURCE |
| Command | Start `01 \| type \| date`, then `02`, `03` as B1.4. Types: `13` automatic stress, `12` manual stress, `25` SpO2 (`HuamiFetchDataType.java:26-28`). CONFIRMED-SOURCE |
| Order | GB queues activity, then stress automatic and manual, then SpO2 (`S/huami/HuamiSupport.java:1691, 1703-1704, 1712`); sports summaries, debug logs and PAI sit between them and are not fetched by WearBridge. When one operation finishes or fails, GB starts the next (`AbstractFetchOperation.java:137-153`). WearBridge runs the four in that order; a refusal or a bad round ends only that type. CONFIRMED-SOURCE |
| Payload: automatic stress | One byte per minute from the start answer's time; `FF` = no reading (`FetchStressAutoOperation.java:59-88`). GB's comment gives the bands 0–39 relaxed, 40–59 mild, 60–79 moderate, 80–100 high (:68-71). CONFIRMED-SOURCE |
| Payload: manual stress | Records of 5 bytes: `u32 LE time (Unix s, unsigned) \| u8 stress`; any other size fails the round (`FetchStressManualOperation.java:61-92`). CONFIRMED-SOURCE |
| Payload: SpO2 | `u8 version (must be 2) \| records`, each 65 bytes: `u32 LE time (Unix s; GB reads it signed) \| u8 value \| 60 bytes GB does not read`; the value's top bit marks an automatic reading, the low 7 bits are the percentage. Size must be 1 + 65 n (`FetchSpo2NormalOperation.java:60-97`). CONFIRMED-SOURCE. What the 60 bytes hold: UNKNOWN (GB comment: "starts with a few spo2 values, but mostly zeroes after?") |
| Authentication | None of its own. CONFIRMED-SOURCE |
| Response | As B1.4. The CRC-32 in the end answer **is** checked for these types (`AbstractFetchOperation.java:170-172, 298-307`; only `FetchActivityOperation` overrides it); on a mismatch a Zepp OS watch is told to keep the data (`03 09`). CONFIRMED-SOURCE; WearBridge does the same |
| Timeout | As B1.4: 15 s per answer or packet (WearBridge choice); a timeout ends the whole sync |
| Reliability | CONFIRMED-SOURCE for the messages; simulator-tested; no capture. Experimental until a hardware test. |

| Topic | WearBridge | GB evidence | Label |
|---|---|---|---|
| Cursor | One per type in `DeviceStateStore` (`zeppos_stress_auto_cursor`, `zeppos_stress_manual_cursor`, `zeppos_spo2_cursor`; activity keeps `zeppos_activity_cursor`) | One last-sync preference per operation (`getLastSyncTimeKey` in each operation) | CONFIRMED-SOURCE |
| Where a round ends | Automatic stress: the last byte's minute. Manual stress and SpO2: the last record's time (the last one wins even if records are not in order). Next round starts a minute later | `FetchStressAutoOperation.java:82, 85`; `FetchStressManualOperation.java:80`; `FetchSpo2NormalOperation.java:85`; `AbstractRepeatingFetchOperation.java:87-88` | CONFIRMED-SOURCE |
| Values kept | Stress 0–100, SpO2 1–100; others dropped | GB stores any value but `FF` (stress) | deliberate difference |
| Watch without a type | A refused start (`10 01` with a status other than success) ends that type and counts as a failed round | GB ends the operation and runs the next (AFO:239-243, 137-153) | CONFIRMED-SOURCE; what a real watch answers is UNKNOWN (ZEPP-13) |
| Logging | Per type: start, round counts, CRC result, refusals; values never | – | WearBridge policy |

## B2. Huawei / Honor

| Field | Description |
|---|---|
| Device | Huawei and Honor bands and watches. BLE models extend `HuaweiLECoordinator`, Classic models extend `HuaweiBRCoordinator`. CONFIRMED-SOURCE (`J/devices/huawei/`). |
| Protocol | Huawei link-layer packets carrying TLV commands (service id, command id). CONFIRMED-SOURCE (`HuaweiPacket.java`). |
| Service UUID | BLE: `FE86` (via `BASE_UUID`), also used as a scan filter (`HuaweiLECoordinator.createBLEScanFilters`). Classic: SDP UUID `82FF3820-8411-400C-B85A-55BDB32CF060`. CONFIRMED-SOURCE (`J/devices/huawei/HuaweiConstants.java:25-28`). |
| Characteristic UUID | Write `FE01`, read/notify `FE02` (via `BASE_UUID`). CONFIRMED-SOURCE. |
| Direction | Bidirectional request/response with notifications. CONFIRMED-SOURCE. |
| Command | (serviceId, commandId) pairs, e.g. DeviceConfig service 0x01 (link params, product info, battery, auth). Full list: UNKNOWN (not tabulated). |
| Payload | `HUAWEI_MAGIC 0x5A` \| length (big-endian) \| … \| serviceId \| commandId \| TLVs \| CRC16. Payloads larger than the slice size (`slicesize = 0xf4`) are sliced. CONFIRMED-SOURCE (`HuaweiConstants.java:33`, `HuaweiPacket.java:64`). |
| Authentication | Several schemes chosen by device "support type": legacy HMAC-SHA256 challenge/response, HiChain-Lite and HiChain. Session encryption uses AES-CBC or AES-GCM. No user-supplied key for most models. CONFIRMED-SOURCE (summary); HiChain details UNKNOWN. |
| Response | Per-command replies. Retry and timeout semantics: UNKNOWN. |
| Timeout | UNKNOWN. |
| Reliability | CONFIRMED-SOURCE for the identifiers; protocol semantics mostly UNKNOWN. |

## B3. Garmin

| Field | Description |
|---|---|
| Device | Garmin watches; one coordinator per model, extending `GarminCoordinator` (BLE). CONFIRMED-SOURCE (`J/devices/garmin/`). |
| Protocol | GFDI messages framed with COBS, carried over "V0", "V1" or "ML" (multi-link) GATT layouts. CONFIRMED-SOURCE. |
| Service UUID | V0 `9B012401-BC30-CE9A-E111-0F67E491ABDE`; V1 `6A4E2401-667B-11E3-949A-0800200C9A66`; ML: `String.format("6A4E%04X-667B-11E3-949A-0800200C9A66", 0x2800)`. CONFIRMED-SOURCE (`J/service/devices/garmin/communicator/v1/CommunicatorV1.java:21-28`, `…/v2/CommunicatorV2.java:43-44`). |
| Characteristic UUID | V0 send `DF334C80-E6A7-D082-274D-78FC66F85E16`, receive `4ACBCD28-7425-868E-F447-915C8F00D0CB`. V1 send `6A4E4C80-667B-11E3-949A-0800200C9A66`, receive `6A4ECD28-667B-11E3-949A-0800200C9A66`. ML: receive ids `0x2810`–`0x2814`, send = receive + `0x10` (`CommunicatorV2.java:83`). CONFIRMED-SOURCE. |
| Direction | Bidirectional. ML prefixes each write and notification with a handle byte; handle 0 is used for handle management. CONFIRMED-SOURCE. |
| Command | GFDI message ids, e.g. `RESPONSE(5000)`, `DEVICE_INFORMATION(5024)`, `NOTIFICATION_DATA(5035)`, `FIND_MY_PHONE_REQUEST(5039)`, `FIND_MY_PHONE_CANCEL(5040)`, `MUSIC_CONTROL(5041)`, `PROTOBUF_REQUEST(5043)`, `PROTOBUF_RESPONSE(5044)`, `CURRENT_TIME_REQUEST(5052)`, `AUTH_NEGOTIATION(5101)`. CONFIRMED-SOURCE (`…/garmin/messages/GFDIMessage.java:93-119`). |
| Payload | COBS frame `00 … 00` → GFDI `size u16 \| messageType u16 \| payload \| CRC u16` (Garmin nibble-table CRC). Protobuf messages carry fragments of a `Smart` protobuf. CONFIRMED-SOURCE. |
| Authentication | No application-layer crypto found; GB sends `AuthNegotiation` with all flags zero and relies on the BLE bond (bonding style ASK, because `GarminCoordinator` has no override). CONFIRMED-SOURCE (absence) / INFERRED. |
| Response | Most inbound messages are acknowledged with a status message (`RESPONSE`). CONFIRMED-SOURCE. |
| Timeout | The COBS decoder resets its buffer after `BUFFER_TIMEOUT = 1500L` ms of silence (`…/communicator/CobsCoDec.java:6`). GB requests MTU 515 (`GarminSupport.java:148`); `useAutoConnect()` returns false (`:139-141`). CONFIRMED-SOURCE. |
| Reliability | CONFIRMED-SOURCE for identifiers and framing; nothing tested. |

---

## C. Open unknowns (need hardware captures)

1. Which SPP framing version each Classic model uses; what the watch sends in its session config.
2. Whether Smart Band 10, 11 and 11 Pro use the same name pattern, transport, framing and handshake
   as Smart Band 9. These models are **not in GB v0.83.0**; WearBridge's entries for them are guesses.
3. The alarm-edit subtype (GB code uses 2, the proto comment says 3 → 5), and the replies to edit and delete.
4. The real watch-nonce length, the failure reply to (1,27), and the meaning of `AuthDeviceInfo` 0 and 224.
5. Whether a watch retransmits unacknowledged v2 packets, and what it does with the phone's ACK timing.
6. Whether the `…-00807f9b34fb` BLE base in UUID sets 2 and 3 is what devices really advertise.
7. Device behaviour when two requests with the same (type, subtype) are in flight.

The full list is in [XIAOMI_PROTOCOL.md §8](docs/research/XIAOMI_PROTOCOL.md).
