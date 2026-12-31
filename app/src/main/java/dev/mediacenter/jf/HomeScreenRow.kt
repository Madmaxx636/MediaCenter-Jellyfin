package dev.mediacenter.jf

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.MediaRepository
import dev.mediacenter.jf.data.thumbUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The TV's home screen "Continue watching" row (Android's Watch Next): films and episodes left part
 * way through, and the next episode of shows being watched, for whoever is signed in. Choosing one
 * there opens Media Center and carries on playing it (see [link]). Android 8 and later.
 *
 * Something removed from the row on the home screen stays off it until it's watched some more.
 */
object HomeScreenRow {
    private const val Scheme = "mediacenter"
    private val lock = Mutex()

    /** Puts the row in step with [repo]'s user (or empties it: signed out, the demo, or [enabled] off). */
    suspend fun refresh(context: Context, repo: MediaRepository?, serverId: String?, userId: String?, enabled: Boolean) {
        if (Build.VERSION.SDK_INT < 26) return
        lock.withLock {
            withContext(Dispatchers.IO) {
                runCatching { update(context.applicationContext, repo?.takeIf { enabled && !it.isDemo && serverId != null && userId != null }, serverId, userId) }
                    .onFailure { AppLog.w("HomeRow", "Couldn't update the home screen row: ${it.message}") }
            }
        }
    }

    /** The link a home screen card opens: the item, and the server and user it belongs to. */
    data class Link(val itemId: String, val serverId: String, val userId: String)

    fun link(intent: Intent?): Link? {
        val uri = intent?.data?.takeIf { it.scheme == Scheme && it.host == "play" } ?: return null
        val itemId = uri.lastPathSegment ?: return null
        return Link(itemId, uri.getQueryParameter("server") ?: return null, uri.getQueryParameter("user") ?: return null)
    }

    @RequiresApi(26)
    private suspend fun update(context: Context, repo: MediaRepository?, serverId: String?, userId: String?) {
        val resolver = context.contentResolver
        val prefs = context.getSharedPreferences("home_row", Context.MODE_PRIVATE)
        // Only this app's own rows come back from the query.
        val existing = mutableMapOf<String, Pair<Long, Boolean>>()
        resolver.query(
            WatchNextPrograms.CONTENT_URI,
            arrayOf(WatchNextPrograms._ID, WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, WatchNextPrograms.COLUMN_BROWSABLE),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val key = c.getString(1) ?: continue
                existing[key] = c.getLong(0) to (c.getInt(2) != 0)
            }
        }
        // Taken off the row on the home screen: remembered (with how far in it was), so it isn't put back.
        val dismissed = prefs.getStringSet("dismissed", emptySet()).orEmpty().associate { it.substringBeforeLast('@') to it.substringAfterLast('@') }.toMutableMap()

        val wanted = if (repo == null) emptyList() else {
            // If the server can't be asked, this stops here and the row stays as it was.
            val resume = repo.resume().filter { it.type == "Movie" || it.type == "Episode" || it.type == "Video" }
            val next = repo.nextUp(limit = 12).filter { n -> resume.none { it.id == n.id } }
            resume.map { it to true } + next.map { it to false }
        }.take(20)

        // Next episodes go after what's part way through: the home screen orders the row by when each was last watched.
        val oldest = wanted.filter { it.second }.mapNotNull { lastPlayed(it.first) }.minOrNull() ?: System.currentTimeMillis()
        val keep = mutableSetOf<String>()
        wanted.forEachIndexed { i, (item, continuing) ->
            val key = "$serverId/$userId/${item.id}"
            val position = item.userData?.playbackPositionTicks ?: 0
            existing[key]?.let { (_, browsable) -> if (!browsable) dismissed[key] = position.toString() }
            // Watched some more since it was taken off: back on.
            if (dismissed[key]?.let { it == position.toString() } == true) return@forEachIndexed
            dismissed.remove(key)
            val engaged = if (continuing) lastPlayed(item) ?: (oldest - i * 60_000L) else oldest - (i + 1) * 60_000L
            val values = values(repo!!, item, continuing, key, serverId!!, userId!!, engaged)
            val row = existing[key]
            if (row != null) resolver.update(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, row.first), values, null, null)
            else resolver.insert(WatchNextPrograms.CONTENT_URI, values)
            keep += key
        }
        existing.filterKeys { it !in keep }.forEach { (_, row) -> resolver.delete(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, row.first), null, null) }
        // Forget dismissals for things no longer on the server's lists.
        val current = wanted.map { (item, _) -> "$serverId/$userId/${item.id}" }.toSet()
        prefs.edit { putStringSet("dismissed", dismissed.filterKeys { it in current || repo == null }.map { (k, v) -> "$k@$v" }.toSet()) }
    }

    private fun lastPlayed(item: BaseItem) = item.userData?.lastPlayedDate?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }

    @RequiresApi(26)
    private fun values(repo: MediaRepository, item: BaseItem, continuing: Boolean, key: String, serverId: String, userId: String, engaged: Long) = ContentValues().apply {
        val episode = item.type == "Episode"
        put(WatchNextPrograms.COLUMN_TYPE, if (episode) WatchNextPrograms.TYPE_TV_EPISODE else WatchNextPrograms.TYPE_MOVIE)
        put(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, if (continuing) WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else WatchNextPrograms.WATCH_NEXT_TYPE_NEXT)
        put(WatchNextPrograms.COLUMN_TITLE, if (episode) item.seriesName ?: item.name else item.name)
        if (episode) {
            put(WatchNextPrograms.COLUMN_EPISODE_TITLE, item.name)
            item.parentIndexNumber?.let { put(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, it.toString()) }
            item.indexNumber?.let { put(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, it.toString()) }
        }
        item.overview?.let { put(WatchNextPrograms.COLUMN_SHORT_DESCRIPTION, it.take(300)) }
        item.productionYear?.let { put(WatchNextPrograms.COLUMN_RELEASE_DATE, it.toString()) }
        repo.thumbUrl(item, 540)?.let {
            put(WatchNextPrograms.COLUMN_POSTER_ART_URI, it)
            put(WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, WatchNextPrograms.ASPECT_RATIO_16_9)
        }
        item.runTimeTicks?.let { put(WatchNextPrograms.COLUMN_DURATION_MILLIS, (it / BaseItem.TicksPerMs).toInt()) }
        if (continuing) put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, ((item.userData?.playbackPositionTicks ?: 0) / BaseItem.TicksPerMs).toInt())
        put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, engaged)
        put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, key)
        val uri = Uri.Builder().scheme(Scheme).authority("play").appendPath(item.id)
            .appendQueryParameter("server", serverId).appendQueryParameter("user", userId).build()
        put(WatchNextPrograms.COLUMN_INTENT_URI, Intent(Intent.ACTION_VIEW, uri).setPackage(BuildConfig.APPLICATION_ID).toUri(Intent.URI_INTENT_SCHEME))
    }
}
