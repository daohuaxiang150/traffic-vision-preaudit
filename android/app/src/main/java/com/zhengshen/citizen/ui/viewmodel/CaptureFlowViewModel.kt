package com.zhengshen.citizen.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zhengshen.citizen.BuildConfig
import com.zhengshen.citizen.core.geo.CoordinateConverter
import com.zhengshen.citizen.core.geo.GeoPoint
import com.zhengshen.citizen.core.media.EvidenceMediaStore
import com.zhengshen.citizen.core.media.LocalEvidenceMedia
import com.zhengshen.citizen.core.plate.PlateNormalizer
import com.zhengshen.citizen.core.util.TimeFormatters
import com.zhengshen.citizen.data.local.db.DraftSyncStatus
import com.zhengshen.citizen.data.local.db.DraftWithMedia
import com.zhengshen.citizen.data.remote.dto.AdminRegionNodeDto
import com.zhengshen.citizen.data.remote.dto.CitizenPackageDetailDto
import com.zhengshen.citizen.data.remote.dto.LocationSearchItemDto
import com.zhengshen.citizen.data.repository.ApiFailureException
import com.zhengshen.citizen.data.repository.EvidenceRepository
import com.zhengshen.citizen.data.repository.LocationRepository
import com.zhengshen.citizen.data.repository.toLocalEvidenceMedia
import com.zhengshen.citizen.ui.components.CaptureModeUi
import com.zhengshen.citizen.ui.components.SelectedRegionPath
import com.zhengshen.citizen.ui.components.UiDefectSeverity
import com.zhengshen.citizen.ui.screens.CaptureCameraUiState
import com.zhengshen.citizen.ui.screens.MapPickerUiState
import com.zhengshen.citizen.ui.screens.PlateCandidateUi
import com.zhengshen.citizen.ui.screens.PrecheckWarningUi
import com.zhengshen.citizen.ui.screens.StagedMediaUi
import com.zhengshen.citizen.ui.screens.SubmitConfirmUiState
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
import java.io.File
import java.util.Locale

data class DuplicateNoticeState(
    val existingPackageId: String,
    val existingPackageNo: String,
    val remark: String,
)

data class CaptureFlowState(
    val draftId: String? = null,
    val stagedMedia: List<LocalEvidenceMedia> = emptyList(),
    val cameraState: CaptureCameraUiState = CaptureCameraUiState(),
    val submitState: SubmitConfirmUiState = SubmitConfirmUiState(),
    val mapState: MapPickerUiState = MapPickerUiState(
        onlineMapMode = BuildConfig.AMAP_KEY_CONFIGURED,
        selectedAddress = "北京市朝阳区建国路",
        regionPathLabel = "北京市 · 朝阳区",
        wgsLng = 116.458210,
        wgsLat = 39.908742,
    ),
    val districtCode: String? = "110105",
    val plateCandidates: List<PlateCandidateUi> = emptyList(),
    val editedPlate: String = "",
    val plateDegradedMessage: String? = null,
    val showPlateSheet: Boolean = false,
    val showPrecheckSheet: Boolean = false,
    val duplicateNotice: DuplicateNoticeState? = null,
    val showRegionSheet: Boolean = false,
    val regionTree: List<AdminRegionNodeDto> = emptyList(),
    val isLoadingRegions: Boolean = false,
    val regionError: String? = null,
    val showSearchSheet: Boolean = false,
    val poiQuery: String = "",
    val poiResults: List<LocationSearchItemDto> = emptyList(),
    val poiSourceLabel: String? = null,
    val isSearchingPoi: Boolean = false,
    val exifGpsCandidate: GeoPoint? = null,
)

sealed interface CaptureFlowEvent {
    data class Snackbar(val message: String) : CaptureFlowEvent
    data class SubmittedNavigateDetail(val packageId: String) : CaptureFlowEvent
    data object SavedToDraftNavigateRecords : CaptureFlowEvent
}

object RetakePlanner {
    data class RetakePreset(
        val mode: CaptureModeUi,
        val hint: String,
    )

