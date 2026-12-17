package com.zhengshen.citizen.ui.navigation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.zhengshen.citizen.BuildConfig
import com.zhengshen.citizen.di.AppContainer
import com.zhengshen.citizen.ui.components.AmapOrOfflinePickerCanvas
import com.zhengshen.citizen.ui.components.AmapPrivacyConsentDialog
import com.zhengshen.citizen.ui.components.CameraControllerHandle
import com.zhengshen.citizen.ui.components.CameraXPreviewHost
import com.zhengshen.citizen.ui.components.CaptureModeUi
import com.zhengshen.citizen.ui.components.CitizenTab
import com.zhengshen.citizen.ui.components.LocationSearchSheetContent
import com.zhengshen.citizen.ui.components.RegionPickerSheetContent
import com.zhengshen.citizen.ui.components.ZhengshenBottomBar
import com.zhengshen.citizen.ui.components.ZoomablePhotoDialog
import com.zhengshen.citizen.ui.components.rememberWgs84Location
import com.zhengshen.citizen.ui.screens.AuthScreen
import com.zhengshen.citizen.ui.screens.CaptureCameraScreen
import com.zhengshen.citizen.ui.screens.DuplicateNoticeSheetContent
import com.zhengshen.citizen.ui.screens.HomeScreen
import com.zhengshen.citizen.ui.screens.HomeUiState
import com.zhengshen.citizen.ui.screens.MapPickerScreen
import com.zhengshen.citizen.ui.screens.MyReportsScreen
import com.zhengshen.citizen.ui.screens.NonCitizenGuideScreen
import com.zhengshen.citizen.ui.screens.PackageDetailScreen
import com.zhengshen.citizen.ui.screens.PlateConfirmSheetContent
import com.zhengshen.citizen.ui.screens.PrecheckDetailSheetContent
import com.zhengshen.citizen.ui.screens.ProfileScreen
import com.zhengshen.citizen.ui.screens.ProfileUiState
import com.zhengshen.citizen.ui.screens.RecordFilterTab
import com.zhengshen.citizen.ui.screens.SubmitConfirmScreen
import com.zhengshen.citizen.ui.theme.modalEnterTransition
import com.zhengshen.citizen.ui.theme.modalExitTransition
import com.zhengshen.citizen.ui.theme.popEnterTransition
import com.zhengshen.citizen.ui.theme.popExitTransition
import com.zhengshen.citizen.ui.theme.pushEnterTransition
import com.zhengshen.citizen.ui.theme.pushExitTransition
import com.zhengshen.citizen.ui.theme.rememberReducedMotion
import com.zhengshen.citizen.ui.theme.tabCrossfadeSpec
import com.zhengshen.citizen.ui.viewmodel.AppSessionViewModel
import com.zhengshen.citizen.ui.viewmodel.CaptureFlowEvent
import com.zhengshen.citizen.ui.viewmodel.CaptureFlowViewModel
import com.zhengshen.citizen.ui.viewmodel.ReportsViewModel
import kotlinx.coroutines.launch

object CitizenRoutes {
    const val MAIN = "main"
    const val CAMERA = "camera"
    const val SUBMIT = "submit"
    const val MAP = "map"
    const val DETAIL = "detail/{packageId}"

