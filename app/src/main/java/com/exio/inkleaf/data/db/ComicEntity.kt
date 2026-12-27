package com.exio.inkleaf.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A library item survives removal from the shelf, including its progress and bookmarks. */
@Entity(
    tableName = "comics",
    indices =
        [
            // fileKey 是漫画文件身份；uri 只是当前可用于打开文件的 SAF 地址
            Index(value = ["fileKey"], unique = true),
            Index(value = ["uri"], unique = true),
            Index(value = ["groupId"]),
            // Two independently linked books can be converted from identical files.
            Index(value = ["archiveContentKey"]),
        ],
)
@kotlinx.serialization.Serializable
data class ComicEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uri: String, // 外部 SAF Uri 或应用自有副本的 file Uri
    val fileKey: String, // 稳定文件身份：同一文件跨链接与导入不重复入库
    val title: String, // 文件名去掉扩展名
    val pageCount: Int = 0, // 0 = 还没成功打开过，首次打开后回填真实总页数
    val lastReadChapterIndex: Int = 0, // 阅读进度：章节索引（单文件漫画固定为 0）
    val lastReadPage: Int = 0, // 阅读进度：章节内页索引（从 0 开始）
    val coverPath: String? = null, // 封面文件绝对路径，null = 还没生成
    val addedAt: Long, // 添加时间戳（毫秒）
    val lastReadAt: Long = 0, // 最近阅读时间，书架按它倒序排
    val folderId: Long? = null, // 来自哪个库目录；null = 手动添加（不参与扫描同步）
    val groupId: Long? = null, // 用户自定义分组；null = 未分组
    val isMissing: Boolean = false, // 扫描发现文件消失 → true；文件找回 → false
    val sourceType: BookSourceType = BookSourceType.EXTERNAL_ARCHIVE,
    /** Album page UUID or PDF bookmark identity; older PDF progress has only an index. */
    val lastReadPageId: String? = null,
    /** Album page selected as the shelf cover; null for non-album books. */
    val coverPageId: String? = null,
    /** Hidden until album pages and metadata have been committed successfully. */
    val isDraft: Boolean = false,
    @ColumnInfo(defaultValue = "1") val onShelf: Boolean = true,
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = 0,
    /** Local digest of the owned bytes. Backups recompute this from the payload on restore. */
    @kotlinx.serialization.Transient val archiveContentKey: String? = null,
)
