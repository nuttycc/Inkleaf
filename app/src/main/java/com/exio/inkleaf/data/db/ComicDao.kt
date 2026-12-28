package com.exio.inkleaf.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 数据访问接口：只写方法签名 + SQL 注解，实现由 Room 在编译期生成（KSP）。
 *
 * 两个约定：
 * - 返回 Flow 的查询是"订阅"：表里数据一变，Flow 自动发出新列表，UI 跟着刷新
 * - suspend 方法 Room 自动切到后台线程执行，调用方不需要 withContext
 */
@Dao
interface ComicDao {
    @Query("SELECT * FROM comics WHERE isDraft = 0 ORDER BY lastReadAt DESC, addedAt DESC")
    fun observeAll(): Flow<List<ComicEntity>>

    @Query("SELECT * FROM comics WHERE id = :id") suspend fun getById(id: Long): ComicEntity?

    @Query("SELECT * FROM comics WHERE uri = :uri") suspend fun getByUri(uri: String): ComicEntity?

    // A relocated link or an owned document can have a stable fileKey unrelated to its current URI.
    @Query("SELECT uri FROM comics WHERE folderId IS NULL AND uri LIKE 'content://%'")
    suspend fun getStandaloneDocumentUris(): List<String>

    @Query(
        "SELECT * FROM comics WHERE folderId IS NULL AND sourceType = :type AND (:allBooks OR isMissing = 1)"
    )
    suspend fun standaloneArchives(type: BookSourceType, allBooks: Boolean): List<ComicEntity>

    @Query("SELECT * FROM comics WHERE fileKey = :fileKey")
    suspend fun getByFileKey(fileKey: String): ComicEntity?

    // Two hits are enough to establish that the digest alone is ambiguous.
    @Query("SELECT * FROM comics WHERE archiveContentKey = :contentKey LIMIT 2")
    suspend fun findArchiveCopies(contentKey: String): List<ComicEntity>

    @Query("SELECT * FROM comics WHERE fileKey IN (:fileKeys)")
    suspend fun getByFileKeys(fileKeys: List<String>): List<ComicEntity>

    /** 返回新插入行的自增 id；重复时返回 -1 */
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(comic: ComicEntity): Long

    @Query(
        "UPDATE comics SET lastReadChapterIndex = :chapterIndex, lastReadPage = :page, lastReadPageId = :pageId, lastReadAt = :time WHERE id = :id"
    )
    suspend fun updateProgress(
        id: Long,
        chapterIndex: Int,
        page: Int,
        time: Long,
        pageId: String? = null,
    )

    @Query(
        "UPDATE comics SET lastReadChapterIndex = 0, lastReadPage = :page, lastReadPageId = :pageId, lastReadAt = :time WHERE id = :id"
    )
    suspend fun updateAlbumProgress(id: Long, page: Int, pageId: String?, time: Long)

    /** Preserve the last read time even when a scan must anchor a legacy position. */
    @Query(
        "UPDATE comics SET lastReadChapterIndex = :chapterIndex, lastReadPageId = :pageId WHERE id = :id"
    )
    suspend fun remapPdfProgress(id: Long, chapterIndex: Int, pageId: String)

    @Query("UPDATE comics SET groupId = :groupId WHERE id = :id")
    suspend fun updateGroup(id: Long, groupId: Long?)

    @Query("UPDATE comics SET pageCount = :pageCount WHERE id = :id")
    suspend fun updatePageCount(id: Long, pageCount: Int)

    @Query("DELETE FROM comics WHERE id = :id") suspend fun deleteById(id: Long)

    @Query("SELECT * FROM comics WHERE folderId = :folderId")
    suspend fun getByFolderId(folderId: Long): List<ComicEntity>

