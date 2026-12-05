package dev.mediacenter.jf.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dev.mediacenter.jf.AppState
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.ImageKind
import dev.mediacenter.jf.data.ItemQuery
import dev.mediacenter.jf.data.MediaRepository
import dev.mediacenter.jf.data.backdropUrl
import dev.mediacenter.jf.data.posterUrl
import dev.mediacenter.jf.ui.components.Glyph
import dev.mediacenter.jf.ui.components.GlyphIcon
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.components.formatTime
import dev.mediacenter.jf.ui.theme.RibbonBackdrop
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType
import kotlinx.coroutines.delay
import java.util.Date
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

/** One picture on the screensaver: the artwork, and what it's from (a title's logo or name, and a line about it). */
private class ScreensaverPicture(val id: String, val image: String, val logo: String?, val title: String, val info: String)

/**
 * The screensaver, in one of two styles (settings › general): artwork, the server's pictures full
 * screen one after another, each slowly zooming and cross-fading into the next, with the title's
 * logo or name low on one side; or mosaic, a tilted wall of covers drifting across the screen with
 * a cover changing now and then. The time sits in a top corner. Over either, the season or holiday
 * (see [saverSeason]) can bring its own titles and something drifting down the screen.
 *
 * Nothing stays put for hours: the time and the title change sides every so often and wander a
 * little all the while, so a TV left on can't keep their shape.
 *
 * It's drawn over the app, so music keeps playing and a paused video stays where it was. Without a
 * server's artwork (the demo, or the TV's own screensaver before signing in) it shows Media
 * Center's ribbons. Also the TV's own screensaver (MediaCenterDream).
 */
@Composable
fun Screensaver(app: AppState) {
    val settings = app.settings
    // Settled when it comes up: a holiday starting while it's on can wait for the next time.
    val season = remember { saverSeason(settings.screensaverSeason.value) }
    val seconds = rememberRunningSeconds()
    // Every 12 minutes the time and the title change sides.
    val flipped by remember { derivedStateOf { floor(seconds.value / (12 * 60)).toInt() % 2 == 1 } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (settings.screensaverStyle.value == "mosaic") Mosaic(app, season, seconds)
        else Artwork(app, season, flipped, seconds)
        Shade()
        Crossfade(flipped, Modifier.fillMaxSize(), animationSpec = tween(1_500), label = "clock shade") { left -> ClockShade(left) }
        Box(Modifier.fillMaxSize().seasonGlow(season.glow))
        SeasonalEffect(season.effect, seconds)
        Crossfade(flipped, Modifier.fillMaxSize(), animationSpec = tween(1_500), label = "clock side") { left ->
            Box(Modifier.fillMaxSize()) {
                ClockAndSong(
                    app, season.greeting, left,
                    Modifier.align(if (left) Alignment.TopStart else Alignment.TopEnd)
                        .padding(top = 40.dp, start = 64.dp, end = 64.dp).drift(seconds, 0f),
                )
            }
        }
    }
}

/** Seconds since the screensaver came up, a new value each frame; read it only while laying out or drawing. */
@Composable
private fun rememberRunningSeconds(): State<Float> {
    val seconds = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { seconds.floatValue = (it - start) / 1e9f }
    }
    return seconds
}

/** A slow wander of up to 14dp each way, so text that stays up for hours never sits still. */
private fun Modifier.drift(seconds: State<Float>, phase: Float) = offset {
    val t = seconds.value / 40f + phase
    IntOffset((sin(t) * 14.dp.toPx()).toInt(), (cos(t * 0.7f) * 10.dp.toPx()).toInt())
}

/** Text over any picture, however bright: white, lifted off it by a soft dark shadow. */
private val Legible = Shadow(Color(0xD0000000), Offset(0f, 2f), 12f)
private val Bright = Color(0xF0FFFFFF)

/** A soft darkening in the time's corner, so it reads over the brightest covers. */
@Composable
private fun ClockShade(left: Boolean) = Box(
    Modifier.fillMaxSize().drawWithCache {
        val corner = Offset(if (left) 0f else size.width, 0f)
        val shade = Brush.radialGradient(0f to Color(0xA0000000), 0.5f to Color(0x50000000), 1f to Color.Transparent, center = corner, radius = size.width * 0.42f)
        onDrawBehind { drawRect(shade) }
    },
)

