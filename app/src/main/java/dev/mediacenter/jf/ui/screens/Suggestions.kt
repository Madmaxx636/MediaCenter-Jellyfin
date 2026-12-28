package dev.mediacenter.jf.ui.screens

import dev.mediacenter.jf.data.BaseItem
import dev.mediacenter.jf.data.ItemQuery
import dev.mediacenter.jf.data.MediaRepository
import dev.mediacenter.jf.ui.LibraryDest
import dev.mediacenter.jf.ui.Pivot

/** The last few different films watched, newest first. */
suspend fun watchedMovies(repo: MediaRepository): List<BaseItem> =
    repo.items(ItemQuery(includeItemTypes = listOf("Movie"), filters = "IsPlayed", sortBy = "DatePlayed", descending = true, limit = 6))

/** The last few different shows an episode was watched of, newest first. */
suspend fun watchedShows(repo: MediaRepository): List<BaseItem> =
    repo.items(ItemQuery(includeItemTypes = listOf("Episode"), filters = "IsPlayed", sortBy = "DatePlayed", descending = true, limit = 80))
        .mapNotNull { e -> e.seriesId?.let { BaseItem(id = it, name = e.seriesName, type = "Series") } }.distinctBy { it.id }.take(6)

/** "Because you watched": a tab for each of [watched], with what's like it and not yet seen. */
fun suggestionsFor(view: BaseItem, watched: List<BaseItem>) = LibraryDest(
    "because you watched", view,
    watched.map { title ->
        Pivot(dev.mediacenter.jf.data.Lang.name((title.name ?: "").lowercase())) { repo ->
            val like = repo.similar(title.id).filter { it.id != title.id }.distinctBy { it.id }
            // Everything like it seen already: better those than an empty page.
            like.filter { it.userData?.played != true }.ifEmpty { like }
        }
    },
)
