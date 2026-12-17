package com.zhengshen.citizen.data.local.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "draft_package")
data class DraftPackageEntity(
    @PrimaryKey val draftId: String,
    val reportedPlate: String,
    val locationText: String,
    val districtCode: String?,
    val regionLabel: String,
    val gpsLng: Double?,
    val gpsLat: Double?,
    val description: String,
    val syncStatus: String,
    val lastError: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "draft_media",
    indices = [Index(value = ["draftId"])],
)
data class DraftMediaEntity(
    @PrimaryKey val mediaId: String,
    val draftId: String,
    val filePath: String,
    val fileName: String,
    val mediaType: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val captureTimeIso: String?,
    val durationSec: Double?,
    val gpsLng: Double?,
    val gpsLat: Double?,
    val sortOrder: Int,
)

data class DraftWithMedia(
    @Embedded val draft: DraftPackageEntity,
    @Relation(parentColumn = "draftId", entityColumn = "draftId")
    val media: List<DraftMediaEntity>,
)

@Entity(tableName = "region_tree_cache")
data class RegionTreeCacheEntity(
    @PrimaryKey val cacheKey: String,
    val treeJson: String,
    val cachedAtMs: Long,
)

object DraftSyncStatus {
    const val DRAFT = "DRAFT"
    const val PENDING_UPLOAD = "PENDING_UPLOAD"
    const val UPLOADING = "UPLOADING"
    const val FAILED = "FAILED"
}
