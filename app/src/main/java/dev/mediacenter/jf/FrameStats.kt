package dev.mediacenter.jf

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi

/**
 * How smoothly each screen runs, for the log: how many frames it drew, how many missed the moment the TV was
 * ready for them, and the longest. Android times every frame anyway; this only adds the results up, on a thread
 * of its own. They stay in memory until the log is sent, and start again with the app. Android 7 and later.
 */
object FrameStats {
    /** The screen in front, as the log names it. */
    @Volatile var showing = "Start-up"

    private class Tally {
        var frames = 0
        var late = 0
        var veryLate = 0
        var byApp = 0
        var longest = Timing(0, 0, 0, 0)
    }

    /** One frame, in milliseconds: all of it, waiting for the app to be free, the app's own work, and the graphics. */
    private class Timing(val total: Long, val waiting: Long, val app: Long, val graphics: Long) {
        override fun toString() = "$total ms (waiting $waiting, app $app, graphics $graphics)"
    }

    private val tallies = LinkedHashMap<String, Tally>()
    private val handler by lazy { Handler(HandlerThread("frames", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper) }
    private var missed = 0
    private var hitchesLogged = 0

    fun watch(window: Window) {
        if (Build.VERSION.SDK_INT < 24) return
        // A TV box's maker can leave this out; the app runs the same without it.
        runCatching {
            window.addOnFrameMetricsAvailableListener({ w, metrics, dropped -> add(w, metrics, dropped) }, handler)
        }.onFailure { AppLog.w("Perf", "Frames can't be timed on this TV: ${it.message}") }
    }

    @RequiresApi(24)
    private fun add(window: Window, m: FrameMetrics, dropped: Int) {
        // A window's very first frame includes building everything; the time to open is logged separately.
        if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
        val total = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val waiting = m.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION)
        val app = m.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + m.getMetric(FrameMetrics.ANIMATION_DURATION) +
            m.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + m.getMetric(FrameMetrics.DRAW_DURATION)
        // Android 12 says when each frame was due; before that, it's one refresh of the TV.
        val due = if (Build.VERSION.SDK_INT >= 31) m.getMetric(FrameMetrics.DEADLINE) else {
            @Suppress("DEPRECATION")
            (1e9 / window.windowManager.defaultDisplay.refreshRate.coerceAtLeast(20f)).toLong()
        }
        if (total <= 0 || due <= 0) return
        val screen = showing
        val timing = Timing(total / 1_000_000, waiting / 1_000_000, app / 1_000_000, (total - waiting - app).coerceAtLeast(0) / 1_000_000)
        synchronized(tallies) {
            missed += dropped
            val t = tallies.getOrPut(screen) { Tally() }
            t.frames++
            // When the app falls behind, Android moves the time a frame is due; one this slow is late whatever it says.
            if (total > due || timing.total >= 100) {
                t.late++
                if (waiting + app > total / 2) t.byApp++
            }
            if (timing.total >= 100) t.veryLate++
            if (timing.total > t.longest.total) t.longest = timing
        }
        // The worst ones by themselves too, so the lines around them show what was going on.
        if (timing.total >= 200 && hitchesLogged < 100) {
            hitchesLogged++
            AppLog.i("Perf", "Hitch on $screen: $timing")
        }
    }

    /** The totals so far, a line for each screen, the one with the most late frames first. */
    fun report(): String = synchronized(tallies) {
        if (tallies.isEmpty()) return "Not measured"
        buildString {
            tallies.entries.sortedByDescending { it.value.late }.forEach { (screen, t) ->
                append("$screen: ${t.frames} frames, ${t.late} late (${"%.1f".format(java.util.Locale.US, t.late * 100.0 / t.frames)}%")
                if (t.late > 0) append(", ${t.byApp} of them by the app")
                appendLine("), ${t.veryLate} over 100 ms, longest ${t.longest}")
            }
            if (missed > 0) appendLine("$missed more frames weren't timed")
        }.trimEnd()
    }
}