    fun planFromDefects(defectCodes: List<String>): RetakePreset {
        return when {
            defectCodes.any { it == "R03_VIDEO_MIN_DURATION_SEC" } -> RetakePreset(
                mode = CaptureModeUi.SHORT_VIDEO,
                hint = "上次视频未满 12 秒，请连续录制至绿环达标",
            )
            defectCodes.any { it == "R02_PHOTO_MIN_INTERVAL_SEC" || it == "R01_PHOTO_MIN_COUNT" } -> RetakePreset(
                mode = CaptureModeUi.DUAL_PHOTO,
                hint = "需拍摄至少 2 张原图且间隔大于 10 秒",
            )
            defectCodes.any { it == "R06_GPS_DRIFT_EXCEEDED" } -> RetakePreset(
                mode = CaptureModeUi.DUAL_PHOTO,
                hint = "两张照片需在同一停放位置拍摄（偏移 ≤ 50m）",
            )
            defectCodes.any { it.startsWith("VISION_PLATE") } -> RetakePreset(
                mode = CaptureModeUi.DUAL_PHOTO,
                hint = "请靠近清晰拍全号牌，同时保留周边环境参照物",
            )
            defectCodes.any { it == "VISION_IMAGE_BLUR" || it == "VISION_OVEREXPOSED" || it == "VISION_UNDEREXPOSED" || it == "VISION_BACKLIGHT" } -> RetakePreset(
                mode = CaptureModeUi.DUAL_PHOTO,
                hint = "请稳持手机避开强逆光，确保车身与号牌清晰",
            )
            else -> RetakePreset(
                mode = CaptureModeUi.DUAL_PHOTO,
                hint = "请按合规取证环完成双图或 12 秒短视频补拍",
            )
        }
    }
}

