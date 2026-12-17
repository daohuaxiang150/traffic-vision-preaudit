package com.zhengshen.citizen.ui.components

import android.os.Bundle
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.model.CameraPosition
import com.amap.api.maps.model.LatLng
import com.zhengshen.citizen.BuildConfig
import com.zhengshen.citizen.core.geo.CoordinateConverter
import com.zhengshen.citizen.core.geo.GeoPoint

@Composable
fun AmapOrOfflinePickerCanvas(
    wgsLng: Double,
    wgsLat: Double,
    privacyAccepted: Boolean,
    onDraggingChanged: (Boolean) -> Unit,
    onWgsCenterSettled: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canUseAmap = BuildConfig.AMAP_KEY_CONFIGURED && privacyAccepted
    if (canUseAmap) {
        RealAmapCanvas(
            wgsLng = wgsLng,
            wgsLat = wgsLat,
            onDraggingChanged = onDraggingChanged,
            onWgsCenterSettled = onWgsCenterSettled,
            modifier = modifier,
        )
    } else {
        InteractiveOfflineCoordinateCanvas(
            wgsLng = wgsLng,
            wgsLat = wgsLat,
            onDraggingChanged = onDraggingChanged,
            onWgsCenterSettled = onWgsCenterSettled,
            modifier = modifier,
        )
    }
}

@Composable
private fun RealAmapCanvas(
    wgsLng: Double,
    wgsLat: Double,
    onDraggingChanged: (Boolean) -> Unit,
    onWgsCenterSettled: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnDrag by rememberUpdatedState(onDraggingChanged)
    val latestOnSettled by rememberUpdatedState(onWgsCenterSettled)

    val mapView = remember(context) {
        MapsInitializer.updatePrivacyShow(context.applicationContext, true, true)
        MapsInitializer.updatePrivacyAgree(context.applicationContext, true)
        MapView(context).apply { onCreate(Bundle()) }
    }
    var aMapRef by remember { mutableStateOf<AMap?>(null) }
    var ignoreNextFinish by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { mapView.onDestroy() }
        }
    }

    LaunchedEffect(aMapRef, wgsLng, wgsLat) {
        val amap = aMapRef ?: return@LaunchedEffect
        val gcj = CoordinateConverter.wgs84ToGcj02(wgsLng, wgsLat)
        val target = LatLng(gcj.lat, gcj.lng)
        val current = amap.cameraPosition?.target
        val distMeters = if (current != null) {
            CoordinateConverter.haversineMeters(current.longitude, current.latitude, target.longitude, target.latitude)
        } else {
            Double.MAX_VALUE
        }
        if (distMeters > 4.0) {
            ignoreNextFinish = true
            amap.animateCamera(CameraUpdateFactory.newLatLngZoom(target, 17f))
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = {
            mapView.apply {
                val amap = map
                amap.uiSettings.isZoomControlsEnabled = false
                amap.uiSettings.isMyLocationButtonEnabled = false
                val gcj = CoordinateConverter.wgs84ToGcj02(wgsLng, wgsLat)
                amap.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(gcj.lat, gcj.lng), 17f))
                amap.setOnCameraChangeListener(
                    object : AMap.OnCameraChangeListener {
                        override fun onCameraChange(position: CameraPosition?) {
                            latestOnDrag(true)
                        }

                        override fun onCameraChangeFinish(position: CameraPosition?) {
                            latestOnDrag(false)
                            if (ignoreNextFinish) {
                                ignoreNextFinish = false
                                return
                            }
                            val target = position?.target ?: return
                            val wgs = CoordinateConverter.gcj02ToWgs84(target.longitude, target.latitude)
                            latestOnSettled(wgs)
                        }
                    },
                )
                aMapRef = amap
            }
        },
    )
}

@Composable
private fun InteractiveOfflineCoordinateCanvas(
    wgsLng: Double,
    wgsLat: Double,
    onDraggingChanged: (Boolean) -> Unit,
    onWgsCenterSettled: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = MaterialTheme.colorScheme.surfaceContainerLow
    val grid = MaterialTheme.colorScheme.outlineVariant
    val primary = MaterialTheme.colorScheme.primary

    var liveLng by remember(wgsLng) { mutableDoubleStateOf(wgsLng) }
    var liveLat by remember(wgsLat) { mutableDoubleStateOf(wgsLat) }
    var gridOffsetX by remember { mutableDoubleStateOf(0.0) }
    var gridOffsetY by remember { mutableDoubleStateOf(0.0) }

    val latestOnDrag by rememberUpdatedState(onDraggingChanged)
    val latestOnSettled by rememberUpdatedState(onWgsCenterSettled)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bg)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { latestOnDrag(true) },
                    onDragEnd = {
                        latestOnDrag(false)
                        latestOnSettled(GeoPoint(lng = liveLng, lat = liveLat))
                    },
                    onDragCancel = { latestOnDrag(false) },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        gridOffsetX += dragAmount.x.toDouble()
                        gridOffsetY += dragAmount.y.toDouble()
                        liveLng = (liveLng - dragAmount.x * 0.000008).coerceIn(-180.0, 180.0)
                        liveLat = (liveLat + dragAmount.y * 0.000008).coerceIn(-90.0, 90.0)
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val step = 36.dp.toPx()
            val shiftX = ((gridOffsetX % step) + step) % step
            val shiftY = ((gridOffsetY % step) + step) % step
            var x = shiftX.toFloat() - step
            while (x <= size.width + step) {
                drawLine(grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += step
            }
            var y = shiftY.toFloat() - step
            while (y <= size.height + step) {
                drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += step
            }
            val center = Offset(size.width / 2f, size.height * 0.43f)
            drawCircle(
                color = primary.copy(alpha = 0.08f),
                radius = 96.dp.toPx(),
                center = center,
            )
            drawCircle(
                color = primary.copy(alpha = 0.35f),
                radius = 96.dp.toPx(),
                center = center,
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)),
                ),
            )
        }
    }
}

@Composable
fun AmapPrivacyConsentDialog(
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDecline,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(text = "在线地图隐私合规说明", style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Text(
                text = "启用在线高德地图选点前需征得您的同意。同意后仅用于地图渲染与拖图选点，所有入库与上传坐标全程保持 WGS-84 标准；若拒绝，仍可使用离线选点画布、全国三级行政区划联动及云端地点检索。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(onClick = onAccept, shape = RoundedCornerShape(10.dp)) {
                Text("同意并启用在线地图")
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) {
                Text("暂不启用，使用离线画布")
            }
        },
    )
}
