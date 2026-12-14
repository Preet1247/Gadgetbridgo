package dev.wearbridge.device.zeppos

import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.MusicAction
import dev.wearbridge.core.model.MusicState
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException
import dev.wearbridge.core.protocol.bytes.hexToBytes
import dev.wearbridge.core.protocol.bytes.toHex
import dev.wearbridge.device.zeppos.services.ZeppOsMusic
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Expected bytes assembled by hand from HuamiSupport.encodeMusicState and ZeppOsMusicService. */
class ZeppOsMusicTest {
    private fun hex(s: String) = s.replace(" ", "").hexToBytes()
    private fun ascii(s: String) = s.toByteArray(Charsets.UTF_8).toHex()

    private val song = MusicState(
        playing = true, title = "Song", artist = "Band", album = "LP",
        positionMs = 61_500, durationMs = 200_000, volumePercent = 40,
    )

    @Test
    fun fullState() {
        // flags 01|02|04|08|10 = 1f; playing, 00, position 61 s; artist, album, track; duration 200 s.
        val expected = "03 1f 01 00 3d00" + ascii("Band") + "00" + ascii("LP") + "00" + ascii("Song") + "00" + "c800"
        assertEquals(hex(expected).toHex(), ZeppOsMusic.state(song).toHex())
    }

    @Test
    fun emptyFieldsAndUnknownValuesAreLeftOut() {
        val paused = MusicState(playing = false, title = "Song", artist = "", album = null, positionMs = null, durationMs = null, volumePercent = null)
        assertEquals(hex("03 09 00 00 0000" + ascii("Song") + "00").toHex(), ZeppOsMusic.state(paused).toHex())
        val nothing = MusicState(playing = false, title = null, artist = null, album = null, positionMs = null, durationMs = 0, volumePercent = null)
        assertEquals("0301" + "00000000", ZeppOsMusic.state(nothing).toHex())
    }

    @Test
    fun longValuesAreCappedAndTextIsCleaned() {
        val long = song.copy(title = "t".repeat(100), artist = "B\u0000and", album = null, positionMs = 100_000_000, durationMs = 100_000_000)
        val hexOut = ZeppOsMusic.state(long).toHex()
        assertEquals(hex("03 1b 01 00 ffff" + ascii("Band") + "00" + ascii("t".repeat(80)) + "00" + "ffff").toHex(), hexOut)
    }

    @Test
    fun volume() {
        assertEquals("034028", ZeppOsMusic.volume(40).toHex())
        assertEquals("034064", ZeppOsMusic.volume(150).toHex())
        assertEquals("034000", ZeppOsMusic.volume(-3).toHex())
    }

    @Test
    fun fromTheWatch() {
        assertEquals(ZeppOsMusic.Event.FromWatch(DeviceEvent.MusicStateRequested), ZeppOsMusic.parse(hex("04 01")))
        assertEquals(ZeppOsMusic.Event.MusicScreenClosed, ZeppOsMusic.parse(hex("04 02")))
        val buttons = mapOf(
            "00" to MusicAction.PLAY, "01" to MusicAction.PAUSE, "03" to MusicAction.NEXT,
            "04" to MusicAction.PREVIOUS, "05" to MusicAction.VOLUME_UP, "06" to MusicAction.VOLUME_DOWN,
        )
        for ((b, action) in buttons) {
            assertEquals(ZeppOsMusic.Event.FromWatch(DeviceEvent.MusicControl(action)), ZeppOsMusic.parse(hex("05 $b")))
        }
        assertEquals(ZeppOsMusic.Event.Other(0x05), ZeppOsMusic.parse(hex("05 02")))
        assertEquals(ZeppOsMusic.Event.Other(0x07), ZeppOsMusic.parse(hex("07")))
        assertFailsWith<ProtocolFormatException> { ZeppOsMusic.parse(hex("05")) }
        val rnd = Random(20261214)
        repeat(10_000) {
            try {
                ZeppOsMusic.parse(rnd.nextBytes(rnd.nextInt(0, 6)))
            } catch (_: ProtocolFormatException) {
                // expected for malformed input
            }
        }
    }
}
