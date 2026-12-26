package dev.mediacenter.jf.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import dev.mediacenter.jf.LocalAppState
import dev.mediacenter.jf.data.SyncGroup
import dev.mediacenter.jf.ui.components.ActionButton
import dev.mediacenter.jf.ui.components.Glyph
import dev.mediacenter.jf.ui.components.ScreenPadH
import dev.mediacenter.jf.ui.components.TopChrome
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.components.aeroGlass
import dev.mediacenter.jf.ui.components.focusWhenReady
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Watching together: start a group or join one, and who's in it. */
@Composable
fun TogetherScreen() {
    val app = LocalAppState.current
    val sync = app.syncPlay
    val mine = sync.group
    val nowPlaying by app.playback.nowPlaying.collectAsState()
    var groups by remember { mutableStateOf<List<SyncGroup>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(mine == null) { first.focusWhenReady() }
    LaunchedEffect(mine?.groupId) {
        while (true) {
            try {
                groups = sync.groups()
                problem = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                groups = emptyList()
                problem = if (e.message.orEmpty().contains("403")) "Your account isn't allowed to watch together on this server. Its owner can turn that on in the dashboard, under Users."
                else "Couldn't get the list of groups: ${e.message}"
            }
            delay(5_000)
        }
    }

    Box(Modifier.fillMaxSize()) {
        WText("watch together", WmcType.PageTitle, Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = ScreenPadH))
        Column(Modifier.fillMaxSize()) {
            TopChrome()
            Row(Modifier.fillMaxSize().padding(start = ScreenPadH + 20.dp, end = ScreenPadH).padding(top = 40.dp, bottom = 24.dp)) {
                Column(Modifier.width(330.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (mine == null) {
                        ActionButton("start a group", {
                            val name = app.repository?.userName ?: ""
                            app.prompt = TextPrompt("start a group", "group name", "$name's group", "start") { sync.create(it) }
                        }, Modifier.focusRequester(first), Glyph.Plus)
                    } else {
                        ActionButton("leave the group", { sync.leave() }, Modifier.focusRequester(first), Glyph.Exit)
                        if (sync.steppedOut && sync.hasQueue) ActionButton("rejoin what's playing", { sync.stepIn() }, glyph = Glyph.Play)
                        else if (nowPlaying != null) ActionButton("back to the video", { app.navigator.showPlayer() }, glyph = Glyph.Play)
                    }
                }
                Column(Modifier.weight(1f).padding(start = 36.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (mine != null) {
                        WText(mine.groupName, WmcType.Title)
                        WText("Play anything, and it starts for everyone in the group at once. Pausing and skipping are shared too.", WmcType.Label, color = Wmc.TextDim, maxLines = 3)
                        Column(Modifier.padding(top = 10.dp).fillMaxWidth().aeroGlass(corner = 6.dp).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            WText("watching together", WmcType.Label, color = Wmc.Accent)
                            mine.participants.forEach { WText(it, WmcType.Body) }
                        }
                    } else {
                        WText(
                            "Watch the same thing at the same time as someone in another house, on any Jellyfin app that has SyncPlay. " +
                                "Start a group here, or join one that's already going.",
                            WmcType.Label, color = Wmc.TextDim, maxLines = 4,
                        )
                        problem?.let { WText(it, WmcType.Label, color = Wmc.Warning, maxLines = 3) }
                        val list = groups
                        if (list != null && list.isEmpty() && problem == null) WText("No groups right now.", WmcType.Heading, Modifier.padding(top = 12.dp), color = Wmc.TextFaint)
                        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(6.dp)) {
                            items(list.orEmpty(), key = { it.groupId }) { g ->
                                ActionButton("join ${g.groupName}", { sync.join(g.groupId) }, Modifier.fillMaxWidth(), Glyph.People, detail = g.participants.joinToString(", "))
                            }
                        }
                    }
                }
            }
        }
    }
}
