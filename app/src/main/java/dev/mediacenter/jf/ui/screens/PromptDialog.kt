package dev.mediacenter.jf.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.mediacenter.jf.LocalAppState
import dev.mediacenter.jf.ui.components.ActionButton
import dev.mediacenter.jf.ui.components.Glyph
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.components.WmcTextField
import dev.mediacenter.jf.ui.components.aeroGlass
import dev.mediacenter.jf.ui.components.focusWhenReady
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType

/** A question answered with a few words (a new playlist's name), with [initial] filled in ready. */
class TextPrompt(val title: String, val label: String, val initial: String, val action: String, val onDone: (String) -> Unit)

/** A glass panel in a window of its own, over everything, so the remote can't wander off it. Back is [onDismiss]. */
@Composable
fun GlassDialog(width: Int = 520, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        CompositionLocalProvider(LocalDensity provides density) {
            Box(Modifier.fillMaxSize().background(Color(0x8C000814)), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.width(width.dp)
                        .background(Wmc.themed(Color(0xE6020C24)), RoundedCornerShape(8.dp))
                        .aeroGlass(corner = 8.dp, strong = true)
                        .padding(horizontal = 26.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { content() }
            }
        }
    }
}

/** The open text question, if there is one. */
@Composable
fun TextPromptHost() {
    val app = LocalAppState.current
    val prompt = app.prompt ?: return
    var text by remember(prompt) { mutableStateOf(prompt.initial) }
    val save = remember(prompt) { FocusRequester() }
    fun close() { app.prompt = null }
    fun done() {
        val answer = text.trim()
        if (answer.isEmpty()) return
        close()
        prompt.onDone(answer)
    }
    GlassDialog(onDismiss = { app.sounds.back(); close() }) {
        // The name's filled in, so the likely next press is OK on the button.
        LaunchedEffect(prompt) { save.focusWhenReady() }
        WText(prompt.title, WmcType.Heading, maxLines = 2)
        WmcTextField(text, { text = it }, prompt.label, Modifier.fillMaxWidth(), imeAction = ImeAction.Done, onDone = { save.focusSafely() })
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(prompt.action, ::done, Modifier.width(200.dp).focusRequester(save), Glyph.Check)
            ActionButton("cancel", { app.sounds.back(); close() }, Modifier.width(160.dp), Glyph.Back)
        }
    }
}

private fun FocusRequester.focusSafely() { runCatching { requestFocus() } }
