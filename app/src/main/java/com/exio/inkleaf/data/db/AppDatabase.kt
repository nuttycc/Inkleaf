package com.exio.inkleaf.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Preserve user data from v16 onward. Missing migration paths must not silently wipe it. */
@Database(
    entities =
        [
            ComicEntity::class,
            ChapterEntity::class,
            LibraryFolderEntity::class,
            LibraryExclusionEntity::class,
            FavoritePageEntity::class,
            ComicGroupEntity::class,
            OnlineComicGroupEntity::class,
            AlbumPageEntity::class,
            BookmarkEntity::class,
            ReadingSessionEntity::class,
        ],
    // v16 retired the enhancement schema. Only earlier development versions may be rebuilt.
    // v17 persists comics explicitly excluded from directory scans.
    // v18 keeps custom group membership for online shelf comics alongside local groups.
    // v19: preserve every existing shelf entry. Only future discoveries start off the shelf.
    // v20 tracks unread additions by PDF file, independently of the book's last read time.
    // v21 preserves PDF bookmark and history identities when a series changes document providers.
    // v22 keeps the digest of converted archives separate from their original library identity.
    // v23 stores stable page identities for local favorite snapshots.
    version = 23,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun comicDao(): ComicDao

    abstract fun chapterDao(): ChapterDao

    abstract fun libraryFolderDao(): LibraryFolderDao

    abstract fun libraryExclusionDao(): LibraryExclusionDao

    abstract fun favoriteDao(): FavoriteDao

    abstract fun comicGroupDao(): ComicGroupDao

    abstract fun onlineComicGroupDao(): OnlineComicGroupDao

    abstract fun albumPageDao(): AlbumPageDao

    abstract fun bookmarkDao(): BookmarkDao

    abstract fun readingSessionDao(): ReadingSessionDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance
                ?: synchronized(this) {
                    instance
                        ?: Room.databaseBuilder(
                                // 必须 applicationContext：数据库活得比任何页面都久，
                                // 持有 Activity 的 context 会造成内存泄漏
                                context.applicationContext,
                                AppDatabase::class.java,
                                "comic_reader.db",
                            )
                            .addMigrations(
                                MIGRATION_16_17,
                                MIGRATION_17_18,
                                MIGRATION_18_19,
                                MIGRATION_19_20,
                                MIGRATION_20_21,
                                MIGRATION_21_22,
                                MIGRATION_22_23,
                            )
                            .fallbackToDestructiveMigrationFrom(
                                dropAllTables = true,
                                startVersions = IntArray(15) { it + 1 },
                            )
                            .build()
                            .also { instance = it }
                }

        private val MIGRATION_21_22 =
            object : Migration(21, 22) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE comics ADD COLUMN archiveContentKey TEXT")
                    // No file or provider I/O during upgrade. Converted links are pinned lazily.
                    db.execSQL(
                        "UPDATE comics SET archiveContentKey = fileKey " +
                            "WHERE sourceType = 'IMPORTED_ARCHIVE' AND fileKey GLOB 'archive:*'"
                    )
                    db.execSQL(
                        "CREATE INDEX index_comics_archiveContentKey ON comics (archiveContentKey)"
                    )
                }
            }

        private val MIGRATION_22_23 =
            object : Migration(22, 23) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE favorite_pages ADD COLUMN pageIdentity TEXT")
                    db.execSQL("DROP INDEX IF EXISTS index_favorite_pages_sourceFileKey_pageIndex")
                    db.execSQL(
                        "CREATE INDEX index_favorite_pages_sourceFileKey_pageIndex " +
                            "ON favorite_pages (sourceFileKey, pageIndex)"
                    )
                    db.execSQL(
                        "CREATE UNIQUE INDEX index_favorite_pages_sourceFileKey_pageIdentity " +
                            "ON favorite_pages (sourceFileKey, pageIdentity)"
                    )
                }
            }

        private val MIGRATION_20_21 =
            object : Migration(20, 21) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE chapters ADD COLUMN pageToken TEXT")
                }
            }

        private val MIGRATION_19_20 =
            object : Migration(19, 20) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE chapters ADD COLUMN isNew INTEGER NOT NULL DEFAULT 0")
                }
            }

        private val MIGRATION_18_19 =
            object : Migration(18, 19) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE comics ADD COLUMN onShelf INTEGER NOT NULL DEFAULT 1")
                    db.execSQL("ALTER TABLE comics ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                }
            }

        private val MIGRATION_17_18 =
            object : Migration(17, 18) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `online_comic_groups` (" +
                            "`pluginId` TEXT NOT NULL, " +
                            "`sourceId` TEXT NOT NULL, " +
                            "`groupId` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`pluginId`, `sourceId`))"
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_online_comic_groups_groupId` " +
                            "ON `online_comic_groups` (`groupId`)"
                    )
                }
            }

        private val MIGRATION_16_17 =
            object : Migration(16, 17) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `library_exclusions` (" +
                            "`fileKey` TEXT NOT NULL, " +
                            "`excludedAt` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`fileKey`))"
                    )
                }
            }
    }
}
