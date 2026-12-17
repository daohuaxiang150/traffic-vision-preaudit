package com.zhengshen.citizen.ui.preview

import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.zhengshen.citizen.ui.components.CaptureModeUi
import com.zhengshen.citizen.ui.components.CitizenTab
import com.zhengshen.citizen.ui.components.UiDefectSeverity
import com.zhengshen.citizen.ui.components.UiPackageStatus
import com.zhengshen.citizen.ui.components.ZhengshenBottomBar
import com.zhengshen.citizen.ui.screens.AuthScreen
import com.zhengshen.citizen.ui.screens.AuthUiState
import com.zhengshen.citizen.ui.screens.CaptureCameraScreen
import com.zhengshen.citizen.ui.screens.CaptureCameraUiState
import com.zhengshen.citizen.ui.screens.DetailDefectUi
import com.zhengshen.citizen.ui.screens.DetailKeyframeUi
import com.zhengshen.citizen.ui.screens.DetailMediaUi
import com.zhengshen.citizen.ui.screens.DraftItemUi
import com.zhengshen.citizen.ui.screens.HomeScreen
import com.zhengshen.citizen.ui.screens.HomeUiState
import com.zhengshen.citizen.ui.screens.MapPickerScreen
import com.zhengshen.citizen.ui.screens.MapPickerUiState
import com.zhengshen.citizen.ui.screens.MyReportsScreen
import com.zhengshen.citizen.ui.screens.MyReportsUiState
import com.zhengshen.citizen.ui.screens.PackageDetailScreen
import com.zhengshen.citizen.ui.screens.PackageDetailUiState
import com.zhengshen.citizen.ui.screens.PlateCandidateUi
import com.zhengshen.citizen.ui.screens.PlateConfirmSheetContent
import com.zhengshen.citizen.ui.screens.ProfileUiState
import com.zhengshen.citizen.ui.screens.RecentPackageSummaryUi
import com.zhengshen.citizen.ui.screens.StagedMediaUi
import com.zhengshen.citizen.ui.screens.SubmitConfirmScreen
import com.zhengshen.citizen.ui.screens.SubmitConfirmUiState
import com.zhengshen.citizen.ui.theme.ZhengshenTheme

private const val PHONE_SPEC = "spec:width=411dp,height=915dp,dpi=420"

object SampleUiFixtures {
    val homeState = HomeUiState(
        userDisplayName = "王市民",
        serverOnline = true,
        selectedMode = CaptureModeUi.DUAL_PHOTO,
        pendingDraftCount = 1,
        recentPackages = listOf(
            RecentPackageSummaryUi(
                packageId = "101",
                plate = "京A·T0001",
                locationText = "朝阳区建国路辅路近国贸桥",
                relativeTime = "10 分钟前",
                status = UiPackageStatus.REVIEWING,
            ),
            RecentPackageSummaryUi(
                packageId = "102",
                plate = "京AD88219",
                locationText = "海淀区中关村南大街西侧",
                relativeTime = "昨天 18:14",
                status = UiPackageStatus.RETURNED_FOR_CORRECTION,
                returnHint = "需补正：两张照片拍摄间隔不足 10 秒，建议按瑕疵重拍",
            ),
        ),
    )

    val cameraDualCountdownState = CaptureCameraUiState(
        mode = CaptureModeUi.DUAL_PHOTO,
        flashEnabled = false,
        gpsLocked = true,
        gpsDriftMeters = 4,
        capturedPhotoCount = 1,
        elapsedIntervalSec = 6.2f,
        targetIntervalSec = 10f,
    )

    val cameraVideoCompliantState = CaptureCameraUiState(
        mode = CaptureModeUi.SHORT_VIDEO,
        flashEnabled = false,
        gpsLocked = true,
        gpsDriftMeters = 3,
        isRecording = true,
        videoDurationSec = 13.4f,
        targetVideoSec = 12f,
    )

    val submitConfirmState = SubmitConfirmUiState(
        mediaItems = listOf(
            StagedMediaUi("m1", "原图 1", false, "14:20:01"),
            StagedMediaUi("m2", "原图 2", false, "14:20:14"),
        ),
        metadataSummary = "2 张原图 · EXIF 完整 · 间隔 13.0s · GPS 偏移 4m",
        plate = "京AT0001",
        plateConfirmed = true,
        plateStale = false,
        locationText = "北京市朝阳区建国路辅路近国贸桥",
        regionLabel = "北京市 · 朝阳区",
        wgsCoordinateLabel = "WGS-84 116.45821, 39.90874",
        precheckPassed = true,
    )

    val mapOnlineState = MapPickerUiState(
        onlineMapMode = true,
        showExifGpsPill = true,
        selectedAddress = "北京市朝阳区建国路辅路近国贸桥",
        regionPathLabel = "北京市 · 朝阳区",
        wgsLng = 116.458210,
        wgsLat = 39.908742,
    )

