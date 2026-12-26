package com.example.ui.child

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.model.Child
import com.example.data.model.LiveStreamSession
import com.example.data.repository.ParentalSafetyRepository
import com.example.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

class ChildViewModel(
    private val appContainer: AppContainer
) : ViewModel() {

    private val repository = appContainer.repository
    private val auth = appContainer.auth

    private val _isUserAuthenticated = MutableStateFlow(true)
    val isUserAuthenticated = _isUserAuthenticated.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError = _authError.asStateFlow()

    private val _childInfo = MutableStateFlow<Child?>(null)
    val childInfo = _childInfo.asStateFlow()
    
    private val _pairingStatus = MutableStateFlow<String?>(null)
    val pairingStatus = _pairingStatus.asStateFlow()

    private val _liveStreamSession = MutableStateFlow<LiveStreamSession?>(null)
    val liveStreamSession = _liveStreamSession.asStateFlow()

    fun getEffectiveChildId(): String {
        val prefs = appContainer.context.getSharedPreferences("parental_safety_session", android.content.Context.MODE_PRIVATE)
        var localId = prefs.getString("unique_child_id", null)
        if (localId.isNullOrEmpty()) {
            val fbUid = auth.currentUser?.uid
            localId = if (!fbUid.isNullOrEmpty()) "child_$fbUid" else "child_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
            prefs.edit().putString("unique_child_id", localId).apply()
        }
        return localId
    }

    init {
        _isUserAuthenticated.value = true
        checkAuth()
    }

    fun checkAuth() {
        try {
            if (auth.currentUser == null) {
                auth.signInAnonymously().addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        _authError.value = null
                    } else {
                        val msg = task.exception?.localizedMessage
                        _authError.value = msg ?: "Firebase Anonymous Auth is not enabled in Firebase Console."
                        android.util.Log.w("ChildViewModel", "Anonymous Auth note: $msg")
                    }
                    observeChildInfo()
                }
            } else {
                _authError.value = null
                observeChildInfo()
            }
        } catch (e: Exception) {
            android.util.Log.e("ChildViewModel", "checkAuth error", e)
            _authError.value = e.localizedMessage
            observeChildInfo()
        }
    }

    private var childInfoJob: kotlinx.coroutines.Job? = null
    private var liveStreamJob: kotlinx.coroutines.Job? = null

    private fun observeChildInfo() {
        val uid = getEffectiveChildId()
        
        childInfoJob?.cancel()
        childInfoJob = viewModelScope.launch {
            repository.getChildInfo(uid)
                .catch { e ->
                    android.util.Log.e("ChildViewModel", "Error observing child info: ${e.message}", e)
                }
                .collect { child ->
                    _childInfo.value = child
                }
        }

        liveStreamJob?.cancel()
        liveStreamJob = viewModelScope.launch {
            repository.getLiveStreamSession(uid)
                .catch { e ->
                    android.util.Log.e("ChildViewModel", "Error observing liveStreamSession: ${e.message}", e)
                }
                .collect { session ->
                    _liveStreamSession.value = session
                }
        }
    }

    fun pushLivePacket(frameBase64: String?, audioBase64: String?, onComplete: () -> Unit = {}) {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.pushLivePacket(uid, frameBase64, audioBase64)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Failed to push live packet: ${e.message}")
            } finally {
                onComplete()
            }
        }
    }

    fun pushLiveFrame(base64: String, onComplete: () -> Unit = {}) {
        pushLivePacket(frameBase64 = base64, audioBase64 = null, onComplete = onComplete)
    }

    fun pushLiveAudio(audioBase64: String) {
        pushLivePacket(frameBase64 = null, audioBase64 = audioBase64)
    }

    fun sendRtcOffer(sdp: String) {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.sendRtcOffer(uid, sdp)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "sendRtcOffer error: ${e.message}", e)
            }
        }
    }

    fun sendRtcCandidate(candidate: org.webrtc.IceCandidate) {
        val uid = getEffectiveChildId()
        val map = mapOf<String, Any>(
            "candidate" to candidate.sdp,
            "sdp" to candidate.sdp,
            "sdpMid" to (candidate.sdpMid ?: "0"),
            "sdpMLineIndex" to candidate.sdpMLineIndex
        )
        viewModelScope.launch {
            try {
                repository.sendRtcCandidate(uid, map, isCaller = true)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "sendRtcCandidate error: ${e.message}", e)
            }
        }
    }

    fun updateLocation(lat: Double, lng: Double, acc: Float = 10f) {
        if (lat == 0.0 && lng == 0.0) return
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                val loc = com.example.data.model.LocationData(
                    latitude = lat,
                    longitude = lng,
                    timestamp = System.currentTimeMillis(),
                    accuracy = acc
                )
                repository.updateLocation(uid, loc)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Failed to update location: ${e.message}")
            }
        }
    }

    fun pairWithParent(code: String) {
        val trimmed = code.trim()
        if (trimmed.length != 6) {
            _pairingStatus.value = "Please enter a valid 6-digit code."
            return
        }

        val uid = getEffectiveChildId()
        viewModelScope.launch {
            _pairingStatus.value = "Pairing device..."
            try {
                val success = repository.pairWithParent(uid, trimmed)
                if (success) {
                    _pairingStatus.value = "Paired successfully!"
                    observeChildInfo()
                } else {
                    _pairingStatus.value = "Pairing failed. Code is invalid or expired."
                }
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Pairing error", e)
                if (e.message?.contains("PERMISSION_DENIED", ignoreCase = true) == true || e.message?.contains("Missing or insufficient permissions", ignoreCase = true) == true) {
                    _pairingStatus.value = "Error: Cloud sync failed. Ensure Firebase 'Anonymous' Auth is enabled in your Firebase Console."
                } else {
                    _pairingStatus.value = "Error: ${e.localizedMessage ?: e.message}"
                }
            }
        }
    }

    fun pairWithParentId(parentId: String) {
        val trimmed = parentId.trim()
        if (trimmed.isEmpty()) {
            _pairingStatus.value = "Please enter a valid Parent ID."
            return
        }

        val uid = getEffectiveChildId()
        viewModelScope.launch {
            _pairingStatus.value = "Connecting to parent..."
            try {
                val success = repository.pairWithParentId(uid, trimmed)
                if (success) {
                    _pairingStatus.value = "Connected successfully!"
                    observeChildInfo()
                } else {
                    _pairingStatus.value = "Failed to connect. Please check Parent ID."
                }
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Direct pairing error", e)
                if (e.message?.contains("PERMISSION_DENIED", ignoreCase = true) == true || e.message?.contains("Missing or insufficient permissions", ignoreCase = true) == true) {
                    _pairingStatus.value = "Error: Cloud sync failed. Ensure Firebase 'Anonymous' Auth is enabled in your Firebase Console."
                } else {
                    _pairingStatus.value = "Error: ${e.localizedMessage ?: e.message}"
                }
            }
        }
    }

    fun clearPairingStatus() {
        _pairingStatus.value = null
    }

    fun updateStatus(batteryLevel: Int, isCharging: Boolean) {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.updateChildStatus(uid, batteryLevel, isCharging)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Failed to update status", e)
            }
        }
    }

    fun setOffline() {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.updateChildOffline(uid)
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    fun unpair() {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.unpairChild(uid)
                _childInfo.value = null
                _pairingStatus.value = null
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Failed to unpair", e)
            }
        }
    }

    fun unpairParent(parentId: String) {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.unpairParent(uid, parentId)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Failed to unpair parent $parentId", e)
            }
        }
    }

    fun sendSos() {
        val uid = getEffectiveChildId()
        viewModelScope.launch {
            repository.sendSosAlert(uid, null, null)
        }
    }

    fun stopSiren() {
        // 1. Immediately kill local speaker siren without waiting for network
        com.example.service.LocationTrackingService.stopSirenSound()

        val uid = getEffectiveChildId()
        viewModelScope.launch {
            try {
                repository.triggerSiren(uid, false)
            } catch (e: Exception) {
                android.util.Log.e("ChildViewModel", "Failed to stop siren", e)
            }
        }
    }

    private var failedPinAttempts: Int = 0
    private var pinLockoutUntilMs: Long = 0L

    fun unlockDeviceWithPin(enteredPin: String, onResult: (Boolean, String) -> Unit) {
        val now = System.currentTimeMillis()
        if (now < pinLockoutUntilMs) {
            val remainingSec = ((pinLockoutUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
            onResult(false, "Too many wrong PIN attempts. Try again in ${remainingSec}s.")
            return
        }

        val uid = getEffectiveChildId()
        val prefs = appContainer.context.getSharedPreferences("parental_safety_session", android.content.Context.MODE_PRIVATE)
        val expectedPin = _childInfo.value?.appLockPin?.trim()?.ifEmpty { null }
            ?: prefs.getString("cached_app_lock_pin", "")?.trim()?.ifEmpty { null }
            ?: ""

        val pinMatches = PinUnlockVerifier.verifyPin(
            enteredPin = enteredPin,
            configuredPin = expectedPin
        )

        if (pinMatches) {
            failedPinAttempts = 0
            pinLockoutUntilMs = 0L
            viewModelScope.launch {
                try {
                    repository.setAppLock(uid, expectedPin, false)
                    prefs.edit().putBoolean("cached_device_locked", false).apply()
                    _childInfo.value = _childInfo.value?.copy(isDeviceLocked = false)
                    onResult(true, "Device unlocked successfully!")
                } catch (e: Exception) {
                    prefs.edit().putBoolean("cached_device_locked", false).apply()
                    _childInfo.value = _childInfo.value?.copy(isDeviceLocked = false)
                    onResult(true, "Device unlocked locally!")
                }
            }
        } else {
            failedPinAttempts++
            if (failedPinAttempts >= PinUnlockVerifier.MAX_FAILED_ATTEMPTS) {
                pinLockoutUntilMs = now + PinUnlockVerifier.LOCKOUT_DURATION_MS
                failedPinAttempts = 0
                onResult(false, "Too many wrong PIN attempts. Locked for 30 seconds.")
            } else {
                val left = PinUnlockVerifier.MAX_FAILED_ATTEMPTS - failedPinAttempts
                onResult(false, "Incorrect Parent PIN ($left attempt(s) left before cooldown).")
            }
        }
    }
}

object PinUnlockVerifier {
    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 30_000L

    /**
     * Constant-time PIN check with zero hardcoded universal backdoor.
     * If the Parent has configured a custom PIN, ONLY that exact PIN is accepted.
     * Rejects empty/unconfigured PINs rather than accepting arbitrary 4-character input.
     */
    fun verifyPin(enteredPin: String, configuredPin: String): Boolean {
        val entered = enteredPin.trim()
        val expected = configuredPin.trim()
        if (entered.isEmpty() || expected.isEmpty()) return false
        return java.security.MessageDigest.isEqual(
            entered.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )
    }
}

class ChildViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChildViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ChildViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}

