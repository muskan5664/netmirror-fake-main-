package com.example.ui.parent

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.Child
import kotlinx.coroutines.delay

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LiveMapDialog(
    child: Child,
    onClose: () -> Unit,
    onOpenLiveCamera: () -> Unit,
    onRefreshLocation: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isMapLoaded by remember { mutableStateOf(false) }
    var isSatelliteView by remember { mutableStateOf(false) }

    LaunchedEffect(child.id) {
        val lastTs = maxOf(child.lastLocation?.timestamp ?: 0L, child.lastSyncTime)
        if (lastTs == 0L || (System.currentTimeMillis() - lastTs) > 30_000L) {
            onRefreshLocation?.invoke()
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

    // Seconds ago live counter
    var secondsAgo by remember { mutableLongStateOf(0L) }
    LaunchedEffect(child.lastLocation?.timestamp) {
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
    val acc = child.lastLocation?.accuracy ?: 15f
    val childName = child.name.ifEmpty { "Child" }
    val escapedChildName = remember(childName) { LiveMapSecurity.escapeHtmlText(childName) }

    val mapUrl = remember(safeLat, safeLng, isSatelliteView, hasValidLocation, escapedChildName) {
        if (!hasValidLocation || !validBounds) "" else {
            // OpenStreetMap static and interactive embedded HTML (strictly escaped text & validated coords)
        """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
            <style>
                * { box-sizing: border-box; margin: 0; padding: 0; }
                html, body { width: 100%; height: 100%; overflow: hidden; background: #e8eaed; font-family: -apple-system, Roboto, sans-serif; }
                #map-container { position: relative; width: 100%; height: 100%; }
                iframe { width: 100%; height: 100%; border: none; }
                .center-marker {
                    position: absolute;
                    top: 50%;
                    left: 50%;
                    transform: translate(-50%, -50%);
                    pointer-events: none;
                    display: flex;
                    flex-direction: column;
                    align-items: center;
                    z-index: 999;
                }
                .name-tag {
                    background: #202124;
                    color: #fff;
                    font-size: 11px;
                    font-weight: 600;
                    padding: 3px 8px;
                    border-radius: 12px;
                    box-shadow: 0 2px 6px rgba(0,0,0,0.4);
                    margin-bottom: 4px;
                    white-space: nowrap;
                }
                .pin-pulse {
                    position: relative;
                    width: 24px;
                    height: 24px;
                }
                .pin-core {
                    width: 24px;
                    height: 24px;
                    background: #1a73e8;
                    border: 3px solid #ffffff;
                    border-radius: 50%;
                    box-shadow: 0 2px 8px rgba(0,0,0,0.5);
                }
                .radar-wave {
                    position: absolute;
                    top: -12px;
                    left: -12px;
                    width: 48px;
                    height: 48px;
                    border-radius: 50%;
                    background: rgba(26, 115, 232, 0.35);
                    animation: pulse 1.6s infinite ease-out;
                }
                @keyframes pulse {
                    0% { transform: scale(0.3); opacity: 1; }
                    100% { transform: scale(1.6); opacity: 0; }
                }
            </style>
        </head>
        <body>
            <div id="map-container">
                <iframe 
                    id="map-frame"
                    src="https://www.openstreetmap.org/export/embed.html?bbox=${safeLng - 0.006}%2C${safeLat - 0.004}%2C${safeLng + 0.006}%2C${safeLat + 0.004}&amp;layer=${if (isSatelliteView) "hot" else "mapnik"}"
                    loading="eager">
                </iframe>
                <div class="center-marker">
                    <div class="name-tag">$escapedChildName</div>
                    <div class="pin-pulse">
                        <div class="radar-wave"></div>
                        <div class="pin-core"></div>
                    </div>
                </div>
            </div>
        </body>
        </html>
        """.trimIndent()
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (!hasValidLocation) {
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
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Waiting for live GPS coordinates from the child device.\nEnsure GPS and internet are active on the device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "🔋 ${child.batteryLevel}% ${if (child.isCharging) "(Charging)" else ""}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(onClick = onClose) {
                            Text("Close")
                        }
                    }
                } else {
                    // Interactive Live Map View
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = false
                                settings.databaseEnabled = false
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.loadsImagesAutomatically = true
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: android.webkit.WebResourceRequest?
                                    ): Boolean {
                                        val targetUrl = request?.url?.toString().orEmpty()
                                        return !LiveMapSecurity.isAllowedMapUrl(targetUrl)
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        isMapLoaded = true
                                    }
                                }
                                tag = mapUrl
                                loadDataWithBaseURL("https://www.openstreetmap.org", mapUrl, "text/html", "UTF-8", null)
                                webViewRef = this
                            }
                        },
                        update = { view ->
                            if (view.tag != mapUrl) {
                                view.tag = mapUrl
                                view.loadDataWithBaseURL("https://www.openstreetmap.org", mapUrl, "text/html", "UTF-8", null)
                            }
                        },
                        onRelease = { webView ->
                            try {
                                webView.stopLoading()
                                webView.webChromeClient = null
                                webView.webViewClient = android.webkit.WebViewClient()
                                webView.onPause()
                                webView.removeAllViews()
                                webView.destroy()
                            } catch (e: Exception) {
                                // Ignore
                            }
                            webViewRef = null
                        }
                    )

                // Top Floating Status Header (WhatsApp Live style)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .align(Alignment.TopCenter),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                    tonalElevation = 6.dp,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (secondsAgo <= 5) "● Sharing live right now" else "Updated $secondsAgo sec ago",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        IconButton(onClick = onClose) {
                            Icon(Icons.Filled.Close, contentDescription = "Close Live Map")
                        }
                    }
                }

                // Map Action Buttons (Right side: Layers & Recenter)
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Google Street / Satellite Toggle Button
                    SmallFloatingActionButton(
                        onClick = {
                            isSatelliteView = !isSatelliteView
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ) {
                        Icon(
                            Icons.Filled.Layers, 
                            contentDescription = if (isSatelliteView) "Switch to Street Map" else "Switch to Satellite Map"
                        )
                    }

                    // Recenter & Refresh Floating Action Button
                    FloatingActionButton(
                        onClick = {
                            onRefreshLocation?.invoke()
                            webViewRef?.loadDataWithBaseURL("https://www.openstreetmap.org", mapUrl, "text/html", "UTF-8", null)
                        },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ) {
                        Icon(Icons.Filled.MyLocation, contentDescription = "Recenter and Refresh Child Location")
                    }
                }

                // Bottom Floating Control Card
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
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
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Accuracy: ±${acc.toInt()}m",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Text(
                                text = "🔋 ${child.batteryLevel}% ${if (child.isCharging) "(Charging)" else ""}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Lat: ${String.format("%.5f", lat)}, Lng: ${String.format("%.5f", lng)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Turn-by-turn Navigation in Google Maps
                            OutlinedButton(
                                onClick = {
                                    val uri = Uri.parse("google.navigation:q=$lat,$lng")
                                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                        setPackage("com.google.android.apps.maps")
                                    }
                                    try {
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        val webUri = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lng")
                                        context.startActivity(Intent(Intent.ACTION_VIEW, webUri))
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Navigate")
                            }

                            // Watch Live Camera Button
                            FilledTonalButton(
                                onClick = onOpenLiveCamera,
                                modifier = Modifier.weight(1f)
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
}

