package com.zhengshen.citizen.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zhengshen.citizen.core.geo.CoordinateConverter
import com.zhengshen.citizen.core.geo.GeoPoint
import java.io.File
import java.util.concurrent.TimeUnit

class CameraControllerHandle {
    internal var capturePhotoAction: ((File, (File) -> Unit, (Throwable) -> Unit) -> Unit)? = null
    internal var startVideoAction: ((File, Boolean, (Long) -> Unit, (File, Double) -> Unit, (Throwable) -> Unit) -> Unit)? = null
    internal var stopVideoAction: (() -> Unit)? = null

    fun takePhoto(outputFile: File, onSaved: (File) -> Unit, onError: (Throwable) -> Unit) {
        val action = capturePhotoAction
        if (action == null) {
            onError(IllegalStateException("相机尚未就绪"))
            return
        }
        action(outputFile, onSaved, onError)
    }

    fun startVideo(
        outputFile: File,
        withAudio: Boolean,
        onDurationMs: (Long) -> Unit,
        onFinished: (File, Double) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val action = startVideoAction
        if (action == null) {
            onError(IllegalStateException("录像通道尚未就绪"))
            return
        }
        action(outputFile, withAudio, onDurationMs, onFinished, onError)
    }

    fun stopVideo() {
        stopVideoAction?.invoke()
    }
}

@SuppressLint("MissingPermission")
@Composable
fun CameraXPreviewHost(
    mode: CaptureModeUi,
    flashEnabled: Boolean,
    controllerHandle: CameraControllerHandle,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var activeRecording by remember { mutableStateOf<Recording?>(null) }

    LaunchedEffect(boundCamera, flashEnabled) {
        runCatching {
            boundCamera?.cameraControl?.enableTorch(flashEnabled)
        }
    }

    DisposableEffect(previewView, mode, lifecycleOwner) {
        val view = previewView ?: return@DisposableEffect onDispose {}
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var cameraProvider: ProcessCameraProvider? = null

        providerFuture.addListener(
            {
                runCatching {
                    val provider = providerFuture.get()
                    cameraProvider = provider
                    provider.unbindAll()

                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = view.surfaceProvider
                    }
                    val selector = CameraSelector.DEFAULT_BACK_CAMERA

                    if (mode == CaptureModeUi.DUAL_PHOTO) {
                        val imageCapture = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                            .setJpegQuality(95)
                            .build()
                        val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
                        boundCamera = camera
                        controllerHandle.stopVideoAction = null
                        controllerHandle.startVideoAction = null
                        controllerHandle.capturePhotoAction = { outputFile, onSaved, onError ->
                            val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
                            imageCapture.takePicture(
                                options,
                                mainExecutor,
                                object : ImageCapture.OnImageSavedCallback {
                                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                        onSaved(outputFile)
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        onError(exception)
                                    }
                                },
                            )
                        }
                    } else {
                        val qualitySelector = QualitySelector.fromOrderedList(
                            listOf(Quality.FHD, Quality.HD, Quality.SD),
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                        )
                        val recorder = Recorder.Builder()
                            .setQualitySelector(qualitySelector)
                            .build()
                        val videoCapture = VideoCapture.withOutput(recorder)
                        val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, videoCapture)
                        boundCamera = camera
                        controllerHandle.capturePhotoAction = null
                        controllerHandle.startVideoAction = { outputFile, withAudio, onDurationMs, onFinished, onError ->
                            activeRecording?.stop()
                            val fileOptions = FileOutputOptions.Builder(outputFile).build()
                            var pending = videoCapture.output.prepareRecording(context, fileOptions)
                            val audioGranted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (withAudio && audioGranted) {
                                pending = pending.withAudioEnabled()
                            }
                            activeRecording = pending.start(mainExecutor) { event ->
                                when (event) {
                                    is VideoRecordEvent.Status -> {
                                        val ms = TimeUnit.NANOSECONDS.toMillis(event.recordingStats.recordedDurationNanos)
                                        onDurationMs(ms)
                                    }
                                    is VideoRecordEvent.Finalize -> {
                                        activeRecording = null
                                        if (event.hasError()) {
                                            onError(IllegalStateException("视频录制异常（错误码 ${event.error}）"))
                                        } else {
                                            val secs = event.recordingStats.recordedDurationNanos / 1_000_000_000.0
                                            onFinished(outputFile, secs)
                                        }
                                    }
                                }
                            }
                        }
                        controllerHandle.stopVideoAction = {
                            activeRecording?.stop()
                        }
                    }
                }.onFailure { err ->
                    onCameraError(err.message ?: "无法启动摄像头")
                }
            },
            mainExecutor,
        )

        onDispose {
            runCatching { activeRecording?.stop() }
            activeRecording = null
            controllerHandle.capturePhotoAction = null
            controllerHandle.startVideoAction = null
            controllerHandle.stopVideoAction = null
            runCatching { cameraProvider?.unbindAll() }
            boundCamera = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(boundCamera, previewView) {
                detectTapGestures { offset ->
                    val view = previewView ?: return@detectTapGestures
                    val camera = boundCamera ?: return@detectTapGestures
                    val point = view.meteringPointFactory.createPoint(offset.x, offset.y)
                    val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                        .setAutoCancelDuration(3, TimeUnit.SECONDS)
                        .build()
                    runCatching { camera.cameraControl.startFocusAndMetering(action) }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    previewView = this
                }
            },
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
fun rememberWgs84Location(hasLocationPermission: Boolean): State<GeoPoint?> {
    val context = LocalContext.current
    val pointState = remember { mutableStateOf<GeoPoint?>(null) }

    DisposableEffect(hasLocationPermission) {
        if (!hasLocationPermission) {
            return@DisposableEffect onDispose {}
        }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@DisposableEffect onDispose {}

        fun applyLocation(loc: Location?) {
            if (loc != null && CoordinateConverter.isValidWgs84(loc.longitude, loc.latitude)) {
                pointState.value = GeoPoint(lng = loc.longitude, lat = loc.latitude)
            }
        }

        runCatching {
            val bestLast = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
                .maxByOrNull { it.time }
            applyLocation(bestLast)
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                applyLocation(location)
            }

            @Deprecated("Deprecated in Android API")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }

        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { provider ->
            runCatching {
                if (manager.isProviderEnabled(provider)) {
                    manager.requestLocationUpdates(provider, 2500L, 2f, listener)
                }
            }
        }

        onDispose {
            runCatching { manager.removeUpdates(listener) }
        }
    }

    return pointState
}
