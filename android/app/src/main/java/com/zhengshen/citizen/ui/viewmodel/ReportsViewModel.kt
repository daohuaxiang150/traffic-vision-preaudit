package com.zhengshen.citizen.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zhengshen.citizen.core.util.TimeFormatters
import com.zhengshen.citizen.data.local.AppPreferences
import com.zhengshen.citizen.data.local.db.DraftSyncStatus
import com.zhengshen.citizen.data.local.db.DraftWithMedia
import com.zhengshen.citizen.data.remote.NetworkFactory
import com.zhengshen.citizen.data.remote.dto.CitizenPackageDetailDto
import com.zhengshen.citizen.data.remote.dto.CitizenPackageSummaryDto
import com.zhengshen.citizen.data.repository.EvidenceRepository
import com.zhengshen.citizen.data.repository.LocationRepository
import com.zhengshen.citizen.ui.components.UiDefectSeverity
import com.zhengshen.citizen.ui.components.UiPackageStatus
import com.zhengshen.citizen.ui.screens.DetailDefectUi
import com.zhengshen.citizen.ui.screens.DetailKeyframeUi
import com.zhengshen.citizen.ui.screens.DetailMediaUi
import com.zhengshen.citizen.ui.screens.DraftItemUi
import com.zhengshen.citizen.ui.screens.MyReportsUiState
import com.zhengshen.citizen.ui.screens.PackageDetailUiState
import com.zhengshen.citizen.ui.screens.RecentPackageSummaryUi
import com.zhengshen.citizen.ui.screens.RecordFilterTab
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReportsDomainState(
    val reportsUi: MyReportsUiState = MyReportsUiState(),
    val recentTwo: List<RecentPackageSummaryUi> = emptyList(),
    val pendingDraftCount: Int = 0,
    val isRefreshingList: Boolean = false,
    val detailState: PackageDetailUiState? = null,
    val detailRawDto: CitizenPackageDetailDto? = null,
    val isLoadingDetail: Boolean = false,
    val detailError: String? = null,
)