/** A vignette, and shades at the top and bottom for the time and the title. */
@Composable
private fun Shade() = Box(
    Modifier.fillMaxSize().drawWithCache {
        val vignette = Brush.radialGradient(
            0f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color(0x99000000),
            center = Offset(size.width / 2, size.height / 2), radius = maxOf(size.width, size.height) * 0.72f,
        )
        val top = Brush.verticalGradient(0f to Color(0x88000000), 0.22f to Color.Transparent)
        val bottom = Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color(0xB0000000))
        onDrawBehind { drawRect(vignette); drawRect(top); drawRect(bottom) }
    },
)

// --- Artwork: one picture after another ------------------------------------------------------------

@Composable
private fun Artwork(app: AppState, season: SaverSeason, flipped: Boolean, seconds: State<Float>) {
    val repo = app.repository
    val context = LocalContext.current
    val shows = app.settings.screensaverShows.value
    val pictureSeconds = app.settings.screensaverSeconds.value
    val withInfo = app.settings.screensaverInfo.value
    var current by remember { mutableStateOf<ScreensaverPicture?>(null) }
    var empty by remember { mutableStateOf(false) }
    LaunchedEffect(repo, shows) {
        if (repo == null) { empty = true; return@LaunchedEffect }
        var list = batch(repo, shows, season, forMosaic = false)
        if (list.isEmpty()) { empty = true; return@LaunchedEffect }
        var i = 0
        var failedInARow = 0
        while (true) {
            // Through the batch, then a fresh one, so a long evening doesn't go round the same sixty.
            if (i >= list.size) {
                list = batch(repo, shows, season, forMosaic = false).filter { it.id != current?.id }.ifEmpty { list }
                i = 0
            }
            val next = list[i++]
            // Loaded before it's shown, so the cross-fade goes from picture to picture, never to black;
            // one that won't load is passed over.
            val loaded = runCatching {
                context.imageLoader.execute(ImageRequest.Builder(context).data(next.image).build()) is SuccessResult
            }.getOrDefault(false)
            if (!loaded) {
                if (++failedInARow >= list.size) {
                    // None loading (the server gone away): the ribbons, or the last picture, until it's back.
                    if (current == null) empty = true
                    delay(30_000)
                    failedInARow = 0
                }
                continue
            }
            failedInARow = 0
            empty = false
            current = next
            delay(pictureSeconds * 1000L)
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (empty && current == null) {
            dev.mediacenter.jf.ui.theme.CachedBackdrop()
            RibbonBackdrop(Modifier.fillMaxSize())
        }
        Crossfade(current, animationSpec = tween(2_000), label = "screensaver") { picture ->
            if (picture == null) return@Crossfade
            val zoom = remember(picture) { Animatable(1f) }
            LaunchedEffect(picture) { zoom.animateTo(1.1f, tween((pictureSeconds + 2) * 1000, easing = LinearEasing)) }
            AsyncImage(
                picture.image, null, Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value },
                contentScale = ContentScale.Crop,
            )
        }
        // The title on the other side from the time, moving over when it does.
        Crossfade(current to flipped, Modifier.fillMaxSize(), animationSpec = tween(2_000), label = "screensaver title") { (picture, right) ->
            if (picture == null) return@Crossfade
            Box(Modifier.fillMaxSize()) {
                TitleMark(
                    picture, withInfo, right,
                    Modifier.align(if (right) Alignment.BottomEnd else Alignment.BottomStart)
                        .padding(horizontal = 64.dp, vertical = 56.dp).drift(seconds, 2f),
                )
            }
        }
    }
}

