package dev.wearbridge.device.xiaomi

import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.Crc
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.proto.ProtoMessage
import dev.wearbridge.core.protocol.proto.ProtoWriter
import dev.wearbridge.device.xiaomi.activity.ActivityChunk
import dev.wearbridge.device.xiaomi.activity.ActivityFileAssembler
import dev.wearbridge.device.xiaomi.activity.ActivityFileContainer
import dev.wearbridge.device.xiaomi.activity.ParsedActivityFile
import dev.wearbridge.device.xiaomi.activity.XiaomiActivityFileId
import dev.wearbridge.device.xiaomi.activity.XiaomiActivityParsers
import dev.wearbridge.device.xiaomi.proto.CommandType
import dev.wearbridge.device.xiaomi.proto.XiaomiCommand
import dev.wearbridge.device.xiaomi.proto.XiaomiMessages
import dev.wearbridge.device.xiaomi.spp.SppV1
import dev.wearbridge.device.xiaomi.spp.SppV2
import dev.wearbridge.device.xiaomi.spp.StreamDeframer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Property tests with seeded random input (SECURITY_AUDIT §6): every parser that sees bytes from a
 * wearable either returns a result, returns null, or throws [ProtocolFormatException]. Anything else
 * (index errors, IllegalArgumentException, OutOfMemoryError) is a bug, even though the device's
 * crash guards (audit H1) would contain it.
 */
class ParserFuzzTest {
    private val rnd = Random(20261214)

    private fun bytes(max: Int, min: Int = 0) = ByteArray(rnd.nextInt(min, max + 1)).also(rnd::nextBytes)

    /** Runs [block]; only a [ProtocolFormatException] is an acceptable failure. */
    private inline fun <T> clean(what: String, input: ByteArray, block: () -> T): T? = try {
        block()
    } catch (e: ProtocolFormatException) {
        null
    } catch (e: Exception) {
        fail("$what threw ${e.javaClass.simpleName} (${e.message}) for input ${input.joinToString("") { "%02x".format(it) }}")
    }

    /** Splits [data] into random pieces, as a socket read would. */
    private fun pieces(data: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var i = 0
        while (i < data.size) {
            val n = rnd.nextInt(1, minOf(64, data.size - i) + 1)
            out += data.copyOfRange(i, i + n)
            i += n
        }
        return out
    }

    @Test
    fun `deframers never throw on random streams`() {
        val v1 = StreamDeframer(SppV1::parse, SppV1.PREAMBLE[0])
        val v2 = StreamDeframer(SppV2::parse, SppV2.PREAMBLE[0])
        repeat(3_000) {
            val chunk = bytes(96)
            // Bias towards the interesting cases: preambles followed by random headers.
            if (chunk.size >= 3 && it % 3 == 0) SppV1.PREAMBLE.copyInto(chunk)
            if (chunk.size >= 2 && it % 3 == 1) SppV2.PREAMBLE.copyInto(chunk)
            clean("SPP v1 deframer", chunk) { v1.feed(chunk) }
            clean("SPP v2 deframer", chunk) { v2.feed(chunk) }
        }
    }

    @Test
    fun `valid v2 frames with random headers survive random splits and interleaved garbage`() {
        val deframer = StreamDeframer(SppV2::parse, SppV2.PREAMBLE[0])
        val sent = List(300) { SppV2.Packet(rnd.nextInt(0, 16), rnd.nextInt(0, 256), bytes(200)) }
        val stream = java.io.ByteArrayOutputStream()
        for (p in sent) {
            // Garbage without the preamble byte between frames: skipped by resynchronisation.
            stream.write(ByteArray(rnd.nextInt(0, 8)) { (rnd.nextInt(0, 0xA5)).toByte() })
            stream.write(SppV2.encode(p))
        }
        val received = pieces(stream.toByteArray()).flatMap { deframer.feed(it) }
        assertEquals(sent, received)
        assertEquals(0, deframer.corruptPackets)
    }