class ReportsViewModel(
    private val evidenceRepository: EvidenceRepository,
    private val locationRepository: LocationRepository,
    private val preferences: AppPreferences,
) : ViewModel() {

    private val _state = MutableStateFlow(ReportsDomainState())
    val state: StateFlow<ReportsDomainState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var allLoadedSummaries: List<CitizenPackageSummaryDto> = emptyList()
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            evidenceRepository.observeDrafts().collect { list ->
                val uiDrafts = list.map { it.toDraftItemUi() }
                val pendingCount = list.count {
                    it.draft.syncStatus == DraftSyncStatus.PENDING_UPLOAD ||
                        it.draft.syncStatus == DraftSyncStatus.UPLOADING ||
                        it.draft.syncStatus == DraftSyncStatus.FAILED
                }
                _state.update { cur ->
                    cur.copy(
                        pendingDraftCount = pendingCount.coerceAtLeast(uiDrafts.size),
                        reportsUi = cur.reportsUi.copy(drafts = uiDrafts),
                    )
                }
            }
        }
    }

    fun refreshPackages() {
        viewModelScope.launch {
            _state.update { it.copy(isRefreshingList = true) }
            val query = _state.value.reportsUi.searchPlate.trim().takeIf { it.isNotEmpty() }
            val filter = _state.value.reportsUi.selectedFilter
            val statusParam = when (filter) {
                RecordFilterTab.RETURNED -> "RETURNED_FOR_CORRECTION"
                RecordFilterTab.ADOPTED -> "ADOPTED"
                else -> null
            }
            evidenceRepository.listPackages(page = 1, size = 30, status = statusParam, reportedPlate = query)
                .onSuccess { page ->
                    allLoadedSummaries = page.records
                    applyLocalFilterAndEmit()
                }
                .onFailure { err ->
                    _messages.emit(err.message ?: "刷新举报记录失败")
                }
            _state.update { it.copy(isRefreshingList = false) }
        }
    }

    fun onSelectFilter(tab: RecordFilterTab) {
        _state.update { it.copy(reportsUi = it.reportsUi.copy(selectedFilter = tab)) }
        if (tab != RecordFilterTab.DRAFTS) {
            refreshPackages()
        }
    }

    fun onSearchPlateChange(query: String) {
        _state.update { it.copy(reportsUi = it.reportsUi.copy(searchPlate = query)) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(320L)
            refreshPackages()
        }
    }

    fun loadPackageDetail(packageId: String) {
        viewModelScope.launch {
            _state.update { it.copy(isLoadingDetail = true, detailError = null) }
            evidenceRepository.getPackageDetail(packageId)
                .onSuccess { dto ->
                    val baseUrl = preferences.currentSession().baseUrl
                    _state.update {
                        it.copy(
                            isLoadingDetail = false,
                            detailRawDto = dto,
                            detailState = dto.toDetailUiState(baseUrl),
                            detailError = null,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            isLoadingDetail = false,
                            detailError = err.message ?: "加载案件详情失败",
                        )
                    }
                }
        }
    }

    fun selectDetailMedia(index: Int) {
        _state.update { cur ->
            val detail = cur.detailState ?: return@update cur
            cur.copy(detailState = detail.copy(selectedMediaIndex = index, selectedKeyframeIndex = 0))
        }
    }

    fun selectDetailKeyframe(index: Int) {
        _state.update { cur ->
            val detail = cur.detailState ?: return@update cur
            cur.copy(
                detailState = detail.copy(
                    selectedKeyframeIndex = index,
                    seekNonce = detail.seekNonce + 1,
                ),
            )
        }
    }

    fun retryDraft(draftId: String) {
        viewModelScope.launch {
            evidenceRepository.retryDraftNow(draftId)
                .onSuccess { resp ->
                    val msg = if (resp.isDuplicate) "草稿命中已有重复案件，已自动清理队列" else "草稿重传成功，已进入云端预审"
                    _messages.emit(msg)
                    refreshPackages()
                }
                .onFailure { err ->
                    _messages.emit(err.message ?: "重传失败，网络恢复后将自动再试")
                }
        }
    }

    fun deleteDraft(draftId: String) {
        viewModelScope.launch {
            evidenceRepository.deleteDraft(draftId)
            _messages.emit("已删除本地草稿")
        }
    }

    suspend fun getDraftForResume(draftId: String): DraftWithMedia? = evidenceRepository.getDraftById(draftId)

    fun refreshRegionCache() {
        viewModelScope.launch {
            locationRepository.getRegionTree(forceRefresh = true)
                .onSuccess { _messages.emit("全国行政区划缓存已更新（24 小时有效）") }
                .onFailure { err -> _messages.emit(err.message ?: "更新行政区划缓存失败") }
        }
    }

    private fun applyLocalFilterAndEmit() {
        val filter = _state.value.reportsUi.selectedFilter
        val filtered = when (filter) {
            RecordFilterTab.IN_PROGRESS -> allLoadedSummaries.filter {
                it.status in setOf("UPLOADED", "METADATA_PARSED", "RULE_CHECKED", "PREAUDIT_COMPLETED", "QUEUED", "REVIEWING")
            }
            else -> allLoadedSummaries
        }.map { it.toSummaryUi() }

        val recent = allLoadedSummaries.take(2).map { it.toSummaryUi() }
        _state.update { cur ->
            cur.copy(
                recentTwo = recent,
                reportsUi = cur.reportsUi.copy(packages = filtered),
            )
        }
    }
}

private fun CitizenPackageSummaryDto.toSummaryUi(): RecentPackageSummaryUi = RecentPackageSummaryUi(
    packageId = packageId,
    plate = reportedPlate,
    locationText = locationText,
    relativeTime = TimeFormatters.formatRelativeTime(createdAt),
    status = status.toUiPackageStatus(),
    returnHint = statusRemark?.takeIf {
        it.isNotBlank() && (status == "RETURNED_FOR_CORRECTION" || status == "REJECTED" || status == "DUPLICATE_BLOCKED")
    },
)

