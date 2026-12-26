package dev.mediacenter.jf.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.mediacenter.jf.LocalAppState
import dev.mediacenter.jf.ui.components.ActionButton
import dev.mediacenter.jf.ui.components.FocusBox
import dev.mediacenter.jf.ui.components.Glyph
import dev.mediacenter.jf.ui.components.GlyphIcon
import dev.mediacenter.jf.ui.components.TopChrome
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.components.aeroGlass
import dev.mediacenter.jf.ui.components.focusWhenReady
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType

/** Asks for four digits. [check] takes them: null accepts and closes, anything else is what's wrong, and asks again. */
class PinPrompt(val title: String, val text: String?, val check: (String) -> String?)

private const val PinLength = 4

/** Four dots that fill in, over a keypad for the remote; the number keys on a remote or keyboard work too. */
@Composable
fun PinPad(prompt: PinPrompt, onAccepted: () -> Unit) {
    var digits by remember(prompt) { mutableStateOf("") }
    var problem by remember(prompt) { mutableStateOf<String?>(null) }
    val app = LocalAppState.current
    val first = remember(prompt) { FocusRequester() }
    LaunchedEffect(prompt) { first.focusWhenReady() }

    fun press(d: Int) {
        problem = null
        digits += d
        if (digits.length < PinLength) return
        val wrong = prompt.check(digits)
        digits = ""
        if (wrong == null) onAccepted() else { problem = wrong; app.sounds.error() }
    }

    Column(
        Modifier.onPreviewKeyEvent { e ->
            val code = e.nativeKeyEvent.keyCode
            val d = when (code) {
                in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> code - android.view.KeyEvent.KEYCODE_0
                in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> code - android.view.KeyEvent.KEYCODE_NUMPAD_0
                else -> return@onPreviewKeyEvent false
            }
            if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) press(d)
            true
        },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WText(prompt.title, WmcType.Title)
        prompt.text?.let { WText(it, WmcType.Label, color = Wmc.TextDim, maxLines = 3) }
        Row(
            Modifier.padding(vertical = 8.dp).semantics { contentDescription = dev.mediacenter.jf.data.tr("${digits.length} of $PinLength digits entered"); liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            repeat(PinLength) { i ->
                Box(
                    Modifier.size(18.dp).border(1.5.dp, Wmc.GlassEdge, CircleShape)
                        .background(if (i < digits.length) Wmc.Text else Color.Transparent, CircleShape),
                )
            }
        }
        WText(problem ?: " ", WmcType.Label, color = Wmc.Warning, maxLines = 2)
        listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(null, 0, -1)).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { key ->
                    if (key == null) Box(Modifier.size(76.dp, 46.dp))
                    else FocusBox(
                        onClick = { if (key >= 0) press(key) else { digits = digits.dropLast(1); problem = null } },
                        fill = true, scale = 1.06f, corner = 5.dp, contentAlignment = Alignment.Center,
                        modifier = Modifier.size(76.dp, 46.dp)
                            .then(if (key == 1) Modifier.focusRequester(first) else Modifier)
                            .then(if (key < 0) Modifier.semantics { contentDescription = dev.mediacenter.jf.data.tr("delete") } else Modifier),
                    ) {
                        Box(Modifier.size(76.dp, 46.dp).border(1.dp, Wmc.GlassEdge, androidx.compose.foundation.shape.RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                            if (key >= 0) WText("$key", WmcType.Heading) else GlyphIcon(Glyph.Back, size = 20.dp)
                        }
                    }
                }
            }
        }
    }
}

/** The PIN question that's open, if there is one. */
@Composable
fun PinPromptHost() {
    val app = LocalAppState.current
    val prompt = app.pinPrompt ?: return
    GlassDialog(width = 420, onDismiss = { app.sounds.back(); app.pinPrompt = null }) {
        Box(Modifier.fillMaxSizeWidth(), contentAlignment = Alignment.Center) {
            // The answer may open another question (the new PIN, then the same again), so only this one is cleared.
            PinPad(prompt) { if (app.pinPrompt === prompt) app.pinPrompt = null }
        }
    }
}

private fun Modifier.fillMaxSizeWidth() = this.then(Modifier.width(420.dp))

/** In place of every screen while whoever is signed in has a PIN and it hasn't been given yet. */
@Composable
fun LockScreen() {
    val app = LocalAppState.current
    val name = app.repository?.userName ?: ""
    LaunchedEffect(Unit) { app.introMenuReady = true }
    val prompt = remember(name) { PinPrompt("hello, $name", "Enter your PIN to carry on.") { app.tryUnlock(it) } }
    Box(Modifier.fillMaxSize()) {
        TopChrome(showBack = false)
        Column(
            Modifier.align(Alignment.Center).aeroGlass(corner = 10.dp, strong = true).padding(horizontal = 40.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PinPad(prompt) {}
            ActionButton("someone else is watching", { app.switchUser() }, Modifier.width(320.dp), Glyph.User)
        }
    }
}
