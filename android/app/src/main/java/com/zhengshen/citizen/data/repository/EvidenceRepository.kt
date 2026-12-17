package com.zhengshen.citizen.data.repository

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.zhengshen.citizen.core.media.LocalEvidenceMedia
import com.zhengshen.citizen.data.local.db.DraftDao
import com.zhengshen.citizen.data.local.db.DraftMediaEntity
import com.zhengshen.citizen.data.local.db.DraftPackageEntity
import com.zhengshen.citizen.data.local.db.DraftSyncStatus
import com.zhengshen.citizen.data.local.db.DraftWithMedia
import com.zhengshen.citizen.data.remote.ProgressRequestBody
import com.zhengshen.citizen.data.remote.ZhengshenApiService
import com.zhengshen.citizen.data.remote.dto.CitizenPackageDetailDto
import com.zhengshen.citizen.data.remote.dto.CitizenPackageSummaryDto
import com.zhengshen.citizen.data.remote.dto.PackageSubmitResponseDto
import com.zhengshen.citizen.data.remote.dto.PageResultDto
import com.zhengshen.citizen.data.remote.dto.PlateRecognizeResponseDto
import com.zhengshen.citizen.data.remote.dto.PrecheckMediaItemDto
import com.zhengshen.citizen.data.remote.dto.PrecheckRequestDto
import com.zhengshen.citizen.data.remote.dto.PrecheckResponseDto
import com.zhengshen.citizen.data.worker.DraftUploadWorker
import kotlinx.coroutines.flow.Flow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class EvidenceRepository(
    private val context: Context,
    private val api: ZhengshenApiService,
    private val draftDao: DraftDao,
) {
    fun observeDrafts(): Flow<List<DraftWithMedia>> = draftDao.observeDrafts()

    suspend fun getDraftById(draftId: String): DraftWithMedia? = draftDao.getDraftById(draftId)

    suspend fun recognizePlate(mediaItems: List<LocalEvidenceMedia>): Result<PlateRecognizeResponseDto> = runCatching {
        val parts = mediaItems.mapNotNull { item ->
            val file = File(item.filePath)
            if (!file.isFile) return@mapNotNull null
            val body = file.asRequestBody(item.mimeType.toMediaType())
            MultipartBody.Part.createFormData("files", item.fileName, body)
        }
        if (parts.isEmpty()) throw ApiFailureException("请至少选择 1 个媒体文件")
        val resp = api.recognizePlate(parts)
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "车牌识别失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun precheck(mediaItems: List<LocalEvidenceMedia>): Result<PrecheckResponseDto> = runCatching {
        val request = PrecheckRequestDto(
            mediaItems = mediaItems.map { item ->
                PrecheckMediaItemDto(
                    mediaType = item.mediaType,
                    fileSizeBytes = item.fileSizeBytes.coerceAtLeast(1L),
                    mimeType = item.mimeType,
                    captureTime = item.captureTimeIso,
                    durationSec = item.durationSec,
                )
            },
        )
        val resp = api.precheck(request)
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "上传前预检失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun submitPackage(
        mediaItems: List<LocalEvidenceMedia>,
        reportedPlate: String,
        locationText: String,
        districtCode: String?,
        gpsLng: Double?,
        gpsLat: Double?,
        description: String?,
        onProgress: (Float) -> Unit = {},
    ): Result<PackageSubmitResponseDto> = runCatching {
        val validFiles = mediaItems.mapNotNull { item ->
            val file = File(item.filePath)
            if (file.isFile) item to file else null
        }
        if (validFiles.isEmpty()) throw ApiFailureException("请至少提供 1 个有效媒体原件")

        val totalBytes = validFiles.sumOf { it.second.length() }.coerceAtLeast(1L)
        val uploadedCounter = AtomicLong(0L)
        val parts = mutableListOf<MultipartBody.Part>()

        validFiles.forEach { (item, file) ->
            val reqBody = ProgressRequestBody(
                file = file,
                mediaType = item.mimeType.toMediaType(),
                onBytesWritten = { delta ->
                    val written = uploadedCounter.addAndGet(delta)
                    onProgress((written.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                },
            )
            parts.add(MultipartBody.Part.createFormData("files", item.fileName, reqBody))
        }

        parts.add(MultipartBody.Part.createFormData("reportedPlate", reportedPlate.trim()))
        parts.add(MultipartBody.Part.createFormData("locationText", locationText.trim()))
        districtCode?.trim()?.takeIf { it.isNotEmpty() }?.let {
            parts.add(MultipartBody.Part.createFormData("districtCode", it))
        }
        if (gpsLng != null && gpsLat != null) {
            parts.add(MultipartBody.Part.createFormData("gpsLng", gpsLng.toString()))
            parts.add(MultipartBody.Part.createFormData("gpsLat", gpsLat.toString()))
        }
        description?.trim()?.takeIf { it.isNotEmpty() }?.let {
            parts.add(MultipartBody.Part.createFormData("description", it))
        }

        val resp = api.submitPackage(parts)
        onProgress(1f)
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "证据包上传失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun listPackages(
        page: Int = 1,
        size: Int = 20,
        status: String? = null,
        reportedPlate: String? = null,
    ): Result<PageResultDto<CitizenPackageSummaryDto>> = runCatching {
        val resp = api.listPackages(
            page = page,
            size = size,
            status = status,
            reportedPlate = reportedPlate?.trim()?.takeIf { it.isNotEmpty() },
        )
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "加载举报列表失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun getPackageDetail(packageId: String): Result<CitizenPackageDetailDto> = runCatching {
        val resp = api.getPackageDetail(packageId)
        resp.data?.takeIf { resp.code == "OK" }
            ?: throw ApiFailureException(resp.message.ifBlank { "加载案件详情失败" })
    }.recoverCatching { throw it.toReadableApiError() }

    suspend fun saveDraft(
        draftId: String?,
        reportedPlate: String,
        locationText: String,
        districtCode: String?,
        regionLabel: String,
        gpsLng: Double?,
        gpsLat: Double?,
        description: String,
        mediaItems: List<LocalEvidenceMedia>,
        syncStatus: String,
        lastError: String? = null,
    ): String {
        val id = draftId ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val existing = draftId?.let { draftDao.getDraftById(it)?.draft }
        val draftEntity = DraftPackageEntity(
            draftId = id,
            reportedPlate = reportedPlate,
            locationText = locationText,
            districtCode = districtCode,
            regionLabel = regionLabel,
            gpsLng = gpsLng,
            gpsLat = gpsLat,
            description = description,
            syncStatus = syncStatus,
            lastError = lastError,
            createdAtMs = existing?.createdAtMs ?: now,
            updatedAtMs = now,
        )
        val mediaEntities = mediaItems.mapIndexed { index, item ->
            DraftMediaEntity(
                mediaId = item.id,
                draftId = id,
                filePath = item.filePath,
                fileName = item.fileName,
                mediaType = item.mediaType,
                mimeType = item.mimeType,
                fileSizeBytes = item.fileSizeBytes,
                sha256 = item.sha256,
                captureTimeIso = item.captureTimeIso,
                durationSec = item.durationSec,
                gpsLng = item.gpsLng,
                gpsLat = item.gpsLat,
                sortOrder = index,
            )
        }
        draftDao.saveDraftWithMedia(draftEntity, mediaEntities)
        if (syncStatus == DraftSyncStatus.PENDING_UPLOAD) {
            enqueueDraftSyncWorker()
        }
        return id
    }

    suspend fun deleteDraft(draftId: String) {
        draftDao.deleteDraftCascade(draftId)
    }

    suspend fun retryDraftNow(draftId: String): Result<PackageSubmitResponseDto> {
        val draftWithMedia = draftDao.getDraftById(draftId)
            ?: return Result.failure(ApiFailureException("草稿不存在"))
        val draft = draftWithMedia.draft
        val media = draftWithMedia.media.sortedBy { it.sortOrder }.map { it.toLocalEvidenceMedia() }
        draftDao.updateSyncStatus(draftId, DraftSyncStatus.UPLOADING, null, System.currentTimeMillis())
        val result = submitPackage(
            mediaItems = media,
            reportedPlate = draft.reportedPlate,
            locationText = draft.locationText,
            districtCode = draft.districtCode,
            gpsLng = draft.gpsLng,
            gpsLat = draft.gpsLat,
            description = draft.description,
        )
        if (result.isSuccess) {
            draftDao.deleteDraftCascade(draftId)
        } else {
            val err = result.exceptionOrNull()?.message ?: "重传失败"
            draftDao.updateSyncStatus(draftId, DraftSyncStatus.FAILED, err, System.currentTimeMillis())
            enqueueDraftSyncWorker()
        }
        return result
    }

    fun enqueueDraftSyncWorker() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DraftUploadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            DRAFT_SYNC_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    companion object {
        const val DRAFT_SYNC_WORK_NAME = "zhengshen_draft_sync"
    }
}

fun DraftMediaEntity.toLocalEvidenceMedia(): LocalEvidenceMedia = LocalEvidenceMedia(
    id = mediaId,
    filePath = filePath,
    fileName = fileName,
    mediaType = mediaType,
    mimeType = mimeType,
    fileSizeBytes = fileSizeBytes,
    sha256 = sha256,
    captureTimeIso = captureTimeIso,
    durationSec = durationSec,
    gpsLng = gpsLng,
    gpsLat = gpsLat,
    hasExifTime = captureTimeIso != null,
)
