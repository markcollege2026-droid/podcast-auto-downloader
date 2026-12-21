package com.example.podcastfetcher.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.podcastfetcher.data.model.EpisodeStatus

/** Stores enums as their stable names, so re-ordering an enum never corrupts existing rows. */
class Converters {
    @TypeConverter
    fun fromStatus(status: EpisodeStatus?): String? = status?.name

    @TypeConverter
    fun toStatus(value: String?): EpisodeStatus? = value?.let { name ->
        runCatching { EpisodeStatus.valueOf(name) }.getOrDefault(EpisodeStatus.IGNORED_OLD)
    }
}

@Database(
    entities = [PodcastEntity::class, EpisodeEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao
    abstract fun episodeDao(): EpisodeDao

    companion object {
        const val DATABASE_NAME = "podcast_fetcher.db"

        /**
         * Migrations are added here as the schema evolves. The database is deliberately built
         * WITHOUT fallbackToDestructiveMigration: a missing migration must fail loudly in
         * development rather than silently wiping a user's Inbox.
         *
         * Example for the next version:
         *   val MIGRATION_1_2 = object : Migration(1, 2) { ... }
         */
        val MIGRATIONS: Array<Migration> = emptyArray()

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }

        private fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, DATABASE_NAME)
                // No fallbackToDestructiveMigration(): see MIGRATIONS above.
                .apply { MIGRATIONS.forEach { addMigrations(it) } }
                .build()
    }
}
