package com.kanglei.sana.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogDao {
    @Query("SELECT * FROM catalog_cache ORDER BY title ASC")
    fun observeAll(): Flow<List<CachedVideoEntity>>

    @Query("SELECT * FROM catalog_cache WHERE (:bucket IS NULL OR storageProject = :bucket) AND (:query = '' OR title LIKE '%' || :query || '%') ORDER BY title ASC")
    fun observeFiltered(bucket: String?, query: String): Flow<List<CachedVideoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedVideoEntity>)

    @Query("UPDATE catalog_cache SET visible = :visible WHERE id = :videoId")
    suspend fun updateVisibility(videoId: String, visible: Boolean)

    @Query("DELETE FROM catalog_cache")
    suspend fun clear()
}

@Dao
interface WatchedHistoryDao {
    @Query("SELECT * FROM watched_history ORDER BY lastWatchedAtEpochMs DESC")
    fun observeAll(): Flow<List<WatchedHistoryEntity>>

    @Query("SELECT * FROM watched_history WHERE videoId = :videoId LIMIT 1")
    suspend fun getById(videoId: String): WatchedHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: WatchedHistoryEntity)

    @Query("DELETE FROM watched_history WHERE videoId = :videoId")
    suspend fun deleteById(videoId: String)

    @Query("DELETE FROM watched_history")
    suspend fun clearAll()
}

@Dao
interface SavedVideosDao {
    @Query("SELECT * FROM saved_videos ORDER BY savedAtEpochMs DESC")
    fun observeAll(): Flow<List<SavedVideoEntity>>

    @Query("SELECT * FROM saved_videos WHERE videoId = :videoId LIMIT 1")
    suspend fun getById(videoId: String): SavedVideoEntity?

    @Query("SELECT * FROM saved_videos WHERE videoId = :videoId LIMIT 1")
    fun getByIdBlocking(videoId: String): SavedVideoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SavedVideoEntity)

    @Query("DELETE FROM saved_videos WHERE videoId = :videoId")
    suspend fun deleteById(videoId: String)

    @Query("SELECT * FROM saved_videos WHERE expiresAtEpochMs > 0 AND expiresAtEpochMs <= :nowEpochMs")
    suspend fun getExpired(nowEpochMs: Long): List<SavedVideoEntity>
}

@Dao
interface ControlsDao {
    @Query("SELECT * FROM backend_controls WHERE id = 1 LIMIT 1")
    fun observe(): Flow<BackendControlsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(controls: BackendControlsEntity)
}
