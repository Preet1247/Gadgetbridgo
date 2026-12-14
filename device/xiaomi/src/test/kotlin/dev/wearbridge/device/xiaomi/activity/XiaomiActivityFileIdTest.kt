package dev.wearbridge.device.xiaomi.activity

import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Vectors from Gadgetbridge's XiaomiActivityFileIdTest
 * (app/src/test/java/nodomain/freeyourgadget/gadgetbridge/service/devices/xiaomi/activity/XiaomiActivityFileIdTest.java).
 */
class XiaomiActivityFileIdTest {
    @Test
    fun `decodes the GB vector`() {
        // GB testDecode: 21F328650403A0 -> 2023-10-13T07:34:57Z, tz 4, v3, SPORTS, FREESTYLE (0x08), DETAILS.
        val id = XiaomiActivityFileId.decode("21F328650403A0".hexToBytes())
        assertEquals(1697182497L, id.timestampEpochSec)
        assertEquals(4, id.timezone)
        assertEquals(3, id.version)
        assertEquals(XiaomiActivityFileId.TYPE_SPORTS, id.type)
        assertEquals(0x08, id.subtype)
        assertEquals(XiaomiActivityFileId.DETAIL_DETAILS, id.detailType)
        assertEquals("21f328650403a0", id.encode().toHex())
    }

    @Test
    fun `encodes the GB vector`() {
        // GB testEncode builds (type 3, subtype 1, detail 8, version 0) and expects 21F3286504008C. Those
        // values overflow their bit fields (type << 7 | 1 << 2 | 8 = 0x18C, truncated to 0x8C); WearBridge
        // rejects out-of-range fields, so the same byte comes from the in-range equivalent:
        // type 1, subtype 3, detail 0.
        val id = XiaomiActivityFileId(1697182497L, 4, version = 0, type = 1, subtype = 3, detailType = 0)
        assertEquals("21f3286504008c", id.encode().toHex())
        assertEquals(id, XiaomiActivityFileId.decode("21F3286504008C".hexToBytes()))
    }

    @Test
    fun `decodes and re-encodes a list as GB does`() {
        // GB testDecodeEncode.
        val bytes = "21F328650403A021F3286504008C".hexToBytes()
        val ids = XiaomiActivityFileId.decodeList(bytes)!!
        assertEquals(2, ids.size)
        assertEquals(bytes.toHex(), ids.joinToString("") { it.encode().toHex() })
    }

    @Test
    fun `all-zero id is invalid`() {
        // GB testZero, and XiaomiHealthService.java:852-855 skipping such ids.
        assertFalse(XiaomiActivityFileId.decode(ByteArray(7)).isValid)
        assertTrue(XiaomiActivityFileId.decode("00000000000100".hexToBytes()).isValid) // version 1
    }

    @Test
    fun `a list that is not a multiple of 7 bytes is rejected`() {
        assertNull(XiaomiActivityFileId.decodeList(ByteArray(8)))
        assertEquals(emptyList(), XiaomiActivityFileId.decodeList(ByteArray(0)))
    }

    @Test
    fun `negative time zones and every flag bit round-trip`() {
        val bytes = "00000000F8FFFF".hexToBytes()
        val id = XiaomiActivityFileId.decode(bytes)
        assertEquals(-8, id.timezone)
        assertEquals(255, id.version)
        assertEquals(1, id.type)
        assertEquals(0x1F, id.subtype)
        assertEquals(3, id.detailType)
        assertEquals(bytes.toHex(), id.encode().toHex())
    }

    @Test
    fun `fetch order is GB's priority order`() {
        fun id(ts: Long, subtype: Int, detail: Int, version: Int = 1, type: Int = 1) =
            XiaomiActivityFileId(ts, 4, version, type, subtype, detail)
        val gps = id(100, 8, XiaomiActivityFileId.DETAIL_GPS_TRACK)
        val details = id(100, 8, XiaomiActivityFileId.DETAIL_DETAILS)
        val summary = id(100, 8, XiaomiActivityFileId.DETAIL_SUMMARY)
        val unknown = id(100, 8, 3)
        val earlier = id(50, 0x16, XiaomiActivityFileId.DETAIL_GPS_TRACK)
        val activity = id(100, 0x1F, XiaomiActivityFileId.DETAIL_GPS_TRACK, type = 0)
        assertEquals(listOf(earlier, activity, summary, details, gps, unknown), listOf(gps, unknown, details, activity, summary, earlier).sorted())
    }

    @Test
    fun `log description carries no timestamp`() {
        val id = XiaomiActivityFileId.decode("21F328650403A0".hexToBytes())
        assertEquals("type=1 subtype=0x08 detail=0 v3", id.describe())
        assertFalse(id.toString().contains("1697182497"))
    }
}