    /** IGNORE：撞 fileKey/uri 唯一索引时静默跳过该行而不是抛异常—— 扫描不依赖返回值，让唯一索引成为真正的"兜底"而非崩溃点 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(comics: List<ComicEntity>): List<Long>

    @Query("UPDATE comics SET isMissing = :missing WHERE id IN (:ids)")
    suspend fun setMissing(ids: List<Long>, missing: Boolean)

    @Query("UPDATE comics SET folderId = NULL, isMissing = 1 WHERE folderId = :folderId")
    suspend fun detachFolder(folderId: Long)

    @Query("UPDATE comics SET folderId = :folderId, uri = :uri, isMissing = 0 WHERE id = :id")
    suspend fun reconnect(id: Long, folderId: Long?, uri: String)

    @Query("UPDATE comics SET onShelf = :value WHERE id = :id")
    suspend fun setOnShelf(id: Long, value: Boolean)

    @Query(
        "UPDATE comics SET onShelf = 1 WHERE folderId = :folderId AND isMissing = 0 AND onShelf = 0"
    )
    suspend fun shelveFolder(folderId: Long): Int

    @Query("UPDATE comics SET updatedAt = :now WHERE id = :id")
    suspend fun markUpdated(id: Long, now: Long)

    /** 只更新封面，不动 pageCount（页数留给首次打开时回填） */
    @Query("UPDATE comics SET coverPath = :coverPath WHERE id = :id")
    suspend fun updateCover(id: Long, coverPath: String?)

    @Query("UPDATE comics SET coverPath = :coverPath, coverPageId = :coverPageId WHERE id = :id")
    suspend fun updateAlbumCover(id: Long, coverPath: String?, coverPageId: String?)

    @Query("UPDATE comics SET uri = :uri, fileKey = :fileKey WHERE id = :id")
    suspend fun updateIdentity(id: Long, uri: String, fileKey: String)

    @Query(
        """UPDATE comics SET uri = :uri, sourceType = 'IMPORTED_ARCHIVE', archiveContentKey = :contentKey,
               folderId = NULL, isMissing = 0, pageCount = :pageCount WHERE id = :id"""
    )
    suspend fun updateImportedIdentity(
        id: Long,
        uri: String,
        contentKey: String,
        pageCount: Int,
    ): Int

    @Query(
        """UPDATE comics SET archiveContentKey = :contentKey
           WHERE id = :id AND uri = :uri AND sourceType = 'IMPORTED_ARCHIVE'
           AND archiveContentKey IS NULL"""
    )
    suspend fun rememberArchiveContentKey(id: Long, uri: String, contentKey: String)

    @Query(
        """UPDATE comics SET
               title = :title,
               pageCount = :pageCount,
               lastReadChapterIndex = 0,
               lastReadPage = :lastReadPage,
               lastReadPageId = :lastReadPageId,
               coverPageId = :coverPageId,
               isMissing = 0,
               isDraft = 0
           WHERE id = :id"""
    )
    suspend fun updateAlbumMetadata(
        id: Long,
        title: String,
        pageCount: Int,
        lastReadPage: Int,
        lastReadPageId: String?,
        coverPageId: String?,
    )

    @Query("SELECT * FROM comics WHERE sourceType = :sourceType")
    suspend fun getBySourceType(sourceType: BookSourceType): List<ComicEntity>

    /** 自动生成的封面只能填补当前快照里的空位/失效路径；如果用户已经手动 换了封面，coverPath 会改变，这次 UPDATE 就不会覆盖用户选择。 */
    @Query(
        """UPDATE comics SET coverPath = :coverPath
           WHERE id = :id
           AND (
               (:expectedCoverPath IS NULL AND coverPath IS NULL)
               OR coverPath = :expectedCoverPath
           )"""
    )
    suspend fun updateCoverIfUnchanged(
        id: Long,
        expectedCoverPath: String?,
        coverPath: String?,
    ): Int

    @Query("SELECT * FROM comics WHERE coverPath IS NULL AND isMissing = 0 AND isDraft = 0")
    suspend fun getComicsWithoutCover(): List<ComicEntity>
}
