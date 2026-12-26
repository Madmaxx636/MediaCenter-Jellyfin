package dev.mediacenter.jf.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import dev.mediacenter.jf.AppState
import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.Chapter
import dev.mediacenter.jf.data.ItemQuery
import dev.mediacenter.jf.data.MediaRepository
import dev.mediacenter.jf.ui.LibraryDest
import dev.mediacenter.jf.ui.Pivot
import dev.mediacenter.jf.ui.PivotLayout
import dev.mediacenter.jf.ui.components.FocusBox
import dev.mediacenter.jf.ui.components.WText
import dev.mediacenter.jf.ui.components.formatDuration
import dev.mediacenter.jf.ui.theme.Wmc
import dev.mediacenter.jf.ui.theme.WmcType

val BaseItem.isAudiobook get() = type == "AudioBook"

private val Books = listOf("AudioBook")

/** The audiobook library: by title, by author, newest, and the ones being listened to. */
fun audiobookLibrary(view: BaseItem) = LibraryDest(
    view.name ?: "audiobooks", view,
    listOf(
        Pivot("title") { it.items(ItemQuery(view.id, Books)) },
        Pivot("author", layout = PivotLayout.Text) { repo ->
            repo.items(ItemQuery(view.id, Books)).mapNotNull(::author).distinct().sortedBy { it.lowercase() }
                .map { BaseItem(id = "author-$it", name = it, type = "BookAuthor") }
        },
        Pivot("date added") { it.items(ItemQuery(view.id, Books, sortBy = "DateCreated", descending = true)) },
        Pivot("in progress") { it.items(ItemQuery(view.id, Books, filters = "IsResumable", sortBy = "DatePlayed", descending = true)) },
    ),
)

fun author(book: BaseItem): String? = (book.albumArtist ?: book.artists.firstOrNull())?.takeIf { it.isNotBlank() }

/** One author's audiobooks. */
fun booksBy(name: String, view: BaseItem?) = LibraryDest(name, view, listOf(
    Pivot("title") { repo -> repo.items(ItemQuery(view?.id, Books)).filter { author(it) == name } },
))

/**
 * What plays when [book] does: a book kept as a file for each part carries on through the rest of them
 * (they share an album name and a folder); a book in a single file plays by itself.
 */
suspend fun bookQueue(repo: MediaRepository, book: BaseItem): List<BaseItem> {
    // Lists don't say which folder a book is in; the book itself does.
    val folder = book.parentId ?: runCatching { repo.item(book.id) }.getOrNull()?.parentId ?: return listOf(book)
    val album = book.album ?: return listOf(book)
    val parts = runCatching {
        repo.items(ItemQuery(folder, Books, recursive = false, sortBy = "ParentIndexNumber,IndexNumber,SortName"))
    }.getOrDefault(emptyList()).filter { it.album == album }
    return parts.dropWhile { it.id != book.id }.ifEmpty { listOf(book) }
}

/** A book's chapters: OK starts from one. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ChapterList(app: AppState, chapters: List<Chapter>, onPlay: (Chapter) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().focusRestorer(), verticalArrangement = Arrangement.spacedBy(2.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
    ) {
        itemsIndexed(chapters) { i, chapter ->
            FocusBox(onClick = { onPlay(chapter) }, fill = true, scale = 1.01f, corner = 3.dp, modifier = Modifier.fillMaxWidth().height(36.dp)) { f ->
                Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    WText("${i + 1}", WmcType.Label, Modifier.width(44.dp), color = if (f) Wmc.Text else Wmc.TextFaint)
                    WText(chapter.name ?: "chapter ${i + 1}", WmcType.Label, Modifier.weight(1f), color = if (f) Wmc.Text else Wmc.TextDim)
                    WText(formatDuration(chapter.startMs), WmcType.Caption, color = if (f) Wmc.Text else Wmc.TextFaint)
                }
            }
        }
    }
}
