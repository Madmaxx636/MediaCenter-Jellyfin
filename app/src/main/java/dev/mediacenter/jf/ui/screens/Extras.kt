package dev.mediacenter.jf.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.mediacenter.jf.AppState
import dev.mediacenter.jf.LocalAppState
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.MediaRepository
import dev.mediacenter.jf.data.MediaSource
import dev.mediacenter.jf.data.MediaStream
import dev.mediacenter.jf.data.thumbUrl
import dev.mediacenter.jf.playback.AutoTune
import dev.mediacenter.jf.ui.components.Artwork
import dev.mediacenter.jf.ui.components.FocusBox
import dev.mediacenter.jf.ui.components.Glyph
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType

// What a title's page has besides the title itself: its trailers and extras, its versions, and its theme.

/** What kind of extra this is, in words. */
fun extraKind(item: BaseItem): String = when (item.extraType ?: item.type) {
    "Trailer" -> "trailer"
    "BehindTheScenes" -> "behind the scenes"
    "DeletedScene" -> "deleted scene"
    "Interview" -> "interview"
    "Scene" -> "scene"
    "Sample" -> "sample"
    "Featurette" -> "featurette"
    "Short" -> "short"
    else -> "extra"
}

/** Plays an extra by itself; Back returns to the page. */
fun AppState.playExtra(item: BaseItem) = startPlaying(listOf(item))

/** The first trailer the server knows of on YouTube, where a title has none of its own. Only YouTube addresses are opened. */
fun onlineTrailer(item: BaseItem): String? = item.remoteTrailers.mapNotNull { it.url }.firstOrNull { url ->
    val uri = url.toUri()
    uri.scheme in setOf("https", "http") && uri.host?.removePrefix("www.")?.removePrefix("m.") in setOf("youtube.com", "youtu.be")
}

/** Opens an online trailer in the TV's YouTube app (or browser). */
fun AppState.openTrailer(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: android.content.ActivityNotFoundException) {
        toast = "This trailer is on YouTube, and there's no app here to play it"
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ExtrasRow(app: AppState, repo: MediaRepository, extras: List<BaseItem>) {
    LazyRow(
        Modifier.focusRestorer(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 6.dp),
    ) {
        items(extras, key = { it.id }) { extra ->
            Column(Modifier.width(216.dp)) {
                FocusBox(
                    onClick = { app.playExtra(extra) }, scale = 1.06f, artwork = true, corner = 2.dp,
                    modifier = Modifier.size(216.dp, 122.dp),
                ) {
                    Artwork(repo.thumbUrl(extra, 300), extra.name, Modifier.fillMaxSize(), glyph = Glyph.Video, corner = 2.dp)
                }
                WText(extra.name ?: extraKind(extra), WmcType.Label, Modifier.padding(top = 8.dp), color = Wmc.Text)
                WText(
                    listOfNotNull(extraKind(extra), extra.runtimeMinutes?.takeIf { it > 0 }?.let { "$it min" }).joinToString("  ·  "),
                    WmcType.Caption, color = Wmc.TextDim,
                )
            }
        }
    }
}

/** The streams of the version that plays (the server lists the first version's with the title itself). */
internal fun streamsOf(app: AppState, item: BaseItem): List<MediaStream> {
    val source = app.settings.sourceOf(item)
    return if (item.mediaSources.size > 1 && source != null) source.mediaStreams
    else item.mediaStreams.ifEmpty { source?.mediaStreams.orEmpty() }
}

/** "4K HDR", for a button. */
internal fun shortVersion(source: MediaSource): String {
    val v = source.mediaStreams.firstOrNull { it.type == "Video" }
    val size = v?.height?.let { AutoTune.qualityLabel(it, v.width ?: 0) } ?: return source.name ?: source.container?.uppercase() ?: "file"
    val range = (v.videoRangeType ?: v.videoRange)?.takeIf { it != "SDR" && it != "Unknown" }
    return size + if (range != null) " HDR" else ""
}

/** A version in full: "4K HDR  ·  HEVC  ·  21.4 GB  ·  Director's Cut". */
private fun versionLabel(source: MediaSource) = listOfNotNull(
    shortVersion(source),
    source.mediaStreams.firstOrNull { it.type == "Video" }?.codec?.uppercase(),
    source.size?.let { "%.1f GB".format(it / 1e9) },
    source.name?.takeIf { it.isNotBlank() },
).distinct().joinToString("  ·  ")

/** Which version of a title plays from now on, where the server has several files of it. */
fun AppState.chooseVersion(item: BaseItem) {
    val current = settings.sourceOf(item)?.id
    showMenu("version", item.mediaSources.map { source ->
        MenuChoice(versionLabel(source), if (source.id == current) Glyph.Check else Glyph.Video) { settings.setVersion(item.id, source.id) }
    })
}

/** Plays [titleId]'s theme quietly while this is on screen, if it has one and theme songs are on. */
@Composable
internal fun ThemeSong(titleId: String) {
    val app = LocalAppState.current
    DisposableEffect(titleId) {
        app.themeMusic.enter(titleId)
        onDispose { app.themeMusic.leave(titleId) }
    }
}
