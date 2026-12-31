package dev.mediacenter.jf.ui.theme

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Over a full-screen video, and while the TV is at a film's own 24 Hz or so, animations
 * switch to short, simple tweens so the GPU stays free for decoding and frames
 * aren't dropped. Everywhere else, the menus over a video included, the full springs and fades are used.
 */
object Motion {
    var videoActive by mutableStateOf(false)

    fun <T> spec(full: AnimationSpec<T>): AnimationSpec<T> = if (videoActive) tween(110) else full
    fun <T> finite(full: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = if (videoActive) tween(110) else full
}