/** A title's logo art, or its name in Media Center's type where it has no logo; its details under it. */
@Composable
private fun TitleMark(picture: ScreensaverPicture, withInfo: Boolean, right: Boolean, modifier: Modifier) {
    var logoFailed by remember(picture) { mutableStateOf(picture.logo == null) }
    Column(modifier.fillMaxWidth(0.5f), horizontalAlignment = if (right) Alignment.End else Alignment.Start) {
        if (!logoFailed) {
            AsyncImage(
                picture.logo, picture.title, Modifier.size(420.dp, 150.dp),
                alignment = if (right) Alignment.BottomEnd else Alignment.BottomStart, contentScale = ContentScale.Fit,
                onError = { logoFailed = true },
            )
        } else if (picture.title.isNotEmpty()) {
            WText(
                picture.title, WmcType.Hero.copy(fontWeight = FontWeight.Light, shadow = Legible, textAlign = if (right) TextAlign.End else TextAlign.Start),
                color = Wmc.Text, maxLines = 2,
            )
        }
        if (withInfo && picture.info.isNotEmpty()) {
            WText(picture.info, WmcType.Label.copy(shadow = Legible), Modifier.padding(top = 10.dp), color = Bright, maxLines = 1)
        }
    }
}

// --- Mosaic: a wall of covers ----------------------------------------------------------------------

private const val MosaicRows = 5

@Composable
private fun Mosaic(app: AppState, season: SaverSeason, seconds: State<Float>) {
    val repo = app.repository
    val context = LocalContext.current
    val shows = app.settings.screensaverShows.value
    val pool = remember { mutableStateListOf<ScreensaverPicture>() }
    // Covers swapped in since it came up, by place on the wall (row and column).
    val swapped = remember { mutableStateMapOf<Long, Int>() }
    var empty by remember { mutableStateOf(false) }
    // Posters are tall; music and pictures go in squares. A holiday's titles are posters too.
    val tall = shows in setOf("titles", "movies", "shows")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rowHeight = maxHeight / 3.1f
        val gap = 14.dp
        val tileWidth = if (tall) rowHeight * 2 / 3 else rowHeight
        val density = LocalDensity.current.density
        val stepPx = with(LocalDensity.current) { (tileWidth + gap).toPx() }
        // Wide enough to cover the screen once the wall is tilted.
        val wallWidth = maxWidth * 1.5f
        val perRow = (wallWidth / (tileWidth + gap)).toInt() + 2
        // Alternate rows go opposite ways, each at its own pace (dp a second).
        val speeds = remember { List(MosaicRows) { r -> (if (r % 2 == 0) 1 else -1) * (12f + 5f * ((r * 3) % 4)) } }
        LaunchedEffect(repo, shows) {
            if (repo == null) { empty = true; return@LaunchedEffect }
            val first = batch(repo, shows, season, forMosaic = true)
            if (first.isEmpty()) { empty = true; return@LaunchedEffect }
            pool.addAll(first)
            var since = 0L
            while (true) {
                delay(2_500)
                since += 2_500
                // A fresh batch every ten minutes, keeping the wall to a few hundred covers.
                if (since >= 10 * 60_000L) {
                    since = 0
                    val more = batch(repo, shows, season, forMosaic = true).filter { p -> pool.none { it.id == p.id } }
                    pool.addAll(more)
                    while (pool.size > 240) pool.removeAt(0)
                    swapped.clear()
                }
                // One cover in view changes, loaded first so it cross-fades.
                val row = Random.nextInt(MosaicRows)
                val firstColumn = floor(-seconds.value * speeds[row] * density / stepPx).toInt()
                val column = firstColumn + 2 + Random.nextInt((perRow - 4).coerceAtLeast(1))
                // Not the cover already there, nor one beside it.
                fun at(c: Int) = swapped[place(row, c)] ?: Math.floorMod(c * 5 + row * 3, pool.size)
                val avoid = setOf(at(column - 1), at(column), at(column + 1))
                val pick = (0 until 6).map { Random.nextInt(pool.size) }.firstOrNull { it !in avoid } ?: Random.nextInt(pool.size)
                runCatching { context.imageLoader.execute(ImageRequest.Builder(context).data(pool[pick].image).build()) }
                swapped[place(row, column)] = pick
            }
        }
        if (empty) {
            dev.mediacenter.jf.ui.theme.CachedBackdrop()
            RibbonBackdrop(Modifier.fillMaxSize())
        } else if (pool.isNotEmpty()) {
            Column(
                Modifier.align(Alignment.Center).width(wallWidth)
                    .graphicsLayer { rotationZ = -8f; scaleX = 1.05f; scaleY = 1.05f },
            ) {
                repeat(MosaicRows) { row ->
                    MosaicRow(row, pool, swapped, speeds[row], stepPx, perRow, tileWidth, rowHeight, gap, seconds)
                }
            }
        }
    }
}

