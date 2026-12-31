package dev.mediacenter.jf.playback

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.mediacenter.jf.data.MediaRepository
import dev.mediacenter.jf.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A show's or film's theme, played quietly while its page is open: once through, fading in and
 * out. It has a small player of its own, kept only while a theme plays, and gives way to
 * anything the viewer plays.
 */
class ThemeMusic(
    context: Context,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val busy: () -> Boolean,
    private val repository: () -> MediaRepository?,
) {
    private val context = context.applicationContext
    private var player: ExoPlayer? = null
    private var titleId: String? = null
    private var job: Job? = null

    /** Whether the title's theme has begun (it may have finished since). */
    private var begun = false

    /** A title's page has opened. Moving between a show's own pages leaves its theme playing. */
    fun enter(id: String) {
        if (settings.themeSongs.value <= 0f || busy()) return
        if (titleId == id && begun) {
            // Back on the same title before its theme had faded out: bring it back up, or leave it finished.
            job?.cancel()
            job = scope.launch { player?.let { fade(it, settings.themeSongs.value, 500) } }
            return
        }
        stop()
        titleId = id
        job = scope.launch {
            // Not for someone only passing through.
            delay(900)
            val repo = repository() ?: return@launch
            val song = runCatching { repo.themeSongs(id) }.getOrDefault(emptyList()).randomOrNull() ?: return@launch
            val stream = runCatching { repo.resolveStream(song) }.getOrNull() ?: return@launch
            if (busy()) return@launch
            val p = ExoPlayer.Builder(context)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .build()
            player = p
            begun = true
            p.volume = 0f
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED && player === p) release()
                }
            })
            p.setMediaItem(MediaItem.Builder().setUri(stream.url.toUri()).apply { if (stream.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build())
            p.prepare()
            p.play()
            fade(p, settings.themeSongs.value, 1_500)
        }
    }

    /** The page has closed: fades out, unless another page of the same title opens straight away. */
    fun leave(id: String) {
        if (titleId != id) return
        job?.cancel()
        job = scope.launch {
            delay(350)
            player?.let { fade(it, 0f, 700) }
            release()
            titleId = null
            begun = false
        }
    }

    /** Silence at once: something else is starting, or the app is leaving the screen. */
    fun stop() {
        job?.cancel()
        release()
        titleId = null
        begun = false
    }

    private fun release() {
        player?.release()
        player = null
    }

    private suspend fun fade(p: ExoPlayer, to: Float, ms: Long) {
        val from = p.volume
        val steps = (ms / 50).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            if (player !== p) return
            p.volume = from + (to - from) * i / steps
            delay(50)
        }
    }
}
