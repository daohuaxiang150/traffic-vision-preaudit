package com.zhengshen.citizen.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface DraftDao {
    @Transaction
    @Query("SELECT * FROM draft_package ORDER BY updatedAtMs DESC")
    fun observeDrafts(): Flow<List<DraftWithMedia>>

    @Transaction
    @Query("SELECT * FROM draft_package WHERE syncStatus IN ('PENDING_UPLOAD', 'FAILED') ORDER BY updatedAtMs ASC")
    suspend fun listPendingUploads(): List<DraftWithMedia>

    @Transaction
    @Query("SELECT * FROM draft_package WHERE draftId = :draftId LIMIT 1")
    suspend fun getDraftById(draftId: String): DraftWithMedia?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDraft(entity: DraftPackageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMediaList(items: List<DraftMediaEntity>)

    @Query("DELETE FROM draft_media WHERE draftId = :draftId")
    suspend fun deleteMediaForDraft(draftId: String)

    @Query("DELETE FROM draft_package WHERE draftId = :draftId")
    suspend fun deleteDraftRow(draftId: String)

    @Query("UPDATE draft_package SET syncStatus = :status, lastError = :error, updatedAtMs = :updatedAtMs WHERE draftId = :draftId")
    suspend fun updateSyncStatus(draftId: String, status: String, error: String?, updatedAtMs: Long)

    @Transaction
    suspend fun saveDraftWithMedia(draft: DraftPackageEntity, media: List<DraftMediaEntity>) {
        upsertDraft(draft)
        deleteMediaForDraft(draft.draftId)
        if (media.isNotEmpty()) {
            insertMediaList(media)
        }
    }

    @Transaction
    suspend fun deleteDraftCascade(draftId: String) {
        deleteMediaForDraft(draftId)
        deleteDraftRow(draftId)
    }
}

@Dao
interface RegionCacheDao {
    @Query("SELECT * FROM region_tree_cache WHERE cacheKey = 'NATIONAL_TREE' LIMIT 1")
    suspend fun getTreeCache(): RegionTreeCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveTreeCache(entity: RegionTreeCacheEntity)
}