    @Test
    fun `valid v1 frames with random headers survive random splits and interleaved garbage`() {
        val deframer = StreamDeframer(SppV1::parse, SppV1.PREAMBLE[0])
        val sent = List(300) {
            SppV1.Packet(
                channel = rnd.nextInt(0, 16), flag = rnd.nextBoolean(), needsResponse = rnd.nextBoolean(),
                opCode = rnd.nextInt(0, 256), frameSerial = rnd.nextInt(0, 256), dataType = rnd.nextInt(0, 256), payload = bytes(200),
            )
        }
        val stream = java.io.ByteArrayOutputStream()
        for (p in sent) {
            // Garbage without the preamble's first byte (0xBA) between frames.
            stream.write(ByteArray(rnd.nextInt(0, 8)) { (rnd.nextInt(0, 0xBA)).toByte() })
            stream.write(SppV1.encode(p))
        }
        assertEquals(sent, pieces(stream.toByteArray()).flatMap { deframer.feed(it) })
    }

    @Test
    fun `a v2 frame with a wrong checksum is dropped and the next one is kept`() {
        val deframer = StreamDeframer(SppV2::parse, SppV2.PREAMBLE[0])
        repeat(200) {
            val bad = SppV2.encode(SppV2.Packet(SppV2.TYPE_DATA, it and 0xFF, bytes(50, min = 1)))
            bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0x01).toByte()
            val good = SppV2.Packet(SppV2.TYPE_DATA, it and 0xFF, bytes(50))
            assertEquals(listOf(good), pieces(bad + SppV2.encode(good)).flatMap { p -> deframer.feed(p) })
        }
        assertEquals(200, deframer.corruptPackets)
    }

    @Test
    fun `v2 payload decoders never throw`() {
        repeat(3_000) {
            val b = bytes(64)
            clean("SessionConfig.decode", b) { SppV2.SessionConfig.decode(b) }
            clean("DataPayload.decode", b) { SppV2.DataPayload.decode(b) }
        }
    }

    @Test
    fun `protobuf and command decoding fail only with ProtocolFormatException`() {
        repeat(5_000) {
            val b = bytes(80)
            clean("ProtoMessage.parse", b) { ProtoMessage.parse(b) }
            clean("XiaomiCommand.decode", b) { XiaomiCommand.decode(b) }
        }
    }

    @Test
    fun `message parsers fail only with ProtocolFormatException on random sections`() {
        val sections = listOf(
            CommandType.AUTH to XiaomiCommand.AUTH,
            CommandType.SYSTEM to XiaomiCommand.SYSTEM,
            CommandType.NOTIFICATION to XiaomiCommand.NOTIFICATION,
            CommandType.HEALTH to XiaomiCommand.HEALTH,
            CommandType.SCHEDULE to XiaomiCommand.SCHEDULE,
            CommandType.MUSIC to XiaomiCommand.MUSIC,
        )
        repeat(4_000) {
            val (type, field) = sections[it % sections.size]
            // Random section content, sometimes built from valid-looking protobuf fields.
            val body = if (it % 2 == 0) bytes(48) else randomProto(depth = 2)
            val cmd = XiaomiCommand(type, rnd.nextInt(0, 64), XiaomiCommand.Body(field, body))
            clean("parseBattery", body) { XiaomiMessages.System.parseBattery(cmd) }
            clean("parseDeviceInfo", body) { XiaomiMessages.System.parseDeviceInfo(cmd) }
            clean("parseFindPhone", body) { XiaomiMessages.System.parseFindPhone(cmd) }
            clean("parseWatchNonce", body) { XiaomiMessages.Auth.parseWatchNonce(cmd) }
            clean("parseDismissedIds", body) { XiaomiMessages.Notification.parseDismissedIds(cmd) }
            clean("parseAlarms", body) { XiaomiMessages.Schedule.parseAlarms(cmd) }
            clean("parseAckId", body) { XiaomiMessages.Schedule.parseAckId(cmd) }
            clean("parseButton", body) { XiaomiMessages.Music.parseButton(cmd) }
            clean("parseRealtime", body) { XiaomiMessages.Health.parseRealtime(cmd) }
        }
    }

    @Test
    fun `activity chunks, assembler and container check never throw`() {
        val assembler = ActivityFileAssembler()
        repeat(5_000) {
            val b = bytes(80)
            val chunk = clean("ActivityChunk.parse", b) { ActivityChunk.parse(b) } ?: return@repeat
            clean("ActivityFileAssembler.add", b) { assembler.add(chunk) }
            clean("ActivityFileContainer.check", b) { ActivityFileContainer.check(b) }
            assertTrue(assembler.bufferedBytes <= ActivityFileAssembler.MAX_FILE_BYTES)
        }
    }

    @Test
    fun `activity parsers fail only with ProtocolFormatException on CRC-valid random files`() {
        val ids = listOf(
            XiaomiActivityFileId.SUBTYPE_ACTIVITY_DAILY to (1..4),
            XiaomiActivityFileId.SUBTYPE_ACTIVITY_SLEEP_STAGES to (2..2),
        )
        var imported = 0
        repeat(4_000) {
            val (subtype, versions) = ids[it % ids.size]
            val id = XiaomiActivityFileId(
                timestampEpochSec = rnd.nextLong(1_600_000_000L, 1_900_000_000L), timezone = rnd.nextInt(-48, 57),
                version = if (it % 5 == 0) rnd.nextInt(0, 256) else rnd.nextInt(versions.first, versions.last + 1),
                type = XiaomiActivityFileId.TYPE_ACTIVITY, subtype = subtype, detailType = XiaomiActivityFileId.DETAIL_DETAILS,
            )
            val file = containerFor(id, bytes(400))
            when (val r = clean("XiaomiActivityParsers.parse", file) { XiaomiActivityParsers.parse(id, file) }) {
                is ParsedActivityFile.Imported -> {
                    imported++
                    // Whatever a corrupt file says, imported values stay within the documented bounds.
                    r.data.samples.forEach { s ->
                        s.heartRateBpm?.let { hr -> assertTrue(hr in XiaomiActivityParsers.VALID_HEART_RATE) }
                        s.steps?.let { st -> assertTrue(st >= 0) }
                    }
                    r.data.sleep.forEach { n ->
                        assertTrue(n.endEpochSec >= n.startEpochSec)
                        assertTrue(n.endEpochSec - n.startEpochSec <= 3 * 24 * 3600L, "night of ${n.endEpochSec - n.startEpochSec} s")
                    }
                }
                else -> Unit
            }
        }
        assertTrue(imported > 0, "some random files should parse, or the test exercises nothing")
    }

    /**
     * Sleep-details files are mostly a scan for packet magics, which random bytes almost never
     * contain, so these files are built from plausible pieces (header, blocks, packets) with random
     * values, random lengths and random garbage in between.
     */
    @Test
    fun `sleep details files with random structure fail only with ProtocolFormatException and stay bounded`() {
        var nights = 0
        var staged = 0
        repeat(4_000) {
            val version = if (it % 7 == 0) rnd.nextInt(0, 256) else rnd.nextInt(0, 5)
            val id = XiaomiActivityFileId(
                timestampEpochSec = rnd.nextLong(1_600_000_000L, 1_900_000_000L), timezone = 4, version = version,
                type = XiaomiActivityFileId.TYPE_ACTIVITY, subtype = XiaomiActivityFileId.SUBTYPE_ACTIVITY_SLEEP,
                detailType = rnd.nextInt(0, 3),
            )
            val bed = if (it % 11 == 0) rnd.nextLong(0, 0x1_0000_0000L) else rnd.nextLong(1_600_000_000L, 1_900_000_000L)
            val wake = if (it % 13 == 0) rnd.nextLong(0, 0x1_0000_0000L) else (bed + rnd.nextLong(-3600, 30 * 3600)).coerceIn(0, 0xFFFF_FFFFL)
            val w = ByteWriter().u8(rnd.nextInt(256)).u8(rnd.nextInt(256)).u32le(bed).u32le(wake)
            if (version >= 4) w.u8(rnd.nextInt(256))
            repeat(rnd.nextInt(0, 3)) { w.u16le(rnd.nextInt(0x10000)).u16le(rnd.nextInt(0, 40)).bytes(bytes(30)) } // block-like bytes
            repeat(rnd.nextInt(0, 6)) {
                w.bytes(bytes(6))
                val type = listOf(1, 2, 3, 9, 16, 17, 17, 17, rnd.nextInt(256)).random(rnd)
                val time = when (rnd.nextInt(4)) {
                    0 -> rnd.nextLong()
                    else -> bed + rnd.nextLong(-20 * 3600, 30 * 3600)
                }
                val data = if (type == 17) ByteArray(rnd.nextInt(0, 40) * 2).also(rnd::nextBytes) else bytes(20)
                val declared = if (rnd.nextInt(5) == 0) rnd.nextInt(0x10000) else data.size
                w.u8(0xFB).u8(0xFA).u8(0xFC).u8(0xFF).u8(17)
                    .u32le(time and 0xFFFF_FFFFL).u32le(time ushr 32)
                    .u8(rnd.nextInt(256)).u8(type).u16be(declared).bytes(data)
            }
            val file = containerFor(id, w.toByteArray())
            when (val r = clean("XiaomiActivityParsers.parse (sleep details)", file) { XiaomiActivityParsers.parse(id, file) }) {
                is ParsedActivityFile.Imported -> r.data.sleep.forEach { n ->
                    nights++
                    if (n.stages.isNotEmpty()) staged++
                    assertTrue(n.endEpochSec >= n.startEpochSec)
                    assertTrue(n.endEpochSec - n.startEpochSec <= 3 * 24 * 3600L, "night of ${n.endEpochSec - n.startEpochSec} s")
                    n.stages.forEach { s -> assertTrue(s.startEpochSec >= n.startEpochSec && s.endEpochSec <= n.endEpochSec) }
                    n.stages.zipWithNext().forEach { (a, b) -> assertTrue(a.endEpochSec <= b.startEpochSec, "overlapping spans") }
                }
                else -> Unit
            }
        }
        assertTrue(nights > 100 && staged > 100, "the generator must reach the stage code: $nights nights, $staged with stages")
    }

    @Test
    fun `file id lists never throw`() {
        repeat(3_000) {
            val b = bytes(50)
            clean("XiaomiActivityFileId.decodeList", b) { XiaomiActivityFileId.decodeList(b) }
        }
    }

    // ---------------------------------------------------------------------------------------------

    /** `id | 0x00 | body | CRC-32`, so the container check passes and the parsers are reached. */
    private fun containerFor(id: XiaomiActivityFileId, body: ByteArray): ByteArray {
        val withoutCrc = ByteWriter().bytes(id.encode()).u8(0).bytes(body).toByteArray()
        return ByteWriter().bytes(withoutCrc).u32le(Crc.crc32(withoutCrc)).toByteArray()
    }

    /** A random but well-formed protobuf message, nested up to [depth] levels. */
    private fun randomProto(depth: Int): ByteArray {
        val w = ProtoWriter()
        repeat(rnd.nextInt(0, 6)) {
            val field = rnd.nextInt(1, 12)
            when (rnd.nextInt(0, 4)) {
                0 -> w.int(field, rnd.nextLong(-5, 100_000))
                1 -> w.bytes(field, bytes(20))
                2 -> if (depth > 0) w.bytes(field, randomProto(depth - 1)) else w.int(field, rnd.nextInt(0, 300))
                else -> w.string(field, "x".repeat(rnd.nextInt(0, 10)))
            }
        }
        return w.toByteArray()
    }
}
