package com.example.ui.parent

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.Child
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

@Composable
fun LiveMapDialog(
    child: Child,
    onClose: () -> Unit,
    onOpenLiveCamera: () -> Unit,
    onRefreshLocation: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    var isSatelliteView by remember { mutableStateOf(false) }
    var isRefreshingLocation by remember { mutableStateOf(false) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var failedTilesCount by remember { mutableIntStateOf(0) }
    var loadedTilesCount by remember { mutableIntStateOf(0) }
    var lastErrorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(child.id) {
        val lastTs = maxOf(child.lastLocation?.timestamp ?: 0L, child.lastSyncTime)
        if (lastTs == 0L || (System.currentTimeMillis() - lastTs) > 30_000L) {
            isRefreshingLocation = true
            onRefreshLocation?.invoke()
            delay(5_000L)
            isRefreshingLocation = false
        }
    }

    LaunchedEffect(child.lastLocation?.timestamp) {
        if (isRefreshingLocation) {
            isRefreshingLocation = false
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )
    val radarScale by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radarScale"
    )

    // Seconds ago live counter
    var secondsAgo by remember { mutableLongStateOf(0L) }
    LaunchedEffect(child.lastLocation?.timestamp, child.lastSyncTime) {
        while (true) {
            val ts = child.lastLocation?.timestamp ?: child.lastSyncTime
            if (ts > 0) {
                secondsAgo = ((System.currentTimeMillis() - ts) / 1000).coerceAtLeast(0)
            }
            delay(1000)
        }
    }

    val hasValidLocation = child.lastLocation != null &&
        child.lastLocation.latitude != 0.0 &&
        child.lastLocation.longitude != 0.0 &&
        !(child.lastLocation.latitude == 28.6139 && child.lastLocation.longitude == 77.2090)

    val lat = if (hasValidLocation) child.lastLocation!!.latitude else 0.0
    val lng = if (hasValidLocation) child.lastLocation!!.longitude else 0.0
    val validBounds = lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
    val safeLat = if (validBounds) lat else 0.0
    val safeLng = if (validBounds) lng else 0.0
    val acc = (child.lastLocation?.accuracy ?: 15f).let { if (it.isFinite() && it > 0f) it else 15f }
    val initialZoom = remember(child.id) { LiveMapSecurity.recommendedZoomForAccuracy(acc) }
    val childName = child.name.ifEmpty { "Child" }

    // Camera state for native Compose map
    var centerLat by remember(child.id) { mutableDoubleStateOf(safeLat) }
    var centerLng by remember(child.id) { mutableDoubleStateOf(safeLng) }
    var zoom by remember(child.id) { mutableIntStateOf(initialZoom) }
    var pinchAccumulator by remember { mutableFloatStateOf(1f) }
    var canvasWidthPx by remember { mutableIntStateOf(0) }
    var canvasHeightPx by remember { mutableIntStateOf(0) }

    // Keep map centered if it just transitioned from invalid to valid coordinates
    LaunchedEffect(hasValidLocation, child.id) {
        if (hasValidLocation && validBounds) {
            centerLat = safeLat
            centerLng = safeLng
            zoom = LiveMapSecurity.recommendedZoomForAccuracy(acc)
        }
    }

    // Tile bitmap state map rendered directly in Compose Canvas (ZERO WebView!)
    val tileBitmaps = remember { mutableStateMapOf<String, ImageBitmap>() }
    val tileAttempted = remember(retryNonce, isSatelliteView) { mutableSetOf<String>() }

    // Compute visible tiles for current camera viewport
    val visibleTileKeys = remember(
        centerLat, centerLng, zoom, isSatelliteView, canvasWidthPx, canvasHeightPx, hasValidLocation, retryNonce
    ) {
        if (!hasValidLocation || !validBounds || canvasWidthPx <= 0 || canvasHeightPx <= 0) {
            emptyList()
        } else {
            NativeMapMath.computeVisibleTiles(
                centerLat = centerLat,
                centerLng = centerLng,
                zoom = zoom,
                viewportWidthPx = canvasWidthPx.toDouble(),
                viewportHeightPx = canvasHeightPx.toDouble(),
                tileSizePx = with(density) { NativeMapMath.BASE_TILE_SIZE_DP.dp.toPx() }.toDouble().coerceAtLeast(256.0)
            ).map { tile ->
                val prefix = if (isSatelliteView) "S" else "M"
                "$prefix/${tile.z}/${tile.wrappedX}/${tile.y}" to tile
            }
        }
    }

    // Reset error counters when switching layers or retrying
    LaunchedEffect(isSatelliteView, retryNonce) {
        failedTilesCount = 0
        loadedTilesCount = 0
        lastErrorMessage = null
    }

    // Asynchronously load visible tiles via OkHttp with memory + disk caching + 3-provider fallback
    LaunchedEffect(visibleTileKeys, isSatelliteView, retryNonce) {
        if (visibleTileKeys.isEmpty()) return@LaunchedEffect
        val appCtx = context.applicationContext
        for ((key, tile) in visibleTileKeys) {
            val cachedMem = NativeMapTileLoader.getFromMemory(key)
            if (cachedMem != null) {
                if (!tileBitmaps.containsKey(key)) {
                    tileBitmaps[key] = cachedMem
                }
                loadedTilesCount = tileBitmaps.keys.count {
                    it.startsWith(if (isSatelliteView) "S/" else "M/")
                }
                continue
            }
            if (!tileAttempted.add(key)) continue
            launch(Dispatchers.IO) {
                val result = NativeMapTileLoader.fetchTile(
                    context = appCtx,
                    cacheKey = key,
                    z = tile.z,
                    x = tile.wrappedX,
                    y = tile.y,
                    satellite = isSatelliteView
                )
                withContext(Dispatchers.Main) {
                    if (result.bitmap != null) {
                        tileBitmaps[key] = result.bitmap
                        loadedTilesCount = tileBitmaps.keys.count {
                            it.startsWith(if (isSatelliteView) "S/" else "M/")
                        }
                        lastErrorMessage = null
                    } else {
                        failedTilesCount++
                        if (result.error != null) {
                            lastErrorMessage = result.error
                        }
                    }
                }
            }
        }
    }

    val accuracyColor = when {
        acc <= 25f -> Color(0xFF2E7D32)
        acc <= 75f -> Color(0xFFEF6C00)
        else -> MaterialTheme.colorScheme.error
    }

    val accuracyLabel = when {
        acc <= 25f -> "High GPS (±${acc.roundToInt()}m)"
        acc <= 75f -> "Medium (±${acc.roundToInt()}m)"
        else -> "Approx (±${acc.roundToInt()}m)"
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            shape = RoundedCornerShape(24.dp),
            color = if (isSatelliteView) Color(0xFF1B2430) else Color(0xFFDFE5EC)
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                if (!hasValidLocation || !validBounds) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(90.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = pulseAlpha)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.MyLocation,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(modifier = Modifier.height(20.dp))
                            Text(
                                text = "Locating $childName's Phone...",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Waiting for live GPS coordinates from the child device.\nMake sure Location/GPS and internet are ON on the child phone.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Battery: ${child.batteryLevel}% ${if (child.isCharging) "(Charging)" else ""}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        isRefreshingLocation = true
                                        onRefreshLocation?.invoke()
                                    },
                                    modifier = Modifier.testTag("live_map_retry_button")
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Refresh")
                                }
                                Button(
                                    onClick = onClose,
                                    modifier = Modifier.testTag("live_map_close_button")
                                ) {
                                    Text("Close")
                                }
                            }
                        }
                    }
                } else {
                    val tileSizePx = with(density) { NativeMapMath.BASE_TILE_SIZE_DP.dp.toPx() }.toDouble().coerceAtLeast(256.0)
                    val bgColor = if (isSatelliteView) Color(0xFF1B2430) else Color(0xFFDFE5EC)
                    val gridColor = if (isSatelliteView) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)

                    // 100% Native Jetpack Compose Canvas Map (ZERO WebView — never white-screens!)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .background(bgColor)
                            .onSizeChanged { size ->
                                canvasWidthPx = size.width
                                canvasHeightPx = size.height
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (zoom < NativeMapMath.MAX_ZOOM) zoom++
                                    }
                                )
                            }
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, gestureZoom, _ ->
                                    if (pan != Offset.Zero) {
                                        val cW = NativeMapMath.latLngToWorld(centerLat, centerLng, zoom, tileSizePx)
                                        val next = NativeMapMath.worldToLatLng(
                                            worldX = cW.first - pan.x,
                                            worldY = cW.second - pan.y,
                                            zoom = zoom,
                                            tileSizePx = tileSizePx
                                        )
                                        centerLat = next.first
                                        centerLng = next.second
                                    }
                                    if (gestureZoom != 1f) {
                                        pinchAccumulator *= gestureZoom
                                        if (pinchAccumulator >= 1.35f) {
                                            if (zoom < NativeMapMath.MAX_ZOOM) zoom++
                                            pinchAccumulator = 1f
                                        } else if (pinchAccumulator <= 0.72f) {
                                            if (zoom > NativeMapMath.MIN_ZOOM) zoom--
                                            pinchAccumulator = 1f
                                        }
                                    }
                                }
                            }
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width.toDouble()
                            val h = size.height.toDouble()
                            if (w <= 0 || h <= 0) return@Canvas

                            // Cartographic fallback grid so screen is never bare white
                            val step = 40.dp.toPx()
                            var gx = 0f
                            while (gx < size.width) {
                                drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                                gx += step
                            }
                            var gy = 0f
                            while (gy < size.height) {
                                drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                                gy += step
                            }

                            val cW = NativeMapMath.latLngToWorld(centerLat, centerLng, zoom, tileSizePx)
                            val topLeftX = cW.first - w / 2.0
                            val topLeftY = cW.second - h / 2.0
                            val drawTileInt = ceil(tileSizePx).toInt() + 1

                            // Draw all loaded tiles aligned to exact Mercator screen coordinates
                            val tiles = NativeMapMath.computeVisibleTiles(
                                centerLat = centerLat,
                                centerLng = centerLng,
                                zoom = zoom,
                                viewportWidthPx = w,
                                viewportHeightPx = h,
                                tileSizePx = tileSizePx
                            )
                            val layerPrefix = if (isSatelliteView) "S" else "M"
                            for (tile in tiles) {
                                val key = "$layerPrefix/${tile.z}/${tile.wrappedX}/${tile.y}"
                                val leftPx = (tile.x * tileSizePx - topLeftX).roundToInt()
                                val topPx = (tile.y * tileSizePx - topLeftY).roundToInt()
                                val bmp = tileBitmaps[key] ?: NativeMapTileLoader.getFromMemory(key)
                                if (bmp != null) {
                                    drawImage(
                                        image = bmp,
                                        dstOffset = IntOffset(leftPx, topPx),
                                        dstSize = IntSize(drawTileInt, drawTileInt)
                                    )
                                } else {
                                    // Smooth parent-tile fallback while zoom tile downloads
                                    val parentZ = tile.z - 1
                                    if (parentZ >= NativeMapMath.MIN_ZOOM) {
                                        val parentX = floor(tile.wrappedX / 2.0).toInt()
                                        val parentY = floor(tile.y / 2.0).toInt()
                                        val parentKey = "$layerPrefix/$parentZ/$parentX/$parentY"
                                        val parentBmp = tileBitmaps[parentKey] ?: NativeMapTileLoader.getFromMemory(parentKey)
                                        if (parentBmp != null) {
                                            val subX = (tile.wrappedX % 2) * (parentBmp.width / 2)
                                            val subY = (tile.y % 2) * (parentBmp.height / 2)
                                            drawImage(
                                                image = parentBmp,
                                                srcOffset = IntOffset(subX, subY),
                                                srcSize = IntSize(parentBmp.width / 2, parentBmp.height / 2),
                                                dstOffset = IntOffset(leftPx, topPx),
                                                dstSize = IntSize(drawTileInt, drawTileInt)
                                            )
                                        }
                                    }
                                }
                            }

                            // Child exact screen position
                            val pW = NativeMapMath.latLngToWorld(safeLat, safeLng, zoom, tileSizePx)
                            val pinX = (w / 2.0 + (pW.first - cW.first)).toFloat()
                            val pinY = (h / 2.0 + (pW.second - cW.second)).toFloat()

                            // Real geographic accuracy circle
                            val metersPerPx = NativeMapMath.metersPerPixel(safeLat, zoom, tileSizePx)
                            val radiusPx = (acc / metersPerPx.coerceAtLeast(0.01)).toFloat()
                                .coerceIn(18.dp.toPx(), size.width * 0.65f)
                            drawCircle(
                                color = Color(0xFF1A73E8).copy(alpha = 0.16f),
                                radius = radiusPx,
                                center = Offset(pinX, pinY)
                            )
                            drawCircle(
                                color = Color(0xFF1A73E8).copy(alpha = 0.6f),
                                radius = radiusPx,
                                center = Offset(pinX, pinY),
                                style = Stroke(width = 2.dp.toPx())
                            )

                            // Radar pulse ring
                            val basePinPx = 14.dp.toPx()
                            val radarAlpha = (1f - (radarScale - 0.4f) / 1.5f).coerceIn(0f, 0.55f)
                            drawCircle(
                                color = Color(0xFF1A73E8).copy(alpha = radarAlpha),
                                radius = basePinPx * radarScale,
                                center = Offset(pinX, pinY)
                            )

                            // Pin core + crisp white ring
                            drawCircle(
                                color = Color.Black.copy(alpha = 0.25f),
                                radius = 12.dp.toPx(),
                                center = Offset(pinX, pinY + 2.dp.toPx())
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 11.dp.toPx(),
                                center = Offset(pinX, pinY)
                            )
                            drawCircle(
                                color = Color(0xFF1A73E8),
                                radius = 8.dp.toPx(),
                                center = Offset(pinX, pinY)
                            )
                        }

                        // Floating child name label pinned above marker (only while pin is in view)
                        if (canvasWidthPx > 0 && canvasHeightPx > 0) {
                            val cW = NativeMapMath.latLngToWorld(centerLat, centerLng, zoom, tileSizePx)
                            val pW = NativeMapMath.latLngToWorld(safeLat, safeLng, zoom, tileSizePx)
                            val pinX = (canvasWidthPx / 2.0 + (pW.first - cW.first)).roundToInt()
                            val pinY = (canvasHeightPx / 2.0 + (pW.second - cW.second)).roundToInt()
                            if (pinX in -40..(canvasWidthPx + 40) && pinY in -40..(canvasHeightPx + 40)) {
                                val labelLiftPx = with(density) { 42.dp.roundToPx() }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFF202124).copy(alpha = 0.92f),
                                    shadowElevation = 4.dp,
                                    modifier = Modifier
                                        .offset {
                                            IntOffset(
                                                x = (pinX - with(density) { 44.dp.roundToPx() }).coerceIn(12, (canvasWidthPx - 120).coerceAtLeast(12)),
                                                y = (pinY - labelLiftPx).coerceIn(10, (canvasHeightPx - 80).coerceAtLeast(10))
                                            )
                                        }
                                ) {
                                    Text(
                                        text = childName,
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        // Small tile attribution tag
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color.White.copy(alpha = 0.78f),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 18.dp, bottom = 152.dp)
                        ) {
                            Text(
                                text = if (isSatelliteView) "Imagery © Esri" else "© OpenStreetMap • Esri",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF202124),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    // Loading indicator while fetching first tiles
                    AnimatedVisibility(
                        visible = loadedTilesCount == 0 && failedTilesCount < 3,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = 90.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                            shadowElevation = 6.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = "Loading map tiles...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    // Clear retry banner if tile servers are blocked / offline
                    AnimatedVisibility(
                        visible = loadedTilesCount == 0 && failedTilesCount >= 3,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp, vertical = 80.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            shadowElevation = 6.dp
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Filled.WifiOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Map tiles could not load",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = lastErrorMessage?.let { "$it — check internet or tap Retry." }
                                        ?: "Check internet connection or tap Retry. You can also open Google Maps below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        retryNonce++
                                    },
                                    modifier = Modifier.testTag("live_map_retry_button")
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Retry Map")
                                }
                            }
                        }
                    }

                    // Top Floating Status Header
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                            .align(Alignment.TopCenter),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        tonalElevation = 6.dp,
                        shadowElevation = 6.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF4CAF50).copy(alpha = pulseAlpha))
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "$childName's Live Location",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = when {
                                            isRefreshingLocation -> "Requesting fresh GPS fix..."
                                            secondsAgo <= 10 -> "Updated just now"
                                            secondsAgo < 60 -> "Updated ${secondsAgo}s ago"
                                            else -> "Updated ${secondsAgo / 60}m ${secondsAgo % 60}s ago"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }

                            IconButton(
                                onClick = onClose,
                                modifier = Modifier.testTag("live_map_close_button")
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Close Live Map")
                            }
                        }
                    }

                    // Right-side Map Controls (Layer Toggle, Zoom +, Zoom -, Recenter & Refresh)
                    Column(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        SmallFloatingActionButton(
                            onClick = { isSatelliteView = !isSatelliteView },
                            containerColor = if (isSatelliteView) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            contentColor = if (isSatelliteView) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("live_map_layer_button")
                        ) {
                            Icon(
                                Icons.Filled.Layers,
                                contentDescription = if (isSatelliteView) "Switch to Street Map" else "Switch to Satellite Map"
                            )
                        }

                        SmallFloatingActionButton(
                            onClick = { if (zoom < NativeMapMath.MAX_ZOOM) zoom++ },
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("live_map_zoom_in_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = "Zoom In")
                        }

                        SmallFloatingActionButton(
                            onClick = { if (zoom > NativeMapMath.MIN_ZOOM) zoom-- },
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("live_map_zoom_out_button")
                        ) {
                            Icon(Icons.Filled.Remove, contentDescription = "Zoom Out")
                        }

                        FloatingActionButton(
                            onClick = {
                                isRefreshingLocation = true
                                centerLat = safeLat
                                centerLng = safeLng
                                zoom = LiveMapSecurity.recommendedZoomForAccuracy(acc)
                                onRefreshLocation?.invoke()
                            },
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.testTag("live_map_recenter_button")
                        ) {
                            if (isRefreshingLocation) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            } else {
                                Icon(Icons.Filled.MyLocation, contentDescription = "Recenter and Refresh Child Location")
                            }
                        }
                    }

                    // Bottom Floating Control Card
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                            .align(Alignment.BottomCenter),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
                        tonalElevation = 8.dp,
                        shadowElevation = 8.dp
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.Navigation,
                                        contentDescription = null,
                                        tint = accuracyColor,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = accuracyLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accuracyColor
                                    )
                                }

                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Text(
                                        text = if (isSatelliteView) "Satellite • z$zoom" else "Street • z$zoom",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%.5f, %.5f", safeLat, safeLng),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "${child.batteryLevel}% ${if (child.isCharging) "Charging" else "Battery"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val uri = Uri.parse(String.format(Locale.US, "google.navigation:q=%f,%f", safeLat, safeLng))
                                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                            setPackage("com.google.android.apps.maps")
                                        }
                                        try {
                                            context.startActivity(intent)
                                        } catch (_: Exception) {
                                            val webUri = Uri.parse(
                                                String.format(
                                                    Locale.US,
                                                    "https://www.google.com/maps/search/?api=1&query=%f,%f",
                                                    safeLat,
                                                    safeLng
                                                )
                                            )
                                            context.startActivity(Intent(Intent.ACTION_VIEW, webUri))
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("live_map_navigate_button")
                                ) {
                                    Icon(Icons.Filled.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Google Maps")
                                }

                                FilledTonalButton(
                                    onClick = onOpenLiveCamera,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("live_map_camera_button")
                                ) {
                                    Icon(Icons.Filled.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Live Camera")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

data class MapTileCoord(
    val z: Int,
    val x: Int,
    val wrappedX: Int,
    val y: Int
)

object NativeMapMath {
    const val MIN_ZOOM = 3
    const val MAX_ZOOM = 19
    const val BASE_TILE_SIZE_DP = 256f

    fun clampLat(lat: Double): Double = lat.coerceIn(-85.0511, 85.0511)

    fun wrapLng(lng: Double): Double {
        var v = lng
        while (v < -180.0) v += 360.0
        while (v > 180.0) v -= 360.0
        return v
    }

    fun latLngToWorld(lat: Double, lng: Double, zoom: Int, tileSizePx: Double = 256.0): Pair<Double, Double> {
        val scale = tileSizePx * 2.0.pow(zoom.toDouble())
        val x = (lng + 180.0) / 360.0 * scale
        val rad = clampLat(lat) * PI / 180.0
        val y = (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * scale
        return x to y
    }

    fun worldToLatLng(worldX: Double, worldY: Double, zoom: Int, tileSizePx: Double = 256.0): Pair<Double, Double> {
        val scale = tileSizePx * 2.0.pow(zoom.toDouble())
        val lng = wrapLng(worldX / scale * 360.0 - 180.0)
        val n = PI - 2.0 * PI * worldY / scale
        val lat = clampLat(180.0 / PI * atan(sinh(n)))
        return lat to lng
    }

    fun metersPerPixel(lat: Double, zoom: Int, tileSizePx: Double = 256.0): Double {
        return (156543.03392 * cos(clampLat(lat) * PI / 180.0) / 2.0.pow(zoom.toDouble())) * (256.0 / tileSizePx)
    }

    fun computeVisibleTiles(
        centerLat: Double,
        centerLng: Double,
        zoom: Int,
        viewportWidthPx: Double,
        viewportHeightPx: Double,
        tileSizePx: Double = 256.0
    ): List<MapTileCoord> {
        val z = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val maxIdx = 1 shl z
        val cW = latLngToWorld(centerLat, centerLng, z, tileSizePx)
        val topLeftX = cW.first - viewportWidthPx / 2.0
        val topLeftY = cW.second - viewportHeightPx / 2.0

        val minTx = floor(topLeftX / tileSizePx).toInt()
        val maxTx = floor((topLeftX + viewportWidthPx) / tileSizePx).toInt()
        val minTy = floor(topLeftY / tileSizePx).toInt().coerceAtLeast(0)
        val maxTy = floor((topLeftY + viewportHeightPx) / tileSizePx).toInt().coerceAtMost(maxIdx - 1)

        val result = ArrayList<MapTileCoord>()
        for (ty in minTy..maxTy) {
            for (tx in minTx..maxTx) {
                val wrapped = ((tx % maxIdx) + maxIdx) % maxIdx
                result.add(MapTileCoord(z = z, x = tx, wrappedX = wrapped, y = ty))
            }
        }
        return result
    }

    fun tileUrlCandidates(z: Int, x: Int, y: Int, satellite: Boolean): List<String> {
        return if (satellite) {
            listOf(
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x",
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/$z/$y/$x",
                "https://tile.openstreetmap.org/$z/$x/$y.png"
            )
        } else {
            listOf(
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/$z/$y/$x",
                "https://tile.openstreetmap.org/$z/$x/$y.png",
                "https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/$z/$y/$x"
            )
        }
    }
}

private data class TileFetchResult(
    val bitmap: ImageBitmap? = null,
    val error: String? = null
)

private object NativeMapTileLoader {
    private val memoryCache = LruCache<String, ImageBitmap>(72)

    @Volatile
    private var httpClient: OkHttpClient? = null

    private fun getClient(context: Context): OkHttpClient {
        httpClient?.let { return it }
        synchronized(this) {
            httpClient?.let { return it }
            // Delete legacy v1 tile cache that may contain old CARTO "API key required" tiles
            try {
                File(context.applicationContext.cacheDir, "native_map_tiles").deleteRecursively()
            } catch (_: Exception) {}
            val cacheDir = File(context.applicationContext.cacheDir, "native_map_tiles_v2")
            val cache = Cache(cacheDir, 25L * 1024L * 1024L)
            val created = OkHttpClient.Builder()
                .cache(cache)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            httpClient = created
            return created
        }
    }

    fun getFromMemory(cacheKey: String): ImageBitmap? = memoryCache.get(cacheKey)

    fun fetchTile(
        context: Context,
        cacheKey: String,
        z: Int,
        x: Int,
        y: Int,
        satellite: Boolean
    ): TileFetchResult {
        memoryCache.get(cacheKey)?.let { return TileFetchResult(bitmap = it) }
        val client = getClient(context)
        val urls = NativeMapMath.tileUrlCandidates(z, x, y, satellite)
        var lastErr: String? = null

        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "ParentalSafetyApp/1.5 (Android; +https://www.openstreetmap.org)")
                    .header("Referer", "https://www.openstreetmap.org/")
                    .header("Accept", "image/png,image/jpeg,image/*")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body?.bytes()
                        if (bytes != null && bytes.isNotEmpty()) {
                            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (decoded != null) {
                                val img = decoded.asImageBitmap()
                                memoryCache.put(cacheKey, img)
                                return TileFetchResult(bitmap = img)
                            } else {
                                lastErr = "Invalid tile image"
                            }
                        } else {
                            lastErr = "Empty tile response"
                        }
                    } else {
                        lastErr = "HTTP ${resp.code}"
                    }
                }
            } catch (e: Exception) {
                lastErr = e.javaClass.simpleName
            }
        }
        return TileFetchResult(bitmap = null, error = lastErr)
    }
}

object LiveMapSecurity {
    fun escapeHtmlText(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length + 16)
        for (ch in input) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun isAllowedMapUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = java.net.URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "https") return false
            if (uri.userInfo != null) return false
            val host = uri.host?.lowercase() ?: return false
            host == "openstreetmap.org" || host.endsWith(".openstreetmap.org")
        } catch (_: Exception) {
            false
        }
    }

    fun recommendedZoomForAccuracy(accuracyMeters: Float): Int {
        if (!accuracyMeters.isFinite() || accuracyMeters <= 0f) return 16
        return when {
            accuracyMeters <= 25f -> 17
            accuracyMeters <= 80f -> 16
            accuracyMeters <= 250f -> 15
            accuracyMeters <= 800f -> 14
            else -> 13
        }
    }
}
