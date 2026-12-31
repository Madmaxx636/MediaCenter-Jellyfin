package dev.mediacenter.jf

import android.os.Bundle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.mediacenter.jf.ui.AppHost
import dev.mediacenter.jf.ui.theme.WmcBackground

class MainActivity : ComponentActivity() {
    private val state get() = (application as App).state

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                kotlinx.coroutines.flow.combine(
                    state.playback.frameRate,
                    androidx.compose.runtime.snapshotFlow { state.navigator.playerInFront || !state.settings.smoothMenus.value },
                ) { fps, forFilm -> fps to forFilm }.collectLatest { (fps, forFilm) ->
                    // Only once the viewer has settled in the menus: a quick look doesn't switch the TV back and forth.
                    if (fps != null && !forFilm) kotlinx.coroutines.delay(1_500)
                    matchFrameRate(fps, inMenus = !forFilm)
                }
            }
        }
        // Only as it's first opened: built again (the TV's language changed, say), what it was opened with has been done.
        if (savedInstanceState == null) {
            openSearch(intent)
            openHomeRow(intent)
        }
        // Android plays its own click and D-pad sounds on views; turn those off so only ours play.
        window.decorView.isSoundEffectsEnabled = false
        FrameStats.watch(window)
        setContent {
            val composeView = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.SideEffect { composeView.isSoundEffectsEnabled = false }
            // The interface-size setting scales every dp and sp in the app at once.
            val base = LocalDensity.current
            val scale = state.settings.uiScale.value
            CompositionLocalProvider(
                LocalAppState provides state,
                LocalDensity provides Density(base.density * scale, base.fontScale * state.settings.textSize.value),
            ) {
                // With the app's own screensaver on, the TV's is kept away while the app is in front: the TV's would
                // send the app to the background, which stops the music. The app's plays over everything instead.
                val keepAwake = state.settings.screensaver.value > 0 && !state.idleLong
                androidx.compose.runtime.SideEffect {
                    if (keepAwake) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                WmcBackground { AppHost() }
            }
        }
    }

    private var wakeKey = -1

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        openSearch(intent)
        openHomeRow(intent)
    }

    /** A film or episode chosen on the TV's home screen row: carries on playing it. */
    private fun openHomeRow(intent: android.content.Intent?) {
        HomeScreenRow.link(intent)?.let(state::openHomeRowLink)
    }

    /** "Search Media Center for…" from the Assistant or the TV's own search: straight to search, words filled in. */
    private fun openSearch(intent: android.content.Intent?) {
        val searching = intent?.action == android.content.Intent.ACTION_SEARCH || intent?.action == "com.google.android.gms.actions.SEARCH_ACTION"
        val query = intent?.takeIf { searching }?.getStringExtra(android.app.SearchManager.QUERY)?.trim()
        if (query.isNullOrEmpty() || state.repository == null) return
        if (state.locked) { state.afterUnlock = { openSearch(intent) }; return }
        state.screensaver = false
        state.navigator.push(dev.mediacenter.jf.ui.SearchDest().also { it.query = query })
    }

    /** Remote media keys work from any screen while something is playing. */
    // Lint mistakes the call to super for androidx-internal use; it's the ordinary Activity override.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        state.lastInputAt = android.os.SystemClock.elapsedRealtime()
        if (state.idleLong) state.idleLong = false
        // Any button wakes from the screensaver, and does only that (its release is swallowed too).
        if (state.screensaver || event.keyCode == wakeKey) {
            if (event.action == KeyEvent.ACTION_DOWN && state.screensaver) { state.screensaver = false; wakeKey = event.keyCode }
            if (event.action == KeyEvent.ACTION_UP) wakeKey = -1
            return true
        }
        val pm = state.playback
        if (event.action == KeyEvent.ACTION_DOWN) pm.userActivity()
        // The remote's search button opens search from anywhere (once signed in).
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_SEARCH && state.repository != null && !state.locked) {
            if (state.navigator.current !is dev.mediacenter.jf.ui.SearchDest) state.navigator.push(dev.mediacenter.jf.ui.SearchDest())
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && pm.nowPlaying.value != null && !state.locked) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> pm.togglePlayPause()
                KeyEvent.KEYCODE_MEDIA_PLAY -> pm.resume()
                KeyEvent.KEYCODE_MEDIA_PAUSE -> pm.pause()
                KeyEvent.KEYCODE_MEDIA_STOP -> pm.stop()
                KeyEvent.KEYCODE_MEDIA_NEXT -> pm.next()
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> pm.previous()
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> pm.skip()
                KeyEvent.KEYCODE_MEDIA_REWIND -> pm.replay()
                KeyEvent.KEYCODE_CHANNEL_UP -> pm.channel(1)
                KeyEvent.KEYCODE_CHANNEL_DOWN -> pm.channel(-1)
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Frame-rate matching: while a video with a known frame rate plays, asks for the TV mode at the same
     * resolution whose refresh rate is that rate (or a whole multiple: 23.976 fps on 23.976 or 47.95 Hz,
     * 25 on 50), and goes back to the TV's own choice afterwards. Playback holds still while the TV
     * switches (the screen usually goes dark for a moment), so nothing is missed.
     *
     * The menus are drawn at the TV's rate too, and 24 Hz makes them jerky: [inMenus], with the video carrying
     * on behind them, the TV goes back to the rate it had before, unless the film's is quick enough for both.
     */
    private suspend fun matchFrameRate(fps: Float?, inMenus: Boolean) {
        val display = screen() ?: return
        val current = display.mode
        // The mode at this resolution whose rate is closest to a whole multiple of the film's (23.976 → 23.976 Hz rather
        // than 24, 25 → 50 Hz), and the lowest multiple of those.
        val wanted = fps?.let { rate ->
            display.supportedModes
                .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                .mapNotNull { m ->
                    (1..4).map { k -> k to kotlin.math.abs(m.refreshRate - rate * k) / k }
                        .filter { (_, off) -> off < 0.01f }.minByOrNull { it.second }?.let { (k, off) -> Triple(m, k, off) }
                }
                .minWithOrNull(compareBy<Triple<android.view.Display.Mode, Int, Float>> { it.third }.thenBy { it.second })?.first
        }
        val attrs = window.attributes
        val midway = attrs.preferredDisplayModeId != 0
        // Not if it's still at the last film's rate, on its way back.
        if (!midway && (ownMode == null || current.modeId != filmModeId)) ownMode = current
        if (wanted != null) filmModeId = wanted.modeId
        val forMenus = ownMode?.takeIf { inMenus && wanted != null && wanted.refreshRate < SmoothHz && it.refreshRate > wanted.refreshRate }
        val mode = forMenus ?: wanted
        val modeId = mode?.modeId ?: 0
        if (attrs.preferredDisplayModeId == modeId) return
        // Watching together, going to the menus and back doesn't hold everyone up.
        val hold = mode != null && mode.modeId != current.modeId && !(midway && state.playback.group != null)
        if (hold && !inMenus && (state.playback.player.playWhenReady || holdJob?.isActive == true)) {
            // The picture fades to black first, so the TV going dark isn't a cut in the middle of it.
            state.changingRate = true
            try {
                kotlinx.coroutines.delay(200)
            } catch (e: kotlinx.coroutines.CancellationException) {
                state.changingRate = false
                throw e
            }
        }
        AppLog.i(
            "Display",
            when {
                mode == null -> "Back to the TV's own refresh rate"
                forMenus != null -> "Menus over the video: ${"%.3f".format(mode.refreshRate)} Hz"
                else -> "Frame rate ${"%.3f".format(fps)}: ${"%.3f".format(mode.refreshRate)} Hz"
            },
        )
        window.attributes = attrs.apply { preferredDisplayModeId = modeId }
        if (hold) holdWhileSwitching(inPlayer = !inMenus)
    }

    /** The mode the TV was in before a film changed it. */
    private var ownMode: android.view.Display.Mode? = null
    private var filmModeId = 0

    @Suppress("DEPRECATION")
    private fun screen(): android.view.Display? = if (android.os.Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay

    /** Keeps [AppState.slowScreen] up to date with the TV's refresh rate. */
    private val rateListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) { state.slowScreen = (screen()?.refreshRate ?: 60f) < SmoothHz }
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
    }

    private var holdJob: kotlinx.coroutines.Job? = null

    /** Pauses while the TV changes mode (until it reports the change, at most four seconds), then carries on. */
    private fun holdWhileSwitching(inPlayer: Boolean) {
        val player = state.playback.player
        // Already held by a switch that's still under way: hold on for this one instead.
        if (!player.playWhenReady && holdJob?.isActive != true) { state.changingRate = false; return }
        player.playWhenReady = false
        state.changingRate = inPlayer
        val itemId = state.playback.nowPlaying.value?.item?.id
        holdJob?.cancel()
        holdJob = lifecycleScope.launch {
            val job = coroutineContext[kotlinx.coroutines.Job]
            // However this ends, unless another switch has taken over.
            job?.invokeOnCompletion { if (holdJob === job) state.changingRate = false }
            val displays = getSystemService(android.hardware.display.DisplayManager::class.java)
            val changed = kotlinx.coroutines.CompletableDeferred<Unit>()
            val listener = object : android.hardware.display.DisplayManager.DisplayListener {
                override fun onDisplayChanged(displayId: Int) { changed.complete(Unit) }
                override fun onDisplayAdded(displayId: Int) {}
                override fun onDisplayRemoved(displayId: Int) {}
            }
            displays.registerDisplayListener(listener, null)
            try {
                kotlinx.coroutines.withTimeoutOrNull(4_000) { changed.await() }
                // Many TVs take a moment more to show a picture after the switch.
                kotlinx.coroutines.delay(1_200)
            } finally {
                displays.unregisterDisplayListener(listener)
            }
            // Carry on only with the same video, still held by the switch (not played or stopped meanwhile), and the app in front.
            // (The player itself may have been built afresh, if the sound had to be set up another way.)
            val now = state.playback.player
            if (state.playback.nowPlaying.value?.item?.id == itemId && !now.playWhenReady &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            ) now.playWhenReady = true
        }
    }

    override fun onStart() {
        super.onStart()
        getSystemService(android.hardware.display.DisplayManager::class.java).registerDisplayListener(rateListener, null)
        rateListener.onDisplayChanged(0)
        state.playback.away = false
        state.onBack()
        state.remote.foreground = true
        state.remote.pressKey = { code -> dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
    }

    override fun onStop() {
        super.onStop()
        getSystemService(android.hardware.display.DisplayManager::class.java).unregisterDisplayListener(rateListener)
        if (!isChangingConfigurations) state.onAway()
        state.remote.pressKey = null
        if (!isChangingConfigurations) state.remote.foreground = false
        // No background service yet, so don't keep playing behind the TV's home screen
        // (nor resume there when a refresh-rate switch that was under way finishes).
        if (!isChangingConfigurations) {
            holdJob?.cancel()
            state.playback.away = true
            state.themeMusic.stop()
            // Once the server has heard where playback stopped.
            state.refreshHomeRow(afterMs = 2_000)
        }
    }

    private companion object {
        /** From this refresh rate up, menus move smoothly. */
        const val SmoothHz = 45f
    }
}
