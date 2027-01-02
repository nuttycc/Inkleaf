package com.exio.inkleaf.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** 收藏的一页漫画。imagePath / thumbnailPath 指向应用私有 filesDir 下的用户数据， 不是可丢弃缓存。 */
@Entity(
    tableName = "favorite_pages",
    indices =
        [
            Index(value = ["sourceFileKey", "pageIndex"]),
            Index(value = ["sourceFileKey", "pageIdentity"], unique = true),
            Index(value = ["sourceComicId"]),
        ],
)
@kotlinx.serialization.Serializable
data class FavoritePageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceComicId: Long,
    val sourceFileKey: String,
    val sourceTitle: String,
    val pageIndex: Int,
    /** Stable source-specific page identity; null means this legacy snapshot cannot be remapped. */
    val pageIdentity: String? = null,
    val pageCount: Int,
    val imagePath: String,
    val thumbnailPath: String?,
    val addedAt: Long,
)