    fun detail(packageId: String): String = "detail/$packageId"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CitizenAppRoot(
    container: AppContainer,
    onDarkCanvasChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reducedMotion = rememberReducedMotion()
    val snackbarHostState = remember { SnackbarHostState() }

    val sessionVm: AppSessionViewModel = viewModel(
        factory = simpleFactory { AppSessionViewModel(container.preferences, container.authRepository) },
    )
    val captureVm: CaptureFlowViewModel = viewModel(
        factory = simpleFactory {
            CaptureFlowViewModel(container.mediaStore, container.evidenceRepository, container.locationRepository)
        },
    )
    val reportsVm: ReportsViewModel = viewModel(
        factory = simpleFactory {
            ReportsViewModel(container.evidenceRepository, container.locationRepository, container.preferences)
        },
    )

    val sessionState by sessionVm.uiState.collectAsState()
    val captureState by captureVm.state.collectAsState()
    val reportsState by reportsVm.state.collectAsState()

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(currentRoute, sessionState.session.isLoggedIn) {
        onDarkCanvasChanged(currentRoute == CitizenRoutes.CAMERA)
    }

    LaunchedEffect(sessionState.session.isLoggedIn, sessionState.session.isCitizen) {
        if (sessionState.session.isLoggedIn && sessionState.session.isCitizen) {
            reportsVm.refreshPackages()
        }
    }

    LaunchedEffect(Unit) {
        captureVm.events.collect { event ->
            when (event) {
                is CaptureFlowEvent.Snackbar -> snackbarHostState.showSnackbar(event.message)
                is CaptureFlowEvent.SubmittedNavigateDetail -> {
                    reportsVm.refreshPackages()
                    navController.navigate(CitizenRoutes.detail(event.packageId)) {
                        popUpTo(CitizenRoutes.MAIN) { inclusive = false }
                    }
                }
                CaptureFlowEvent.SavedToDraftNavigateRecords -> {
                    reportsVm.onSelectFilter(RecordFilterTab.DRAFTS)
                    navController.popBackStack(CitizenRoutes.MAIN, inclusive = false)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        reportsVm.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    if (!sessionState.initialized) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(strokeWidth = 2.5.dp)
        }
        return
    }

    if (!sessionState.session.isLoggedIn) {
        AuthScreen(
            state = sessionState.authForm,
            onModeChange = sessionVm::onAuthModeChange,
            onUsernameChange = sessionVm::onUsernameChange,
            onPasswordChange = sessionVm::onPasswordChange,
            onRealNameChange = sessionVm::onRealNameChange,
            onPhoneChange = sessionVm::onPhoneChange,
            onServerUrlChange = sessionVm::onServerUrlDraftChange,
            onToggleServerEditor = sessionVm::onToggleServerEditor,
            onSubmit = sessionVm::submitAuth,
        )
        return
    }

    if (!sessionState.session.isCitizen) {
        val roleDisplay = when (sessionState.session.role) {
            "ROLE_OFFICER" -> "审核民警"
            "ROLE_ADMIN" -> "系统管理员"
            else -> sessionState.session.role
        }
        val webUrl = sessionState.session.baseUrl.replace(":8080", ":5173")
        Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { _ ->
            NonCitizenGuideScreen(
                username = sessionState.session.username,
                roleDisplayName = roleDisplay,
                webUrl = webUrl,
                onCopyWebUrl = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("Web工作台地址", webUrl))
                    scope.launch { snackbarHostState.showSnackbar("已复制 Web 工作台地址") }
                },
                onSwitchAccount = sessionVm::logout,
            )
        }
        return
    }

    var currentTab by remember { mutableStateOf(CitizenTab.HOME) }
    var homeMode by remember { mutableStateOf(CaptureModeUi.DUAL_PHOTO) }
    var showServerDialog by remember { mutableStateOf(false) }
    var serverDraftUrl by remember { mutableStateOf(sessionState.session.baseUrl) }
    var showAmapPrivacyDialog by remember { mutableStateOf(false) }
    var zoomPhotoTarget by remember { mutableStateOf<Pair<Any?, String>?>(null) }

    val albumPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10),
    ) { uris ->
        if (uris.isNotEmpty()) {
            captureVm.importAlbumUris(uris) {
                if (navController.currentDestination?.route != CitizenRoutes.SUBMIT) {
                    navController.navigate(CitizenRoutes.SUBMIT)
                }
            }
        }
    }

    fun launchAlbumPicker(freshSession: Boolean) {
        if (freshSession) {
            captureVm.startFreshSession(homeMode)
        }
        albumPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { _ ->
        NavHost(
            navController = navController,
            startDestination = CitizenRoutes.MAIN,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(CitizenRoutes.MAIN) {
                Scaffold(
                    bottomBar = {
                        ZhengshenBottomBar(
                            currentTab = currentTab,
                            pendingDraftCount = reportsState.pendingDraftCount,
                            onSelectTab = { tab ->
                                currentTab = tab
                                if (tab == CitizenTab.RECORDS || tab == CitizenTab.HOME) {
                                    reportsVm.refreshPackages()
                                }
                            },
                        )
                    },
                ) { innerPadding ->
                    AnimatedContent(
                        targetState = currentTab,
                        transitionSpec = { tabCrossfadeSpec(reducedMotion) },
                        label = "mainTabContent",
                    ) { tab ->
                        when (tab) {
                            CitizenTab.HOME -> HomeScreen(
                                state = HomeUiState(
                                    userDisplayName = sessionState.session.realName.ifBlank { sessionState.session.username },
                                    serverOnline = sessionState.serverOnline,
                                    selectedMode = homeMode,
                                    pendingDraftCount = reportsState.pendingDraftCount,
                                    recentPackages = reportsState.recentTwo,
                                ),
                                onSelectMode = { homeMode = it },
                                onStartCapture = { mode ->
                                    captureVm.startFreshSession(mode)
                                    navController.navigate(CitizenRoutes.CAMERA)
                                },
                                onImportAlbum = { launchAlbumPicker(freshSession = true) },
                                onOpenDrafts = {
                                    reportsVm.onSelectFilter(RecordFilterTab.DRAFTS)
                                    currentTab = CitizenTab.RECORDS
                                },
                                onOpenAllRecords = { currentTab = CitizenTab.RECORDS },
                                onOpenPackageDetail = { id ->
                                    navController.navigate(CitizenRoutes.detail(id))
                                },
                                contentBottomPadding = innerPadding,
                            )

                            CitizenTab.RECORDS -> MyReportsScreen(
                                state = reportsState.reportsUi,
                                onSelectFilter = reportsVm::onSelectFilter,
                                onSearchPlateChange = reportsVm::onSearchPlateChange,
                                onOpenPackageDetail = { id ->
                                    navController.navigate(CitizenRoutes.detail(id))
                                },
                                onRetryDraft = reportsVm::retryDraft,
                                onResumeDraft = { draftId ->
                                    scope.launch {
                                        val draft = reportsVm.getDraftForResume(draftId)
                                        if (draft != null) {
                                            captureVm.resumeFromDraft(draft)
                                            navController.navigate(CitizenRoutes.SUBMIT)
                                        }
                                    }
                                },
                                onDeleteDraft = reportsVm::deleteDraft,
                                contentBottomPadding = innerPadding,
                            )

                            CitizenTab.PROFILE -> ProfileScreen(
                                state = ProfileUiState(
                                    realName = sessionState.session.realName.ifBlank { sessionState.session.username },
                                    username = sessionState.session.username,
                                    serverBaseUrl = sessionState.session.baseUrl,
                                    serverOnline = sessionState.serverOnline,
                                    regionCacheSummary = if (sessionState.session.regionCachedAtMs > 0L) {
                                        "全国区划已缓存（24h 有效）"
                                    } else {
                                        "首次选点自动拉取并缓存 24h"
                                    },
                                    amapPrivacySummary = when {
                                        !BuildConfig.AMAP_KEY_CONFIGURED -> "未配置 Key · 自动使用离线画布"
                                        sessionState.session.amapPrivacyAccepted -> "已授权高德在线选点"
                                        else -> "未授权 · 当前使用离线选点画布"
                                    },
                                ),
                                onEditServerUrl = {
                                    serverDraftUrl = sessionState.session.baseUrl
                                    showServerDialog = true
                                },
                                onRefreshRegions = reportsVm::refreshRegionCache,
                                onManageMapPrivacy = {
                                    if (BuildConfig.AMAP_KEY_CONFIGURED) {
                                        showAmapPrivacyDialog = true
                                    } else {
                                        scope.launch {
                                            snackbarHostState.showSnackbar("当前未配置 AMAP_ANDROID_API_KEY，已自动使用清爽离线选点画布")
                                        }
                                    }
                                },
                                onLogout = sessionVm::logout,
                                contentBottomPadding = innerPadding,
                            )
                        }
                    }
                }
            }

            composable(
                route = CitizenRoutes.CAMERA,
                enterTransition = { modalEnterTransition(reducedMotion) },
                exitTransition = { modalExitTransition(reducedMotion) },
                popEnterTransition = { modalEnterTransition(reducedMotion) },
                popExitTransition = { modalExitTransition(reducedMotion) },
            ) {
                var hasCameraPerm by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
                    )
                }
                var hasLocationPerm by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED,
                    )
                }
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { grants ->
                    hasCameraPerm = grants[Manifest.permission.CAMERA] == true || hasCameraPerm
                    hasLocationPerm = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                        grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true || hasLocationPerm
                }
                LaunchedEffect(Unit) {
                    if (!hasCameraPerm) {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.CAMERA,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.RECORD_AUDIO,
                            ),
                        )
                    }
                }

                val liveLocation by rememberWgs84Location(hasLocationPerm)
                LaunchedEffect(liveLocation) {
                    captureVm.updateLiveGps(liveLocation)
                }

                val cameraController = remember { CameraControllerHandle() }

                CaptureCameraScreen(
                    state = captureState.cameraState,
                    onClose = { navController.popBackStack() },
                    onToggleFlash = captureVm::toggleFlash,
                    onSwitchMode = captureVm::switchCameraMode,
                    onShutterClick = {
                        if (!hasCameraPerm) {
                            permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION))
                            return@CaptureCameraScreen
                        }
                        if (captureState.cameraState.mode == CaptureModeUi.DUAL_PHOTO) {
                            val file = container.mediaStore.createCameraPhotoFile()
                            cameraController.takePhoto(
                                outputFile = file,
                                onSaved = { saved -> captureVm.onPhotoCaptured(saved, liveLocation) },
                                onError = { err ->
                                    scope.launch { snackbarHostState.showSnackbar(err.message ?: "拍照失败") }
                                },
                            )
                        } else if (captureState.cameraState.isRecording) {
                            cameraController.stopVideo()
                        } else {
                            val file = container.mediaStore.createCameraVideoFile()
                            captureVm.onVideoRecordingStarted()
                            cameraController.startVideo(
                                outputFile = file,
                                withAudio = false,
                                onDurationMs = captureVm::onVideoDurationProgress,
                                onFinished = captureVm::onVideoCaptured,
                                onError = { err -> captureVm.onVideoRecordingError(err.message ?: "录像失败") },
                            )
                        }
                    },
                    onOpenAlbum = { launchAlbumPicker(freshSession = false) },
                    onProceed = { navController.navigate(CitizenRoutes.SUBMIT) },
                    previewBackdrop = {
                        if (hasCameraPerm) {
                            CameraXPreviewHost(
                                mode = captureState.cameraState.mode,
                                flashEnabled = captureState.cameraState.flashEnabled,
                                controllerHandle = cameraController,
                                onCameraError = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0xFF090B10))
                                    .padding(horizontal = 32.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CameraAlt,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(44.dp),
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "需要相机权限以开启合规取景",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White,
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = {
                                        permissionLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.CAMERA,
                                                Manifest.permission.ACCESS_FINE_LOCATION,
                                                Manifest.permission.RECORD_AUDIO,
                                            ),
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("授予相机权限")
                                }
                            }
                        }
                    },
                )
            }

            composable(
                route = CitizenRoutes.SUBMIT,
                enterTransition = { pushEnterTransition(reducedMotion) },
                exitTransition = { pushExitTransition(reducedMotion) },
                popEnterTransition = { popEnterTransition(reducedMotion) },
                popExitTransition = { popExitTransition(reducedMotion) },
            ) {
                SubmitConfirmScreen(
                    state = captureState.submitState,
                    onBack = { navController.popBackStack() },
                    onSaveDraft = captureVm::saveAsDraft,
                    onAddMoreMedia = { navController.navigate(CitizenRoutes.CAMERA) },
                    onRemoveMedia = captureVm::removeStagedMedia,
                    onRecognizePlate = captureVm::recognizePlateFromCloud,
                    onOpenPlateSheet = captureVm::openPlateSheet,
                    onOpenMapPicker = {
                        if (BuildConfig.AMAP_KEY_CONFIGURED && !sessionState.session.amapPrivacyAccepted) {
                            showAmapPrivacyDialog = true
                        }
                        navController.navigate(CitizenRoutes.MAP)
                    },
                    onToggleDescription = captureVm::toggleDescriptionExpanded,
                    onDescriptionChange = captureVm::onDescriptionChange,
                    onOpenPrecheckSheet = {
                        if (captureState.submitState.precheckWarnings.isNotEmpty()) {
                            captureVm.setPrecheckSheetVisible(true)
                        }
                    },
                    onSubmit = captureVm::submitEvidencePackage,
                )

                if (captureState.showPlateSheet) {
                    ModalBottomSheet(
                        onDismissRequest = captureVm::dismissPlateSheet,
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        PlateConfirmSheetContent(
                            candidates = captureState.plateCandidates,
                            editedPlate = captureState.editedPlate,
                            isStale = captureState.submitState.plateStale,
                            degradedMessage = captureState.plateDegradedMessage,
                            onEditedPlateChange = captureVm::onEditedPlateChange,
                            onSelectCandidate = captureVm::onEditedPlateChange,
                            onConfirmPlate = captureVm::confirmEditedPlate,
                            onDismiss = captureVm::dismissPlateSheet,
                        )
                    }
                }

                if (captureState.showPrecheckSheet) {
                    ModalBottomSheet(
                        onDismissRequest = { captureVm.setPrecheckSheetVisible(false) },
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        PrecheckDetailSheetContent(
                            warnings = captureState.submitState.precheckWarnings,
                            onDismiss = { captureVm.setPrecheckSheetVisible(false) },
                        )
                    }
                }

                val dup = captureState.duplicateNotice
                if (dup != null) {
                    ModalBottomSheet(
                        onDismissRequest = captureVm::dismissDuplicateNotice,
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        DuplicateNoticeSheetContent(
                            existingPackageNo = dup.existingPackageNo,
                            remark = dup.remark,
                            onOpenExisting = {
                                captureVm.dismissDuplicateNotice()
                                navController.navigate(CitizenRoutes.detail(dup.existingPackageId)) {
                                    popUpTo(CitizenRoutes.MAIN) { inclusive = false }
                                }
                            },
                            onDismiss = captureVm::dismissDuplicateNotice,
                        )
                    }
                }
            }

            composable(
                route = CitizenRoutes.MAP,
                enterTransition = { modalEnterTransition(reducedMotion) },
                exitTransition = { modalExitTransition(reducedMotion) },
                popEnterTransition = { modalEnterTransition(reducedMotion) },
                popExitTransition = { modalExitTransition(reducedMotion) },
            ) {
                var hasLocationPerm by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED,
                    )
                }
                val locPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { grants ->
                    hasLocationPerm = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                        grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
                }
                val liveLoc by rememberWgs84Location(hasLocationPerm)
                val onlineAvailable = BuildConfig.AMAP_KEY_CONFIGURED && sessionState.session.amapPrivacyAccepted

                MapPickerScreen(
                    state = captureState.mapState.copy(onlineMapMode = onlineAvailable),
                    onBack = { navController.popBackStack() },
                    onSearchClick = captureVm::openSearchSheet,
                    onApplyExifGps = captureVm::applyExifGpsBackfill,
                    onLocateMe = {
                        if (!hasLocationPerm) {
                            locPermLauncher.launch(
                                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                            )
                        } else {
                            captureVm.applyCurrentDeviceLocation(liveLoc)
                        }
                    },
                    onOpenRegionPicker = captureVm::openRegionSheet,
                    onConfirmLocation = {
                        captureVm.confirmMapSelection()
                        navController.popBackStack()
                    },
                    mapCanvasContent = {
                        AmapOrOfflinePickerCanvas(
                            wgsLng = captureState.mapState.wgsLng,
                            wgsLat = captureState.mapState.wgsLat,
                            privacyAccepted = sessionState.session.amapPrivacyAccepted,
                            onDraggingChanged = captureVm::onMapDraggingChanged,
                            onWgsCenterSettled = captureVm::onMapCenterSettled,
                        )
                    },
                )

                if (captureState.showRegionSheet) {
                    ModalBottomSheet(
                        onDismissRequest = captureVm::dismissRegionSheet,
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        RegionPickerSheetContent(
                            tree = captureState.regionTree,
                            isLoading = captureState.isLoadingRegions,
                            errorMessage = captureState.regionError,
                            onSelectRegion = captureVm::onSelectRegionPath,
                            onDismiss = captureVm::dismissRegionSheet,
                        )
                    }
                }

                if (captureState.showSearchSheet) {
                    ModalBottomSheet(
                        onDismissRequest = captureVm::dismissSearchSheet,
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        LocationSearchSheetContent(
                            query = captureState.poiQuery,
                            items = captureState.poiResults,
                            isSearching = captureState.isSearchingPoi,
                            sourceLabel = captureState.poiSourceLabel,
                            onQueryChange = captureVm::onPoiQueryChange,
                            onSelectPoi = captureVm::onSelectPoi,
                            onDismiss = captureVm::dismissSearchSheet,
                        )
                    }
                }
            }

            composable(
                route = CitizenRoutes.DETAIL,
                arguments = listOf(navArgument("packageId") { type = NavType.StringType }),
                enterTransition = { pushEnterTransition(reducedMotion) },
                exitTransition = { pushExitTransition(reducedMotion) },
                popEnterTransition = { popEnterTransition(reducedMotion) },
                popExitTransition = { popExitTransition(reducedMotion) },
            ) { entry ->
                val packageId = entry.arguments?.getString("packageId").orEmpty()
                LaunchedEffect(packageId) {
                    if (packageId.isNotBlank()) {
                        reportsVm.loadPackageDetail(packageId)
                    }
                }

                val detailUi = reportsState.detailState
                when {
                    reportsState.isLoadingDetail && detailUi == null -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp)
                    }

                    detailUi != null -> PackageDetailScreen(
                        state = detailUi,
                        onBack = { navController.popBackStack() },
                        onSelectMedia = reportsVm::selectDetailMedia,
                        onSelectKeyframe = reportsVm::selectDetailKeyframe,
                        onOpenZoomViewer = {
                            val m = detailUi.mediaItems.getOrNull(detailUi.selectedMediaIndex)
                            if (m != null && !m.isVideo && !m.accessUrl.isNullOrBlank()) {
                                zoomPhotoTarget = m.accessUrl to m.title
                            }
                        },
                        onRetakeForDefects = {
                            val rawDto = reportsState.detailRawDto
                            if (rawDto != null) {
                                captureVm.startRetakeFromDetail(rawDto)
                                navController.navigate(CitizenRoutes.CAMERA)
                            }
                        },
                        mediaClient = container.mediaClient,
                    )

                    else -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = reportsState.detailError ?: "未能加载案件详情",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(onClick = { reportsVm.loadPackageDetail(packageId) }) {
                            Text("重新加载")
                        }
                    }
                }
            }
        }
    }

    if (showAmapPrivacyDialog) {
        AmapPrivacyConsentDialog(
            onAccept = {
                sessionVm.setAmapPrivacyAccepted(true)
                showAmapPrivacyDialog = false
            },
            onDecline = {
                sessionVm.setAmapPrivacyAccepted(false)
                showAmapPrivacyDialog = false
            },
        )
    }

    if (showServerDialog) {
        ModalBottomSheet(
            onDismissRequest = { showServerDialog = false },
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = "配置后端服务地址", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "USB 真机使用 adb reverse tcp:8080 tcp:8080 可直连 http://127.0.0.1:8080，也可填写局域网 IP。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextField(
                    value = serverDraftUrl,
                    onValueChange = { serverDraftUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text("http://127.0.0.1:8080") },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                TextButton(onClick = { serverDraftUrl = BuildConfig.DEFAULT_BASE_URL }) {
                    Text("设为默认本机反代（http://127.0.0.1:8080）")
                }
                Button(
                    onClick = {
                        sessionVm.saveServerUrl(serverDraftUrl) {
                            showServerDialog = false
                            scope.launch { snackbarHostState.showSnackbar("后端服务地址已更新") }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("保存并测试连接")
                }
            }
        }
    }

    val zoomTarget = zoomPhotoTarget
    if (zoomTarget != null) {
        ZoomablePhotoDialog(
            imageModel = zoomTarget.first,
            title = zoomTarget.second,
            onDismiss = { zoomPhotoTarget = null },
        )
    }
}

private inline fun <reified VM : ViewModel> simpleFactory(crossinline creator: () -> VM): ViewModelProvider.Factory {
    return object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = creator() as T
    }
}