    val mapOfflineState = MapPickerUiState(
        onlineMapMode = false,
        showExifGpsPill = false,
        selectedAddress = "北京市朝阳区（离线坐标选点）",
        regionPathLabel = "北京市 · 朝阳区",
        wgsLng = 116.458210,
        wgsLat = 39.908742,
    )

    val myReportsState = MyReportsUiState(
        packages = listOf(
            RecentPackageSummaryUi(
                packageId = "101",
                plate = "京A·T0001",
                locationText = "朝阳区建国路辅路近国贸桥",
                relativeTime = "10 分钟前",
                status = UiPackageStatus.REVIEWING,
            ),
            RecentPackageSummaryUi(
                packageId = "102",
                plate = "京AD88219",
                locationText = "海淀区中关村南大街西侧",
                relativeTime = "昨天 18:14",
                status = UiPackageStatus.RETURNED_FOR_CORRECTION,
                returnHint = "需补正：两张照片拍摄间隔不足 10 秒",
            ),
            RecentPackageSummaryUi(
                packageId = "103",
                plate = "沪B·62901",
                locationText = "东城区王府井大街南口",
                relativeTime = "3 天前",
                status = UiPackageStatus.ADOPTED,
            ),
        ),
        drafts = listOf(
            DraftItemUi(
                draftId = "d1",
                plate = "京N·3K892",
                locationText = "朝阳区三里屯路西侧",
                mediaCount = 2,
                statusText = "等待网络重传",
                updatedLabel = "刚刚",
            ),
        ),
    )

    val packageDetailReturnedState = PackageDetailUiState(
        packageId = "102",
        packageNo = "ZS20261214000010284",
        reportedPlate = "京AD88219",
        detectedPlate = "京AD88219",
        status = UiPackageStatus.RETURNED_FOR_CORRECTION,
        locationText = "海淀区中关村南大街西侧非机动车道",
        districtLabel = "北京市 · 海淀区",
        captureSpanText = "12-14 14:20:01 至 14:20:15",
        mediaItems = listOf(
            DetailMediaUi(
                id = "v1",
                isVideo = true,
                title = "原视频 1080p",
                metaLabel = "14.2s",
                keyframes = listOf(
                    DetailKeyframeUi(0, "首帧", "00:00.5"),
                    DetailKeyframeUi(1, "中帧", "00:07.1"),
                    DetailKeyframeUi(2, "尾帧", "00:13.7"),
                ),
            ),
        ),
        returnReason = "首尾照片拍摄间隔不足 10 秒，且第二张画面局部反光偏强，请原地按引导补拍或改录 12 秒短视频后重新提交。",
        defects = listOf(
            DetailDefectUi(
                id = "def1",
                defectCode = "R02_PHOTO_MIN_INTERVAL_SEC",
                defectName = "拍摄间隔不足",
                severity = UiDefectSeverity.HARD,
                detailMessage = "首尾有效 EXIF 拍摄间隔为 6.2 秒，未达到大于 10 秒的要求。",
            ),
            DetailDefectUi(
                id = "def2",
                defectCode = "VISION_OVEREXPOSED",
                defectName = "画面局部过曝",
                severity = UiDefectSeverity.SOFT,
                detailMessage = "第二张照片车尾反光区域高光占比偏高，建议避开正对强光拍摄。",
            ),
        ),
    )

    val profileState = ProfileUiState()
}

