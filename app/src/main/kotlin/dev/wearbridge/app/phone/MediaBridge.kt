package dev.wearbridge.app.phone

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import dev.wearbridge.core.model.MusicAction
import dev.wearbridge.core.model.MusicState

/**
 * Bridges the phone's media sessions and the wearable's music controls. Reading other apps' media
 * sessions is only possible while notification access is granted (no extra permission needed).
 */
class MediaBridge(private val context: Context, private val listenerComponent: ComponentName) {
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var observed: MediaController? = null
    private var onChange: (() -> Unit)? = null

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { onChange?.invoke() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { onChange?.invoke() }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        attach(controllers?.firstOrNull())
        onChange?.invoke()
    }

    private fun activeController(): MediaController? = try {
        sessions?.getActiveSessions(listenerComponent)?.firstOrNull()
    } catch (_: SecurityException) {
        null // notification access not granted
    }

    fun currentState(): MusicState? {
        val c = activeController() ?: return null
        val state = c.playbackState
        val meta = c.metadata
        return MusicState(
            playing = state?.state == PlaybackState.STATE_PLAYING,
            title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE),
            artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            positionMs = state?.position?.takeIf { it >= 0 },
            durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 },
            volumePercent = phoneVolumePercent(),
        )
    }

    /** Media volume in percent, rounded as Gadgetbridge does (MediaManager.getPhoneVolume). */
    private fun phoneVolumePercent(): Int? {
        val a = audio ?: return null
        val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return null
        return Math.round(100f * a.getStreamVolume(AudioManager.STREAM_MUSIC) / max)
    }

    /**
     * The wearable asked for [requestedPercent]. As in Gadgetbridge (XiaomiMusicService), the phone
     * steps its media volume once, up if the request is above the current volume, else down.
     */
    fun requestVolume(requestedPercent: Int) {
        val current = phoneVolumePercent() ?: return
        val direction = if (requestedPercent > current) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
    }

    /** Executes a wearable music button. Returns false if no media app is active. */
    fun perform(action: MusicAction): Boolean {
        when (action) {
            MusicAction.VOLUME_UP -> {
                audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                return true
            }
            MusicAction.VOLUME_DOWN -> {
                audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                return true
            }
            else -> Unit
        }
        val c = activeController() ?: return false
        val controls = c.transportControls
        when (action) {
            MusicAction.PLAY -> controls.play()
            MusicAction.PAUSE -> controls.pause()
            MusicAction.PLAY_PAUSE ->
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) controls.pause() else controls.play()
            MusicAction.NEXT -> controls.skipToNext()
            MusicAction.PREVIOUS -> controls.skipToPrevious()
            MusicAction.VOLUME_UP, MusicAction.VOLUME_DOWN -> Unit // handled above
        }
        return true
    }

    /** Starts reporting playback changes (requires notification access). */
    fun observe(callback: () -> Unit) {
        onChange = callback
        try {
            sessions?.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, mainHandler)
            attach(activeController())
        } catch (_: SecurityException) {
            onChange = null
        }
    }

    fun stopObserving() {
        runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsListener) }
        attach(null)
        onChange = null
    }

    private fun attach(controller: MediaController?) {
        if (observed?.sessionToken == controller?.sessionToken) return
        observed?.unregisterCallback(controllerCallback)
        observed = controller
        controller?.registerCallback(controllerCallback, mainHandler)
    }
}
