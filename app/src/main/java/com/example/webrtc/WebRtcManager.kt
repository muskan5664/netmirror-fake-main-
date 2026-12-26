package com.example.webrtc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.ByteArrayOutputStream

/**
 * WebRTC engine providing 30 FPS HD video streaming and low-latency audio
 * for live parental monitoring and video calling.
 */
class WebRtcManager(private val context: Context) {

    companion object {
        private const val TAG = "WebRtcManager"
        val eglBase: EglBase by lazy { EglBase.create() }

        @Volatile
        private var isInitialized = false

        fun initGlobals(context: Context) {
            if (!isInitialized) {
                synchronized(this) {
                    if (!isInitialized) {
                        try {
                            val options = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                                .setEnableInternalTracer(false)
                                .createInitializationOptions()
                            PeerConnectionFactory.initialize(options)
                            isInitialized = true
                            Log.d(TAG, "WebRTC global initialized")
                        } catch (e: Exception) {
                            Log.e(TAG, "Error initializing WebRTC globals", e)
                        }
                    }
                }
            }
        }

        @Volatile
        private var sharedFactory: PeerConnectionFactory? = null

        fun getPeerConnectionFactory(context: Context): PeerConnectionFactory {
            return sharedFactory ?: synchronized(this) {
                sharedFactory ?: run {
                    initGlobals(context)
                    val defaultVideoEncoderFactory = try {
                        DefaultVideoEncoderFactory(
                            eglBase.eglBaseContext,
                            /* enableIntelVp8Encoder = */ true,
                            /* enableH264HighProfile = */ false
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Hardware encoder unavailable, using software: ${e.message}")
                        SoftwareVideoEncoderFactory()
                    }

                    val defaultVideoDecoderFactory = try {
                        DefaultVideoDecoderFactory(eglBase.eglBaseContext)
                    } catch (e: Exception) {
                        Log.w(TAG, "Hardware decoder unavailable, using software: ${e.message}")
                        SoftwareVideoDecoderFactory()
                    }

                    val audioRecordErrorCallback = object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                        override fun onWebRtcAudioRecordInitError(errorMessage: String?) {
                            Log.w(TAG, "AudioRecord init notice: $errorMessage")
                        }
                        override fun onWebRtcAudioRecordStartError(
                            errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                            errorMessage: String?
                        ) {
                            Log.w(TAG, "AudioRecord start notice: $errorMessage")
                        }
                        override fun onWebRtcAudioRecordError(errorMessage: String?) {
                            Log.w(TAG, "AudioRecord runtime notice: $errorMessage")
                        }
                    }

                    val audioTrackErrorCallback = object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                        override fun onWebRtcAudioTrackInitError(errorMessage: String?) {
                            Log.w(TAG, "AudioTrack init notice: $errorMessage")
                        }
                        override fun onWebRtcAudioTrackStartError(
                            errorCode: JavaAudioDeviceModule.AudioTrackStartErrorCode?,
                            errorMessage: String?
                        ) {
                            Log.w(TAG, "AudioTrack start notice: $errorMessage")
                        }
                        override fun onWebRtcAudioTrackError(errorMessage: String?) {
                            Log.w(TAG, "AudioTrack runtime notice: $errorMessage")
                        }
                    }

                    val audioDeviceModule = try {
                        JavaAudioDeviceModule.builder(context.applicationContext)
                            .setAudioRecordErrorCallback(audioRecordErrorCallback)
                            .setAudioTrackErrorCallback(audioTrackErrorCallback)
                            .setUseHardwareAcousticEchoCanceler(false)
                            .setUseHardwareNoiseSuppressor(false)
                            .createAudioDeviceModule()
                    } catch (e: Exception) {
                        Log.w(TAG, "JavaAudioDeviceModule error: ${e.message}")
                        null
                    }

                    val builder = PeerConnectionFactory.builder()
                        .setVideoEncoderFactory(defaultVideoEncoderFactory)
                        .setVideoDecoderFactory(defaultVideoDecoderFactory)
                        .setOptions(PeerConnectionFactory.Options())

                    if (audioDeviceModule != null) {
                        builder.setAudioDeviceModule(audioDeviceModule)
                    }

                    builder.createPeerConnectionFactory().also { sharedFactory = it }
                }
            }
        }
    }

    @Volatile
    private var isClosed = false

    private val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    private val peerConnectionFactory: PeerConnectionFactory
        get() = getPeerConnectionFactory(context)

    private var peerConnection: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var localVideoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var localAudioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null

    // For Parent (Viewer)
    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _remoteAudioTrack = MutableStateFlow<AudioTrack?>(null)
    val remoteAudioTrack: StateFlow<AudioTrack?> = _remoteAudioTrack.asStateFlow()
    
    var onDataChannelReceived: ((DataChannel) -> Unit)? = null

    fun setAudioEnabled(enabled: Boolean) {
        _remoteAudioTrack.value?.setEnabled(enabled)
    }

    /**
     * Toggles the device loudspeaker vs receiver/earpiece during active calls.
     */
    fun setSpeakerphoneOn(enable: Boolean) {
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                if (enable) {
                    val speakerDevice = audioManager.availableCommunicationDevices.firstOrNull {
                        it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speakerDevice != null) {
                        audioManager.setCommunicationDevice(speakerDevice)
                    }
                } else {
                    audioManager.clearCommunicationDevice()
                }
            }
            audioManager.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
            audioManager.isSpeakerphoneOn = enable
            Log.d(TAG, "Audio speakerphone set to: $enable")
        } catch (e: Exception) {
            Log.e(TAG, "setSpeakerphoneOn error: ${e.message}")
        }
    }

    /**
     * Controls the camera flashlight while WebRTC Camera2Session has exclusive lock on the camera device.
     */
    fun setTorchEnabled(enable: Boolean): Boolean {
        val capturer = videoCapturer as? CameraVideoCapturer ?: return false
        return try {
            val capturerClass = Class.forName("org.webrtc.CameraCapturer")
            val sessionField = capturerClass.getDeclaredField("currentSession").apply {
                isAccessible = true
            }
            val session = sessionField.get(capturer) ?: return false
            val sessionClass = session.javaClass

            val cameraDeviceField = sessionClass.getDeclaredField("cameraDevice").apply { isAccessible = true }
            val cameraDevice = cameraDeviceField.get(session) as? android.hardware.camera2.CameraDevice ?: return false

            val captureSessionField = sessionClass.getDeclaredField("captureSession").apply { isAccessible = true }
            val captureSession = captureSessionField.get(session) as? android.hardware.camera2.CameraCaptureSession ?: return false

            val surfaceField = sessionClass.getDeclaredField("surface").apply { isAccessible = true }
            val surface = surfaceField.get(session) as? android.view.Surface ?: return false

            val handlerField = sessionClass.getDeclaredField("cameraThreadHandler").apply { isAccessible = true }
            val cameraHandler = handlerField.get(session) as? android.os.Handler ?: return false

            cameraHandler.post {
                try {
                    val builder = cameraDevice.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_RECORD)
                    builder.addTarget(surface)
                    builder.set(
                        android.hardware.camera2.CaptureRequest.FLASH_MODE,
                        if (enable) android.hardware.camera2.CaptureRequest.FLASH_MODE_TORCH
                        else android.hardware.camera2.CaptureRequest.FLASH_MODE_OFF
                    )
                    builder.set(
                        android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE,
                        android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE_ON
                    )
                    builder.set(
                        android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE,
                        android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    )
                    captureSession.setRepeatingRequest(builder.build(), null, cameraHandler)
                    Log.d(TAG, "WebRTC Camera2Session torch set successfully to: $enable")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed applying torch to repeating request: ${e.message}")
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "setTorchEnabled reflection failure: ${e.message}")
            false
        }
    }

    private val _connectionState = MutableStateFlow<PeerConnection.PeerConnectionState>(PeerConnection.PeerConnectionState.NEW)
    val connectionState: StateFlow<PeerConnection.PeerConnectionState> = _connectionState.asStateFlow()

    private val _iceConnectionState = MutableStateFlow<PeerConnection.IceConnectionState>(PeerConnection.IceConnectionState.NEW)
    val iceConnectionState: StateFlow<PeerConnection.IceConnectionState> = _iceConnectionState.asStateFlow()

    private val _callStatus = MutableStateFlow("Idle")
    val callStatus: StateFlow<String> = _callStatus.asStateFlow()

    // Fast, reliable STUN servers (<= 5 entries per libwebrtc best practices; avoids dead TURN 401 stalls)
    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
        PeerConnection.IceServer.builder("stun:global.stun.twilio.com:3478").createIceServer()
    )

    // Strict free public STUN-only server configuration for P2P File Explorer DataChannel
    private val p2pStunOnlyServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
    )

    private fun createRtcConfig(): PeerConnection.RTCConfiguration {
        return PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }
    }

    private fun createStunOnlyDataRtcConfig(): PeerConnection.RTCConfiguration {
        return PeerConnection.RTCConfiguration(p2pStunOnlyServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }
    }

    // Optional single-write batch callback (writes all gathered ICE candidates in 1 Firestore update)
    var onIceCandidatesBatchGenerated: ((List<IceCandidate>) -> Unit)? = null

    // Send collected ICE candidates in batches to prevent spamming Firestore writes
    private val pendingIceCandidates = mutableListOf<IceCandidate>()
    private var iceFlushJob: kotlinx.coroutines.Job? = null

    private fun scheduleIceCandidateFlush(onIceCandidateGenerated: (IceCandidate) -> Unit) {
        if (iceFlushJob?.isActive == true) return
        iceFlushJob = scope.launch {
            kotlinx.coroutines.delay(400L)
            val toSend: List<IceCandidate>
            synchronized(pendingIceCandidates) {
                toSend = pendingIceCandidates.toList()
                pendingIceCandidates.clear()
            }
            if (toSend.isEmpty()) return@launch
            val batchCallback = onIceCandidatesBatchGenerated
            if (batchCallback != null) {
                batchCallback(toSend)
            } else {
                toSend.forEach { candidate ->
                    onIceCandidateGenerated(candidate)
                }
            }
        }
    }

    private var fallbackVideoSink: VideoSink? = null
    private var screenFrameHeartbeatJob: kotlinx.coroutines.Job? = null

    @Volatile
    private var lastCapturedScreenFrameAt: Long = 0L

    @Volatile
    private var connectedAtMs: Long = 0L

    @Volatile
    private var isRemoteDescriptionSet = false
    private val queuedRemoteCandidates = mutableListOf<IceCandidate>()

    private fun resetRemoteIceState() {
        isRemoteDescriptionSet = false
        connectedAtMs = 0L
        synchronized(queuedRemoteCandidates) {
            queuedRemoteCandidates.clear()
        }
    }

    private fun flushQueuedRemoteCandidates(pc: PeerConnection) {
        val pending: List<IceCandidate>
        synchronized(queuedRemoteCandidates) {
            pending = queuedRemoteCandidates.toList()
            queuedRemoteCandidates.clear()
        }
        pending.forEach { cand ->
            try {
                pc.addIceCandidate(cand)
                Log.d(TAG, "Flushed queued ICE candidate: sdpMid=${cand.sdpMid}")
            } catch (e: Exception) {
                Log.w(TAG, "Error flushing queued ICE candidate: ${e.message}")
            }
        }
    }

    /**
     * Start Broadcasting from Child Device (Camera + Mic @ 30 FPS)
     */
    fun startChildBroadcaster(
        lensFacing: String,
        onLocalOfferCreated: (SessionDescription) -> Unit,
        onIceCandidateGenerated: (IceCandidate) -> Unit,
        onFallbackFrameJpeg: ((ByteArray) -> Unit)? = null,
        onError: (String) -> Unit = {}
    ) {
        try {
            resetRemoteIceState()
            _callStatus.value = "Starting camera..."
            _connectionState.value = PeerConnection.PeerConnectionState.CONNECTING

            val hasCameraPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.CAMERA
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasCameraPerm) {
                val msg = "Camera error: Camera permission not granted on child phone"
                Log.e(TAG, msg)
                _callStatus.value = msg
                scope.launch { onError(msg) }
                return
            }

            val rtcConfig = createRtcConfig()
            peerConnection = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    Log.d(TAG, "Broadcaster ICE connection state: $state")
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTED
                                _callStatus.value = "Live Video Call (30 FPS)"
                                tuneVideoSender()
                            }
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                            }
                        }
                        else -> {}
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate?.let { cand ->
                        synchronized(pendingIceCandidates) {
                            pendingIceCandidates.add(cand)
                        }
                        scheduleIceCandidateFlush(onIceCandidateGenerated)
                    }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {}
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onDataChannel(channel: DataChannel?) {
                    channel?.let { onDataChannelReceived?.invoke(it) }
                }
                override fun onRenegotiationNeeded() {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    newState?.let {
                        _connectionState.value = it
                        Log.d(TAG, "Broadcaster connection state: $it")
                        if (it == PeerConnection.PeerConnectionState.CONNECTED) {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            _callStatus.value = "Live Video Call (30 FPS)"
                            tuneVideoSender()
                        }
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver?) {}
            })

            // Setup Camera Capturer with Camera2 -> Camera1 automatic fallback
            val isFront = lensFacing.equals("FRONT", ignoreCase = true)
            val eventsHandler = object : CameraVideoCapturer.CameraEventsHandler {
                override fun onCameraError(p0: String?) {
                    val msg = "Camera error: ${p0 ?: "Camera busy or blocked in background"}"
                    Log.e(TAG, msg)
                    _callStatus.value = msg
                    scope.launch { onError(msg) }
                }
                override fun onCameraDisconnected() {
                    Log.w(TAG, "Camera disconnected")
                }
                override fun onCameraFreezed(p0: String?) {
                    Log.w(TAG, "Camera frozen: $p0")
                }
                override fun onCameraOpening(p0: String?) {
                    Log.d(TAG, "Camera opening: $p0")
                }
                override fun onFirstFrameAvailable() {
                    Log.d(TAG, "First camera video frame captured")
                }
                override fun onCameraClosed() {
                    Log.d(TAG, "Camera closed cleanly")
                }
            }

            fun buildCapturer(enumerator: CameraEnumerator): CameraVideoCapturer? {
                val names = enumerator.deviceNames
                val deviceName = names.firstOrNull { name ->
                    if (isFront) enumerator.isFrontFacing(name) else enumerator.isBackFacing(name)
                } ?: names.firstOrNull() ?: return null
                return try {
                    enumerator.createCapturer(deviceName, eventsHandler)
                } catch (e: Exception) {
                    Log.w(TAG, "createCapturer failed on ${enumerator.javaClass.simpleName}: ${e.message}")
                    null
                }
            }

            val capturer = (if (Camera2Enumerator.isSupported(context)) {
                buildCapturer(Camera2Enumerator(context))
            } else null) ?: buildCapturer(Camera1Enumerator(true))

            if (capturer == null) {
                val msg = "Camera error: No accessible camera found on child device"
                Log.e(TAG, msg)
                _callStatus.value = msg
                scope.launch { onError(msg) }
            } else {
                videoCapturer = capturer
                try {
                    val helper = SurfaceTextureHelper.create("WebRtcCap_${System.currentTimeMillis() % 10000}", eglBase.eglBaseContext)
                    surfaceTextureHelper = helper
                    val videoSource = peerConnectionFactory.createVideoSource(capturer.isScreencast)
                    localVideoSource = videoSource
                    capturer.initialize(helper, context, videoSource.capturerObserver)

                    // Wire track + PeerConnection + fallback sink BEFORE startCapture so frame #1 is never lost
                    val videoTrack = peerConnectionFactory.createVideoTrack("VIDEO_TRACK", videoSource)
                    videoTrack.setEnabled(true)
                    localVideoTrack = videoTrack
                    peerConnection?.addTrack(videoTrack, listOf("stream_child"))
                    tuneVideoSender()

                    if (onFallbackFrameJpeg != null) {
                        var lastSentAt = 0L
                        val sink = VideoSink { frame ->
                            val now = System.currentTimeMillis()
                            val isStableConnected = _connectionState.value == PeerConnection.PeerConnectionState.CONNECTED &&
                                connectedAtMs > 0L && (now - connectedAtMs > 2500L)
                            if (isStableConnected) return@VideoSink
                            if (now - lastSentAt < 500L) return@VideoSink
                            lastSentAt = now
                            val jpeg = encodeVideoFrameToSmallJpeg(frame)
                            if (jpeg != null) {
                                onFallbackFrameJpeg(jpeg)
                            }
                        }
                        fallbackVideoSink = sink
                        videoTrack.addSink(sink)
                    }

                    // Reliable resolution: 640x480 @ 30 FPS with fallback
                    try {
                        capturer.startCapture(640, 480, 30)
                        Log.d(TAG, "WebRTC camera started at 640x480 @ 30 FPS")
                    } catch (e: Exception) {
                        Log.w(TAG, "startCapture 640x480 failed, trying 320x240: ${e.message}")
                        try {
                            capturer.startCapture(320, 240, 24)
                        } catch (e2: Exception) {
                            val errMsg = "Camera error: ${e2.message ?: "Unable to start capture"}"
                            Log.e(TAG, errMsg, e2)
                            scope.launch { onError(errMsg) }
                        }
                    }
                } catch (e: Exception) {
                    val errMsg = "Camera error: ${e.message ?: "Initialization failed"}"
                    Log.e(TAG, errMsg, e)
                    scope.launch { onError(errMsg) }
                }
            }

            // Setup Audio (only if RECORD_AUDIO granted so missing mic permission never breaks video)
            val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (hasMicPerm) {
                try {
                    val audioConstraints = MediaConstraints()
                    localAudioSource = peerConnectionFactory.createAudioSource(audioConstraints)
                    localAudioTrack = peerConnectionFactory.createAudioTrack("AUDIO_TRACK", localAudioSource)
                    localAudioTrack?.setEnabled(true)
                    peerConnection?.addTrack(localAudioTrack, listOf("stream_child"))
                } catch (e: Exception) {
                    Log.w(TAG, "Camera audio track skipped: ${e.message}")
                }
            }

            // Create Offer
            val sdpConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            }

            peerConnection?.createOffer(object : SdpObserver {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    desc?.let { sdp ->
                        peerConnection?.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(p0: SessionDescription?) {}
                            override fun onSetSuccess() {
                                Log.d(TAG, "Broadcaster local description set, notifying offer")
                                scope.launch { onLocalOfferCreated(sdp) }
                                _callStatus.value = "Waiting for parent connection..."
                            }
                            override fun onCreateFailure(p0: String?) {}
                            override fun onSetFailure(p0: String?) {
                                val msg = "Camera error: Failed setting offer (${p0 ?: "unknown"})"
                                Log.e(TAG, msg)
                                scope.launch { onError(msg) }
                            }
                        }, sdp)
                    }
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) {
                    val msg = "Camera error: Create offer failed (${error ?: "unknown"})"
                    Log.e(TAG, msg)
                    scope.launch { onError(msg) }
                }
                override fun onSetFailure(p0: String?) {}
            }, sdpConstraints)

        } catch (e: Exception) {
            Log.e(TAG, "Failed to start broadcaster", e)
            val errMsg = "Camera error: ${e.message ?: "Startup failed"}"
            _callStatus.value = errMsg
            scope.launch { onError(errMsg) }
        }
    }

    /**
     * Start Live Screen Mirroring from Child Device using official Android MediaProjection (ScreenCapturerAndroid)
     */
    fun startScreenBroadcaster(
        mediaProjectionPermissionResultData: android.content.Intent,
        includeAudio: Boolean = false,
        onLocalOfferCreated: (SessionDescription) -> Unit,
        onIceCandidateGenerated: (IceCandidate) -> Unit,
        onFallbackFrameJpeg: ((ByteArray) -> Unit)? = null,
        onError: (String) -> Unit = {},
        onProjectionStopped: () -> Unit = {}
    ) {
        try {
            resetRemoteIceState()
            lastCapturedScreenFrameAt = 0L
            screenFrameHeartbeatJob?.cancel()
            _callStatus.value = "Starting live screen mirror..."
            _connectionState.value = PeerConnection.PeerConnectionState.CONNECTING

            val rtcConfig = createRtcConfig()
            peerConnection = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    Log.d(TAG, "Screen broadcaster ICE state: $state")
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTED
                                _callStatus.value = "Live Screen Mirroring"
                                tuneVideoSender(maxBitrateBps = 1_500_000, maxFramerate = 20)
                                try {
                                    surfaceTextureHelper?.forceFrame()
                                } catch (_: Exception) {}
                            }
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                            }
                        }
                        else -> {}
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate?.let { cand ->
                        synchronized(pendingIceCandidates) { pendingIceCandidates.add(cand) }
                        scheduleIceCandidateFlush(onIceCandidateGenerated)
                    }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {}
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onDataChannel(channel: DataChannel?) {
                    channel?.let { onDataChannelReceived?.invoke(it) }
                }
                override fun onRenegotiationNeeded() {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    newState?.let {
                        _connectionState.value = it
                        Log.d(TAG, "Screen broadcaster connection state: $it")
                        if (it == PeerConnection.PeerConnectionState.CONNECTED) {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            _callStatus.value = "Live Screen Mirroring"
                            tuneVideoSender(maxBitrateBps = 1_500_000, maxFramerate = 20)
                            // Force an immediate frame so WebRTC delivers a keyframe right when Parent connects
                            try {
                                surfaceTextureHelper?.forceFrame()
                            } catch (_: Exception) {}
                        }
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver?) {}
            })

            val screenCapturer = ScreenCapturerAndroid(
                mediaProjectionPermissionResultData,
                object : android.media.projection.MediaProjection.Callback() {
                    override fun onStop() {
                        Log.d(TAG, "MediaProjection stopped by system or user")
                        scope.launch { onProjectionStopped() }
                    }
                }
            )
            videoCapturer = screenCapturer

            val helper = SurfaceTextureHelper.create("WebRtcScreen_${System.currentTimeMillis() % 10000}", eglBase.eglBaseContext)
            surfaceTextureHelper = helper
            val videoSource = peerConnectionFactory.createVideoSource(true)
            localVideoSource = videoSource
            screenCapturer.initialize(helper, context, videoSource.capturerObserver)

            // Wire videoTrack + PeerConnection + fallback sink BEFORE startCapture so the initial screen frame is NEVER dropped!
            val videoTrack = peerConnectionFactory.createVideoTrack("SCREEN_VIDEO_TRACK", videoSource)
            videoTrack.setEnabled(true)
            localVideoTrack = videoTrack
            peerConnection?.addTrack(videoTrack, listOf("stream_screen"))
            tuneVideoSender(maxBitrateBps = 1_500_000, maxFramerate = 20)

            // Lightweight throttled fallback frame sink: provides immediate visual frames while ICE connects
            // or if carrier CGNAT/firewall blocks P2P WebRTC. Pauses automatically once WebRTC is CONNECTED.
            var lastSentAt = 0L
            val sink = VideoSink { frame ->
                val now = System.currentTimeMillis()
                lastCapturedScreenFrameAt = now
                if (onFallbackFrameJpeg == null) return@VideoSink
                val isStableConnected = _connectionState.value == PeerConnection.PeerConnectionState.CONNECTED &&
                    connectedAtMs > 0L && (now - connectedAtMs > 2500L)
                if (isStableConnected) return@VideoSink
                if (now - lastSentAt < 500L) return@VideoSink
                lastSentAt = now
                val jpeg = encodeVideoFrameToSmallJpeg(frame)
                if (jpeg != null) {
                    onFallbackFrameJpeg(jpeg)
                }
            }
            fallbackVideoSink = sink
            videoTrack.addSink(sink)

            // Balanced HD even-aligned dimensions (multiples of 16 prevent MediaCodec encoder crashes/black frames)
            val metrics = context.resources.displayMetrics
            val rawW = metrics.widthPixels.coerceAtLeast(480)
            val rawH = metrics.heightPixels.coerceAtLeast(720)
            val rawTargetW = rawW.coerceIn(480, 720)
            val rawTargetH = (rawTargetW.toFloat() * rawH / rawW).toInt().coerceIn(640, 1280)
            val targetWidth = ((rawTargetW + 8) / 16) * 16
            val targetHeight = ((rawTargetH + 8) / 16) * 16
            try {
                screenCapturer.startCapture(targetWidth, targetHeight, 20)
                Log.d(TAG, "ScreenCapturerAndroid started at ${targetWidth}x${targetHeight} @ 20 FPS")
            } catch (e: Exception) {
                if (screenCapturer.mediaProjection == null) {
                    Log.w(TAG, "Screen startCapture fallback to 544x960: ${e.message}")
                    screenCapturer.startCapture(544, 960, 15)
                } else {
                    throw e
                }
            }

            // Static-screen heartbeat: VirtualDisplay emits zero frames when the screen is motionless,
            // so forceFrame() re-emits the latest texture frame to keep WebRTC keyframes & relay frames alive.
            screenFrameHeartbeatJob = CoroutineScope(Dispatchers.IO).launch {
                kotlinx.coroutines.delay(450L)
                while (peerConnection != null && surfaceTextureHelper === helper) {
                    val now = System.currentTimeMillis()
                    if (now - lastCapturedScreenFrameAt >= 650L) {
                        try {
                            helper.forceFrame()
                        } catch (_: Exception) {}
                    }
                    kotlinx.coroutines.delay(700L)
                }
            }

            // Optional microphone audio alongside screen mirroring (disabled by default for video-only stability)
            if (includeAudio) {
                val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (hasMicPerm) {
                    try {
                        localAudioSource = peerConnectionFactory.createAudioSource(MediaConstraints())
                        localAudioTrack = peerConnectionFactory.createAudioTrack("SCREEN_AUDIO_TRACK", localAudioSource)
                        localAudioTrack?.setEnabled(true)
                        peerConnection?.addTrack(localAudioTrack, listOf("stream_screen"))
                    } catch (e: Exception) {
                        Log.w(TAG, "Screen audio track skipped: ${e.message}")
                    }
                }
            }

            val sdpConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            }
            peerConnection?.createOffer(object : SdpObserver {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    desc?.let { sdp ->
                        peerConnection?.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(p0: SessionDescription?) {}
                            override fun onSetSuccess() {
                                scope.launch { onLocalOfferCreated(sdp) }
                                _callStatus.value = "Waiting for parent screen viewer..."
                            }
                            override fun onCreateFailure(p0: String?) {}
                            override fun onSetFailure(p0: String?) {
                                val msg = p0 ?: "Failed setting local screen offer"
                                Log.e(TAG, "Failed setting local screen offer: $msg")
                                scope.launch { onError(msg) }
                            }
                        }, sdp)
                    }
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) {
                    val msg = error ?: "Failed creating screen offer"
                    Log.e(TAG, "Create screen offer failed: $msg")
                    scope.launch { onError(msg) }
                }
                override fun onSetFailure(p0: String?) {}
            }, sdpConstraints)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start screen broadcaster", e)
            val errMsg = e.message ?: "Screen capture failed"
            _callStatus.value = "Screen mirror error: $errMsg"
            scope.launch { onError(errMsg) }
        }
    }

    private fun encodeVideoFrameToSmallJpeg(frame: VideoFrame): ByteArray? {
        var i420: VideoFrame.I420Buffer? = null
        return try {
            i420 = frame.buffer.toI420() ?: return null
            val w = i420.width
            val h = i420.height
            if (w <= 0 || h <= 0) return null

            val yBuf = i420.dataY.duplicate()
            val uBuf = i420.dataU.duplicate()
            val vBuf = i420.dataV.duplicate()
            val strideY = i420.strideY
            val strideU = i420.strideU
            val strideV = i420.strideV

            val nv21 = ByteArray(w * h * 3 / 2)
            for (row in 0 until h) {
                yBuf.position(row * strideY)
                yBuf.get(nv21, row * w, w)
            }
            var pos = w * h
            val uvH = h / 2
            val uvW = w / 2
            for (row in 0 until uvH) {
                val uRowStart = row * strideU
                val vRowStart = row * strideV
                for (col in 0 until uvW) {
                    nv21[pos++] = vBuf.get(vRowStart + col)
                    nv21[pos++] = uBuf.get(uRowStart + col)
                }
            }

            val yuvImage = YuvImage(nv21, ImageFormat.NV21, w, h, null)
            val fullStream = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, w, h), 62, fullStream)
            val rawJpeg = fullStream.toByteArray()

            val rotation = ((frame.rotation % 360) + 360) % 360
            val needsScale = w > 380 || h > 680
            if (rotation == 0 && !needsScale) {
                return rawJpeg
            }

            var bitmap = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.size) ?: return rawJpeg
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) {
                    bitmap.recycle()
                    bitmap = rotated
                }
            }

            val bw = bitmap.width
            val bh = bitmap.height
            val maxW = 360
            val maxH = 640
            if (bw > maxW || bh > maxH) {
                val scale = minOf(maxW.toFloat() / bw, maxH.toFloat() / bh)
                val targetW = (bw * scale).toInt().coerceAtLeast(1)
                val targetH = (bh * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }

            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 54, out)
            bitmap.recycle()
            out.toByteArray()
        } catch (e: Exception) {
            Log.w(TAG, "encodeVideoFrameToSmallJpeg notice: ${e.message}")
            null
        } finally {
            try {
                i420?.release()
            } catch (_: Exception) {}
        }
    }

    /**
     * Start One-Way Audio Broadcasting from Child Device (Microphone only — no camera required)
     */
    fun startAudioOnlyBroadcaster(
        onLocalOfferCreated: (SessionDescription) -> Unit,
        onIceCandidateGenerated: (IceCandidate) -> Unit,
        onError: (String) -> Unit = {}
    ) {
        try {
            resetRemoteIceState()
            _callStatus.value = "Starting one-way audio..."
            _connectionState.value = PeerConnection.PeerConnectionState.CONNECTING

            val hasMicPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasMicPerm) {
                val msg = "Audio error: Microphone permission not granted on child phone"
                Log.e(TAG, msg)
                _callStatus.value = msg
                scope.launch { onError(msg) }
                return
            }

            val rtcConfig = createRtcConfig()
            peerConnection = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    Log.d(TAG, "Audio broadcaster ICE state: $state")
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTED
                                _callStatus.value = "One-Way Audio Active"
                            }
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                            }
                        }
                        else -> {}
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate?.let { cand ->
                        synchronized(pendingIceCandidates) { pendingIceCandidates.add(cand) }
                        scheduleIceCandidateFlush(onIceCandidateGenerated)
                    }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {}
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onDataChannel(channel: DataChannel?) {
                    channel?.let { onDataChannelReceived?.invoke(it) }
                }
                override fun onRenegotiationNeeded() {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    newState?.let {
                        _connectionState.value = it
                        if (it == PeerConnection.PeerConnectionState.CONNECTED) {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            _callStatus.value = "One-Way Audio Active"
                        }
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver?) {}
            })

            localAudioSource = peerConnectionFactory.createAudioSource(MediaConstraints())
            localAudioTrack = peerConnectionFactory.createAudioTrack("ONE_WAY_AUDIO_TRACK", localAudioSource)
            localAudioTrack?.setEnabled(true)
            peerConnection?.addTrack(localAudioTrack, listOf("stream_audio"))

            val sdpConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            }
            peerConnection?.createOffer(object : SdpObserver {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    desc?.let { sdp ->
                        peerConnection?.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(p0: SessionDescription?) {}
                            override fun onSetSuccess() {
                                scope.launch { onLocalOfferCreated(sdp) }
                                _callStatus.value = "Waiting for parent audio listener..."
                            }
                            override fun onCreateFailure(p0: String?) {}
                            override fun onSetFailure(p0: String?) {
                                val msg = "Audio error: Failed setting audio offer (${p0 ?: "unknown"})"
                                Log.e(TAG, msg)
                                scope.launch { onError(msg) }
                            }
                        }, sdp)
                    }
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) {
                    val msg = "Audio error: Create audio offer failed (${error ?: "unknown"})"
                    Log.e(TAG, msg)
                    scope.launch { onError(msg) }
                }
                override fun onSetFailure(p0: String?) {}
            }, sdpConstraints)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start one-way audio broadcaster", e)
            val errMsg = "Audio error: ${e.message ?: "Startup failed"}"
            _callStatus.value = errMsg
            scope.launch { onError(errMsg) }
        }
    }

    /**
     * Start Receiving on Parent Device (Viewer)
     */
    fun startParentViewer(
        onIceCandidateGenerated: (IceCandidate) -> Unit
    ) {
        try {
            resetRemoteIceState()
            _callStatus.value = "Connecting video call..."
            _connectionState.value = PeerConnection.PeerConnectionState.CONNECTING

            val rtcConfig = createRtcConfig()
            peerConnection = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    Log.d(TAG, "Viewer ICE connection state: $state")
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTED
                                _callStatus.value = "Live HD 30 FPS"
                            }
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            if (_connectionState.value != PeerConnection.PeerConnectionState.CONNECTED) {
                                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                                _callStatus.value = "Connection interrupted"
                            }
                        }
                        else -> {}
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate?.let { cand ->
                        synchronized(pendingIceCandidates) {
                            pendingIceCandidates.add(cand)
                        }
                        scheduleIceCandidateFlush(onIceCandidateGenerated)
                    }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {
                    Log.d(TAG, "Viewer onAddStream: ${stream?.videoTracks?.size} video tracks")
                    stream?.videoTracks?.firstOrNull()?.let { track ->
                        track.setEnabled(true)
                        _remoteVideoTrack.value = track
                    }
                }
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onDataChannel(channel: DataChannel?) {
                    channel?.let { onDataChannelReceived?.invoke(it) }
                }
                override fun onRenegotiationNeeded() {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    newState?.let {
                        _connectionState.value = it
                        Log.d(TAG, "Viewer connection state: $it")
                        when (it) {
                            PeerConnection.PeerConnectionState.CONNECTED -> {
                                _callStatus.value = "Live HD 30 FPS"
                            }
                            PeerConnection.PeerConnectionState.CONNECTING -> {
                                _callStatus.value = "Connecting peer-to-peer..."
                            }
                            PeerConnection.PeerConnectionState.DISCONNECTED,
                            PeerConnection.PeerConnectionState.FAILED -> {
                                _callStatus.value = "Connection interrupted"
                            }
                            else -> {}
                        }
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver?) {
                    val track = transceiver?.receiver?.track()
                    Log.d(TAG, "Viewer onTrack: kind=${track?.kind()}")
                    if (track is VideoTrack) {
                        track.setEnabled(true)
                        _remoteVideoTrack.value = track
                    } else if (track is AudioTrack) {
                        track.setEnabled(true)
                        _remoteAudioTrack.value = track
                    }
                }
            })

        } catch (e: Exception) {
            Log.e(TAG, "Failed to start viewer", e)
            _callStatus.value = "Viewer error: ${e.message}"
        }
    }

    fun handleRemoteOfferAndCreateAnswer(
        offerSdp: String,
        onAnswerCreated: (SessionDescription) -> Unit
    ): Boolean {
        val pc = peerConnection ?: return false
        try {
            val sessionDesc = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
            pc.setRemoteDescription(object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() {
                    Log.d(TAG, "Viewer remote description (Offer) set, creating answer...")
                    isRemoteDescriptionSet = true
                    flushQueuedRemoteCandidates(pc)
                    val sdpConstraints = MediaConstraints().apply {
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                    }
                    pc.createAnswer(object : SdpObserver {
                        override fun onCreateSuccess(answer: SessionDescription?) {
                            answer?.let { sdp ->
                                pc.setLocalDescription(object : SdpObserver {
                                    override fun onCreateSuccess(p0: SessionDescription?) {}
                                    override fun onSetSuccess() {
                                        Log.d(TAG, "Viewer local description (Answer) set")
                                        scope.launch { onAnswerCreated(sdp) }
                                    }
                                    override fun onCreateFailure(p0: String?) {}
                                    override fun onSetFailure(p0: String?) {
                                        Log.e(TAG, "Failed to set local answer: $p0")
                                    }
                                }, sdp)
                            }
                        }
                        override fun onSetSuccess() {}
                        override fun onCreateFailure(p0: String?) {
                            Log.e(TAG, "Failed to create answer: $p0")
                        }
                        override fun onSetFailure(p0: String?) {}
                    }, sdpConstraints)
                }
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(p0: String?) {
                    Log.e(TAG, "Failed to set remote offer: $p0")
                }
            }, sessionDesc)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error handling remote offer", e)
            return false
        }
    }

    fun handleRemoteAnswer(answerSdp: String) {
        val pc = peerConnection ?: return
        try {
            if (pc.remoteDescription != null) return
            val sessionDesc = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
            pc.setRemoteDescription(object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() {
                    Log.d(TAG, "Broadcaster set remote description (Answer) successfully")
                    isRemoteDescriptionSet = true
                    flushQueuedRemoteCandidates(pc)
                }
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(p0: String?) {
                    Log.e(TAG, "Broadcaster failed to set remote answer: $p0")
                }
            }, sessionDesc)
        } catch (e: Exception) {
            Log.e(TAG, "Error setting remote answer", e)
        }
    }

    fun addRemoteIceCandidate(candidateMap: Map<String, Any>) {
        val pc = peerConnection
        try {
            val sdp = (candidateMap["candidate"] as? String)
                ?: (candidateMap["sdp"] as? String)
                ?: return
            if (sdp.isBlank()) return
            val sdpMid = (candidateMap["sdpMid"] as? String) ?: "0"
            val sdpMLineIndex = (candidateMap["sdpMLineIndex"] as? Number)?.toInt() ?: 0
            val candidate = IceCandidate(sdpMid, sdpMLineIndex, sdp)
            if (pc == null || !isRemoteDescriptionSet || pc.remoteDescription == null) {
                synchronized(queuedRemoteCandidates) {
                    queuedRemoteCandidates.add(candidate)
                }
                Log.d(TAG, "Queued remote ICE candidate until remoteDescription is set")
                return
            }
            pc.addIceCandidate(candidate)
            Log.d(TAG, "Added remote ICE candidate: sdpMid=$sdpMid, sdpMLineIndex=$sdpMLineIndex")
        } catch (e: Exception) {
            Log.e(TAG, "Error adding ICE candidate: ${e.message}", e)
        }
    }

    fun switchCamera(onComplete: ((isFront: Boolean) -> Unit)? = null) {
        (videoCapturer as? CameraVideoCapturer)?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFront: Boolean) {
                Log.d(TAG, "Camera switched to: isFront=$isFront")
                onComplete?.invoke(isFront)
            }
            override fun onCameraSwitchError(errorDescription: String?) {
                Log.e(TAG, "Camera switch error: $errorDescription")
            }
        })
    }

    private fun tuneVideoSender(maxBitrateBps: Int = 1_200_000, maxFramerate: Int = 30) {
        try {
            peerConnection?.senders?.forEach { sender ->
                if (sender.track() is VideoTrack) {
                    val parameters = sender.parameters
                    parameters.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                    parameters.encodings.forEach { encoding ->
                        encoding.maxBitrateBps = maxBitrateBps
                        encoding.minBitrateBps = 300_000
                        encoding.maxFramerate = maxFramerate
                    }
                    sender.parameters = parameters
                    Log.d(TAG, "Video sender tuned: maxBitrate=$maxBitrateBps, maxFps=$maxFramerate")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "tuneVideoSender notice: ${e.message}")
        }
    }

    fun createDataChannel(label: String, listener: DataChannel.Observer): DataChannel? {
        val pc = peerConnection ?: return null
        val init = DataChannel.Init()
        init.ordered = true
        return pc.createDataChannel(label, init).also {
            it.registerObserver(listener)
        }
    }

    fun handleDataChannel(channel: DataChannel, listener: DataChannel.Observer) {
        channel.registerObserver(listener)
    }

    private val dataChannelLock = Any()

    @Volatile
    var dataChannel: DataChannel? = null

    /**
     * Start a STUN-only WebRTC DataChannel session as the Offerer (Parent device).
     * Creates an ordered, reliable SCTP DataChannel with zero audio/video tracks.
     */
    fun startDataChannelOfferer(
        channelLabel: String = "p2p-file-transfer",
        dataChannelObserver: DataChannel.Observer,
        onLocalOfferCreated: (SessionDescription) -> Unit,
        onIceCandidateGenerated: (IceCandidate) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        scope.launch {
            if (isClosed) return@launch
            try {
                resetRemoteIceState()
                _iceConnectionState.value = PeerConnection.IceConnectionState.NEW
                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTING
                _callStatus.value = "Connecting direct P2P..."

                val rtcConfig = createStunOnlyDataRtcConfig()
                val pc = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    state?.let {
                        Log.d(TAG, "P2P Offerer ICE state: $it")
                        _iceConnectionState.value = it
                        when (it) {
                            PeerConnection.IceConnectionState.CONNECTED,
                            PeerConnection.IceConnectionState.COMPLETED -> {
                                if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTED
                                _callStatus.value = "Connected (Direct P2P)"
                            }
                            PeerConnection.IceConnectionState.DISCONNECTED -> {
                                _connectionState.value = PeerConnection.PeerConnectionState.DISCONNECTED
                                _callStatus.value = "Reconnecting..."
                            }
                            PeerConnection.IceConnectionState.FAILED -> {
                                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                                _callStatus.value = "Connection Failed"
                            }
                            PeerConnection.IceConnectionState.CLOSED -> {
                                _connectionState.value = PeerConnection.PeerConnectionState.CLOSED
                            }
                            else -> {}
                        }
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                    Log.d(TAG, "P2P Offerer ICE gathering state: $state")
                }
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate?.let { cand ->
                        synchronized(pendingIceCandidates) { pendingIceCandidates.add(cand) }
                        scheduleIceCandidateFlush(onIceCandidateGenerated)
                    }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {}
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onDataChannel(channel: DataChannel?) {
                    channel?.let { onDataChannelReceived?.invoke(it) }
                }
                override fun onRenegotiationNeeded() {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    newState?.let {
                        Log.d(TAG, "P2P Offerer PeerConnection state: $it")
                        _connectionState.value = it
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver?) {}
            })

            if (pc == null) {
                val msg = "Failed to create WebRTC PeerConnection for P2P file session"
                Log.e(TAG, msg)
                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                onError(msg)
                return@launch
            }
                if (isClosed) {
                    try { pc.close(); pc.dispose() } catch (_: Exception) {}
                    return@launch
                }
                peerConnection = pc

                val init = DataChannel.Init().apply {
                    ordered = true
                }
                val dc = pc.createDataChannel(channelLabel, init)
                if (dc == null) {
                    val msg = "Failed to create WebRTC DataChannel"
                    Log.e(TAG, msg)
                    _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                    onError(msg)
                    return@launch
                }
                dataChannel = dc
                dc.registerObserver(dataChannelObserver)

                val sdpConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
                }
                pc.createOffer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        desc?.let { sdp ->
                            if (isClosed) return@let
                            pc.setLocalDescription(object : SdpObserver {
                                override fun onCreateSuccess(p0: SessionDescription?) {}
                                override fun onSetSuccess() {
                                    Log.d(TAG, "P2P Offerer local SDP set")
                                    if (!isClosed) scope.launch { onLocalOfferCreated(sdp) }
                                }
                                override fun onCreateFailure(p0: String?) {}
                                override fun onSetFailure(p0: String?) {
                                    val msg = "Failed setting local P2P offer: ${p0 ?: "unknown"}"
                                    Log.e(TAG, msg)
                                    if (!isClosed) scope.launch { onError(msg) }
                                }
                            }, sdp)
                        }
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String?) {
                        val msg = "Failed creating P2P offer: ${error ?: "unknown"}"
                        Log.e(TAG, msg)
                        if (!isClosed) scope.launch { onError(msg) }
                    }
                    override fun onSetFailure(p0: String?) {}
                }, sdpConstraints)
            } catch (e: Exception) {
                val msg = "P2P offerer initialization error: ${e.message}"
                Log.e(TAG, msg, e)
                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                onError(msg)
            }
        }
    }

    /**
     * Start a STUN-only WebRTC DataChannel session as the Answerer (Child device).
     * Registers [dataChannelObserver] when the remote DataChannel arrives.
     */
    fun startDataChannelAnswerer(
        offerSdp: String,
        dataChannelObserver: DataChannel.Observer,
        onAnswerCreated: (SessionDescription) -> Unit,
        onIceCandidateGenerated: (IceCandidate) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        scope.launch {
            if (isClosed) return@launch
            try {
                resetRemoteIceState()
                _iceConnectionState.value = PeerConnection.IceConnectionState.NEW
                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTING
                _callStatus.value = "Answering P2P file request..."

                val rtcConfig = createStunOnlyDataRtcConfig()
                val pc = peerConnectionFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    state?.let {
                        Log.d(TAG, "P2P Answerer ICE state: $it")
                        _iceConnectionState.value = it
                        when (it) {
                            PeerConnection.IceConnectionState.CONNECTED,
                            PeerConnection.IceConnectionState.COMPLETED -> {
                                if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
                                _connectionState.value = PeerConnection.PeerConnectionState.CONNECTED
                                _callStatus.value = "Connected (Direct P2P)"
                            }
                            PeerConnection.IceConnectionState.DISCONNECTED -> {
                                _connectionState.value = PeerConnection.PeerConnectionState.DISCONNECTED
                            }
                            PeerConnection.IceConnectionState.FAILED -> {
                                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                            }
                            PeerConnection.IceConnectionState.CLOSED -> {
                                _connectionState.value = PeerConnection.PeerConnectionState.CLOSED
                            }
                            else -> {}
                        }
                    }
                }
                override fun onIceConnectionReceivingChange(receiving: Boolean) {}
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                    Log.d(TAG, "P2P Answerer ICE gathering state: $state")
                }
                override fun onIceCandidate(candidate: IceCandidate?) {
                    candidate?.let { cand ->
                        synchronized(pendingIceCandidates) { pendingIceCandidates.add(cand) }
                        scheduleIceCandidateFlush(onIceCandidateGenerated)
                    }
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
                override fun onAddStream(stream: MediaStream?) {}
                override fun onRemoveStream(stream: MediaStream?) {}
                override fun onDataChannel(channel: DataChannel?) {
                    channel?.let { dc ->
                        Log.d(TAG, "P2P Answerer received DataChannel: ${dc.label()}")
                        dataChannel = dc
                        dc.registerObserver(dataChannelObserver)
                        onDataChannelReceived?.invoke(dc)
                    }
                }
                override fun onRenegotiationNeeded() {}
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                    newState?.let {
                        Log.d(TAG, "P2P Answerer PeerConnection state: $it")
                        _connectionState.value = it
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver?) {}
            })

            if (pc == null) {
                val msg = "Failed to create PeerConnection on child device"
                Log.e(TAG, msg)
                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                onError(msg)
                return@launch
            }
                if (isClosed) {
                    try { pc.close(); pc.dispose() } catch (_: Exception) {}
                    return@launch
                }
                peerConnection = pc

                val remoteOffer = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
                pc.setRemoteDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onSetSuccess() {
                        if (isClosed) return
                        isRemoteDescriptionSet = true
                        flushQueuedRemoteCandidates(pc)
                        val sdpConstraints = MediaConstraints().apply {
                            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
                            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
                        }
                        pc.createAnswer(object : SdpObserver {
                            override fun onCreateSuccess(answer: SessionDescription?) {
                                answer?.let { sdp ->
                                    if (isClosed) return@let
                                    pc.setLocalDescription(object : SdpObserver {
                                        override fun onCreateSuccess(p0: SessionDescription?) {}
                                        override fun onSetSuccess() {
                                            Log.d(TAG, "P2P Answerer local SDP answer set")
                                            if (!isClosed) scope.launch { onAnswerCreated(sdp) }
                                        }
                                        override fun onCreateFailure(p0: String?) {}
                                        override fun onSetFailure(p0: String?) {
                                            val msg = "Failed setting local P2P answer: ${p0 ?: "unknown"}"
                                            Log.e(TAG, msg)
                                            if (!isClosed) scope.launch { onError(msg) }
                                        }
                                    }, sdp)
                                }
                            }
                            override fun onSetSuccess() {}
                            override fun onCreateFailure(p0: String?) {
                                val msg = "Failed creating P2P answer: ${p0 ?: "unknown"}"
                                Log.e(TAG, msg)
                                if (!isClosed) scope.launch { onError(msg) }
                            }
                            override fun onSetFailure(p0: String?) {}
                        }, sdpConstraints)
                    }
                    override fun onCreateFailure(p0: String?) {}
                    override fun onSetFailure(p0: String?) {
                        val msg = "Failed setting remote P2P offer: ${p0 ?: "unknown"}"
                        Log.e(TAG, msg)
                        if (!isClosed) scope.launch { onError(msg) }
                    }
                }, remoteOffer)
            } catch (e: Exception) {
                val msg = "P2P answerer initialization error: ${e.message}"
                Log.e(TAG, msg, e)
                _connectionState.value = PeerConnection.PeerConnectionState.FAILED
                onError(msg)
            }
        }
    }

    fun sendData(data: ByteArray): Boolean = synchronized(dataChannelLock) {
        val dc = dataChannel ?: return false
        return try {
            if (dc.state() != DataChannel.State.OPEN) return false
            val buffer = java.nio.ByteBuffer.wrap(data)
            dc.send(DataChannel.Buffer(buffer, false))
        } catch (e: Exception) {
            Log.w(TAG, "sendData failed safely: ${e.message}")
            false
        }
    }

    fun sendText(text: String): Boolean = synchronized(dataChannelLock) {
        val dc = dataChannel ?: return false
        return try {
            if (dc.state() != DataChannel.State.OPEN) return false
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > 240 * 1024) {
                Log.w(TAG, "Rejected oversized DataChannel text frame (${bytes.size} bytes)")
                return false
            }
            dc.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), false))
        } catch (e: Exception) {
            Log.w(TAG, "sendText failed safely: ${e.message}")
            false
        }
    }

    fun sendBinary(bytes: ByteArray): Boolean = synchronized(dataChannelLock) {
        val dc = dataChannel ?: return false
        return try {
            if (dc.state() != DataChannel.State.OPEN) return false
            dc.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), true))
        } catch (e: Exception) {
            Log.w(TAG, "sendBinary failed safely: ${e.message}")
            false
        }
    }

    fun getBufferedAmount(): Long = synchronized(dataChannelLock) {
        return try {
            val dc = dataChannel ?: return 0L
            if (dc.state() != DataChannel.State.OPEN) return 0L
            dc.bufferedAmount()
        } catch (_: Exception) {
            0L
        }
    }

    fun isDataChannelOpen(): Boolean = synchronized(dataChannelLock) {
        return try {
            dataChannel?.state() == DataChannel.State.OPEN
        } catch (_: Exception) {
            false
        }
    }

    fun close() {
        isClosed = true
        screenFrameHeartbeatJob?.cancel()
        screenFrameHeartbeatJob = null
        iceFlushJob?.cancel()
        iceFlushJob = null
        synchronized(pendingIceCandidates) {
            pendingIceCandidates.clear()
        }
        resetRemoteIceState()

        val dc = synchronized(dataChannelLock) {
            val current = dataChannel
            dataChannel = null
            current
        }

        val pc = peerConnection
        peerConnection = null

        val capturer = videoCapturer
        videoCapturer = null

        val helper = surfaceTextureHelper
        surfaceTextureHelper = null

        val vSource = localVideoSource
        localVideoSource = null

        val aSource = localAudioSource
        localAudioSource = null

        val vTrack = localVideoTrack
        localVideoTrack = null

        val fSink = fallbackVideoSink
        fallbackVideoSink = null

        val aTrack = localAudioTrack
        localAudioTrack = null

        val hadMediaSession = capturer != null || aTrack != null || _remoteAudioTrack.value != null

        _remoteVideoTrack.value = null
        _remoteAudioTrack.value = null
        _iceConnectionState.value = PeerConnection.IceConnectionState.CLOSED
        _connectionState.value = PeerConnection.PeerConnectionState.CLOSED
        _callStatus.value = "Disconnected"

        if (hadMediaSession) {
            try {
                setTorchEnabled(false)
            } catch (_: Exception) {}
            try {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    audioManager?.clearCommunicationDevice()
                }
                audioManager?.mode = android.media.AudioManager.MODE_NORMAL
            } catch (_: Exception) {}
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                dc?.unregisterObserver()
                dc?.close()
                dc?.dispose()
            } catch (_: Exception) {}

            try {
                if (fSink != null) {
                    vTrack?.removeSink(fSink)
                }
                vTrack?.setEnabled(false)
                vTrack?.dispose()
            } catch (_: Exception) {}

            try {
                aTrack?.setEnabled(false)
                aTrack?.dispose()
            } catch (_: Exception) {}

            try {
                capturer?.stopCapture()
            } catch (e: Exception) {
                Log.w(TAG, "videoCapturer stopCapture: ${e.message}")
            }

            if (capturer != null) {
                // Wait 150ms for Android Camera HAL to finalize release before tearing down SurfaceTextureHelper
                try {
                    kotlinx.coroutines.delay(150L)
                } catch (_: Exception) {}
            }

            try {
                capturer?.dispose()
            } catch (e: Exception) {
                Log.w(TAG, "videoCapturer dispose: ${e.message}")
            }

            try {
                helper?.dispose()
            } catch (e: Exception) {
                Log.w(TAG, "Error disposing surfaceTextureHelper: ${e.message}")
            }

            try {
                vSource?.dispose()
            } catch (_: Exception) {}

            try {
                aSource?.dispose()
            } catch (_: Exception) {}

            try {
                pc?.close()
                pc?.dispose()
            } catch (_: Exception) {}
        }
    }
}
