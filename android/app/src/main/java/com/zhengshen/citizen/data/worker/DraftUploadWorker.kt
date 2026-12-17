package com.zhengshen.citizen.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zhengshen.citizen.ZhengshenCitizenApp
import com.zhengshen.citizen.data.local.db.DraftSyncStatus
import com.zhengshen.citizen.data.repository.ApiFailureException
import com.zhengshen.citizen.data.repository.toLocalEvidenceMedia

class DraftUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ZhengshenCitizenApp ?: return Result.failure()
        val container = app.container
        val session = container.preferences.awaitInitialLoad()
        if (!session.isLoggedIn || !session.isCitizen) {
            return Result.success()
        }

        val pending = container.database.draftDao().listPendingUploads()
        if (pending.isEmpty()) return Result.success()

        var needsRetry = false
        for (item in pending) {
            val draft = item.draft
            if (draft.reportedPlate.isBlank() || draft.locationText.isBlank() || item.media.isEmpty()) {
                continue
            }
            container.database.draftDao().updateSyncStatus(
                draftId = draft.draftId,
                status = DraftSyncStatus.UPLOADING,
                error = null,
                updatedAtMs = System.currentTimeMillis(),
            )
            val result = container.evidenceRepository.submitPackage(
                mediaItems = item.media.sortedBy { it.sortOrder }.map { it.toLocalEvidenceMedia() },
                reportedPlate = draft.reportedPlate,
                locationText = draft.locationText,
                districtCode = draft.districtCode,
                gpsLng = draft.gpsLng,
                gpsLat = draft.gpsLat,
                description = draft.description,
            )
            if (result.isSuccess) {
                container.database.draftDao().deleteDraftCascade(draft.draftId)
            } else {
                val err = result.exceptionOrNull()
                val isNet = (err as? ApiFailureException)?.isNetworkError == true
                container.database.draftDao().updateSyncStatus(
                    draftId = draft.draftId,
                    status = if (isNet) DraftSyncStatus.PENDING_UPLOAD else DraftSyncStatus.FAILED,
                    error = err?.message ?: "上传失败",
                    updatedAtMs = System.currentTimeMillis(),
                )
                if (isNet) needsRetry = true
            }
        }
        return if (needsRetry) Result.retry() else Result.success()
    }
}
