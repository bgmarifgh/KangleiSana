package com.kanglei.sana.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        CachedVideoEntity::class,
        WatchedHistoryEntity::class,
        SavedVideoEntity::class,
        BackendControlsEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class KangleiSanaDatabase : RoomDatabase() {
    abstract fun catalogDao(): CatalogDao
    abstract fun watchedHistoryDao(): WatchedHistoryDao
    abstract fun savedVideosDao(): SavedVideosDao
    abstract fun controlsDao(): ControlsDao

    companion object {
        @Volatile
        private var INSTANCE: KangleiSanaDatabase? = null

        fun getInstance(context: Context): KangleiSanaDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KangleiSanaDatabase::class.java,
                    "kangleisana_local.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
