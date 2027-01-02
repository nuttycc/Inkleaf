package com.exio.inkleaf.data.backup

import com.exio.inkleaf.data.db.AlbumPageEntity
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.FavoritePageEntity
import com.exio.inkleaf.plugin.OnlineComicRecord
import com.exio.inkleaf.plugin.OnlinePageFavorite
import java.io.File

/** v1–v3 assign data/N by manifest order, including files that merge will skip as duplicates. */
internal class BackupFileLayout(
    val comics: List<ComicEntity>,
    val pages: List<AlbumPageEntity>,
    val favorites: List<FavoritePageEntity>,
    val online: List<OnlineComicRecord>,
) {
    val archives = comics.filter { it.sourceType == BookSourceType.IMPORTED_ARCHIVE }
    val count = archives.size + pages.size + favorites.size + online.sumOf { it.pageFavorites.size }

    private inline fun forEachFile(
        archive: (ComicEntity) -> Unit,
        page: (AlbumPageEntity) -> Unit,
        favorite: (FavoritePageEntity) -> Unit,
        onlineFavorite: (OnlinePageFavorite) -> Unit,
    ) {
        archives.forEach(archive)
        pages.forEach(page)
        favorites.forEach(favorite)
        online.forEach { it.pageFavorites.forEach(onlineFavorite) }
    }

    fun <T> payloads(
        archive: (ComicEntity) -> T,
        page: (AlbumPageEntity) -> T,
        favorite: (FavoritePageEntity) -> T,
        onlineFavorite: (OnlinePageFavorite) -> T,
    ): List<T> =
        buildList(count) {
            forEachFile(
                archive = { add(archive(it)) },
                page = { add(page(it)) },
                favorite = { add(favorite(it)) },
                onlineFavorite = { add(onlineFavorite(it)) },
            )
            check(size == count)
        }

    class StagedFiles(
        val archives: Map<Long, File>,
        val pages: List<Pair<AlbumPageEntity, File>>,
        val favorites: List<Pair<FavoritePageEntity, File>>,
        val onlineFavorites: List<File>,
    )

    suspend fun stage(read: suspend (index: Int, archive: ComicEntity?) -> File): StagedFiles {
        val copies = linkedMapOf<Long, File>()
        val albumPages = mutableListOf<Pair<AlbumPageEntity, File>>()
        val localFavorites = mutableListOf<Pair<FavoritePageEntity, File>>()
        val onlineFavorites = mutableListOf<File>()
        var index = 0
        suspend fun next(archive: ComicEntity? = null) = read(index++, archive)

        forEachFile(
            archive = { copies[it.id] = next(it) },
            page = { albumPages += it to next() },
            favorite = { localFavorites += it to next() },
            onlineFavorite = { onlineFavorites += next() },
        )
        check(index == count)
        return StagedFiles(copies, albumPages, localFavorites, onlineFavorites)
    }

    companion object {
        const val MANIFEST = "inkleaf.json"
        const val COMPLETE = "complete"

        fun entryName(index: Int) = "data/$index"
    }
}
