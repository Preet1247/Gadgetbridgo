package dev.wearbridge.device.zeppos.services

import dev.wearbridge.core.model.DeviceEvent
import dev.wearbridge.core.model.MusicAction
import dev.wearbridge.core.model.MusicState
import dev.wearbridge.core.protocol.bytes.ByteWriter
import dev.wearbridge.core.protocol.bytes.ProtocolFormatException

/**
 * Music endpoint `0x001b`. CONFIRMED-SOURCE, Gadgetbridge v0.83.0:
 * `J/service/devices/huami/zeppos/services/ZeppOsMusicService.java` (constants :33-45, from the
 * watch :56-104, sending :114-136); the state layout is Huami's
 * `J/service/devices/huami/HuamiSupport.java:1469-1555` with flags `J/devices/huami/HuamiService.java:213-219`.
 *
 * Phone `03 | flags | fields`, fields in this order, each present only when its flag is set:
 * * `01` state: playing u8 (1 playing, 0 otherwise), `00`, position u16 in seconds;
 * * `02` artist\0, `04` album\0, `08` track\0 (UTF-8, GB truncates each to 80 characters and leaves
 *   out empty ones);
 * * `10` duration u16 in seconds;
 * * `40` volume u8 in percent (GB sends it alone, in its own message).
 * Flag `20` "nothing playing" exists but GB does not send it ("TODO: Encode not playing state").
 *
 * Watch `04 01` music screen opened (GB answers with the state about 100 ms later: "If we send it
 * right as the app notifies us that it opened, it won't be recognized", `HuamiSupport.java:1417-1428`);
 * `04 02` closed; `05 | button`.
 *
 * Differences from GB: an unknown position is sent as 0 (GB sends 0xFFFF, its "unknown" value cast
 * to 16 bits); an unknown duration is left out (GB sends 0xFFFF with the duration flag); positions and
 * durations beyond the 16-bit range are capped instead of wrapping; NUL is removed from strings
 * and truncation never splits a surrogate pair.
 */
object ZeppOsMusic {
    const val MAX_TEXT_CHARS = 80

    private const val CMD_MEDIA_INFO = 0x03
    private const val CMD_APP_STATE = 0x04
    private const val CMD_BUTTON = 0x05
    private const val APP_OPEN = 0x01
    private const val APP_CLOSE = 0x02

    private const val FLAG_STATE = 0x01
    private const val FLAG_ARTIST = 0x02
    private const val FLAG_ALBUM = 0x04
    private const val FLAG_TRACK = 0x08
    private const val FLAG_DURATION = 0x10
    private const val FLAG_VOLUME = 0x40

    sealed interface Event {
        data class FromWatch(val event: DeviceEvent) : Event
        data object MusicScreenClosed : Event
        data class Other(val command: Int) : Event
    }

    /** The playing state and track, without the volume (as GB's `sendMusicState`). */
    fun state(music: MusicState): ByteArray {
        val artist = text(music.artist)
        val album = text(music.album)
        val track = text(music.title)
        val durationSec = music.durationMs?.takeIf { it > 0 }?.let { seconds(it) }

        var flags = FLAG_STATE
        if (artist.isNotEmpty()) flags = flags or FLAG_ARTIST
        if (album.isNotEmpty()) flags = flags or FLAG_ALBUM
        if (track.isNotEmpty()) flags = flags or FLAG_TRACK
        if (durationSec != null) flags = flags or FLAG_DURATION

        val w = ByteWriter(64).u8(CMD_MEDIA_INFO).u8(flags)
        w.u8(if (music.playing) 1 else 0).u8(0).u16le(music.positionMs?.let { seconds(it) } ?: 0)
        for (s in listOf(artist, album, track)) {
            if (s.isNotEmpty()) w.bytes(s.toByteArray(Charsets.UTF_8)).u8(0)
        }
        durationSec?.let { w.u16le(it) }
        return w.toByteArray()
    }

    /** `03 40 | volume`, as GB's `sendVolume`. */
    fun volume(percent: Int): ByteArray =
        byteArrayOf(CMD_MEDIA_INFO.toByte(), FLAG_VOLUME.toByte(), percent.coerceIn(0, 100).toByte())

    fun parse(payload: ByteArray): Event {
        if (payload.isEmpty()) throw ProtocolFormatException("empty music message")
        val cmd = payload[0].toInt() and 0xFF
        if (cmd != CMD_APP_STATE && cmd != CMD_BUTTON) return Event.Other(cmd)
        if (payload.size < 2) throw ProtocolFormatException("music message without an argument")
        val arg = payload[1].toInt() and 0xFF
        return when (cmd) {
            CMD_APP_STATE -> when (arg) {
                APP_OPEN -> Event.FromWatch(DeviceEvent.MusicStateRequested)
                APP_CLOSE -> Event.MusicScreenClosed
                else -> Event.Other(cmd)
            }
            else -> when (arg) {
                0x00 -> button(MusicAction.PLAY)
                0x01 -> button(MusicAction.PAUSE)
                0x03 -> button(MusicAction.NEXT)
                0x04 -> button(MusicAction.PREVIOUS)
                0x05 -> button(MusicAction.VOLUME_UP)
                0x06 -> button(MusicAction.VOLUME_DOWN)
                else -> Event.Other(cmd)
            }
        }
    }

    private fun button(action: MusicAction) = Event.FromWatch(DeviceEvent.MusicControl(action))

    private fun seconds(ms: Long): Int = (ms / 1000).coerceIn(0, 0xFFFF).toInt()

    private fun text(s: String?): String =
        ZeppOsNotifications.truncate(s.orEmpty().replace("\u0000", ""), MAX_TEXT_CHARS)
}