private fun place(row: Int, column: Int) = row.toLong() shl 32 or (column.toLong() and 0xFFFFFFFFL)

/** One row of the wall, sliding at [speed] dp a second; its covers move along one place as it goes. */
@Composable
private fun MosaicRow(
    row: Int, pool: List<ScreensaverPicture>, swapped: Map<Long, Int>, speed: Float, stepPx: Float, perRow: Int,
    tileWidth: Dp, rowHeight: Dp, gap: Dp, seconds: State<Float>,
) {
    val density = LocalDensity.current.density
    // Places slid past: changes once every few seconds, so the row recomposes only then.
    val first by remember(stepPx) { derivedStateOf { floor(-seconds.value * speed * density / stepPx).toInt() } }
    Box(
        Modifier.fillMaxWidth().height(rowHeight + gap).offset {
            val slid = -seconds.value * speed * density / stepPx
            IntOffset((-(slid - floor(slid)) * stepPx).toInt(), 0)
        },
    ) {
        for (k in 0 until perRow) {
            val column = first + k
            // Each tile belongs to its place on the wall, so moving along a place only moves it; it
            // cross-fades only when its cover is swapped.
            key(column) {
                // Neighbours, along the row and across, are five and three apart in the pool, so a cover rarely sits beside itself.
                val index = swapped[place(row, column)] ?: Math.floorMod(column * 5 + row * 3, pool.size)
                val picture = pool[index.coerceIn(0, pool.size - 1)]
                Box(Modifier.offset { IntOffset(((column - first) * stepPx).toInt(), 0) }.size(tileWidth, rowHeight)) {
                    Crossfade(picture, animationSpec = tween(1_200), label = "mosaic cover") { p ->
                        Cover(p.image, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** A cover on the wall: cropped to its tile, rounded, with a thin glassy rim and a sheen across the top. */
@Composable
private fun Cover(image: String, modifier: Modifier) {
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.clip(shape).background(Color(0xFF0B1A33)).border(1.dp, Color(0x33FFFFFF), shape)) {
        AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val sheen = Brush.verticalGradient(0f to Color(0x30FFFFFF), 0.35f to Color.Transparent, 1f to Color(0x40000000))
                onDrawBehind { drawRect(sheen) }
            },
        )
    }
}

// --- The time ----------------------------------------------------------------------------------------

/** The time and date (and the holiday's greeting), and the song while music plays. */
@Composable
private fun ClockAndSong(app: AppState, greeting: String?, left: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val np by app.playback.nowPlaying.collectAsState()
    val song = np?.takeIf { !it.isVideo }?.item
    Column(modifier, horizontalAlignment = if (left) Alignment.Start else Alignment.End) {
        WText(formatTime(Date(now), context), WmcType.Hero.copy(fontWeight = FontWeight.Light, shadow = Legible), color = Wmc.Text)
        WText(java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL).format(Date(now)).lowercase(), WmcType.Label.copy(shadow = Legible), color = Bright)
        greeting?.let { WText(it, WmcType.Label.copy(shadow = Legible), Modifier.padding(top = 4.dp), color = Wmc.Accent) }
        song?.let {
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.Music, size = 16.dp, color = Wmc.Accent)
                WText(listOfNotNull(it.name, it.albumArtist).joinToString("  ·  "), WmcType.Label.copy(shadow = Legible), Modifier.padding(start = 8.dp), color = Bright)
            }
        }
    }
}

// --- What it shows -----------------------------------------------------------------------------------

/**
 * A batch of pictures, shuffled: backdrops (with logos) for the artwork style, covers for the
 * mosaic. A holiday's own titles take over where the library has a handful; otherwise the usual.
 */
private suspend fun batch(repo: MediaRepository, shows: String, season: SaverSeason, forMosaic: Boolean): List<ScreensaverPicture> =
    runCatching {
        val holiday = season.titles?.let { holidayTitles(repo, it, forMosaic) }.orEmpty()
        // The wall shows dozens at once, so it needs more of them to go holiday-only.
        when {
            holiday.size >= if (forMosaic) 18 else 6 -> holiday.shuffled()
            // Only a few: they come round three times as often as the rest.
            holiday.isNotEmpty() -> (holiday + holiday + holiday + usual(repo, shows, forMosaic).filter { p -> holiday.none { it.id == p.id } }).shuffled()
            else -> usual(repo, shows, forMosaic)
        }
    }.getOrDefault(emptyList())

private suspend fun usual(repo: MediaRepository, shows: String, forMosaic: Boolean): List<ScreensaverPicture> {
    val titleTypes = when (shows) {
        "movies" -> listOf("Movie")
        "shows" -> listOf("Series")
        "titles", "both", "all" -> listOf("Movie", "Series")
        else -> emptyList()
    }
    val titles = if (titleTypes.isEmpty()) emptyList() else titles(repo, ItemQuery(includeItemTypes = titleTypes), forMosaic)
    val music = when {
        shows != "music" && shows != "all" -> emptyList()
        // The mosaic has album covers; the artwork style, artists' pictures with their logos.
        forMosaic -> repo.items(ItemQuery(includeItemTypes = listOf("MusicAlbum"), sortBy = "Random", limit = 60, hasImages = "Primary"))
            .mapNotNull { a -> repo.posterUrl(a, 400)?.let { ScreensaverPicture(a.id, it, null, a.name.orEmpty(), "") } }
        else -> repo.items(ItemQuery(includeItemTypes = listOf("MusicArtist"), hasImages = "Backdrop", sortBy = "Random", limit = 40, fields = "Genres"))
            .mapNotNull { a -> repo.backdropUrl(a, 1080)?.let { ScreensaverPicture(a.id, it, logoUrl(repo, a), a.name.orEmpty(), info(a)) } }
    }
    val photos = if (shows != "pictures" && shows != "both" && shows != "all") emptyList() else {
        repo.items(ItemQuery(includeItemTypes = listOf("Photo"), sortBy = "Random", limit = 60)).mapNotNull { photo ->
            repo.imageUrl(photo.id, ImageKind.Primary, photo.imageTags["Primary"], if (forMosaic) 400 else 1080)
                ?.let { ScreensaverPicture(photo.id, it, null, "", "") }
        }
    }
    return (titles + music + photos).shuffled()
}

/** Films and shows matching [query]: backdrops with logos for the artwork style, posters for the mosaic. */
private suspend fun titles(repo: MediaRepository, query: ItemQuery, forMosaic: Boolean): List<ScreensaverPicture> =
    repo.items(query.copy(hasImages = if (forMosaic) "Primary" else "Backdrop", sortBy = "Random", limit = 60, fields = "Genres"))
        .mapNotNull { item ->
            val image = if (forMosaic) repo.posterUrl(item, 480) else repo.backdropUrl(item, 1080)
            image?.let { ScreensaverPicture(item.id, it, logoUrl(repo, item), item.name.orEmpty(), info(item)) }
        }

/** The holiday's films and shows: tagged for it, in its genres, or named for it. */
private suspend fun holidayTitles(repo: MediaRepository, h: HolidayTitles, forMosaic: Boolean): List<ScreensaverPicture> {
    val base = ItemQuery(includeItemTypes = listOf("Movie", "Series"))
    return listOfNotNull(
        h.tags?.let { base.copy(tags = it) },
        h.genres?.let { base.copy(genres = it) },
        h.nameHas?.let { base.copy(searchTerm = it) },
    ).flatMap { runCatching { titles(repo, it, forMosaic) }.getOrDefault(emptyList()) }.distinctBy { it.id }
}

/** "2003  ·  PG  ·  comedy, family" */
private fun info(item: BaseItem): String =
    listOfNotNull(
        item.productionYear?.toString(),
        item.officialRating?.takeIf { it.isNotBlank() },
        item.genres.take(2).joinToString(", ").lowercase().takeIf { it.isNotEmpty() },
    ).joinToString("  ·  ")

private fun logoUrl(repo: MediaRepository, item: BaseItem): String? =
    item.imageTags["Logo"]?.let { repo.imageUrl(item.id, ImageKind.Logo, it, 300) }