class CaptureFlowViewModel(
    private val mediaStore: EvidenceMediaStore,
    private val evidenceRepository: EvidenceRepository,
    private val locationRepository: LocationRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(CaptureFlowState())
    val state: StateFlow<CaptureFlowState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<CaptureFlowEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<CaptureFlowEvent> = _events.asSharedFlow()

    private var intervalTickerJob: Job? = null
    private var precheckDebounceJob: Job? = null
    private var reverseDebounceJob: Job? = null
    private var poiSearchDebounceJob: Job? = null
    private var firstShotElapsedMs: Long = 0L

    fun startFreshSession(mode: CaptureModeUi) {
        intervalTickerJob?.cancel()
        firstShotElapsedMs = 0L
        _state.value = CaptureFlowState(
            cameraState = CaptureCameraUiState(mode = mode),
            mapState = MapPickerUiState(
                onlineMapMode = BuildConfig.AMAP_KEY_CONFIGURED,
                selectedAddress = "",
                regionPathLabel = "请选择省市区",
                wgsLng = 116.458210,
                wgsLat = 39.908742,
            ),
            districtCode = null,
        )
    }

    fun startRetakeFromDetail(detail: CitizenPackageDetailDto) {
        intervalTickerJob?.cancel()
        firstShotElapsedMs = 0L
        val preset = RetakePlanner.planFromDefects(detail.defects.map { it.defectCode })
        val lng = detail.gpsLng ?: 116.458210
        val lat = detail.gpsLat ?: 39.908742
        val normalizedPlate = PlateNormalizer.normalize(detail.reportedPlate)
        _state.value = CaptureFlowState(
            cameraState = CaptureCameraUiState(
                mode = preset.mode,
                retakeBannerHint = preset.hint,
            ),
            submitState = SubmitConfirmUiState(
                plate = normalizedPlate.ifBlank { null },
                plateConfirmed = normalizedPlate.isNotBlank(),
                locationText = detail.locationText,
                regionLabel = detail.districtCode.orEmpty(),
                wgsCoordinateLabel = if (detail.gpsLng != null && detail.gpsLat != null) {
                    String.format(Locale.US, "WGS-84 %.5f, %.5f", detail.gpsLng, detail.gpsLat)
                } else {
                    null
                },
                description = detail.description.orEmpty(),
            ),
            mapState = MapPickerUiState(
                onlineMapMode = BuildConfig.AMAP_KEY_CONFIGURED,
                selectedAddress = detail.locationText,
                regionPathLabel = detail.districtCode ?: "请选择省市区",
                wgsLng = lng,
                wgsLat = lat,
            ),
            districtCode = detail.districtCode,
            editedPlate = normalizedPlate,
        )
    }

    fun resumeFromDraft(draftWithMedia: DraftWithMedia) {
        intervalTickerJob?.cancel()
        val draft = draftWithMedia.draft
        val media = draftWithMedia.media
            .sortedBy { it.sortOrder }
            .map { it.toLocalEvidenceMedia() }
            .filter { File(it.filePath).isFile }
        val lng = draft.gpsLng ?: 116.458210
        val lat = draft.gpsLat ?: 39.908742
        _state.value = CaptureFlowState(
            draftId = draft.draftId,
            stagedMedia = media,
            districtCode = draft.districtCode,
            editedPlate = draft.reportedPlate,
            submitState = SubmitConfirmUiState(
                plate = draft.reportedPlate.ifBlank { null },
                plateConfirmed = draft.reportedPlate.isNotBlank(),
                locationText = draft.locationText,
                regionLabel = draft.regionLabel,
                wgsCoordinateLabel = if (draft.gpsLng != null && draft.gpsLat != null) {
                    String.format(Locale.US, "WGS-84 %.5f, %.5f", draft.gpsLng, draft.gpsLat)
                } else {
                    null
                },
                description = draft.description,
            ),
            mapState = MapPickerUiState(
                onlineMapMode = BuildConfig.AMAP_KEY_CONFIGURED,
                selectedAddress = draft.locationText,
                regionPathLabel = draft.regionLabel.ifBlank { "请选择省市区" },
                wgsLng = lng,
                wgsLat = lat,
            ),
        )
        recomputeMediaMetadata(markPlateStale = false)
        triggerDebouncedPrecheck()
    }

    fun switchCameraMode(mode: CaptureModeUi) {
        if (_state.value.cameraState.isRecording) return
        _state.update { it.copy(cameraState = it.cameraState.copy(mode = mode)) }
    }

    fun toggleFlash() {
        _state.update { it.copy(cameraState = it.cameraState.copy(flashEnabled = !it.cameraState.flashEnabled)) }
    }

    fun updateLiveGps(point: GeoPoint?) {
        _state.update { cur ->
            val points = cur.stagedMedia.mapNotNull { m ->
                if (CoordinateConverter.isValidWgs84(m.gpsLng, m.gpsLat)) GeoPoint(m.gpsLng!!, m.gpsLat!!) else null
            } + listOfNotNull(point)
            val drift = CoordinateConverter.maxPairwiseDriftMeters(points)?.toInt()
            cur.copy(
                cameraState = cur.cameraState.copy(
                    gpsLocked = point != null,
                    gpsDriftMeters = drift,
                ),
            )
        }
    }

    fun onPhotoCaptured(photoFile: File, currentGps: GeoPoint?) {
        viewModelScope.launch {
            mediaStore.stampLocationIfMissing(photoFile, currentGps)
            val media = mediaStore.inspectLocalFile(photoFile)
            val existing = _state.value.stagedMedia
            if (existing.size >= 10) {
                _events.emit(CaptureFlowEvent.Snackbar("单包最多包含 10 个媒体原件"))
                return@launch
            }
            val updated = existing + media
            val photoCount = updated.count { it.mediaType == "PHOTO" }
            _state.update {
                it.copy(
                    stagedMedia = updated,
                    cameraState = it.cameraState.copy(
                        capturedPhotoCount = photoCount,
                        latestThumbPath = media.filePath,
                        shutterPulseNonce = it.cameraState.shutterPulseNonce + 1,
                    ),
                )
            }
            if (photoCount == 1) {
                startTenSecondIntervalTicker()
            } else if (photoCount >= 2) {
                intervalTickerJob?.cancel()
            }
            recomputeMediaMetadata(markPlateStale = true)
            maybeAutoFillLocationFromExif(media)
            triggerDebouncedPrecheck()
        }
    }

    fun onVideoRecordingStarted() {
        _state.update {
            it.copy(
                cameraState = it.cameraState.copy(
                    isRecording = true,
                    videoDurationSec = 0f,
                ),
            )
        }
    }

    fun onVideoDurationProgress(durationMs: Long) {
        _state.update {
            it.copy(
                cameraState = it.cameraState.copy(
                    isRecording = true,
                    videoDurationSec = durationMs / 1000f,
                ),
            )
        }
    }

    fun onVideoCaptured(videoFile: File, durationSec: Double) {
        viewModelScope.launch {
            val media = mediaStore.inspectLocalFile(
                file = videoFile,
                explicitMime = "video/mp4",
                fallbackVideoDurationSec = durationSec,
            )
            val updated = (_state.value.stagedMedia + media).take(10)
            _state.update {
                it.copy(
                    stagedMedia = updated,
                    cameraState = it.cameraState.copy(
                        isRecording = false,
                        videoDurationSec = (media.durationSec ?: durationSec).toFloat(),
                    ),
                )
            }
            recomputeMediaMetadata(markPlateStale = true)
            maybeAutoFillLocationFromExif(media)
            triggerDebouncedPrecheck()
        }
    }

    fun onVideoRecordingError(message: String) {
        _state.update { it.copy(cameraState = it.cameraState.copy(isRecording = false)) }
        _events.tryEmit(CaptureFlowEvent.Snackbar(message))
    }

    fun importAlbumUris(uris: List<Uri>, onDone: () -> Unit = {}) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val current = _state.value.stagedMedia.toMutableList()
            val remaining = (10 - current.size).coerceAtLeast(0)
            var importedCount = 0
            for (uri in uris.take(remaining)) {
                runCatching { mediaStore.importFromUri(uri) }
                    .onSuccess { item ->
                        current.add(item)
                        importedCount++
                    }
            }
            if (importedCount == 0) {
                _events.emit(CaptureFlowEvent.Snackbar("未能读取所选原件，请检查存储权限或文件格式"))
                return@launch
            }
            _state.update {
                it.copy(
                    stagedMedia = current,
                    cameraState = it.cameraState.copy(
                        capturedPhotoCount = current.count { m -> m.mediaType == "PHOTO" },
                        latestThumbPath = current.lastOrNull()?.filePath,
                    ),
                )
            }
            recomputeMediaMetadata(markPlateStale = true)
            current.firstOrNull { CoordinateConverter.isValidWgs84(it.gpsLng, it.gpsLat) }?.let {
                maybeAutoFillLocationFromExif(it)
            }
            triggerDebouncedPrecheck()
            onDone()
        }
    }

    fun removeStagedMedia(mediaId: String) {
        val updated = _state.value.stagedMedia.filterNot { it.id == mediaId }
        _state.update {
            it.copy(
                stagedMedia = updated,
                cameraState = it.cameraState.copy(
                    capturedPhotoCount = updated.count { m -> m.mediaType == "PHOTO" },
                    latestThumbPath = updated.lastOrNull()?.filePath,
                ),
            )
        }
        recomputeMediaMetadata(markPlateStale = true)
        triggerDebouncedPrecheck()
    }

    fun recognizePlateFromCloud() {
        val items = _state.value.stagedMedia
        if (items.isEmpty()) {
            _events.tryEmit(CaptureFlowEvent.Snackbar("请先拍摄或导入证据照片/视频"))
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(submitState = it.submitState.copy(isRecognizingPlate = true)) }
            val result = evidenceRepository.recognizePlate(items)
            result.onSuccess { resp ->
                val candidates = resp.candidates.map { c ->
                    val src = if (c.mediaType == "VIDEO" && c.timestampSec != null) {
                        "视频 ${TimeFormatters.formatKeyframeTimestamp(c.timestampSec)}"
                    } else {
                        "第 ${c.sourceFileIndex + 1} 件媒体"
                    }
                    PlateCandidateUi(
                        plate = PlateNormalizer.normalize(c.plate),
                        confidence = c.confidence.toFloat(),
                        sourceLabel = src,
                        framePreviewBase64 = c.framePreviewBase64,
                        bboxX = c.bbox?.x?.toFloat(),
                        bboxY = c.bbox?.y?.toFloat(),
                        bboxW = c.bbox?.w?.toFloat(),
                        bboxH = c.bbox?.h?.toFloat(),
                    )
                }
                val best = PlateNormalizer.normalize(resp.bestPlate ?: candidates.firstOrNull()?.plate)
                _state.update {
                    it.copy(
                        submitState = it.submitState.copy(isRecognizingPlate = false, plateStale = false),
                        plateCandidates = candidates,
                        editedPlate = best.ifBlank { it.editedPlate },
                        plateDegradedMessage = when {
                            resp.degraded -> resp.message.ifBlank { "云端视觉识别降级，请手动核对录入号牌" }
                            !resp.recognized -> resp.message.ifBlank { "未自动识别出清晰号牌，请手动输入" }
                            else -> null
                        },
                        showPlateSheet = true,
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        submitState = it.submitState.copy(isRecognizingPlate = false),
                        plateDegradedMessage = err.message ?: "云端识牌暂不可用，请手动录入号牌",
                        showPlateSheet = true,
                    )
                }
            }
        }
    }

    fun openPlateSheet() {
        _state.update {
            it.copy(
                editedPlate = it.submitState.plate ?: it.editedPlate,
                showPlateSheet = true,
            )
        }
    }

    fun dismissPlateSheet() {
        _state.update { it.copy(showPlateSheet = false) }
    }

    fun onEditedPlateChange(value: String) {
        _state.update { it.copy(editedPlate = PlateNormalizer.normalize(value)) }
    }

    fun confirmEditedPlate() {
        val normalized = PlateNormalizer.normalize(_state.value.editedPlate)
        if (normalized.length < 7) {
            _events.tryEmit(CaptureFlowEvent.Snackbar("请输入完整车牌号（至少 7 位）"))
            return
        }
        _state.update {
            it.copy(
                submitState = it.submitState.copy(
                    plate = normalized,
                    plateConfirmed = true,
                    plateStale = false,
                ),
                showPlateSheet = false,
            )
        }
    }

    fun toggleDescriptionExpanded() {
        _state.update {
            it.copy(submitState = it.submitState.copy(descriptionExpanded = !it.submitState.descriptionExpanded))
        }
    }

    fun onDescriptionChange(text: String) {
        _state.update { it.copy(submitState = it.submitState.copy(description = text.take(500))) }
    }

    fun setPrecheckSheetVisible(visible: Boolean) {
        _state.update { it.copy(showPrecheckSheet = visible) }
    }

    fun onMapDraggingChanged(dragging: Boolean) {
        _state.update { it.copy(mapState = it.mapState.copy(isDragging = dragging)) }
    }

    fun onMapCenterSettled(point: GeoPoint) {
        _state.update {
            it.copy(
                mapState = it.mapState.copy(
                    wgsLng = point.lng,
                    wgsLat = point.lat,
                    isDragging = false,
                ),
            )
        }
        reverseGeocodeDebounced(point.lng, point.lat)
    }

    fun applyExifGpsBackfill() {
        val candidate = _state.value.exifGpsCandidate ?: return
        _state.update {
            it.copy(
                mapState = it.mapState.copy(
                    wgsLng = candidate.lng,
                    wgsLat = candidate.lat,
                    showExifGpsPill = false,
                ),
            )
        }
        reverseGeocodeDebounced(candidate.lng, candidate.lat, immediate = true)
    }

    fun applyCurrentDeviceLocation(point: GeoPoint?) {
        if (point == null) {
            _events.tryEmit(CaptureFlowEvent.Snackbar("尚未获取到当前定位，请确认已开启定位权限"))
            return
        }
        _state.update {
            it.copy(
                mapState = it.mapState.copy(
                    wgsLng = point.lng,
                    wgsLat = point.lat,
                ),
            )
        }
        reverseGeocodeDebounced(point.lng, point.lat, immediate = true)
    }

    fun openRegionSheet() {
        _state.update { it.copy(showRegionSheet = true) }
        if (_state.value.regionTree.isEmpty()) {
            loadRegionTree(forceRefresh = false)
        }
    }

    fun dismissRegionSheet() {
        _state.update { it.copy(showRegionSheet = false) }
    }

    fun loadRegionTree(forceRefresh: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(isLoadingRegions = true, regionError = null) }
            locationRepository.getRegionTree(forceRefresh = forceRefresh)
                .onSuccess { tree ->
                    _state.update { it.copy(regionTree = tree, isLoadingRegions = false, regionError = null) }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            isLoadingRegions = false,
                            regionError = err.message ?: "无法加载全国行政区划树",
                        )
                    }
                }
        }
    }

    fun onSelectRegionPath(path: SelectedRegionPath) {
        _state.update {
            it.copy(
                districtCode = path.code,
                showRegionSheet = false,
                mapState = it.mapState.copy(
                    regionPathLabel = path.label,
                    selectedAddress = if (it.mapState.selectedAddress.isBlank()) path.label else it.mapState.selectedAddress,
                    wgsLng = path.centerLng,
                    wgsLat = path.centerLat,
                ),
            )
        }
        reverseGeocodeDebounced(path.centerLng, path.centerLat, immediate = true)
    }

    fun openSearchSheet() {
        _state.update { it.copy(showSearchSheet = true) }
    }

    fun dismissSearchSheet() {
        _state.update { it.copy(showSearchSheet = false) }
    }

    fun onPoiQueryChange(query: String) {
        _state.update { it.copy(poiQuery = query) }
        poiSearchDebounceJob?.cancel()
        if (query.trim().isEmpty()) {
            _state.update { it.copy(poiResults = emptyList(), isSearchingPoi = false) }
            return
        }
        poiSearchDebounceJob = viewModelScope.launch {
            delay(300L)
            _state.update { it.copy(isSearchingPoi = true) }
            locationRepository.searchPois(keyword = query.trim())
                .onSuccess { resp ->
                    _state.update {
                        it.copy(
                            poiResults = resp.items,
                            poiSourceLabel = when (resp.source) {
                                "AMAP" -> "高德 POI"
                                "MOCK" -> "本地离线索引"
                                else -> "全国区划索引"
                            },
                            isSearchingPoi = false,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(isSearchingPoi = false) }
                    _events.emit(CaptureFlowEvent.Snackbar(err.message ?: "地点检索失败"))
                }
        }
    }

    fun onSelectPoi(item: LocationSearchItemDto) {
        val fullAddr = listOf(item.districtName, item.name).filter { it.isNotBlank() }.distinct().joinToString(" ")
        val regionLabel = listOf(item.province, item.city, item.districtName).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        _state.update {
            it.copy(
                districtCode = item.districtCode.takeIf { c -> c.isNotBlank() },
                showSearchSheet = false,
                mapState = it.mapState.copy(
                    searchQuery = item.name,
                    selectedAddress = fullAddr.ifBlank { item.address },
                    regionPathLabel = regionLabel.ifBlank { it.mapState.regionPathLabel },
                    wgsLng = item.lng,
                    wgsLat = item.lat,
                ),
            )
        }
    }

    fun confirmMapSelection() {
        val map = _state.value.mapState
        val resolvedAddr = map.selectedAddress.ifBlank { map.regionPathLabel }
        _state.update {
            it.copy(
                submitState = it.submitState.copy(
                    locationText = resolvedAddr,
                    regionLabel = map.regionPathLabel,
                    wgsCoordinateLabel = String.format(Locale.US, "WGS-84 %.5f, %.5f", map.wgsLng, map.wgsLat),
                ),
            )
        }
    }

    fun saveAsDraft() {
        viewModelScope.launch {
            val cur = _state.value
            if (cur.stagedMedia.isEmpty()) {
                _events.emit(CaptureFlowEvent.Snackbar("尚无媒体文件可保存为草稿"))
                return@launch
            }
            val savedId = evidenceRepository.saveDraft(
                draftId = cur.draftId,
                reportedPlate = cur.submitState.plate.orEmpty(),
                locationText = cur.submitState.locationText,
                districtCode = cur.districtCode,
                regionLabel = cur.submitState.regionLabel,
                gpsLng = cur.mapState.wgsLng,
                gpsLat = cur.mapState.wgsLat,
                description = cur.submitState.description,
                mediaItems = cur.stagedMedia,
                syncStatus = DraftSyncStatus.DRAFT,
            )
            _state.update { it.copy(draftId = savedId) }
            _events.emit(CaptureFlowEvent.Snackbar("已保存到本地草稿箱"))
            _events.emit(CaptureFlowEvent.SavedToDraftNavigateRecords)
        }
    }

    fun submitEvidencePackage() {
        val cur = _state.value
        val plate = PlateNormalizer.normalize(cur.submitState.plate)
        val location = cur.submitState.locationText.trim()
        if (cur.stagedMedia.isEmpty()) {
            _events.tryEmit(CaptureFlowEvent.Snackbar("请先拍摄或导入证据媒体"))
            return
        }
        if (plate.length < 7) {
            _events.tryEmit(CaptureFlowEvent.Snackbar("请先识别或填写完整车牌号"))
            return
        }
        if (location.isEmpty()) {
            _events.tryEmit(CaptureFlowEvent.Snackbar("请先选择停车地点"))
            return
        }

        viewModelScope.launch {
            _state.update {
                it.copy(submitState = it.submitState.copy(isUploading = true, uploadProgress = 0.05f))
            }
            val result = evidenceRepository.submitPackage(
                mediaItems = cur.stagedMedia,
                reportedPlate = plate,
                locationText = location,
                districtCode = cur.districtCode,
                gpsLng = cur.mapState.wgsLng,
                gpsLat = cur.mapState.wgsLat,
                description = cur.submitState.description,
                onProgress = { p ->
                    _state.update {
                        it.copy(submitState = it.submitState.copy(uploadProgress = p))
                    }
                },
            )

            result.onSuccess { resp ->
                cur.draftId?.let { evidenceRepository.deleteDraft(it) }
                _state.update {
                    it.copy(submitState = it.submitState.copy(isUploading = false, uploadProgress = 1f))
                }
                if (resp.isDuplicate || resp.status == "DUPLICATE_BLOCKED") {
                    _state.update {
                        it.copy(
                            duplicateNotice = DuplicateNoticeState(
                                existingPackageId = resp.duplicateOfId ?: resp.packageId,
                                existingPackageNo = resp.packageNo,
                                remark = resp.statusRemark ?: "该证据与近期已有记录重复，请查看关联案件",
                            ),
                        )
                    }
                } else {
                    _events.emit(CaptureFlowEvent.Snackbar("证据包已提交，进入云端智能预审"))
                    _events.emit(CaptureFlowEvent.SubmittedNavigateDetail(resp.packageId))
                }
            }.onFailure { err ->
                _state.update { it.copy(submitState = it.submitState.copy(isUploading = false, uploadProgress = 0f)) }
                val isNet = (err as? ApiFailureException)?.isNetworkError == true
                if (isNet) {
                    val savedId = evidenceRepository.saveDraft(
                        draftId = cur.draftId,
                        reportedPlate = plate,
                        locationText = location,
                        districtCode = cur.districtCode,
                        regionLabel = cur.submitState.regionLabel,
                        gpsLng = cur.mapState.wgsLng,
                        gpsLat = cur.mapState.wgsLat,
                        description = cur.submitState.description,
                        mediaItems = cur.stagedMedia,
                        syncStatus = DraftSyncStatus.PENDING_UPLOAD,
                        lastError = err.message,
                    )
                    _state.update { it.copy(draftId = savedId) }
                    _events.emit(CaptureFlowEvent.Snackbar("当前网络较弱，已安全转入草稿箱并自动排队重传"))
                    _events.emit(CaptureFlowEvent.SavedToDraftNavigateRecords)
                } else {
                    _events.emit(CaptureFlowEvent.Snackbar(err.message ?: "上传失败，请检查内容后重试"))
                }
            }
        }
    }

    fun dismissDuplicateNotice() {
        _state.update { it.copy(duplicateNotice = null) }
    }

    private fun startTenSecondIntervalTicker() {
        intervalTickerJob?.cancel()
        firstShotElapsedMs = System.currentTimeMillis()
        intervalTickerJob = viewModelScope.launch {
            while (true) {
                val elapsedSec = (System.currentTimeMillis() - firstShotElapsedMs) / 1000f
                _state.update {
                    it.copy(cameraState = it.cameraState.copy(elapsedIntervalSec = elapsedSec))
                }
                if (elapsedSec >= 10.6f) break
                delay(150L)
            }
        }
    }

    private fun recomputeMediaMetadata(markPlateStale: Boolean) {
        val items = _state.value.stagedMedia
        val uiTiles = items.mapIndexed { index, m ->
            StagedMediaUi(
                id = m.id,
                label = if (m.mediaType == "VIDEO") "原视频 ${index + 1}" else "原图 ${index + 1}",
                isVideo = m.mediaType == "VIDEO",
                timestampLabel = TimeFormatters.formatShortClock(m.captureTimeIso),
                durationLabel = if (m.mediaType == "VIDEO") TimeFormatters.formatDurationLabel(m.durationSec) else null,
                hasExif = m.hasExifTime,
                filePath = m.filePath,
            )
        }
        val photoCount = items.count { it.mediaType == "PHOTO" }
        val videoCount = items.count { it.mediaType == "VIDEO" }
        val times = items.mapNotNull { TimeFormatters.parseServerDateTime(it.captureTimeIso) }.sorted()
        val intervalText = if (photoCount >= 2 && times.size >= 2) {
            val sec = java.time.Duration.between(times.first(), times.last()).toMillis() / 1000.0
            String.format(Locale.US, "间隔 %.1fs", sec)
        } else {
            null
        }
        val gpsPoints = items.mapNotNull { m ->
            if (CoordinateConverter.isValidWgs84(m.gpsLng, m.gpsLat)) GeoPoint(m.gpsLng!!, m.gpsLat!!) else null
        }
        val driftText = CoordinateConverter.maxPairwiseDriftMeters(gpsPoints)?.let {
            String.format(Locale.US, "GPS 偏移 %.0fm", it)
        }
        val countPart = when {
            photoCount > 0 && videoCount > 0 -> "$photoCount 图 + $videoCount 视频"
            videoCount > 0 -> "$videoCount 段原视频"
            else -> "$photoCount 张原图"
        }
        val exifPart = if (items.isNotEmpty() && items.all { it.hasExifTime }) "EXIF 完整" else "部分缺 EXIF"
        val summary = listOfNotNull(countPart, exifPart, intervalText, driftText).joinToString(" · ")

        val firstExifGps = gpsPoints.firstOrNull()
        _state.update { cur ->
            val shouldMarkStale = markPlateStale && !cur.submitState.plate.isNullOrBlank()
            cur.copy(
                exifGpsCandidate = firstExifGps,
                submitState = cur.submitState.copy(
                    mediaItems = uiTiles,
                    metadataSummary = summary,
                    plateStale = if (shouldMarkStale) true else cur.submitState.plateStale,
                ),
                mapState = cur.mapState.copy(
                    showExifGpsPill = firstExifGps != null,
                ),
            )
        }
    }

    private fun maybeAutoFillLocationFromExif(media: LocalEvidenceMedia) {
        if (!CoordinateConverter.isValidWgs84(media.gpsLng, media.gpsLat)) return
        val curLoc = _state.value.submitState.locationText
        if (curLoc.isNotBlank()) return
        val lng = media.gpsLng!!
        val lat = media.gpsLat!!
        _state.update {
            it.copy(
                mapState = it.mapState.copy(wgsLng = lng, wgsLat = lat),
            )
        }
        reverseGeocodeDebounced(lng, lat, immediate = true, alsoSyncSubmit = true)
    }

    private fun reverseGeocodeDebounced(
        lng: Double,
        lat: Double,
        immediate: Boolean = false,
        alsoSyncSubmit: Boolean = false,
    ) {
        reverseDebounceJob?.cancel()
        reverseDebounceJob = viewModelScope.launch {
            if (!immediate) delay(350L)
            _state.update { it.copy(mapState = it.mapState.copy(isResolvingAddress = true)) }
            locationRepository.reverseGeocode(lng, lat)
                .onSuccess { resp ->
                    val regionLabel = listOf(resp.province, resp.city, resp.districtName)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(" · ")
                    _state.update { cur ->
                        cur.copy(
                            districtCode = resp.districtCode.takeIf { it.isNotBlank() } ?: cur.districtCode,
                            mapState = cur.mapState.copy(
                                selectedAddress = resp.locationText,
                                regionPathLabel = regionLabel.ifBlank { cur.mapState.regionPathLabel },
                                isResolvingAddress = false,
                                geocodeSourceLabel = resp.source,
                            ),
                            submitState = if (alsoSyncSubmit) {
                                cur.submitState.copy(
                                    locationText = resp.locationText,
                                    regionLabel = regionLabel,
                                    wgsCoordinateLabel = String.format(Locale.US, "WGS-84 %.5f, %.5f", lng, lat),
                                )
                            } else {
                                cur.submitState
                            },
                        )
                    }
                }
                .onFailure {
                    _state.update { cur ->
                        val fallbackAddr = cur.mapState.selectedAddress.ifBlank {
                            String.format(Locale.US, "WGS-84 %.5f, %.5f", lng, lat)
                        }
                        cur.copy(
                            mapState = cur.mapState.copy(
                                selectedAddress = fallbackAddr,
                                isResolvingAddress = false,
                            ),
                        )
                    }
                }
        }
    }

    private fun triggerDebouncedPrecheck() {
        precheckDebounceJob?.cancel()
        val items = _state.value.stagedMedia
        if (items.isEmpty()) {
            _state.update {
                it.copy(submitState = it.submitState.copy(precheckPassed = true, precheckWarnings = emptyList()))
            }
            return
        }
        precheckDebounceJob = viewModelScope.launch {
            delay(300L)
            evidenceRepository.precheck(items).onSuccess { resp ->
                val mapped = resp.warnings.map { w ->
                    PrecheckWarningUi(
                        code = w.code,
                        severity = when (w.severity.uppercase()) {
                            "HARD" -> UiDefectSeverity.HARD
                            "RISK" -> UiDefectSeverity.RISK
                            else -> UiDefectSeverity.SOFT
                        },
                        message = w.message,
                    )
                }
                _state.update {
                    it.copy(
                        submitState = it.submitState.copy(
                            precheckPassed = resp.passed,
                            precheckWarnings = mapped,
                        ),
                    )
                }
            }
        }
    }
}