private fun CitizenPackageDetailDto.toDetailUiState(baseUrl: String): PackageDetailUiState {
    val span = when {
        !captureStartTime.isNullOrBlank() && !captureEndTime.isNullOrBlank() ->
            "${TimeFormatters.formatFullDateTime(captureStartTime)} 至 ${TimeFormatters.formatShortClock(captureEndTime)}"
        !captureStartTime.isNullOrBlank() -> TimeFormatters.formatFullDateTime(captureStartTime)
        else -> TimeFormatters.formatFullDateTime(createdAt)
    }
    val mediaUi = mediaList.mapIndexed { idx, m ->
        val isVideo = m.mediaType.equals("VIDEO", ignoreCase = true)
        val meta = if (isVideo) {
            TimeFormatters.formatDurationLabel(m.durationSec)
        } else {
            TimeFormatters.formatShortClock(m.exifCaptureTime)
        }
        val keyframeLabels = listOf("首帧", "中帧", "尾帧")
        DetailMediaUi(
            id = m.id,
            isVideo = isVideo,
            title = if (isVideo) "原视频 ${idx + 1}" else "原图 ${idx + 1}",
            metaLabel = meta,
            accessUrl = NetworkFactory.resolveMediaUrl(baseUrl, m.accessUrl),
            keyframes = m.keyframes.map { kf ->
                DetailKeyframeUi(
                    index = kf.index,
                    label = keyframeLabels.getOrElse(kf.index) { "帧 ${kf.index + 1}" },
                    timestampLabel = TimeFormatters.formatKeyframeTimestamp(kf.timestampSec),
                    timestampSec = kf.timestampSec,
                    imageUrl = NetworkFactory.resolveMediaUrl(baseUrl, kf.url),
                )
            },
        )
    }
    val defectUi = defects.map { d ->
        DetailDefectUi(
            id = d.id,
            defectCode = d.defectCode,
            defectName = d.defectName,
            severity = when (d.severity.uppercase()) {
                "HARD" -> UiDefectSeverity.HARD
                "RISK" -> UiDefectSeverity.RISK
                else -> UiDefectSeverity.SOFT
            },
            detailMessage = d.detailMessage,
        )
    }
    return PackageDetailUiState(
        packageId = packageId,
        packageNo = packageNo,
        reportedPlate = reportedPlate,
        detectedPlate = detectedPlate,
        status = status.toUiPackageStatus(),
        locationText = locationText,
        districtLabel = districtCode ?: "已记录位置",
        captureSpanText = span,
        createdAtText = TimeFormatters.formatFullDateTime(createdAt),
        mediaItems = mediaUi,
        returnReason = returnReason,
        defects = defectUi,
    )
}

private fun DraftWithMedia.toDraftItemUi(): DraftItemUi {
    val label = when (draft.syncStatus) {
        DraftSyncStatus.UPLOADING -> "正在上传"
        DraftSyncStatus.PENDING_UPLOAD -> "等待网络重传"
        DraftSyncStatus.FAILED -> "上传失败 · 待重试"
        else -> "本地草稿"
    }
    return DraftItemUi(
        draftId = draft.draftId,
        plate = draft.reportedPlate.ifBlank { null },
        locationText = draft.locationText,
        mediaCount = media.size,
        statusText = label,
        updatedLabel = TimeFormatters.formatRelativeTime(TimeFormatters.epochMillisToIsoShanghai(draft.updatedAtMs)),
    )
}

fun String.toUiPackageStatus(): UiPackageStatus = runCatching {
    UiPackageStatus.valueOf(this.uppercase())
}.getOrDefault(UiPackageStatus.UPLOADED)
