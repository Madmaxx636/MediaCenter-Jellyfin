package dev.mediacenter.jf.playback

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.Renderer
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.MediaRepository
import android.os.SystemClock
import dev.mediacenter.jf.data.MediaSegment
import dev.mediacenter.jf.data.PlaybackReport
import dev.mediacenter.jf.data.Settings
import dev.mediacenter.jf.data.Stream
import dev.mediacenter.jf.data.StreamMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class Repeat { Off, All, One }

data class NowPlaying(
    val queue: List<BaseItem>,
    val index: Int,
    val stream: Stream? = null,
    val shuffle: Boolean = false,
    val repeat: Repeat = Repeat.Off,
) {
    val item get() = queue[index]
    val isVideo get() = item.isVideo
    val isLive get() = item.isChannel
    val hasNext get() = index < queue.lastIndex
}

/** The "up next" card: the next episode, and how many seconds until it starts; [early] while this episode is still playing out. */
data class UpNext(val item: BaseItem, val secondsLeft: Int, val early: Boolean = false)

/** A selectable audio or subtitle track, as shown in the player's track menu. */
data class TrackOption(val label: String, val group: Tracks.Group?, val trackIndex: Int, val selected: Boolean)

/**
 * Whoever playback belongs to while watching together: what the viewer asks for goes to the group,
 * and what the group decides comes back to the player.
 */
interface GroupControl {
    fun play()
    fun pause()
    fun seek(ms: Long)
    fun next()
    fun previous()
    fun skipTo(index: Int)
    fun remove(index: Int)
    fun move(from: Int, to: Int)
    fun setShuffle(on: Boolean)
    fun setRepeat(repeat: Repeat)
    fun setQueue(items: List<BaseItem>, index: Int, startTicks: Long)
    fun enqueue(items: List<BaseItem>, next: Boolean)

    /** Playback has stopped here. */
    fun stopped()

    /** Something's being loaded here, and will hold still until the group plays. */
    fun loading()

    /** The player's state changed (Player.STATE_…). */
    fun playerState(state: Int)
}

/**
 * Owns the single ExoPlayer instance and the play queue, resolves Jellyfin streams
 * (falling back to a server transcode if direct play fails) and reports progress.
 * It outlives screens so playback continues in the "now playing" inset.
 */