@Preview(name = "1. Home Light", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun HomeScreenLightPreview() {
    ZhengshenTheme(darkTheme = false) {
        Scaffold(
            bottomBar = {
                ZhengshenBottomBar(
                    currentTab = CitizenTab.HOME,
                    pendingDraftCount = 1,
                    onSelectTab = {},
                )
            },
        ) { innerPadding ->
            HomeScreen(
                state = SampleUiFixtures.homeState,
                onSelectMode = {},
                onStartCapture = {},
                onImportAlbum = {},
                onOpenDrafts = {},
                onOpenAllRecords = {},
                onOpenPackageDetail = {},
                contentBottomPadding = innerPadding,
            )
        }
    }
}

@Preview(name = "2. Home Dark", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun HomeScreenDarkPreview() {
    ZhengshenTheme(darkTheme = true) {
        Scaffold(
            bottomBar = {
                ZhengshenBottomBar(
                    currentTab = CitizenTab.HOME,
                    pendingDraftCount = 1,
                    onSelectTab = {},
                )
            },
        ) { innerPadding ->
            HomeScreen(
                state = SampleUiFixtures.homeState,
                onSelectMode = {},
                onStartCapture = {},
                onImportAlbum = {},
                onOpenDrafts = {},
                onOpenAllRecords = {},
                onOpenPackageDetail = {},
                contentBottomPadding = innerPadding,
            )
        }
    }
}

@Preview(name = "3. Camera Dual-Photo Countdown", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun CaptureCameraDualPhotoPreview() {
    ZhengshenTheme(darkTheme = true) {
        CaptureCameraScreen(
            state = SampleUiFixtures.cameraDualCountdownState,
            onClose = {},
            onToggleFlash = {},
            onSwitchMode = {},
            onShutterClick = {},
            onOpenAlbum = {},
            onProceed = {},
        )
    }
}

@Preview(name = "4. Camera Video Compliant", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun CaptureCameraVideoPreview() {
    ZhengshenTheme(darkTheme = true) {
        CaptureCameraScreen(
            state = SampleUiFixtures.cameraVideoCompliantState,
            onClose = {},
            onToggleFlash = {},
            onSwitchMode = {},
            onShutterClick = {},
            onOpenAlbum = {},
            onProceed = {},
        )
    }
}

@Preview(name = "5. Submit Confirm", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun SubmitConfirmLightPreview() {
    ZhengshenTheme(darkTheme = false) {
        SubmitConfirmScreen(
            state = SampleUiFixtures.submitConfirmState,
            onBack = {},
            onSaveDraft = {},
            onAddMoreMedia = {},
            onRemoveMedia = {},
            onRecognizePlate = {},
            onOpenPlateSheet = {},
            onOpenMapPicker = {},
            onToggleDescription = {},
            onDescriptionChange = {},
            onOpenPrecheckSheet = {},
            onSubmit = {},
        )
    }
}

@Preview(name = "6. Plate OCR Confirm Sheet", widthDp = 411, showBackground = true)
@Composable
fun PlateConfirmSheetPreview() {
    ZhengshenTheme(darkTheme = false) {
        PlateConfirmSheetContent(
            candidates = listOf(
                PlateCandidateUi("京AT0001", 0.96f, "第 1 张原图"),
                PlateCandidateUi("京AT000I", 0.72f, "第 2 张原图"),
            ),
            editedPlate = "京AT0001",
            isStale = false,
            degradedMessage = null,
            onEditedPlateChange = {},
            onSelectCandidate = {},
            onConfirmPlate = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "7. Map Picker Online", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun MapPickerOnlinePreview() {
    ZhengshenTheme(darkTheme = false) {
        MapPickerScreen(
            state = SampleUiFixtures.mapOnlineState,
            onBack = {},
            onSearchClick = {},
            onApplyExifGps = {},
            onLocateMe = {},
            onOpenRegionPicker = {},
            onConfirmLocation = {},
        )
    }
}

@Preview(name = "8. Map Picker Offline Fallback", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun MapPickerOfflinePreview() {
    ZhengshenTheme(darkTheme = false) {
        MapPickerScreen(
            state = SampleUiFixtures.mapOfflineState,
            onBack = {},
            onSearchClick = {},
            onApplyExifGps = {},
            onLocateMe = {},
            onOpenRegionPicker = {},
            onConfirmLocation = {},
        )
    }
}

@Preview(name = "9. My Reports List", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun MyReportsLightPreview() {
    ZhengshenTheme(darkTheme = false) {
        Scaffold(
            bottomBar = {
                ZhengshenBottomBar(
                    currentTab = CitizenTab.RECORDS,
                    pendingDraftCount = 1,
                    onSelectTab = {},
                )
            },
        ) { innerPadding ->
            MyReportsScreen(
                state = SampleUiFixtures.myReportsState,
                onSelectFilter = {},
                onSearchPlateChange = {},
                onOpenPackageDetail = {},
                onRetryDraft = {},
                onResumeDraft = {},
                onDeleteDraft = {},
                contentBottomPadding = innerPadding,
            )
        }
    }
}

@Preview(name = "10. Package Detail & Retake", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun PackageDetailReturnedPreview() {
    ZhengshenTheme(darkTheme = false) {
        PackageDetailScreen(
            state = SampleUiFixtures.packageDetailReturnedState,
            onBack = {},
            onSelectMedia = {},
            onSelectKeyframe = {},
            onOpenZoomViewer = {},
            onRetakeForDefects = {},
        )
    }
}

@Preview(name = "11. Auth Screen", device = PHONE_SPEC, showSystemUi = true)
@Composable
fun AuthScreenLightPreview() {
    ZhengshenTheme(darkTheme = false) {
        AuthScreen(
            state = AuthUiState(username = "citizen01"),
            onModeChange = {},
            onUsernameChange = {},
            onPasswordChange = {},
            onRealNameChange = {},
            onPhoneChange = {},
            onServerUrlChange = {},
            onToggleServerEditor = {},
            onSubmit = {},
        )
    }
}
