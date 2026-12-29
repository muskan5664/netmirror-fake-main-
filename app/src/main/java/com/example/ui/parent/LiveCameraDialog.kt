package com.example.ui.parent

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.example.data.model.Child
import com.example.data.model.LiveStreamSession
import com.example.webrtc.WebRtcManager
import io.getstream.webrtc.android.ui.VideoTextureViewRenderer
import org.webrtc.RendererCommon

@Composable
fun LiveCameraDialog(
    child: Child,
    session: LiveStreamSession?,
    onClose: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleTorch: () -> Unit,
    onSendAnswer: (String) -> Unit = {},
    onSendIceCandidate: (org.webrtc.IceCandidate) -> Unit = {},
    onSendIceCandidatesBatch: (List<org.webrtc.IceCandidate>) -> Unit = {},
    onRestartSession: () -> Unit = {}
) {
    val context = LocalContext.current
    var reconnectTrigger by remember { mutableIntStateOf(0) }
    val webRtcManager = remember(context, reconnectTrigger) { WebRtcManager(context) }

    val remoteVideoTrack by webRtcManager.remoteVideoTrack.collectAsState()
    val callStatus by webRtcManager.callStatus.collectAsState()
    val connectionState by webRtcManager.connectionState.collectAsState()
    val activeAudioDevice by webRtcManager.activeAudioDevice.collectAsState()

    val streamType = session?.streamType?.ifEmpty { "CAMERA" } ?: "CAMERA"
    val isScreenMode = streamType == "SCREEN"
    val isAudioMode = streamType == "AUDIO"

    var isAudioMuted by remember { mutableStateOf(false) }
    var reconnectAttempt by remember { mutableIntStateOf(0) }
    var isReconnecting by remember { mutableStateOf(false) }

    val bluetoothPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && !isScreenMode) {
            webRtcManager.refreshAudioRoute()
        }
    }

    // Start WebRTC Parent Viewer BEFORE processing any remote Offer SDP or ICE candidates
    var viewerReady by remember(webRtcManager) { mutableStateOf(false) }
    LaunchedEffect(webRtcManager) {
        if (!isScreenMode) {
            webRtcManager.startParentAudioRouting()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val hasBtConnect = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasBtConnect) {
                    bluetoothPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
        }
        webRtcManager.onIceCandidatesBatchGenerated = { batch ->
            onSendIceCandidatesBatch(batch)
        }
        webRtcManager.startParentViewer(
            onIceCandidateGenerated = { candidate ->
                onSendIceCandidate(candidate)
            }
        )
        viewerReady = true
    }

    // Re-apply active Bluetooth/headset/speaker route cleanly after WebRTC connects
    LaunchedEffect(connectionState, webRtcManager) {
        if (!isScreenMode && connectionState == org.webrtc.PeerConnection.PeerConnectionState.CONNECTED) {
            webRtcManager.refreshAudioRoute()
        }
    }

    // Handle incoming WebRTC Offer SDP from Child (strictly after viewerReady so offer is never dropped)
    var lastHandledOffer by remember { mutableStateOf("") }
    var lastSessionId by remember { mutableStateOf("") }
    var lastHandledManager by remember { mutableStateOf<WebRtcManager?>(null) }
    LaunchedEffect(viewerReady, session?.offerSdp, session?.sessionId, webRtcManager) {
        if (!viewerReady) return@LaunchedEffect
        val currentSid = session?.sessionId ?: ""
        if (currentSid != lastSessionId || lastHandledManager !== webRtcManager) {
            lastSessionId = currentSid
            lastHandledOffer = ""
        }
        val offer = session?.offerSdp
        if (!offer.isNullOrEmpty() && offer != lastHandledOffer) {
            val accepted = webRtcManager.handleRemoteOfferAndCreateAnswer(offer) { answerSdp ->
                onSendAnswer(answerSdp.description)
            }
            if (accepted) {
                lastHandledOffer = offer
                lastHandledManager = webRtcManager
            }
        }
    }

    // Handle incoming ICE candidates from Child (Caller)
    val processedCandidates = remember { mutableSetOf<String>() }
    var lastCandidatesSessionId by remember { mutableStateOf("") }
    var lastCandidatesManager by remember { mutableStateOf<WebRtcManager?>(null) }
    LaunchedEffect(viewerReady, session?.callerCandidates, session?.sessionId, webRtcManager) {
        if (!viewerReady) return@LaunchedEffect
        val sid = session?.sessionId ?: ""
        if (sid != lastCandidatesSessionId || lastCandidatesManager !== webRtcManager) {
            lastCandidatesSessionId = sid
            lastCandidatesManager = webRtcManager
            processedCandidates.clear()
        }
        session?.callerCandidates?.forEach { candMap ->
            val candStr = (candMap["candidate"] as? String) ?: (candMap["sdp"] as? String) ?: ""
            if (candStr.isNotEmpty() && !processedCandidates.contains(candStr)) {
                processedCandidates.add(candStr)
                webRtcManager.addRemoteIceCandidate(candMap)
            }
        }
    }

    // Fallback live frame decode when WebRTC is negotiating or traversing strict Carrier CGNAT
    val fallbackBitmap = remember(session?.latestFrameBase64, session?.sessionId) {
        val b64 = session?.latestFrameBase64
        if (!b64.isNullOrEmpty()) {
            try {
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            } catch (e: Exception) {
                null
            }
        } else null
    }

    // Automatic Reconnect on WebRTC FAILED:
    // - Never restart Screen Mirroring (would invalidate active MediaProjection & re-prompt child)
    // - Never restart when live relay fallback frames are already displaying cleanly
    // - When restarting Camera/Audio, always request a fresh child session so the child accepts the new Answer SDP
    LaunchedEffect(connectionState, isScreenMode, session?.offerSdp, fallbackBitmap != null) {
        val hasFallbackFeed = fallbackBitmap != null
        val awaitingOffer = session?.offerSdp.isNullOrEmpty()
        if (isScreenMode || awaitingOffer || hasFallbackFeed) {
            isReconnecting = false
            return@LaunchedEffect
        }
        if (connectionState == org.webrtc.PeerConnection.PeerConnectionState.FAILED) {
            if (reconnectAttempt < 2) {
                isReconnecting = true
                reconnectAttempt++
                android.util.Log.d("LiveCameraDialog", "WebRTC FAILED without relay. Restarting session #$reconnectAttempt in 4s...")
                kotlinx.coroutines.delay(4000L)
                onRestartSession()
                reconnectTrigger++
            } else {
                isReconnecting = false
            }
        } else if (connectionState == org.webrtc.PeerConnection.PeerConnectionState.CONNECTED) {
            reconnectAttempt = 0
            isReconnecting = false
        }
    }

    // Call Duration Counter
    var callSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000L)
            callSeconds++
        }
    }

    val formattedDuration = remember(callSeconds) {
        val mins = callSeconds / 60
        val secs = callSeconds % 60
        "%02d:%02d".format(mins, secs)
    }

    var activeRenderer by remember { mutableStateOf<VideoTextureViewRenderer?>(null) }
    var hasFirstFrameRendered by remember(remoteVideoTrack, webRtcManager) { mutableStateOf(false) }

    DisposableEffect(remoteVideoTrack, activeRenderer) {
        val track = remoteVideoTrack
        val renderer = activeRenderer
        if (track != null && renderer != null) {
            try {
                track.addSink(renderer)
            } catch (e: Exception) {
                android.util.Log.w("LiveCameraDialog", "addSink notice: ${e.message}")
            }
        }
        onDispose {
            if (track != null && renderer != null) {
                try {
                    track.removeSink(renderer)
                } catch (_: Exception) {}
            }
        }
    }

    DisposableEffect(webRtcManager) {
        onDispose {
            try {
                activeRenderer?.let { remoteVideoTrack?.removeSink(it) }
                webRtcManager.close()
            } catch (e: Exception) {
                android.util.Log.w("LiveCameraDialog", "Error closing WebRtcManager: ${e.message}")
            }
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF101214) // Deep modern dark video call canvas
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Video stream surface, One-Way Audio live monitor, fallback frame, or connecting state
                if (isAudioMode) {
                    val isAudioConnected = connectionState == org.webrtc.PeerConnection.PeerConnectionState.CONNECTED
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(136.dp)
                                .clip(CircleShape)
                                .background(
                                    (if (isAudioConnected) Color(0xFF00E676) else Color(0xFF42A5F5))
                                        .copy(alpha = if (isAudioMuted) 0.15f else pulseAlpha * 0.35f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(CircleShape)
                                    .background(if (isAudioConnected) Color(0xFF1B5E20) else MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (isAudioMuted) Icons.Filled.MicOff else Icons.Filled.Headphones,
                                    contentDescription = "One-Way Audio",
                                    tint = Color.White,
                                    modifier = Modifier.size(48.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                        Text(
                            text = child.name.ifEmpty { "Child Device" },
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        val audioStatusMsg = session?.statusMessage.orEmpty()
                        val hasAudioError = audioStatusMsg.contains("error", ignoreCase = true) ||
                            audioStatusMsg.contains("not granted", ignoreCase = true) ||
                            audioStatusMsg.contains("failed", ignoreCase = true) ||
                            audioStatusMsg.contains("blocked", ignoreCase = true)
                        Text(
                            text = when {
                                hasAudioError -> audioStatusMsg
                                isAudioMuted -> "Audio Muted on Parent Device"
                                isAudioConnected -> "Listening to Surroundings Live..."
                                else -> audioStatusMsg.ifEmpty { "Connecting One-Way Audio..." }
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = when {
                                hasAudioError -> Color(0xFFFF8A80)
                                isAudioConnected -> Color(0xFF81C784)
                                else -> Color(0xFF90CAF9)
                            },
                            fontWeight = FontWeight.SemiBold,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Encrypted WebRTC Audio • No Camera Needed",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.LightGray,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        if (hasAudioError || (!isAudioConnected && callSeconds >= 10)) {
                            Spacer(modifier = Modifier.height(20.dp))
                            FilledTonalButton(
                                onClick = {
                                    reconnectAttempt = 0
                                    onRestartSession()
                                    reconnectTrigger++
                                },
                                modifier = Modifier.testTag("retry_audio_button")
                            ) {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = "Retry Audio Connection",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Retry Connection")
                            }
                        }
                    }
                } else {
                    // Mount TextureView renderer whenever remoteVideoTrack exists so WebRTC can decode & render frames
                    if (remoteVideoTrack != null) {
                        AndroidView(
                            factory = { ctx ->
                                VideoTextureViewRenderer(ctx).apply {
                                    try {
                                        init(
                                            WebRtcManager.eglBase.eglBaseContext,
                                            object : RendererCommon.RendererEvents {
                                                override fun onFirstFrameRendered() {
                                                    Handler(Looper.getMainLooper()).post {
                                                        hasFirstFrameRendered = true
                                                    }
                                                }
                                                override fun onFrameResolutionChanged(
                                                    videoWidth: Int,
                                                    videoHeight: Int,
                                                    rotation: Int
                                                ) {}
                                            }
                                        )
                                    } catch (e: Exception) {
                                        android.util.Log.w("LiveCameraDialog", "VideoTextureViewRenderer init: ${e.message}")
                                    }
                                    try {
                                        setScalingType(
                                            if (isScreenMode) RendererCommon.ScalingType.SCALE_ASPECT_FIT
                                            else RendererCommon.ScalingType.SCALE_ASPECT_FILL
                                        )
                                        setMirror(!isScreenMode && session?.lensFacing == "FRONT")
                                    } catch (_: Exception) {}
                                    activeRenderer = this
                                }
                            },
                            update = { renderer ->
                                try {
                                    renderer.setScalingType(
                                        if (isScreenMode) RendererCommon.ScalingType.SCALE_ASPECT_FIT
                                        else RendererCommon.ScalingType.SCALE_ASPECT_FILL
                                    )
                                    renderer.setMirror(!isScreenMode && session?.lensFacing == "FRONT")
                                } catch (_: Exception) {}
                            },
                            onRelease = { renderer ->
                                try {
                                    remoteVideoTrack?.removeSink(renderer)
                                } catch (_: Exception) {}
                                if (activeRenderer === renderer) {
                                    activeRenderer = null
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Show fallback frames or connecting state until WebRTC actually renders its first frame
                    if (!hasFirstFrameRendered) {
                        if (fallbackBitmap != null) {
                            Image(
                                bitmap = fallbackBitmap,
                                contentDescription = "Live Frame",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0xFF101214)),
                                contentScale = if (isScreenMode) ContentScale.Fit else ContentScale.Crop
                            )
                        } else {
                            // Call / Mirror Connecting Screen
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0xFF101214))
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(110.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = pulseAlpha)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (isScreenMode) Icons.Filled.ScreenShare else Icons.Filled.Videocam,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(54.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.height(24.dp))

                                Text(
                                    text = child.name.ifEmpty { "Child Device" },
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                val statusMsg = session?.statusMessage.orEmpty()
                                val hasErrorStatus = statusMsg.contains("error", ignoreCase = true) ||
                                    statusMsg.contains("not granted", ignoreCase = true) ||
                                    statusMsg.contains("blocked", ignoreCase = true) ||
                                    statusMsg.contains("failed", ignoreCase = true)
                                Text(
                                    text = when {
                                        hasErrorStatus -> statusMsg
                                        isScreenMode && session?.offerSdp.isNullOrEmpty() -> "Waiting for screen share approval on child phone..."
                                        isScreenMode -> "Connecting live screen mirroring..."
                                        session?.offerSdp.isNullOrEmpty() -> statusMsg.ifEmpty { "Connecting video call..." }
                                        else -> "Connecting live camera stream..."
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (hasErrorStatus) Color(0xFFFF8A80) else Color(0xFF81C784),
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                Text(
                                    text = if (isScreenMode) {
                                        "Tap 'Start' / 'Share screen' on the child phone prompt"
                                    } else {
                                        "Make sure child device is online with Camera permission enabled"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.LightGray,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(24.dp))

                                if (!hasErrorStatus) {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .width(180.dp)
                                            .height(4.dp)
                                            .clip(CircleShape),
                                        color = Color(0xFF81C784)
                                    )
                                }

                                if (hasErrorStatus || callSeconds >= 10) {
                                    Spacer(modifier = Modifier.height(20.dp))
                                    FilledTonalButton(
                                        onClick = {
                                            reconnectAttempt = 0
                                            onRestartSession()
                                            reconnectTrigger++
                                        },
                                        modifier = Modifier.testTag("retry_stream_button")
                                    ) {
                                        Icon(
                                            Icons.Filled.Refresh,
                                            contentDescription = "Retry Connection",
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Retry Connection")
                                    }
                                }
                            }
                        }
                    }
                }

                // Top Gradient & Header Bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.85f),
                                    Color.Black.copy(alpha = 0.4f),
                                    Color.Transparent
                                )
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF00E676))
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = child.name.ifEmpty { "Child" },
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = formattedDuration,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.9f),
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = when {
                                        isAudioMode -> " • One-Way Audio"
                                        isScreenMode && hasFirstFrameRendered -> " • Screen HD"
                                        isScreenMode && fallbackBitmap != null -> " • Live Screen"
                                        isScreenMode -> " • Screen Mirror"
                                        hasFirstFrameRendered -> " • HD 30 FPS"
                                        fallbackBitmap != null -> " • Live Relay"
                                        else -> " • Connecting"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF81C784),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        // Top Badges
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isReconnecting) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFFFFA000).copy(alpha = 0.85f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(10.dp),
                                            strokeWidth = 1.5.dp,
                                            color = Color.White
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Reconnecting...",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = when {
                                        isScreenMode -> "Live Screen"
                                        isAudioMode -> "Audio Only"
                                        session?.lensFacing == "FRONT" -> "Front Camera"
                                        else -> "Rear Camera"
                                    },
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                // Bottom Floating Control Dock (Video Call Controls)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.5f),
                                    Color.Black.copy(alpha = 0.9f)
                                )
                            )
                        )
                        .padding(horizontal = 20.dp, vertical = 24.dp)
                        .navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Camera-only controls: Flip Camera & Torch
                        if (!isScreenMode && !isAudioMode) {
                            IconButton(
                                onClick = onSwitchCamera,
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.25f))
                            ) {
                                Icon(
                                    Icons.Filled.Cameraswitch,
                                    contentDescription = "Switch Front/Rear Camera",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            val isTorchOn = session?.torchOn == true
                            IconButton(
                                onClick = onToggleTorch,
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isTorchOn) Color(0xFFFFD54F) else Color.White.copy(alpha = 0.25f)
                                    )
                            ) {
                                Icon(
                                    if (isTorchOn) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                                    contentDescription = "Toggle Torch",
                                    tint = if (isTorchOn) Color.Black else Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        // Snapshot / Screenshot Capture Button (for Camera and Screen Mirroring)
                        if (!isAudioMode) {
                            IconButton(
                                onClick = {
                                    captureAndSaveSnapshot(context, activeRenderer, fallbackBitmap) { msg ->
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier
                                    .size(58.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                            ) {
                                Icon(
                                    if (isScreenMode) Icons.Filled.Screenshot else Icons.Filled.Camera,
                                    contentDescription = if (isScreenMode) "Save Screen Snapshot" else "Take Snapshot Photo",
                                    tint = Color(0xFF101214),
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }

                        // Audio controls (hidden in video-only Screen Mirroring mode)
                        if (!isScreenMode) {
                            // Smart Audio Output Toggle (Bluetooth / Wired Headset / Speaker / Earpiece)
                            val routeBgColor = when (activeAudioDevice) {
                                WebRtcManager.ActiveAudioDevice.BLUETOOTH -> Color(0xFF1E88E5)
                                WebRtcManager.ActiveAudioDevice.WIRED_HEADSET -> Color(0xFF00897B)
                                WebRtcManager.ActiveAudioDevice.SPEAKER -> Color(0xFF4CAF50)
                                WebRtcManager.ActiveAudioDevice.EARPIECE -> Color.White.copy(alpha = 0.25f)
                            }
                            val routeIcon = when (activeAudioDevice) {
                                WebRtcManager.ActiveAudioDevice.BLUETOOTH -> Icons.Filled.BluetoothAudio
                                WebRtcManager.ActiveAudioDevice.WIRED_HEADSET -> Icons.Filled.Headset
                                WebRtcManager.ActiveAudioDevice.SPEAKER -> Icons.Filled.VolumeUp
                                WebRtcManager.ActiveAudioDevice.EARPIECE -> Icons.Filled.PhoneInTalk
                            }
                            val routeDesc = when (activeAudioDevice) {
                                WebRtcManager.ActiveAudioDevice.BLUETOOTH -> "Audio Output: Bluetooth"
                                WebRtcManager.ActiveAudioDevice.WIRED_HEADSET -> "Audio Output: Headset"
                                WebRtcManager.ActiveAudioDevice.SPEAKER -> "Audio Output: Speaker"
                                WebRtcManager.ActiveAudioDevice.EARPIECE -> "Audio Output: Earpiece"
                            }
                            IconButton(
                                onClick = {
                                    val newDevice = webRtcManager.cycleAudioOutputRoute()
                                    val label = when (newDevice) {
                                        WebRtcManager.ActiveAudioDevice.BLUETOOTH -> "Audio: Bluetooth Earbuds"
                                        WebRtcManager.ActiveAudioDevice.WIRED_HEADSET -> "Audio: Wired Headset"
                                        WebRtcManager.ActiveAudioDevice.SPEAKER -> "Audio: Speaker"
                                        WebRtcManager.ActiveAudioDevice.EARPIECE -> "Audio: Earpiece"
                                    }
                                    Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(routeBgColor)
                                    .testTag("audio_output_route_button")
                            ) {
                                Icon(
                                    routeIcon,
                                    contentDescription = routeDesc,
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            // Audio Mute/Unmute
                            IconButton(
                                onClick = {
                                    val nextMuted = !isAudioMuted
                                    isAudioMuted = nextMuted
                                    webRtcManager.setAudioEnabled(!nextMuted)
                                },
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isAudioMuted) Color(0xFFD32F2F) else Color.White.copy(alpha = 0.25f)
                                    )
                            ) {
                                Icon(
                                    if (isAudioMuted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                    contentDescription = if (isAudioMuted) "Unmute Audio" else "Mute Audio",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        // End Call / Stop Mirroring (Large Red Button)
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFE53935))
                        ) {
                            Icon(
                                Icons.Filled.CallEnd,
                                contentDescription = "End Video Call",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun captureAndSaveSnapshot(
    context: Context,
    renderer: VideoTextureViewRenderer?,
    fallbackBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    onResult: (String) -> Unit
) {
    if (renderer != null && renderer.isAvailable && renderer.width > 0 && renderer.height > 0) {
        try {
            val bitmap = renderer.bitmap
            if (bitmap != null) {
                val saved = saveBitmapToGallery(context, bitmap)
                onResult(if (saved) "📸 Snapshot saved to Gallery!" else "Failed saving image to Gallery")
            } else if (fallbackBitmap != null) {
                val bmp = fallbackBitmap.asAndroidBitmap()
                val saved = saveBitmapToGallery(context, bmp)
                onResult(if (saved) "📸 Snapshot saved to Gallery!" else "Failed saving image to Gallery")
            } else {
                onResult("Could not capture frame")
            }
        } catch (e: Exception) {
            onResult("Capture error: ${e.message}")
        }
    } else if (fallbackBitmap != null) {
        try {
            val bmp = fallbackBitmap.asAndroidBitmap()
            val saved = saveBitmapToGallery(context, bmp)
            onResult(if (saved) "📸 Snapshot saved to Gallery!" else "Failed saving image to Gallery")
        } catch (e: Exception) {
            onResult("Capture error: ${e.message}")
        }
    } else {
        onResult("Video stream not ready yet")
    }
}

private fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    return try {
        val filename = "Safety_Snapshot_${System.currentTimeMillis()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.IS_PENDING, 1)
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ParentalSafety")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            }
            true
        } else false
    } catch (e: Exception) {
        false
    }
}
