package dev.mediacenter.jf.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.dp
import dev.mediacenter.jf.AppState
import dev.mediacenter.jf.LocalAppState
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.Reminder
import dev.mediacenter.jf.ui.components.ActionButton
import dev.mediacenter.jf.ui.components.Glyph
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.components.focusWhenReady
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Whether a reminder can be set for [program]: it's still to come, on a known channel. */
fun canRemind(program: BaseItem) = program.channelId != null && program.end != null && program.start?.let { it > java.time.Instant.now() } == true

/** Sets a reminder for [program], or takes it off again. */
fun AppState.toggleReminder(program: BaseItem) {
    val name = program.name ?: "this program"
    if (reminders.has(program.id)) {
        reminders.remove(program.id)
        toast = "You won't be reminded of “$name”"
        return
    }
    val (server, user) = viewerKey()
    reminders.add(
        Reminder(
            program.id, name, program.channelId ?: return, listOfNotNull(program.channelNumber, program.channelName).joinToString(" ").ifEmpty { null },
            program.start?.epochSecond ?: return, program.end?.epochSecond ?: return, server, user,
        )
    )
    toast = "Media Center will remind you when “$name” is about to start, if it's open"
}

/** Looks for reminders coming due while the app is open, and shows the one that is, over whatever's on screen. */
@Composable
fun ReminderHost() {
    val app = LocalAppState.current
    var due by remember { mutableStateOf<Reminder?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            if (due == null && app.repository != null && !app.locked && app.introShown) {
                val (server, user) = app.viewerKey()
                due = app.reminders.takeDue(System.currentTimeMillis() / 1000, app.settings.reminderLead.value * 60 + 10, server, user)
                if (due != null) app.screensaver = false
            }
            delay(10_000)
        }
    }
    val reminder = due ?: return
    // Someone else has signed in since it came up: it isn't theirs.
    if (app.locked || app.repository == null || app.viewerKey() != reminder.serverId to reminder.userId) {
        LaunchedEffect(reminder, app.locked) { if (!app.locked) due = null }
        return
    }
    val watch = remember(reminder) { FocusRequester() }
    // It can come up just as someone presses OK for something else: the first moment's presses don't count.
    var armed by remember(reminder) { mutableStateOf(false) }
    var minutes by remember(reminder) { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(reminder) {
        app.sounds.select()
        watch.focusWhenReady()
        delay(900)
        armed = true
        // Still up two minutes in: nobody's interested (or there).
        while (System.currentTimeMillis() / 1000 < reminder.start + 120) delay(5_000)
        due = null
    }
    LaunchedEffect(reminder) {
        while (true) { minutes = (reminder.start - System.currentTimeMillis() / 1000 + 30) / 60; delay(5_000) }
    }
    GlassDialog(width = 600, onDismiss = { app.sounds.back(); due = null }) {
        Box(Modifier.onPreviewKeyEvent { !armed && isOkKey(it) }) {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WText(if (minutes > 0) "starting in $minutes min" else "starting now", WmcType.Label, color = Wmc.Accent)
                WText(reminder.name, WmcType.Title, maxLines = 2)
                reminder.channelName?.let { WText(it, WmcType.Label, color = Wmc.TextDim) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionButton("watch", {
                        due = null
                        app.scope.launch {
                            val channels = runCatching { app.repository?.channels() }.getOrNull().orEmpty()
                            val channel = channels.firstOrNull { it.id == reminder.channelId }
                            if (channel != null) app.watchLiveTv(channels, channel) else app.toast = "That channel couldn't be found"
                        }
                    }, Modifier.width(200.dp).focusRequester(watch), Glyph.LiveTv)
                    ActionButton("not now", { app.sounds.back(); due = null }, Modifier.width(180.dp), Glyph.Back)
                }
            }
        }
    }
}