class PlaybackManager(
    context: Context,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val repository: () -> MediaRepository?,
) {
    /** Compose state, so screens showing the video pick up a rebuilt player straight away. */
    private var activePlayer by androidx.compose.runtime.mutableStateOf<ExoPlayer?>(null)
    private var rebuildPending = false

    /**
     * "Compatible sound" for the current item: every format decoded here and mixed down to
     * 16-bit stereo, the one output every TV takes. Used when a TV fails with the sound as it
     * is (some can't take multichannel or high-resolution output), before asking the server.
     */
    private var compatibleAudio = false

    /**
     * "Plain sound": high-resolution (32-bit float) output off, with the channels and passthrough
     * as they are. The first thing tried when an item fails while its sound goes out in float,
     * which some TVs' audio drivers mishandle with multichannel sound.
     */
    private var plainAudio = false

    /** Soundtracks (e.g. "flac/6") this TV has failed to play as-is, and the sound they start in from then on. */
    private val soundFallbacks = mutableMapOf<String, Attempt>()

    /**
     * Outputs that took high-resolution sound and then stood still, by where the sound goes and its channels
     * ("HDMI/6"). Kept on the TV: they start in plain sound from then on, rather than freezing each time to find out.
     */
    private val stalls by lazy { context.applicationContext.getSharedPreferences("sound", Context.MODE_PRIVATE) }

    private fun stallKey(stream: Stream) = "stalls_${AutoTune.device.outputName}/${stream.audioKey?.substringAfterLast('/') ?: 0}"

    /** High-resolution sound was switched off or on in settings: it gets a fresh chance. */
    fun retryHighResolution() {
        stalls.edit().clear().apply()
        soundFallbacks.clear()
    }

    /** Where playback stood when it was last seen to move, and when that was, while high-resolution sound plays. */
    private var movedTo = -1L
    private var movedAt = 0L

    /** Whether the current item has been started again after standing still. */
    private var stallRetried = false

    /**
     * High-resolution sound that some TVs' audio drivers accept and then never play: nothing moves, picture
     * included. The player itself only gives up after ten seconds; this moves on to plain sound sooner.
     */
    private fun checkSoundStalled() {
        val np = _nowPlaying.value ?: return
        val now = SystemClock.elapsedRealtime()
        val position = player.currentPosition
        if (outputEncoding != C.ENCODING_PCM_FLOAT || plainAudio || !player.isPlaying || position != movedTo) {
            movedTo = position
            movedAt = now
            return
        }
        if (now - movedAt < 3_500) return
        movedAt = now
        dev.mediacenter.jf.AppLog.w("Player", "High-resolution sound isn't playing (stood still at $position ms)")
        rememberStall(np)
        recover(np, ErrorSide.Unknown)
    }

    private fun rememberStall(np: NowPlaying) {
        np.stream?.let { stalls.edit().putBoolean(stallKey(it), true).apply() }
    }

    private fun stoodStill(error: PlaybackException) = generateSequence<Throwable>(error) { it.cause }
        .any { it is androidx.media3.common.util.StuckPlayerException && it.stuckType == androidx.media3.common.util.StuckPlayerException.STUCK_PLAYING_NO_PROGRESS }

    /** The output encoding of the current item's sound, once it's started (for choosing a fallback). */
    private var outputEncoding = C.ENCODING_INVALID

    /** The audio settings the current player was built with; a change rebuilds it before the next item. */
    private var builtFor = ""
    /** What the player is built around (sound output, decoders, subtitles); a change means building it afresh. */
    private fun playerSetup() = "${settings.softwareAudio.value}/${dev.mediacenter.jf.data.JellyfinRepository.passthroughAllowed(settings)}/" +
        "${settings.hiResAudio.value}/${dev.mediacenter.jf.data.JellyfinRepository.stereoOutput(settings)}/$compatibleAudio/$plainAudio/" +
        "${settings.videoDecoding.value == "ffmpeg"}/${settings.styledSubtitles.value}"

    /** Created on first use rather than at app start, which keeps launch quick. */
    val player: ExoPlayer
        get() {
            activePlayer?.let { p ->
                // Audio decoding and passthrough are fixed when the player is built; if they've changed
                // and nothing is playing, start afresh with the new ones.
                if (builtFor == playerSetup() || p.mediaItemCount > 0) return p
                activePlayer = null
                p.release()
            }
            return synchronized(this) {
                activePlayer ?: createPlayer(appContext).also { activePlayer = it; builtFor = playerSetup() }
            }
        }

    /** Builds the player afresh if its setup no longer matches (called as an item loads). */
    private fun ensurePlayerSetup() {
        val p = activePlayer ?: return
        if (builtFor == playerSetup()) return
        activePlayer = null
        p.release()
    }

    private val hasPlayer get() = activePlayer != null

    /** Frees the player (and its decoders) when nothing is playing; it's built again on next use. */
    fun releaseIfIdle() {
        val p = activePlayer ?: return
        if (_nowPlaying.value != null) return
        activePlayer = null
        p.release()
    }

    /**
     * The audio decoding settings changed: the player is built afresh with them, now if
     * nothing is playing, otherwise as soon as playback stops.
     */
    fun rebuildPlayer() {
        val p = activePlayer ?: return
        if (_nowPlaying.value != null) {
            rebuildPending = true
            return
        }
        activePlayer = null
        p.release()
    }

    /** The app has left the screen: nothing starts playing until it's back, even if it was being opened at the time. */
    var away = false
        set(value) {
            field = value
            if (value && hasPlayer) player.pause()
        }

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying = _nowPlaying.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    /** A marked segment (intro, credits...) the viewer can skip right now, if skipping is set to "show button". */
    private val _segment = MutableStateFlow<MediaSegment?>(null)
    val segment = _segment.asStateFlow()

    private val _upNext = MutableStateFlow<UpNext?>(null)
    val upNext = _upNext.asStateFlow()

    private val _trickplay = MutableStateFlow<TrickplayFrames?>(null)
    val trickplay = _trickplay.asStateFlow()

    /** libass's handler for the player as built (null with styled subtitles off); the player screen hosts its layer. */
    private val _assHandler = MutableStateFlow<io.github.peerless2012.ass.media.AssHandler?>(null)
    val assHandler = _assHandler.asStateFlow()

    /** The chapters of the video playing (empty for none); skip next and previous go chapter by chapter. */
    private val _chapters = MutableStateFlow<List<dev.mediacenter.jf.data.Chapter>>(emptyList())
    val chapters = _chapters.asStateFlow()

    /** The frame rate the TV should switch to while this video plays, or null to leave the TV as it is. */
    private val _frameRate = MutableStateFlow<Float?>(null)
    val frameRate = _frameRate.asStateFlow()

    /**
     * Sync: the sound later (positive) or earlier than the picture, kept for every video (it's usually the TV
     * or receiver that's out); and the subtitles later or earlier, for this video only. Milliseconds.
     */
    private val _audioDelay = MutableStateFlow(settings.audioDelayMs)
    val audioDelay = _audioDelay.asStateFlow()
    private val _subtitleDelay = MutableStateFlow(0L)
    val subtitleDelay = _subtitleDelay.asStateFlow()

    fun setAudioDelay(ms: Long) {
        _audioDelay.value = ms.coerceIn(-2_000L, 2_000L)
        settings.audioDelayMs = _audioDelay.value
    }

    fun setSubtitleDelay(ms: Long) {
        _subtitleDelay.value = ms.coerceIn(-10_000L, 10_000L)
    }

    private val _speed = MutableStateFlow(1f)
    val speed = _speed.asStateFlow()

    /** The group being watched with, if any (see SyncPlay). */
    var group: GroupControl? = null

    /** What the group has moved on to; it's loaded and held until the group plays. */
    fun playFromGroup(queue: List<BaseItem>, index: Int, startTicks: Long, shuffle: Boolean, repeat: Repeat) {
        reportStopped()
        endStillWatching()
        upNextJob?.cancel()
        _upNext.value = null
        _error.value = null
        _nowPlaying.value = NowPlaying(queue, index, shuffle = shuffle, repeat = repeat)
        load(index, startTicks)
    }

    /** The group's queue has changed around what's playing. */
    fun groupQueue(queue: List<BaseItem>, index: Int, shuffle: Boolean, repeat: Repeat) {
        if (index !in queue.indices) return
        _nowPlaying.update { it?.copy(queue = queue, index = index, shuffle = shuffle, repeat = repeat) }
    }

    fun setSpeed(speed: Float) {
        // Together, everyone goes at the same pace.
        if (group != null && speed != 1f) return
        _speed.value = speed
        if (_nowPlaying.value?.item?.type == "AudioBook") settings.bookSpeed = speed
        player.setPlaybackSpeed(speed)
    }

    // --- Volume: mute, the volume set from a remote control app, and even volume between songs ---

    private val _muted = MutableStateFlow(false)
    val muted = _muted.asStateFlow()

    /** 0..1, as set from another device (the TV's own remote changes the TV's volume, not this). */
    private val _volume = MutableStateFlow(1f)
    val volume = _volume.asStateFlow()

    /** Decibels to add to this song so it's about as loud as the rest; 0 for everything else. */
    private var songGain = 0f
    private var booster: android.media.audiofx.LoudnessEnhancer? = null

    fun setMuted(on: Boolean) { _muted.value = on; applyVolume(); reportProgress() }

    fun setVolume(level: Float) { _volume.value = level.coerceIn(0f, 1f); _muted.value = false; applyVolume(); reportProgress() }

    /** A loud song is turned down in the player; a quiet one is turned up by Android's loudness effect, which guards against clipping. */
    private fun applyVolume() {
        if (!hasPlayer) return
        val down = if (songGain < 0f) Math.pow(10.0, songGain / 20.0).toFloat() else 1f
        player.volume = if (_muted.value) 0f else _volume.value * down
        booster?.let { runCatching { it.release() } }
        booster = null
        val session = player.audioSessionId
        if (songGain > 0.5f && outputEncoding.isPcm() && session != C.AUDIO_SESSION_ID_UNSET) {
            booster = runCatching {
                android.media.audiofx.LoudnessEnhancer(session).apply { setTargetGain((songGain.coerceAtMost(12f) * 100).toInt()); enabled = true }
            }.getOrNull()
        }
    }

    private val nightMode = NightMode()

    /** How loud the bass, middle and treble of what's playing are, for the music visualizer. */
    val audioLevels = AudioLevels()

    /** Turns night mode on or off for what's playing (and remembers it). */
    fun setNightMode(on: Boolean) {
        settings.nightMode.set(on)
        applyNightMode()
    }

    private fun applyNightMode() {
        if (!hasPlayer) return
        nightMode.apply(settings.nightMode.value && outputEncoding.isPcm(), player.audioSessionId, player.audioFormat?.channelCount ?: 2)
    }

    private fun Int.isPcm() = this == C.ENCODING_INVALID || this == C.ENCODING_PCM_16BIT || this == C.ENCODING_PCM_FLOAT ||
        this == C.ENCODING_PCM_24BIT || this == C.ENCODING_PCM_32BIT

    /** "Are you still watching?" is up: the episode that plays if someone is. */
    private val _stillWatching = MutableStateFlow<BaseItem?>(null)
    val stillWatching = _stillWatching.asStateFlow()

    /** How many episodes have started by themselves since a button was last pressed. */
    private var unattended = 0
    private var stillWatchingJob: Job? = null

    private var segments: List<MediaSegment> = emptyList()
    private val autoSkipped = mutableSetOf<String>()
    private var monitorJob: Job? = null
    private var upNextJob: Job? = null
    private var sleepDeadline = 0L

    /** Subtitles to draw right now; the player screen renders these over the video. */
    private val _cues = MutableStateFlow<List<Cue>>(emptyList())
    val cues = _cues.asStateFlow()

    /** How far the current item has fallen back after failing (see [recover]). */
    private var attempt = Attempt.AsIs

    private enum class Attempt { AsIs, PlainSound, CompatibleSound, ServerSound, ServerAll }

    /** The current item's way of playing, and whether a network error has already been retried. */
    private var lastMode = StreamMode.Direct
    private var networkRetried = false

    /**
     * Live TV: how many times in a row the channel has been tuned in again after the stream dropped,
     * and since when it's been buffering (0 when it isn't). A live stream that drops is tuned in
     * again, quietly and as often as it takes; it never falls back to conversions meant for files.
     */
    private var liveRetunes = 0
    private var liveBufferingSince = 0L
    private var livePlayingSince = 0L
    private var loadJob: Job? = null
    private var progressJob: Job? = null

    private fun createPlayer(context: Context): ExoPlayer {
        // The TV's own decoders first; the bundled FFmpeg then covers DTS, TrueHD, Dolby Digital and
        // the like when the TV has no decoder for them (and nothing takes them as passthrough).
        val compatible = compatibleAudio
        val plain = plainAudio
        val useFfmpegVideo = settings.videoDecoding.value == "ffmpeg"
        val stereo = dev.mediacenter.jf.data.JellyfinRepository.stereoOutput(settings)
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? {
                // Last in each chain: the music visualizer's levels, measured from what's about to play.
                val levels = androidx.media3.exoplayer.audio.TeeAudioProcessor(audioLevels)
                // Stereo (chosen, or automatic with no surround connected) and compatible sound: everything is
                // decoded here and mixed down to two channels by the app itself, rather than handing 5.1 or 7.1
                // to Android to mix, which some TVs can't do. The mix is 16-bit: high-resolution output skips
                // the app's audio processing, and two TV speakers gain nothing audible from 24-bit.
                if (compatible || stereo) {
                    @Suppress("DEPRECATION")
                    return DefaultAudioSink.Builder(context)
                        .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                        .setEnableFloatOutput(false)
                        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                        .setAudioProcessors(arrayOf(StereoDownmix.create(), levels))
                        .build()
                }
                if (dev.mediacenter.jf.data.JellyfinRepository.passthroughAllowed(settings)) {
                    // As the player's own, plus the levels (sound passed through to a receiver isn't measured).
                    return DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                        .setAudioProcessors(arrayOf(levels))
                        .build()
                }
                // Passthrough off: claim a plain stereo PCM output, so every format is decoded here.
                @Suppress("DEPRECATION")
                return DefaultAudioSink.Builder(context)
                    .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(levels))
                    .build()
            }

            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                audioSink: AudioSink, eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                val built = ArrayList<Renderer>()
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, built)
                built.mapTo(out) {
                    if (it is androidx.media3.exoplayer.audio.MediaCodecAudioRenderer) {
                        RoomyAudioRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink)
                    } else it
                }
            }

            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
            ) {
                val built = ArrayList<Renderer>()
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, built)
                // The app's own FFmpeg video decoder: first when chosen in settings, otherwise the last resort
                // for what no decoder on the TV plays (AV1 on older boxes, MPEG-2 and the like).
                val ffmpeg = runCatching {
                    io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, 50)
                }.getOrNull()
                if (ffmpeg != null) if (useFfmpegVideo) built.add(0, ffmpeg) else built.add(ffmpeg)
                // Audio sync: the picture runs ahead by the delay, so the sound lands later against it.
                built.forEach { out += SyncOffset(it) { _audioDelay.value } }
            }

            override fun buildTextRenderers(
                context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper,
                extensionRendererMode: Int, out: ArrayList<Renderer>,
            ) {
                val built = ArrayList<Renderer>()
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, built)
                // Subtitle sync: a later subtitle is shown for an earlier position.
                built.forEach { out += SyncOffset(it) { -_subtitleDelay.value } }
            }
        }
            .setExtensionRendererMode(
                if (settings.softwareAudio.value) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
            )
            .setEnableDecoderFallback(true)
            // 24-bit and high-sample-rate sound kept at full resolution (as 32-bit float) to the output.
            .setEnableAudioFloatOutput(settings.hiResAudio.value && !compatible && !stereo && !plain)
            // Which video decoder to try first follows the "video decoding" setting, read each time a
            // decoder is chosen; if one fails to start, the next in line is tried.
            .setMediaCodecSelector { mime, secure, tunneling ->
                val all = MediaCodecUtil.getDecoderInfos(mime, secure, tunneling)
                if (!mime.startsWith("video/")) return@setMediaCodecSelector all
                when (settings.videoDecoding.value) {
                    "hardware" -> all.filter { it.hardwareAccelerated }.ifEmpty { all }
                    "software" -> all.sortedBy { !it.softwareOnly }
                    else -> all.sortedBy { !it.hardwareAccelerated }
                }
            }
        // Buffer ahead within what this TV's memory allows (see Hardware.videoBufferBytes).
        val loadControl = DefaultLoadControl.Builder()
            .setTargetBufferBytes(dev.mediacenter.jf.Hardware.videoBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        // A server converting a film can take a while to produce the first seconds (more so on a small
        // server or with several people watching), so allow up to 30 s rather than the player's usual 8.
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
        val data = androidx.media3.datasource.DefaultDataSource.Factory(context, http)
        val builder = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        // ASS/SSA subtitles through libass, with their fonts, colours, positions and animations, drawn over the
        // picture on their own layer (see assHandler); everything else goes through the app's subtitle overlay.
        val ass = if (settings.styledSubtitles.value) {
            io.github.peerless2012.ass.media.AssHandler(
                io.github.peerless2012.ass.media.type.AssRenderType.OVERLAY_OPEN_GL,
                // Drawn at up to 1080p and scaled to the screen, so a 4K TV's processor isn't asked for 4K subtitles.
                io.github.peerless2012.ass.media.AssHandlerConfig(maxRenderPixels = 1920 * 1080),
            )
        } else null
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().let { base ->
            if (ass == null) base else base.withAssMkvSupport(io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory(ass), ass)
        }
        val sources = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(data, AviFirst(extractors)).apply {
            if (ass != null) setSubtitleParserFactory(io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory(ass))
        }
        // The ASS layer follows the same subtitle sync as the rest.
        val factory = if (ass == null) renderers else androidx.media3.exoplayer.RenderersFactory { handler, video, audio, text, metadata ->
            renderers.createRenderers(handler, video, audio, text, metadata) +
                SyncOffset(io.github.peerless2012.ass.media.render.AssRenderer(ass)) { -_subtitleDelay.value }
        }
        val p = builder.setRenderersFactory(factory).setMediaSourceFactory(sources).build()
        ass?.init(p)
        _assHandler.value = ass
        // What actually reaches the TV or receiver, for the log: format, rate and channels.
        p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioTrackInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                config: AudioSink.AudioTrackConfig,
            ) {
                outputEncoding = config.encoding
                applyNightMode()
                applyVolume()
                dev.mediacenter.jf.AppLog.i(
                    "Player",
                    "Audio output: ${encodingName(config.encoding)}, ${config.sampleRate} Hz, " +
                        channelName(Integer.bitCount(config.channelConfig)) + (if (compatible) " (compatible sound)" else if (plain) " (plain sound)" else ""),
                )
            }

            override fun onAudioSessionIdChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioSessionId: Int) {
                applyNightMode()
            }

            override fun onVideoInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                // The server didn't say (a conversion, a recording): the frame rate the video itself declares.
                val np = _nowPlaying.value ?: return
                if (_frameRate.value == null && format.frameRate > 0f && np.isVideo && !np.isLive && settings.matchFrameRate.value) {
                    _frameRate.value = format.frameRate
                }
            }

            override fun onAudioSinkError(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioSinkError: Exception) {
                dev.mediacenter.jf.AppLog.w("Player", "Audio output problem: ${audioSinkError.message}")
            }

            // Media3 carries on after these, so without a line here the log would only show what went wrong later.
            override fun onAudioCodecError(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioCodecError: Exception) {
                dev.mediacenter.jf.AppLog.w("Player", "Audio decoder problem: $audioCodecError")
            }
        })
        p.addListener(object : Player.Listener {
            @android.annotation.SuppressLint("PrivateApi") // Debug builds only, below.
            override fun onPlaybackStateChanged(state: Int) {
                // Test builds only: "adb shell setprop debug.mc.failaudio N" pretends the sound fails for the first
                // N ways of playing an item, to exercise the fallbacks on a TV where it wouldn't fail.
                if (dev.mediacenter.jf.BuildConfig.DEBUG && state == Player.STATE_READY &&
                    attempt.ordinal < (runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.mc.failaudio") as String }.getOrNull()?.toIntOrNull() ?: 0)
                ) {
                    dev.mediacenter.jf.AppLog.w("Player", "Test: pretending the sound failed")
                    _nowPlaying.value?.let { recover(it, ErrorSide.Sound) }
                    return
                }
                if (state == Player.STATE_BUFFERING) dev.mediacenter.jf.AppLog.i("Player", "Buffering at ${player.currentPosition} ms")
                liveBufferingSince = if (state == Player.STATE_BUFFERING) SystemClock.elapsedRealtime() else 0L
                group?.playerState(state)
                if (state == Player.STATE_ENDED) onEnded()
            }

            override fun onTracksChanged(tracks: Tracks) {
                val formats = tracks.groups.filter { it.isSelected }.map { g ->
                    val f = g.getTrackFormat((0 until g.length).firstOrNull { g.isTrackSelected(it) } ?: 0)
                    listOfNotNull(f.sampleMimeType, f.codecs, if (f.width > 0) "${f.width}x${f.height}" else null,
                        if (f.channelCount > 0) "${f.channelCount}ch" else null, f.language).joinToString(" ")
                }
                if (formats.isNotEmpty()) dev.mediacenter.jf.AppLog.i("Player", "Selected tracks: ${formats.joinToString(" | ")}")
                readBookChapters(tracks)
                if (pictureMissing(tracks)) return
                val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                if (text.isNotEmpty()) dev.mediacenter.jf.AppLog.i(
                    "Player",
                    "Subtitle tracks: " + text.joinToString(" | ") { g -> g.getTrackFormat(0).let { f -> listOfNotNull(f.sampleMimeType, f.language, f.label).joinToString(" ") } },
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                val current = _nowPlaying.value ?: return
                if (loadJob?.isActive == true) return // What played before; something else is already being opened.
                dev.mediacenter.jf.AppLog.e(
                    "Player",
                    "Playback error ${error.errorCodeName} on \"${current.item.name}\" (${current.item.id}), " +
                        "${if (current.stream?.isTranscode == true) "transcode" else "direct"} at ${player.currentPosition} ms",
                    error,
                )
                logFailedAddress(error)
                if (current.isLive && recoverLive(current, error)) return
                // Network trouble isn't the file's fault: try the same way again once before anything else.
                if (error.errorCode in 2000..2999 && !networkRetried) {
                    networkRetried = true
                    dev.mediacenter.jf.AppLog.w("Player", "Network problem; trying again")
                    load(current.index, player.currentPosition * BaseItem.TicksPerMs, lastMode, fallback = true)
                    return
                }
                if (stoodStill(error)) {
                    if (outputEncoding == C.ENCODING_PCM_FLOAT && !plainAudio) rememberStall(current)
                    else if (!stallRetried) {
                        // Not down to high-resolution sound: often the TV was still settling (a change of refresh rate).
                        stallRetried = true
                        dev.mediacenter.jf.AppLog.w("Player", "Playback stood still; starting it again")
                        load(current.index, player.currentPosition * BaseItem.TicksPerMs, lastMode, fallback = true)
                        return
                    }
                }
                // Unexpected errors don't say where they came from: log where, for the box's logcat.
                if (error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK || error.errorCode == PlaybackException.ERROR_CODE_UNSPECIFIED) {
                    val cause = generateSequence(error.cause) { it.cause }.lastOrNull()
                    if (cause != null) dev.mediacenter.jf.AppLog.e(
                        "Player",
                        "Error cause: $cause @ " + cause.stackTrace.take(6).joinToString(" < ") { "${it.className}.${it.methodName}:${it.lineNumber}" },
                    )
                }
                if (!recover(current, errorSide(error))) _error.value = error.localizedMessage ?: "This item can't be played."
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val stream = _nowPlaying.value?.stream
                if (isPlaying && stream != null && stream === stopReported && loadJob?.isActive != true) {
                    // Played on after it had ended (wound back from the credits): to the server, it's started again.
                    stopReported = null
                    report { repo, r -> repo.reportStart(r) }
                    startProgressLoop()
                } else reportProgress()
                livePlayingSince = if (isPlaying) SystemClock.elapsedRealtime() else 0L
            }

            override fun onCues(cueGroup: CueGroup) {
                _cues.value = cueGroup.cues
            }
        })
        return p
    }

    /** Plays [queue] from [index]: where that item was left off ([resume]), from [startTicks] when given, else its beginning. */
    fun play(queue: List<BaseItem>, index: Int = 0, resume: Boolean = true, startTicks: Long? = null) {
        if (queue.isEmpty()) return
        // Live TV can't be watched together: it plays here, and the group carries on without this TV.
        if (group != null && !queue[index].isChannel) {
            // The part of a long queue around what's to play; a group's list goes to everyone in it.
            val from = (index - 50).coerceAtLeast(0)
            group?.setQueue(queue.drop(from).take(300), index - from, startTicks ?: if (resume) queue[index].resumeTicks else 0L)
            return
        }
        group?.stopped()
        reportStopped()
        endStillWatching()
        upNextJob?.cancel()
        _upNext.value = null
        unattended = 0
        _error.value = null
        _nowPlaying.value = NowPlaying(queue, index)
        if (queue[index].isChannel) onChannelChanged?.invoke(queue[index])
        load(index, startTicks ?: if (resume) queue[index].resumeTicks else 0L)
    }

    /**
     * A video the player found no picture in, or one nothing here can show: the server converts it instead.
     * Without this it would carry on as sound over a black screen, with no error.
     */
    private fun pictureMissing(tracks: Tracks): Boolean {
        val np = _nowPlaying.value ?: return false
        if (tracks.groups.isEmpty() || loadJob?.isActive == true || !np.isVideo || np.isLive || np.stream?.videoLabel == null) return false
        if (tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true)) return false
        val found = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.map { it.getTrackFormat(0).sampleMimeType }
        dev.mediacenter.jf.AppLog.w("Player", if (found.isEmpty()) "No picture found in the file" else "Nothing here can show the picture ($found)")
        return recover(np, ErrorSide.Picture, from = maxOf(startedAt, player.currentPosition))
    }

    /** Whether a video has "finished" long before its length: a file read wrongly or cut off, not one watched to the end. */
    private fun endedEarly(np: NowPlaying): Boolean {
        val length = (np.item.runTimeTicks ?: 0L) / BaseItem.TicksPerMs
        val position = player.currentPosition
        // One that has played for a while is simply shorter than the server thinks.
        return np.isVideo && !np.isLive && repository()?.isDemo == false && length > 60_000 && position < length / 2 &&
            position - startedAt < 60_000
    }

    /** An audiobook in MP3 often has its chapters inside the file, which the server doesn't list: read as it opens. */
    private fun readBookChapters(tracks: Tracks) {
        if (_nowPlaying.value?.item?.type != "AudioBook" || _chapters.value.isNotEmpty()) return
        val found = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g ->
            val metadata = g.getTrackFormat(0).metadata ?: return@flatMap emptyList()
            (0 until metadata.length()).mapNotNull { metadata.get(it) as? androidx.media3.extractor.metadata.id3.ChapterFrame }
        }.map { frame ->
            val title = (0 until frame.subFrameCount).firstNotNullOfOrNull { i ->
                (frame.getSubFrame(i) as? androidx.media3.extractor.metadata.id3.TextInformationFrame)?.values?.firstOrNull()
            }
            dev.mediacenter.jf.data.Chapter(frame.startTimeMs * BaseItem.TicksPerMs, title)
        }.sortedBy { it.startMs }
        if (found.size > 1) _chapters.value = found
    }

    fun skipTo(index: Int) {
        val np = _nowPlaying.value ?: return
        if (index !in np.queue.indices) return
        group?.takeIf { !np.isLive }?.let { return it.skipTo(index) }
        upNextJob?.cancel()
        _upNext.value = null
        endStillWatching()
        reportStopped()
        load(index, 0L)
    }

    /** The next chapter when the video has them (as Media Center's skip did on a DVD), else the next in the queue. */
    fun next() {
        val np = _nowPlaying.value ?: return
        if (np.isLive) return channel(1)
        val position = player.currentPosition
        if (standing(np) == np.index) _chapters.value.firstOrNull { it.startMs > position + 1_000 }?.let { return seek(it.startMs) }
        skipTo(standing(np) + 1)
    }

    // --- Queue (Media Center's "Now Playing + Queue") ------------------------------

    /** Adds to the end of the queue, or starts playing if nothing is. */
    fun enqueue(items: List<BaseItem>) {
        if (items.isEmpty()) return
        val np = _nowPlaying.value
        if (np != null && !np.isLive) group?.let { return it.enqueue(items, next = false) }
        if (np == null) play(items, 0, resume = false) else _nowPlaying.update { it?.copy(queue = it.queue + items) }
    }

    /** Queues [items] straight after what's playing, or starts playing them if nothing is. */
    fun playNext(items: List<BaseItem>) {
        if (items.isEmpty()) return
        val np = _nowPlaying.value
        if (np != null && !np.isLive) group?.let { return it.enqueue(items, next = true) }
        if (np == null) play(items, 0, resume = false)
        else _nowPlaying.update { it?.copy(queue = it.queue.take(it.index + 1) + items + it.queue.drop(it.index + 1)) }
    }

    fun removeFromQueue(index: Int) {
        val np = _nowPlaying.value ?: return
        if (index !in np.queue.indices) return
        group?.takeIf { !np.isLive }?.let { return it.remove(index) }
        if (index == np.index) {
            if (np.queue.size == 1) return stop()
            val rest = np.queue.toMutableList().apply { removeAt(index) }
            // While it's still the one playing: afterwards the server would be told the next one had stopped.
            reportStopped()
            _nowPlaying.update { it?.copy(queue = rest, index = index.coerceAtMost(rest.lastIndex), stream = null) }
            load(index.coerceAtMost(rest.lastIndex), 0L)
        } else {
            _nowPlaying.update { it?.copy(queue = it.queue.toMutableList().apply { removeAt(index) }, index = if (index < it.index) it.index - 1 else it.index) }
        }
    }

    /** Moves a queued song up (-1) or down (+1). */
    fun moveInQueue(index: Int, delta: Int) {
        val np = _nowPlaying.value ?: return
        val to = index + delta
        if (index !in np.queue.indices || to !in np.queue.indices) return
        group?.takeIf { !np.isLive }?.let { return it.move(index, to) }
        val q = np.queue.toMutableList().apply { add(to, removeAt(index)) }
        val current = when (np.index) { index -> to; to -> index; else -> np.index }
        _nowPlaying.update { it?.copy(queue = q, index = current) }
    }

    /** Shuffles everything after the current song (or restores nothing: shuffle is one-way, like Media Center's). */
    fun toggleShuffle() {
        val np = _nowPlaying.value ?: return
        val on = !np.shuffle
        group?.takeIf { !np.isLive }?.let { return it.setShuffle(on) }
        val q = if (on) np.queue.take(np.index + 1) + np.queue.drop(np.index + 1).shuffled() else np.queue
        _nowPlaying.update { it?.copy(queue = q, shuffle = on) }
    }

    fun cycleRepeat() { _nowPlaying.value?.let { setRepeat(Repeat.entries[(it.repeat.ordinal + 1) % Repeat.entries.size]) } }

    fun setRepeat(repeat: Repeat) {
        group?.let { return it.setRepeat(repeat) }
        _nowPlaying.update { it?.copy(repeat = repeat) }
    }

    /** Changes channel while watching live TV, wrapping around the channel list. */
    fun channel(delta: Int) {
        val np = _nowPlaying.value ?: return
        if (!np.isLive || np.queue.size < 2) return
        val target = ((standing(np) + delta) % np.queue.size + np.queue.size) % np.queue.size
        tuneTo(target)
    }

    /** Tunes in to the channel at [index] in the list. */
    fun tuneTo(index: Int) {
        val np = _nowPlaying.value ?: return
        if (!np.isLive || index !in np.queue.indices) return
        skipTo(index)
        onChannelChanged?.invoke(np.queue[index])
    }

    /** Lets the app remember the last channel watched. */
    var onChannelChanged: ((BaseItem) -> Unit)? = null

    fun previous() {
        val np = _nowPlaying.value ?: return
        if (np.isLive) return channel(-1)
        // Still opening the one skipped to: straight back to the one before it.
        if (standing(np) != np.index) return skipTo((standing(np) - 1).coerceAtLeast(0))
        // By chapter: back to this chapter's start, or, near its start, to the one before.
        val chapters = _chapters.value
        if (chapters.isNotEmpty()) {
            val position = player.currentPosition
            val current = chapters.lastOrNull { it.startMs <= position }
            val target = if (current != null && position - current.startMs > 5_000) current else chapters.lastOrNull { it.startMs < (current?.startMs ?: 0) }
            if (target != null) return seek(target.startMs)
        }
        if (player.currentPosition > 5_000 || np.index == 0) seek(0) else skipTo(np.index - 1)
    }

    /** Plays on, from a pause or from "are you still watching?". */
    fun resume() {
        if (_nowPlaying.value == null) return
        if (_stillWatching.value != null) return keepWatching()
        togetherWith?.let { return it.play() }
        player.play()
    }

    fun pause() {
        if (_nowPlaying.value == null) return
        togetherWith?.let { return it.pause() }
        player.pause()
    }

    /** Goes to [ms]: here, or for the whole group. */
    fun seek(ms: Long) {
        val to = ms.coerceAtLeast(0)
        togetherWith?.let { return it.seek(if (player.duration > 0) to.coerceAtMost(player.duration) else to) }
        player.seekTo(to)
    }

    /** The group, where what's playing is the group's (live TV never is). */
    private val togetherWith get() = group?.takeIf { _nowPlaying.value?.isLive == false }

    fun togglePlayPause() {
        if (_nowPlaying.value == null) return
        if (_stillWatching.value != null) return keepWatching()
        if (togetherWith != null) { if (player.playWhenReady) pause() else resume(); return }
        // Buffering counts as playing, so a press then pauses rather than doing nothing.
        val going = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE
        if (going) player.pause() else player.play()
    }

    fun replay() = seek(player.currentPosition - settings.replaySeconds.value * 1000L)
    fun skip() = seek(player.currentPosition + settings.skipSeconds.value * 1000L)

    private var replaySubtitlesJob: Job? = null

    /**
     * "Subtitles on replay": with subtitles off, turns them on for a replayed stretch (in the
     * subtitle or audio language, else the first there is) until playback gets back to [until],
     * then puts them back as they were, unless they've been changed meanwhile.
     */
    fun subtitlesForReplay(until: Long) {
        val groups = player.currentTracks.groups
        if (groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }) return
        val options = tracks(C.TRACK_TYPE_TEXT).filter { it.group != null }
        if (options.isEmpty()) return
        val audioLanguage = groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it).language } }
        val wanted = listOf(settings.subtitleLanguage.value, settings.audioLanguage.value, audioLanguage).filter { !it.isNullOrEmpty() }
        val choice = options.firstOrNull { o ->
            val lang = o.group!!.getTrackFormat(o.trackIndex).language ?: return@firstOrNull false
            wanted.any { w -> lang.startsWith(w!!.take(2), ignoreCase = true) }
        } ?: options.first()
        val before = player.trackSelectionParameters
        selectTrack(C.TRACK_TYPE_TEXT, choice, remember = false)
        val ours = player.trackSelectionParameters
        val itemId = _nowPlaying.value?.item?.id
        replaySubtitlesJob?.cancel()
        replaySubtitlesJob = scope.launch {
            while (_nowPlaying.value?.item?.id == itemId && player.currentPosition < until) delay(300)
            if (_nowPlaying.value?.item?.id == itemId && player.trackSelectionParameters == ours) player.trackSelectionParameters = before
        }
    }

    fun stop() {
        group?.stopped()
        reportStopped()
        loadJob?.cancel()
        monitorJob?.cancel()
        upNextJob?.cancel()
        _upNext.value = null
        endStillWatching()
        songGain = 0f
        booster?.let { runCatching { it.release() } }
        booster = null
        _segment.value = null
        _trickplay.value?.release()
        _trickplay.value = null
        _chapters.value = emptyList()
        _frameRate.value = null
        nightMode.release()
        segments = emptyList()
        if (hasPlayer) {
            player.stop()
            player.clearMediaItems()
        }
        _cues.value = emptyList()
        _nowPlaying.value = null
        if (rebuildPending) {
            rebuildPending = false
            rebuildPlayer()
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun tracks(type: Int): List<TrackOption> {
        val options = mutableListOf<TrackOption>()
        if (type == C.TRACK_TYPE_TEXT) {
            val anySelected = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
            options += TrackOption("off", null, -1, !anySelected)
        }
        player.currentTracks.groups.filter { it.type == type }.forEach { group ->
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val f = group.getTrackFormat(i)
                val label = listOfNotNull(f.label, f.language?.let { java.util.Locale.forLanguageTag(it).displayLanguage.ifEmpty { it } })
                    .distinct().joinToString(" · ").ifEmpty { "track ${options.size + 1}" } +
                    (if (f.channelCount > 0) " (${channelName(f.channelCount)})" else "")
                options += TrackOption(label, group, i, group.isTrackSelected(i))
            }
        }
        return options
    }

    /** How many subtitles the server lists for what's playing; taken before a download, to see when it's been added. */
    suspend fun subtitleCount(): Int? {
        val id = _nowPlaying.value?.item?.id ?: return null
        return runCatching { repository()?.item(id) }.getOrNull()?.let(::subtitleCount)
    }

    private fun subtitleCount(item: BaseItem) =
        settings.sourceOf(item)?.mediaStreams.orEmpty().ifEmpty { item.mediaStreams }.count { it.type == "Subtitle" }

    /**
     * After a subtitle has been downloaded for what's playing: waits for the server to list it with the video
     * (more than [before]), then plays on from the same moment with it shown. False if it isn't listed in time.
     */
    suspend fun reloadWithNewSubtitle(language: String, before: Int?): Boolean {
        val np = _nowPlaying.value ?: return false
        val repo = repository() ?: return false
        if (before == null) return false
        // The server saves the file and then looks at the video again, which takes a few seconds.
        repeat(20) {
            delay(1_000)
            if (_nowPlaying.value?.item?.id != np.item.id) return false
            val now = runCatching { repo.item(np.item.id) }.getOrNull() ?: return@repeat
            if (subtitleCount(now) > before) {
                _nowPlaying.update { it?.copy(queue = it.queue.toMutableList().also { q -> q[it.index] = now }) }
                pendingTextLanguage = language
                picked.remove(C.TRACK_TYPE_TEXT)
                // Where it is in the queue now, which may have changed while the server looked.
                load(_nowPlaying.value?.index ?: return false, player.currentPosition * BaseItem.TicksPerMs, lastMode, fallback = true)
                return true
            }
        }
        return false
    }

    /** A subtitle language to switch on as the next load starts (after a subtitle download). */
    private var pendingTextLanguage: String? = null

    /** Picks a soundtrack or subtitles (off when [option] has no group); by the viewer, so it's kept for the show. */
    fun selectTrack(type: Int, option: TrackOption, remember: Boolean = true) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (option.group == null) {
            builder.setTrackTypeDisabled(type, true)
        } else {
            builder.setTrackTypeDisabled(type, false)
                .setOverrideForType(TrackSelectionOverride(option.group.mediaTrackGroup, option.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
        if (remember) { picked[type] = option; rememberForShow(type, option) }
    }

    /** Picks a soundtrack or subtitle by the server's number for it (-1: no subtitles), as other apps' remotes ask. */
    fun selectStream(type: Int, index: Int) {
        val np = _nowPlaying.value ?: return
        val options = tracks(type)
        if (index < 0) { if (type == C.TRACK_TYPE_TEXT) options.firstOrNull { it.group == null }?.let { selectTrack(type, it) }; return }
        scope.launch {
            val source = runCatching { repository()?.item(np.item.id) }.getOrNull()?.let { full -> full.mediaSources.firstOrNull { it.id == np.stream?.mediaSourceId } ?: full.mediaSources.firstOrNull() } ?: return@launch
            // The player lists what's in the file in the server's order, then the separate subtitle files.
            val streams = source.mediaStreams.filter { it.type == if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtitle" }.sortedBy { it.isExternal }
            // Counted with the ones this TV can't play, which the menu leaves out.
            val all = player.currentTracks.groups.filter { it.type == type }.flatMap { g -> (0 until g.length).map { g to it } }
            val (group, track) = all.getOrNull(streams.indexOfFirst { it.index == index }) ?: return@launch
            if (group.isTrackSupported(track)) selectTrack(type, TrackOption("", group, track, false))
        }
    }

    /** Keeps an episode's soundtrack or subtitle choice for the rest of its show: the language, "off", or forced only. */
    private fun rememberForShow(type: Int, option: TrackOption) {
        val item = _nowPlaying.value?.item ?: return
        val show = item.seriesId?.takeIf { item.type == "Episode" && settings.rememberTracks.value } ?: return
        val format = option.group?.getTrackFormat(option.trackIndex)
        val choice = when {
            format == null -> "off"
            format.language.isNullOrEmpty() -> return
            type == C.TRACK_TYPE_TEXT && format.selectionFlags and C.SELECTION_FLAG_FORCED != 0 -> "${format.language}:forced"
            else -> format.language!!
        }
        val key = if (type == C.TRACK_TYPE_AUDIO) "audio" else "text"
        val kept = showTracks(show).filterKeys { it != key } + (key to choice)
        settings.setShowTracks(show, kept.entries.joinToString(";") { "${it.key}=${it.value}" })
    }

    private fun showTracks(show: String): Map<String, String> =
        settings.showTracks(show)?.split(';')?.mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap().orEmpty()

    /** Audio/subtitle language and subtitle mode from settings, applied before each item starts. */
    private fun applyTrackPreferences() {
        val b = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setPreferredAudioLanguage(settings.audioLanguage.value.ifEmpty { null })
            .setPreferredTextLanguage(settings.subtitleLanguage.value.ifEmpty { null })
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, settings.subtitleMode.value == "off")
        when (settings.subtitleMode.value) {
            "always" -> b.setSelectUndeterminedTextLanguage(true).setIgnoredTextSelectionFlags(0)
            "forced" -> b.setSelectUndeterminedTextLanguage(false).setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            else -> b.setSelectUndeterminedTextLanguage(false).setIgnoredTextSelectionFlags(0)
        }
        if (settings.subtitleMode.value == "always" && settings.subtitleLanguage.value.isEmpty()) {
            b.setPreferredTextLanguageAndRoleFlagsToCaptioningManagerSettings()
        }
        // A subtitle just downloaded for this video: on, in its language.
        pendingTextLanguage?.let { lang ->
            pendingTextLanguage = null
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(lang).setIgnoredTextSelectionFlags(0)
            player.trackSelectionParameters = b.build()
            return
        }
        // What was picked earlier in this show wins over the general settings.
        val item = _nowPlaying.value?.item
        val show = item?.seriesId?.takeIf { item.type == "Episode" && settings.rememberTracks.value }
        if (show != null) {
            val kept = showTracks(show)
            kept["audio"]?.let { b.setPreferredAudioLanguage(it) }
            when (val text = kept["text"]) {
                null -> {}
                "off" -> b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                else -> {
                    val forced = text.endsWith(":forced")
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setPreferredTextLanguage(text.removeSuffix(":forced"))
                        .setSelectUndeterminedTextLanguage(false)
                        .setIgnoredTextSelectionFlags(if (forced) C.SELECTION_FLAG_DEFAULT else 0)
                }
            }
        }
        player.trackSelectionParameters = b.build()
    }

    private val appContext = context.applicationContext

    private fun channelName(n: Int) = when (n) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$n ch" }

    /** Where a playback error came from: the sound, the picture, or it doesn't say. */
    private enum class ErrorSide { Sound, Picture, Unknown }

    private fun errorSide(error: PlaybackException): ErrorSide {
        if (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED
        ) return ErrorSide.Sound
        val mime = (error as? androidx.media3.exoplayer.ExoPlaybackException)?.rendererFormat?.sampleMimeType
        return when {
            mime?.startsWith("audio/") == true -> ErrorSide.Sound
            mime?.startsWith("video/") == true -> ErrorSide.Picture
            else -> ErrorSide.Unknown
        }
    }

    /**
     * After an item fails, tries the next way of playing it, gentlest first, so as little as
     * possible is converted and the server does as little work as possible:
     *  1. as it is, with high-resolution output off ("plain sound"; when the sound was going out in float),
     *  2. as it is, with the sound decoded here in 16-bit stereo ("compatible sound"; sound errors only),
     *  3. the picture as it is, with the server converting only the sound (unless the picture failed),
     *  4. converted entirely by the server.
     * Errors that don't say where they came from are treated as possibly the sound's, short of
     * giving up surround for them. Returns false when there's nothing left to try.
     */
    private fun recover(current: NowPlaying, side: ErrorSide, from: Long = player.currentPosition): Boolean {
        val stream = current.stream ?: return false
        val position = from * BaseItem.TicksPerMs
        val server = repository()?.isDemo == false
        val local = !stream.isTranscode
        val next = when {
            side != ErrorSide.Picture && attempt < Attempt.PlainSound && local && outputEncoding == C.ENCODING_PCM_FLOAT && !plainAudio -> Attempt.PlainSound
            side == ErrorSide.Sound && attempt < Attempt.CompatibleSound && local && !compatibleAudio &&
                !dev.mediacenter.jf.data.JellyfinRepository.stereoOutput(settings) -> Attempt.CompatibleSound
            side != ErrorSide.Picture && attempt < Attempt.ServerSound && lastMode == StreamMode.Direct && server -> Attempt.ServerSound
            attempt < Attempt.ServerAll && server -> Attempt.ServerAll
            else -> return false
        }
        attempt = next
        when (next) {
            Attempt.PlainSound -> {
                stream.audioKey?.let { soundFallbacks[it] = Attempt.PlainSound }
                dev.mediacenter.jf.AppLog.w("Player", "Failed with high-resolution sound; trying plain sound (the same channels, not in float)")
                plainAudio = true
                load(current.index, position, StreamMode.Direct, fallback = true)
            }
            Attempt.CompatibleSound -> {
                stream.audioKey?.let { soundFallbacks[it] = Attempt.CompatibleSound }
                dev.mediacenter.jf.AppLog.w("Player", "Sound failed as it is; trying compatible sound (decoded here, 16-bit stereo)")
                compatibleAudio = true
                load(current.index, position, StreamMode.Direct, fallback = true)
            }
            Attempt.ServerSound -> {
                dev.mediacenter.jf.AppLog.w("Player", "Still failing; asking the server to convert only the sound (the picture stays as it is)")
                load(current.index, position, StreamMode.ConvertAudio, fallback = true)
            }
            else -> {
                dev.mediacenter.jf.AppLog.w("Player", "Playing as it is failed; asking the server to convert it")
                load(current.index, position, StreamMode.ConvertAll, fallback = true)
            }
        }
        return true
    }

    private fun encodingName(encoding: Int) = when (encoding) {
        C.ENCODING_PCM_16BIT -> "PCM 16-bit"
        C.ENCODING_PCM_24BIT -> "PCM 24-bit"
        C.ENCODING_PCM_32BIT -> "PCM 32-bit"
        C.ENCODING_PCM_FLOAT -> "PCM float (high resolution)"
        C.ENCODING_AC3 -> "Dolby Digital (passthrough)"
        C.ENCODING_E_AC3 -> "Dolby Digital Plus (passthrough)"
        C.ENCODING_E_AC3_JOC -> "Dolby Atmos in Dolby Digital Plus (passthrough)"
        C.ENCODING_DTS -> "DTS (passthrough)"
        C.ENCODING_DTS_HD -> "DTS-HD (passthrough)"
        C.ENCODING_DOLBY_TRUEHD -> "Dolby TrueHD (passthrough)"
        else -> "encoding $encoding"
    }

    /** The place in the queue being opened while [loadJob] runs, and where in it playback was to start (ms). */
    private var loadingIndex = 0
    private var startedAt = 0L

    /** Where skipping counts from: what's being opened, if something is, so quick presses add up. */
    private fun standing(np: NowPlaying) = if (loadJob?.isActive == true && loadingIndex in np.queue.indices) loadingIndex else np.index

    /** The soundtrack and subtitles the viewer has picked in what's playing, kept if it has to be opened again. */
    private val picked = mutableMapOf<Int, TrackOption>()

    /** The soundtrack language to ask for when the server converts (it sends only one): picked, kept for the show, or from settings. */
    private fun wantedAudioLanguage(item: BaseItem): String? =
        picked[C.TRACK_TYPE_AUDIO]?.let { it.group?.getTrackFormat(it.trackIndex)?.language }
            ?: item.seriesId?.takeIf { item.type == "Episode" && settings.rememberTracks.value }?.let { showTracks(it)["audio"] }
            ?: settings.audioLanguage.value.ifEmpty { null }

    /** Puts back what was picked: the very track where it's the same file, else one in its language. */
    private fun applyPicked() {
        if (picked.isEmpty()) return
        val b = player.trackSelectionParameters.buildUpon()
        picked.forEach { (type, option) ->
            val group = option.group
            b.setTrackTypeDisabled(type, group == null)
            if (group == null) return@forEach
            b.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            val language = group.getTrackFormat(option.trackIndex).language ?: return@forEach
            if (type == C.TRACK_TYPE_AUDIO) b.setPreferredAudioLanguage(language) else b.setPreferredTextLanguage(language)
        }
        player.trackSelectionParameters = b.build()
    }

    private fun load(index: Int, startTicks: Long, mode: StreamMode = StreamMode.Direct, fallback: Boolean = false) {
        val np = _nowPlaying.value ?: return
        val item = np.queue[index]
        if (!fallback) {
            // A new item starts afresh: as it is, with the sound set up normally.
            attempt = Attempt.AsIs
            compatibleAudio = false
            plainAudio = false
            networkRetried = false
            stallRetried = false
            liveRetunes = 0
        }
        // A conversion left for another: the server stops the old one now, not when it notices nobody's watching.
        if (fallback && np.stream?.isTranscode == true) reportStopped()
        if (!fallback) picked.clear()
        outputEncoding = C.ENCODING_INVALID
        lastMode = mode
        loadingIndex = index
        startedAt = startTicks / BaseItem.TicksPerMs
        _error.value = null
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val repo = repository() ?: return@launch
                dev.mediacenter.jf.AppLog.i(
                    "Player",
                    "Loading \"${item.name}\" (${item.type}, ${item.id})" + when (mode) {
                        StreamMode.Direct -> ""
                        StreamMode.ConvertAudio -> " with the sound converted"
                        StreamMode.ConvertAll -> " converted"
                    },
                )
                // The song's level, fetched alongside where the list it came from didn't have it.
                val gain = if (item.type == "Audio" && settings.evenVolume.value && !repo.isDemo) {
                    async { item.normalizationGain ?: runCatching { repo.item(item.id) }.getOrNull()?.normalizationGain ?: 0f }
                } else null
                val stream = repo.resolveStream(item, mode, settings.version(item.id), wantedAudioLanguage(item))
                val level = gain?.await() ?: 0f
                // A soundtrack this TV couldn't play as it is before starts straight in the sound that worked.
                val known = stream.audioKey?.let { soundFallbacks[it] }
                if (known != null && !stream.isTranscode && attempt < known) {
                    dev.mediacenter.jf.AppLog.i("Player", "Using ${if (known == Attempt.PlainSound) "plain" else "compatible"} sound for ${stream.audioKey} (failed as it is earlier)")
                    if (known == Attempt.PlainSound) plainAudio = true else compatibleAudio = true
                }
                if (!stream.isTranscode && settings.hiResAudio.value && !plainAudio && !compatibleAudio && stalls.getBoolean(stallKey(stream), false)) {
                    dev.mediacenter.jf.AppLog.i("Player", "Using plain sound: high-resolution sound stood still on this output before")
                    plainAudio = true
                }
                // Paused when it had to be opened again (a dropped connection, another way of playing it): it stays paused.
                val paused = fallback && activePlayer?.playWhenReady == false
                ensurePlayerSetup()
                dev.mediacenter.jf.AppLog.i(
                    "Player",
                    "Stream: ${if (stream.isTranscode) "transcode" else "direct"}${if (stream.isHls) " (HLS)" else ""}, source ${stream.mediaSourceId}" +
                        (if (stream.subtitles.isNotEmpty()) ", ${stream.subtitles.size} separate subtitle track(s)" else "") + ", ${stream.url}",
                )
                val mediaItem = MediaItem.Builder()
                    .setUri(stream.url)
                    .setMediaId(item.id)
                    .apply { if (stream.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                    .setSubtitleConfigurations(
                        stream.subtitles.map { sub ->
                            MediaItem.SubtitleConfiguration.Builder(sub.url.toUri())
                                .setMimeType(sub.mimeType)
                                .setLanguage(sub.language)
                                .setLabel(sub.label)
                                .setSelectionFlags(
                                    (if (sub.isDefault) C.SELECTION_FLAG_DEFAULT else 0) or (if (sub.isForced) C.SELECTION_FLAG_FORCED else 0)
                                )
                                .build()
                        }
                    )
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(item.name)
                            .setArtist(item.albumArtist ?: item.seriesName)
                            .setAlbumTitle(item.album)
                            .build()
                    )
                    .build()
                _nowPlaying.update {
                    // Where it is in the queue now, which may have been changed while it was being opened.
                    val at = if (it?.queue?.getOrNull(index)?.id == item.id) index else it?.queue?.indexOfFirst { q -> q.id == item.id } ?: -1
                    if (at < 0) it?.copy(index = index.coerceAtMost(it.queue.lastIndex), stream = stream) else it?.copy(index = at, stream = stream)
                }
                // The TV switches to the film's frame rate before it starts (not for live TV: every channel change would blank it).
                _frameRate.value = stream.frameRate.takeIf { settings.matchFrameRate.value && item.isVideo && !item.isChannel }
                // Opened again part way through: the speed and subtitle sync set for it stay.
                if (!fallback) _subtitleDelay.value = 0L
                // Everything starts at normal speed but audiobooks, which keep the listener's own.
                val pace = if (fallback) _speed.value else if (item.type == "AudioBook") settings.bookSpeed else 1f
                // Always told to the player: it may have been built afresh, at normal speed, since the last book.
                _speed.value = pace
                player.setPlaybackSpeed(pace)
                songGain = level
                applyVolume()
                applyTrackPreferences()
                applyPicked()
                // Live TV starts at the live edge; anything else where it left off.
                if (item.isChannel) player.setMediaItem(mediaItem) else player.setMediaItem(mediaItem, startTicks / BaseItem.TicksPerMs)
                // Together: ready, but still, until the group plays.
                val together = togetherWith
                if (together != null) { player.pause(); together.loading() }
                player.prepare()
                if (together == null) { if (paused || away) player.pause() else player.play() }
                report { r, rep -> r.reportStart(rep) }
                startProgressLoop()
                prepareExtras(repo, item, stream, again = fallback)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                dev.mediacenter.jf.AppLog.e("Player", "Couldn't start \"${item.name}\"", e)
                // Live TV being tuned in again: the server can need a few tries to get its tuner back.
                val live = _nowPlaying.value
                if (item.isChannel && fallback && liveRetunes > 0 && live?.item?.id == item.id && retuneLive(live, "couldn't tune in: ${e.message}")) return@launch
                // What was playing before mustn't carry on behind the message.
                reportStopped()
                if (hasPlayer) player.stop()
                pendingTextLanguage = null
                _nowPlaying.update { it?.copy(index = index.coerceAtMost(it.queue.lastIndex), stream = null) }
                _error.value = e.message ?: "This item can't be played."
            }
        }
    }

    private fun onEnded() {
        val np = _nowPlaying.value ?: return
        // Something else is already being opened: this is only the last of what played before it.
        if (loadJob?.isActive == true) return
        if (endedEarly(np)) {
            // Not on to the next one: that would run through a whole season in seconds.
            dev.mediacenter.jf.AppLog.w("Player", "\"${np.item.name}\" ended at ${player.currentPosition} ms, long before its end")
            // From where it was meant to start: the place it "ended" at is only the length it was taken to have.
            if (recover(np, ErrorSide.Picture, from = maxOf(startedAt, player.currentPosition))) return
            reportStopped()
            player.stop()
            _error.value = "This item can't be played."
            return
        }
        reportStopped()
        when {
            settings.sleepTimer.value == -1 -> stop()
            np.isLive -> stop()
            // The first player to finish moves everyone on.
            group != null -> if (np.hasNext || np.repeat != Repeat.Off) group?.next() else stop()
            np.repeat == Repeat.One && !np.isVideo -> {
                player.seekTo(0)
                player.play()
                // Another play of it, as far as the server's concerned.
                stopReported = null
                report { r, rep -> r.reportStart(rep) }
                startProgressLoop()
            }
            // The card has been up through the last moments, counting down to now: straight on to the next.
            _upNext.value?.early == true && canUpNext(np) -> advanceByItself()
            canUpNext(np) -> beginUpNext()
            !np.hasNext && np.repeat == Repeat.All && (np.queue.size > 1 || !np.isVideo) -> load(0, 0L)
            np.hasNext && np.item.type != "Episode" -> load(np.index + 1, 0L)
            else -> stop()
        }
    }

    // --- Segments, up next, sleep timer, trickplay -------------------------------

    /** [again]: the same item, opened again part way through; what's been skipped or put away in it stays so. */
    private fun prepareExtras(repo: MediaRepository, item: BaseItem, stream: Stream, again: Boolean) {
        segments = emptyList()
        if (!again) {
            autoSkipped.clear()
            dismissedSegments.clear()
        }
        _segment.value = null
        _trickplay.value?.release()
        _trickplay.value = null
        val hidden = again && upNextHidden
        cancelUpNext(stopIfEnded = false)
        upNextHidden = hidden
        _chapters.value = emptyList()
        if (item.isVideo && !item.isChannel) {
            scope.launch {
                val list = runCatching { repo.segments(item.id) }.getOrDefault(emptyList())
                // Moved on to another video meanwhile: these intros and credits aren't its.
                if (_nowPlaying.value?.item?.id == item.id) segments = list
            }
            scope.launch {
                val list = runCatching { repo.chapters(item.id) }.getOrDefault(emptyList()).sortedBy { it.startMs }
                // One "chapter" covering the whole film isn't worth skipping by.
                if (list.size > 1 && _nowPlaying.value?.item?.id == item.id) _chapters.value = list
            }
        }
        if (item.type == "AudioBook") scope.launch {
            val list = runCatching { repo.chapters(item.id) }.getOrDefault(emptyList()).sortedBy { it.startMs }
            if (list.size > 1 && _nowPlaying.value?.item?.id == item.id) _chapters.value = list
        }
        if (item.isVideo && !item.isChannel) {
            if (settings.trickplay.value) scope.launch {
                val info = runCatching { repo.trickplay(item, stream.mediaSourceId) }
                    .onFailure { dev.mediacenter.jf.AppLog.w("Player", "Trickplay info couldn't be fetched: ${it.message}") }
                    .getOrNull()
                if (info == null) {
                    dev.mediacenter.jf.AppLog.i("Player", "Trickplay: none for this video (the server makes them per library: Dashboard > Libraries > Trickplay)")
                    return@launch
                }
                dev.mediacenter.jf.AppLog.i("Player", "Trickplay: ${info.info.width}x${info.info.height}, ${info.info.thumbnailCount} frames, ${info.perSheet} per sheet")
                val dir = java.io.File(appContext.cacheDir, "trickplay")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { TrickplayFrames.clearOthers(dir, item.id) }
                // Moved on to another video meanwhile: these previews aren't its.
                if (_nowPlaying.value?.item?.id != item.id) return@launch
                val frames = TrickplayFrames(info, scope, dir) { sheet -> repo.trickplaySheet(info, sheet) }
                // The sheet around where playback starts, so the first scrub has its previews ready.
                frames.prefetch(player.currentPosition)
                _trickplay.value?.release()
                _trickplay.value = frames
            }
        }
        restartSleepTimer()
        monitorJob?.cancel()
        monitorJob = scope.launch {
            while (isActive) {
                delay(400)
                checkSleep()
                // Something else is being opened: what's still playing meanwhile has had its cards and skips.
                if (loadJob?.isActive == true) continue
                checkSoundStalled()
                checkSegments()
                checkUpNextEarly()
                checkLive()
            }
        }
    }

    /**
     * Live TV that's gone quiet: after a long stall the server has usually dropped the stream, so tune
     * in again rather than wait forever. A stretch of good playback clears the count of tries.
     */
    private fun checkLive() {
        val np = _nowPlaying.value ?: return
        val now = SystemClock.elapsedRealtime()
        // A minute's good playback: the next network problem gets a fresh try as it is, too, before anything's converted.
        if (livePlayingSince > 0 && now - livePlayingSince > 60_000) networkRetried = false
        if (!np.isLive) return
        if (livePlayingSince > 0 && now - livePlayingSince > 30_000) liveRetunes = 0
        if (liveBufferingSince > 0 && now - liveBufferingSince > 15_000 && player.playWhenReady) {
            liveBufferingSince = 0L
            if (!retuneLive(np, "stalled for 15 s")) {
                player.stop()
                reportStopped()
                _error.value = "This channel has stopped sending. Try another, or come back to it later."
            }
        }
    }

    /** Handles a live stream's error: back to the live edge, or tune in again. False to handle it as usual. */
    private fun recoverLive(current: NowPlaying, error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            dev.mediacenter.jf.AppLog.w("Player", "Fell behind the live stream; jumping to live")
            player.seekToDefaultPosition()
            player.prepare()
            return true
        }
        if (error.errorCode !in 2000..2999 && error.errorCode != PlaybackException.ERROR_CODE_UNSPECIFIED) return false
        return retuneLive(current, error.errorCodeName)
    }

    private fun retuneLive(current: NowPlaying, why: String): Boolean {
        // Many drops in a row, with no real playback between them: the channel is genuinely off the air.
        if (liveRetunes >= 8) return false
        liveRetunes++
        dev.mediacenter.jf.AppLog.w("Player", "Live stream dropped ($why); tuning in again (try $liveRetunes)")
        // Let go of the old stream first: the server closes its tuner when told playback stopped. Opening a
        // new stream while the old one still holds the tuner fails (the server answers 500).
        player.stop()
        reportStopped()
        scope.launch {
            delay(1_000L + (liveRetunes * 1_000L).coerceAtMost(4_000L))
            // Unless something else has been put on meanwhile.
            val now = _nowPlaying.value ?: return@launch
            if (now.item.id == current.item.id && loadJob?.isActive != true) load(now.index, 0L, lastMode, fallback = true)
        }
        return true
    }

    /** For a failed request, which address the server refused (without the sign-in in it), for the log. */
    private fun logFailedAddress(error: PlaybackException) {
        val http = generateSequence(error.cause) { it.cause }.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull() ?: return
        dev.mediacenter.jf.AppLog.w("Player", "Server answered ${http.responseCode} for ${http.dataSpec.uri.path}")
    }

    private fun checkSegments() {
        val np = _nowPlaying.value ?: return
        if (segments.isEmpty() || _upNext.value != null || _stillWatching.value != null) return
        val pos = player.currentPosition
        val seg = segments.firstOrNull { pos >= it.startMs && pos < it.endMs - 1_000 }
        if (seg == null) {
            _segment.value = null
            return
        }
        val mode = settings.skipMode(seg.type, np.item)
        // Together, a skip is everyone's, so it waits to be asked for.
        when (if (mode == "auto" && group != null) "button" else mode) {
            "auto" -> {
                if (autoSkipped.add(segmentKey(seg))) skipSegment(seg)
            }
            "button" -> _segment.value = seg.takeIf { segmentKey(it) !in dismissedSegments }
            else -> _segment.value = null
        }
    }

    private fun skipSegment(seg: MediaSegment) {
        _segment.value = null
        val np = _nowPlaying.value ?: return
        val nearEnd = player.duration > 0 && seg.endMs >= player.duration - 5_000
        if (seg.type == "Outro" && nearEnd && canUpNext(np)) beginUpNext() else seek(seg.endMs)
    }

    /** OK on the skip button. */
    fun skipCurrentSegment() {
        _segment.value?.let(::skipSegment)
    }

    /** Segments whose skip button Back has put away, for this video. */
    private val dismissedSegments = mutableSetOf<String>()

    private fun segmentKey(seg: MediaSegment) = seg.id ?: "${seg.type}@${seg.startTicks}"

    /** Back on the skip button: it goes for this segment (the segment itself plays on). */
    fun dismissSegment() {
        _segment.value?.let { dismissedSegments += segmentKey(it) }
        _segment.value = null
    }

    /** Back hid the early card for this episode: it doesn't come back until the episode ends. */
    private var upNextHidden = false

    /** In an episode's last moments (as set in settings): the Up Next card, counting down to its end. */
    private fun checkUpNextEarly() {
        val np = _nowPlaying.value ?: return
        val lead = settings.upNextLead.value
        val duration = player.duration
        if (lead <= 0 || upNextHidden || duration <= 0 || _stillWatching.value != null || !canUpNext(np)) return
        val current = _upNext.value
        if (current != null && !current.early) return
        val left = ((duration - player.currentPosition) / 1000L).toInt()
        when {
            // Scrubbed back out of the last moments: the card goes until they come round again.
            left > lead -> if (current != null) _upNext.value = null
            left >= 0 && player.playbackState != Player.STATE_ENDED -> {
                if (current == null) dev.mediacenter.jf.AppLog.i("Player", "Up next with ${left}s left")
                if (current?.secondsLeft != left) _upNext.value = UpNext(np.queue[np.index + 1], left, early = true)
            }
        }
    }

    private fun canUpNext(np: NowPlaying) = np.item.type == "Episode" && np.hasNext && settings.autoplayNext.value && group == null &&
        settings.sleepTimer.value != -1 // "After this item": it stops there.

    private fun beginUpNext() {
        val np = _nowPlaying.value ?: return
        if (_upNext.value != null) return
        val next = np.queue[np.index + 1]
        val seconds = settings.nextCountdown.value
        if (seconds <= 0) return advanceByItself()
        _upNext.value = UpNext(next, seconds)
        upNextJob?.cancel()
        upNextJob = scope.launch {
            for (left in seconds downTo 1) {
                _upNext.value = UpNext(next, left)
                delay(1_000)
            }
            advanceByItself()
        }
    }

    /** On to the next episode with nobody having asked for it: now and then, checks first that someone's still there. */
    private fun advanceByItself() {
        val np = _nowPlaying.value ?: return
        val limit = settings.stillWatching.value
        if (limit <= 0 || unattended + 1 < limit || !np.hasNext) {
            unattended++
            return playUpNextNow()
        }
        dev.mediacenter.jf.AppLog.i("Player", "Asking whether anyone's still watching, after $limit episodes")
        _upNext.value = null
        _segment.value = null
        // The credits may still be running.
        player.pause()
        _stillWatching.value = np.queue[np.index + 1]
        stillWatchingJob?.cancel()
        stillWatchingJob = scope.launch {
            delay(5 * 60_000L)
            stillWatchingJob = null
            stop()
        }
    }

    /** OK on "are you still watching?": on to the next episode. */
    fun keepWatching() {
        if (_stillWatching.value == null) return
        endStillWatching()
        unattended = 0
        playUpNextNow()
    }

    private fun endStillWatching() {
        stillWatchingJob?.cancel()
        stillWatchingJob = null
        _stillWatching.value = null
    }

    fun playUpNextNow() {
        val np = _nowPlaying.value ?: return
        upNextJob?.cancel()
        _upNext.value = null
        if (np.hasNext) skipTo(np.index + 1)
    }

    /** Back on the up next card: stay on the credits, or leave if the episode has already ended. */
    fun cancelUpNext(stopIfEnded: Boolean = true) {
        upNextJob?.cancel()
        val shown = _upNext.value ?: return
        if (shown.early) upNextHidden = true
        _upNext.value = null
        if (stopIfEnded && hasPlayer && player.playbackState == Player.STATE_ENDED) stop()
    }

    /** A button was pressed: somebody's there. */
    fun userActivity() {
        unattended = 0
        restartSleepTimer()
    }

    /** Any button press (or a new item) restarts the sleep timer, so it only fires when nobody's watching. */
    private fun restartSleepTimer() {
        val minutes = settings.sleepTimer.value
        sleepDeadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
    }

    private fun checkSleep() {
        if (sleepDeadline == 0L) {
            if (settings.sleepTimer.value > 0) restartSleepTimer()
            return
        }
        if (settings.sleepTimer.value <= 0) {
            sleepDeadline = 0L
            return
        }
        if (SystemClock.elapsedRealtime() >= sleepDeadline) stop()
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                delay(10_000)
                val np = _nowPlaying.value
                when {
                    player.isPlaying -> reportProgress()
                    // Paused or buffering: still tell the server the session's alive, or it may end a
                    // conversion or close a live channel that's only waiting for its next piece.
                    np?.stream?.isTranscode == true || np?.isLive == true -> {
                        reportProgress()
                        np.stream?.playSessionId?.let { id -> repository()?.let { repo -> scope.launch { runCatching { repo.ping(id) } } } }
                    }
                }
            }
        }
    }

    /** The stream whose stop the server has been told of, so it's told once (the end of a queue stops it twice over). */
    private var stopReported: Any? = null

    private fun reportStopped() {
        progressJob?.cancel()
        val stream = _nowPlaying.value?.stream
        if (stream != null && stream === stopReported) return
        stopReported = stream
        report { r, rep -> r.reportStop(rep) }
    }

    /** Not once it's been told of the stop: it would take the item for playing again, with nothing to end it. */
    private fun reportProgress() {
        val stream = _nowPlaying.value?.stream ?: return
        if (stream !== stopReported) report { r, rep -> r.reportProgress(rep) }
    }

    private fun report(block: suspend (MediaRepository, PlaybackReport) -> Unit) {
        val np = _nowPlaying.value ?: return
        val stream = np.stream ?: return
        val repo = repository() ?: return
        val rep = PlaybackReport(np.item.id, stream, player.currentPosition * BaseItem.TicksPerMs, !player.isPlaying, (_volume.value * 100).toInt(), _muted.value)
        scope.launch { runCatching { block(repo, rep) } }
    }
}
