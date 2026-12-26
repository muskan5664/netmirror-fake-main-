package com.example.ui.parent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.model.Child
import com.example.data.model.LiveStreamSession
import com.example.data.repository.ParentalSafetyRepository
import com.example.di.AppContainer
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class ParentViewModel(
    private val appContainer: AppContainer
) : ViewModel() {

    private val repository = appContainer.repository
    private val auth = appContainer.auth

    private val _isUserAuthenticated = MutableStateFlow(true)
    val isUserAuthenticated = _isUserAuthenticated.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError = _authError.asStateFlow()
    
    private val _pairingCode = MutableStateFlow<String?>(null)
    val pairingCode = _pairingCode.asStateFlow()

    private val _isGeneratingCode = MutableStateFlow(false)
    val isGeneratingCode = _isGeneratingCode.asStateFlow()

    private val _isPairingCodeSynced = MutableStateFlow(false)
    val isPairingCodeSynced = _isPairingCodeSynced.asStateFlow()

    private val _pairingCodeCloudStatus = MutableStateFlow<String?>(null)
    val pairingCodeCloudStatus = _pairingCodeCloudStatus.asStateFlow()

    private val _generationError = MutableStateFlow<String?>(null)
    val generationError = _generationError.asStateFlow()

    private val _children = MutableStateFlow<List<Child>>(emptyList())
    val children = _children.asStateFlow()

    private val _selectedChildForLive = MutableStateFlow<Child?>(null)
    val selectedChildForLive = _selectedChildForLive.asStateFlow()

    private val _activeLiveSession = MutableStateFlow<LiveStreamSession?>(null)
    val activeLiveSession = _activeLiveSession.asStateFlow()

    private var liveStreamJob: Job? = null

    fun getEffectiveUserId(): String {
        val prefs = appContainer.context.getSharedPreferences("parental_safety_session", android.content.Context.MODE_PRIVATE)
        var localId = prefs.getString("unique_parent_id", null)
        if (localId.isNullOrEmpty()) {
            val fbUid = auth.currentUser?.uid
            localId = if (!fbUid.isNullOrEmpty()) "parent_$fbUid" else "parent_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
            prefs.edit().putString("unique_parent_id", localId).apply()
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
                        android.util.Log.w("ParentViewModel", "Anonymous Auth note: $msg")
                    }
                    observeChildren()
                }
            } else {
                _authError.value = null
                observeChildren()
            }
        } catch (e: Exception) {
            android.util.Log.e("ParentViewModel", "checkAuth error", e)
            _authError.value = e.localizedMessage
            observeChildren()
        }
    }

    private var observeChildrenJob: kotlinx.coroutines.Job? = null

    private fun observeChildren() {
        val uid = getEffectiveUserId()
        observeChildrenJob?.cancel()
        observeChildrenJob = viewModelScope.launch {
            repository.getChildren(uid)
                .catch { e ->
                    android.util.Log.e("ParentViewModel", "Error observing children: ${e.message}", e)
                }
                .collect { list ->
                    _children.value = list
                }
        }
    }

    fun generatePairingCode() {
        val secureRandom = java.security.SecureRandom()
        val code = (100000 + secureRandom.nextInt(900000)).toString()
        _pairingCode.value = code
        _isGeneratingCode.value = true
        _isPairingCodeSynced.value = false
        _pairingCodeCloudStatus.value = "Syncing code to Firebase Cloud..."
        _generationError.value = null
        val uid = getEffectiveUserId()
        viewModelScope.launch {
            try {
                val syncResult = repository.syncPairingCodeToCloud(code, uid)
                if (syncResult.isSuccess) {
                    _isPairingCodeSynced.value = true
                    _pairingCodeCloudStatus.value = syncResult.getOrNull() ?: "Synced to Cloud — Ready for Child Phone"
                } else {
                    _isPairingCodeSynced.value = false
                    _pairingCodeCloudStatus.value = syncResult.exceptionOrNull()?.localizedMessage
                        ?: "Cloud sync failed. Check internet or Firebase quota."
                }
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "generatePairingCode error", e)
                _isPairingCodeSynced.value = false
                _pairingCodeCloudStatus.value = e.localizedMessage ?: "Cloud sync failed."
            } finally {
                _isGeneratingCode.value = false
            }
        }
    }

    fun retryPairingCodeSync() {
        val code = _pairingCode.value ?: return
        val uid = getEffectiveUserId()
        _isGeneratingCode.value = true
        _pairingCodeCloudStatus.value = "Retrying Firebase Cloud sync..."
        viewModelScope.launch {
            try {
                val syncResult = repository.syncPairingCodeToCloud(code, uid)
                if (syncResult.isSuccess) {
                    _isPairingCodeSynced.value = true
                    _pairingCodeCloudStatus.value = syncResult.getOrNull() ?: "Synced to Cloud — Ready for Child Phone"
                } else {
                    _isPairingCodeSynced.value = false
                    _pairingCodeCloudStatus.value = syncResult.exceptionOrNull()?.localizedMessage
                        ?: "Cloud sync failed. Check internet or Firebase quota."
                }
            } catch (e: Exception) {
                _isPairingCodeSynced.value = false
                _pairingCodeCloudStatus.value = e.localizedMessage ?: "Cloud sync failed."
            } finally {
                _isGeneratingCode.value = false
            }
        }
    }

    fun clearPairingCode() {
        _pairingCode.value = null
        _isPairingCodeSynced.value = false
        _pairingCodeCloudStatus.value = null
    }

    fun clearGenerationError() {
        _generationError.value = null
    }

    fun openLiveCamera(child: Child) {
        startMediaSession(child, "CAMERA")
    }

    fun openScreenMirroring(child: Child) {
        startMediaSession(child, "SCREEN")
    }

    fun openOneWayAudio(child: Child) {
        startMediaSession(child, "AUDIO")
    }

    private fun startMediaSession(child: Child, streamType: String) {
        _selectedChildForLive.value = child
        val newSessionId = java.util.UUID.randomUUID().toString()
        val initialStatus = when (streamType) {
            "SCREEN" -> "Requesting Screen Mirroring..."
            "AUDIO" -> "Connecting One-Way Audio..."
            else -> "Connecting video call..."
        }
        // Immediately seed optimistic session so LiveCameraDialog never flashes "Rear Camera" from null/stale state
        _activeLiveSession.value = com.example.data.model.LiveStreamSession(
            childId = child.id,
            active = true,
            sessionId = newSessionId,
            streamType = streamType,
            lensFacing = "BACK",
            requestedAt = System.currentTimeMillis(),
            statusMessage = initialStatus
        )

        liveStreamJob?.cancel()
        liveStreamJob = viewModelScope.launch {
            try {
                repository.startLiveStream(child.id, "BACK", newSessionId, streamType = streamType)
                repository.getLiveStreamSession(child.id).collect { session ->
                    // Ignore stale snapshots belonging to an older sessionId
                    if (session != null && (session.sessionId.isEmpty() || session.sessionId == newSessionId)) {
                        _activeLiveSession.value = session.copy(
                            streamType = session.streamType.ifEmpty { streamType }
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "startMediaSession ($streamType) failed", e)
                _activeLiveSession.value = _activeLiveSession.value?.copy(
                    statusMessage = "Error: ${e.localizedMessage ?: "Failed starting session"}"
                )
            }
        }
    }

    fun restartLiveSession() {
        val child = _selectedChildForLive.value ?: return
        val currentLens = _activeLiveSession.value?.lensFacing ?: "BACK"
        val currentType = _activeLiveSession.value?.streamType?.ifEmpty { "CAMERA" } ?: "CAMERA"
        startMediaSession(child, currentType)
    }

    fun requestChildSync(childId: String) {
        viewModelScope.launch {
            try {
                repository.requestChildSync(childId)
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    fun closeLiveCamera() {
        val child = _selectedChildForLive.value
        liveStreamJob?.cancel()
        liveStreamJob = null
        _selectedChildForLive.value = null
        _activeLiveSession.value = null
        if (child != null) {
            viewModelScope.launch {
                try {
                    repository.stopLiveStream(child.id)
                } catch (e: Exception) {
                    android.util.Log.e("ParentViewModel", "stopLiveStream failed", e)
                }
            }
        }
    }

    fun switchCamera() {
        val child = _selectedChildForLive.value ?: return
        val currentLens = _activeLiveSession.value?.lensFacing ?: "BACK"
        val nextLens = if (currentLens == "BACK") "FRONT" else "BACK"
        viewModelScope.launch {
            try {
                repository.switchCamera(child.id, nextLens)
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "switchCamera failed", e)
            }
        }
    }

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage = _userMessage.asStateFlow()

    private val _isRemovingChild = MutableStateFlow(false)
    val isRemovingChild = _isRemovingChild.asStateFlow()

    fun clearUserMessage() {
        _userMessage.value = null
    }

    fun removeChild(childId: String) {
        viewModelScope.launch {
            _isRemovingChild.value = true
            try {
                if (_selectedChildForLive.value?.id == childId) {
                    closeLiveCamera()
                }
                appContainer.p2pSessionHub.disconnectChild(childId)
                _children.value = _children.value.filter { it.id != childId }
                repository.removeChild(childId)
                _userMessage.value = "Child device removed successfully."
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "removeChild failed", e)
                _userMessage.value = "Failed to remove device: ${e.localizedMessage ?: e.message}"
            } finally {
                _isRemovingChild.value = false
            }
        }
    }

    fun removeAllChildren() {
        val currentChildren = _children.value
        viewModelScope.launch {
            _isRemovingChild.value = true
            try {
                appContainer.p2pSessionHub.disconnectAll()
                _children.value = emptyList()
                for (child in currentChildren) {
                    repository.removeChild(child.id)
                }
                repository.resetAllLocalPairing()
                _userMessage.value = "All paired devices have been reset."
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "removeAllChildren failed", e)
            } finally {
                _isRemovingChild.value = false
            }
        }
    }

    fun renameChild(childId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        _children.value = _children.value.map { if (it.id == childId) it.copy(name = trimmed) else it }
        viewModelScope.launch {
            try {
                repository.renameChild(childId, trimmed)
                _userMessage.value = "Device renamed to \"$trimmed\""
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "renameChild failed", e)
                _userMessage.value = "Failed to rename device: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun toggleSiren(child: Child) {
        val newActive = !child.sirenActive
        // Optimistically update local list state so button text instantly toggles
        _children.value = _children.value.map {
            if (it.id == child.id) it.copy(sirenActive = newActive) else it
        }

        viewModelScope.launch {
            try {
                repository.triggerSiren(child.id, newActive)
                _userMessage.value = if (newActive) "Loud Alarm / Siren ringing on ${child.name.ifEmpty { "Child Device" }}!" else "Siren stopped."
            } catch (e: Exception) {
                // Revert state if failed
                _children.value = _children.value.map {
                    if (it.id == child.id) it.copy(sirenActive = child.sirenActive) else it
                }
                _userMessage.value = "Failed to toggle siren: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun updateSafeZone(childId: String, name: String, lat: Double, lng: Double, radius: Float) {
        viewModelScope.launch {
            try {
                repository.updateSafeZone(childId, name, lat, lng, radius)
                _userMessage.value = "Safe Zone \"$name\" saved successfully!"
            } catch (e: Exception) {
                _userMessage.value = "Failed updating safe zone: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun toggleTorch() {
        val child = _selectedChildForLive.value ?: return
        val currentTorch = _activeLiveSession.value?.torchOn ?: false
        viewModelScope.launch {
            try {
                repository.toggleTorch(child.id, !currentTorch)
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "toggleTorch failed", e)
            }
        }
    }

    fun sendRtcAnswer(childId: String, sdp: String) {
        viewModelScope.launch {
            try {
                repository.sendRtcAnswer(childId, sdp)
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "sendRtcAnswer error: ${e.message}", e)
            }
        }
    }

    fun sendRtcCandidate(childId: String, candidate: org.webrtc.IceCandidate) {
        val map = mapOf<String, Any>(
            "candidate" to candidate.sdp,
            "sdp" to candidate.sdp,
            "sdpMid" to (candidate.sdpMid ?: "0"),
            "sdpMLineIndex" to candidate.sdpMLineIndex
        )
        viewModelScope.launch {
            try {
                repository.sendRtcCandidate(childId, map, isCaller = false)
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "sendRtcCandidate error: ${e.message}", e)
            }
        }
    }

    fun sendRtcCandidatesBatch(childId: String, candidates: List<org.webrtc.IceCandidate>) {
        if (candidates.isEmpty()) return
        val maps = candidates.map { candidate ->
            mapOf<String, Any>(
                "candidate" to candidate.sdp,
                "sdp" to candidate.sdp,
                "sdpMid" to (candidate.sdpMid ?: "0"),
                "sdpMLineIndex" to candidate.sdpMLineIndex
            )
        }
        viewModelScope.launch {
            try {
                repository.sendRtcCandidatesBatch(childId, maps, isCaller = false)
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "sendRtcCandidatesBatch error: ${e.message}", e)
            }
        }
    }

    fun updateChildNotification(childId: String, title: String, message: String) {
        viewModelScope.launch {
            try {
                repository.updateChildNotification(childId, title, message)
            } catch (e: Exception) {
                android.util.Log.e("ParentViewModel", "updateChildNotification error: ${e.message}", e)
            }
        }
    }

    fun toggleInstantBlock(child: Child) {
        val nextLocked = !child.isDeviceLocked
        val pin = child.appLockPin.ifBlank { "1234" }
        _children.value = _children.value.map {
            if (it.id == child.id) it.copy(isDeviceLocked = nextLocked, appLockPin = pin) else it
        }
        viewModelScope.launch {
            try {
                repository.setAppLock(child.id, pin, nextLocked)
                _userMessage.value = if (nextLocked) {
                    "Instant Block ON: ${child.name.ifEmpty { "Child device" }} is locked (PIN: $pin)"
                } else {
                    "Instant Block OFF: ${child.name.ifEmpty { "Child device" }} unlocked"
                }
            } catch (e: Exception) {
                _userMessage.value = "Failed updating Instant Block: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun updateDowntime(childId: String, enabled: Boolean, startHour: Int, startMinute: Int, endHour: Int, endMinute: Int) {
        _children.value = _children.value.map {
            if (it.id == childId) {
                it.copy(
                    downtimeEnabled = enabled,
                    downtimeStartHour = startHour,
                    downtimeStartMinute = startMinute,
                    downtimeEndHour = endHour,
                    downtimeEndMinute = endMinute
                )
            } else it
        }
        viewModelScope.launch {
            try {
                repository.updateDowntime(childId, enabled, startHour, startMinute, endHour, endMinute)
                _userMessage.value = if (enabled) "Downtime schedule enabled!" else "Downtime schedule disabled."
            } catch (e: Exception) {
                _userMessage.value = "Failed saving Downtime: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun updateBlockedWebsites(childId: String, websites: List<String>) {
        _children.value = _children.value.map {
            if (it.id == childId) it.copy(blockedWebsites = websites) else it
        }
        viewModelScope.launch {
            try {
                repository.updateBlockedWebsites(childId, websites)
                _userMessage.value = "Safe Browsing restrictions updated (${websites.size} sites)"
            } catch (e: Exception) {
                _userMessage.value = "Failed saving blocked websites: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun updateSocialKeywords(childId: String, keywords: List<String>) {
        _children.value = _children.value.map {
            if (it.id == childId) it.copy(socialKeywords = keywords) else it
        }
        viewModelScope.launch {
            try {
                repository.updateSocialKeywords(childId, keywords)
                _userMessage.value = "Social Content Detection keywords saved"
            } catch (e: Exception) {
                _userMessage.value = "Failed saving keywords: ${e.localizedMessage ?: e.message}"
            }
        }
    }

    fun updateDrivingSettings(childId: String, enabled: Boolean, speedLimitKmh: Int) {
        _children.value = _children.value.map {
            if (it.id == childId) it.copy(drivingAlertEnabled = enabled, drivingSpeedLimitKmh = speedLimitKmh) else it
        }
        viewModelScope.launch {
            try {
                repository.updateDrivingSettings(childId, enabled, speedLimitKmh)
                _userMessage.value = if (enabled) "Driving Detection ON (Limit: $speedLimitKmh km/h)" else "Driving Detection OFF"
            } catch (e: Exception) {
                _userMessage.value = "Failed saving driving settings: ${e.localizedMessage ?: e.message}"
            }
        }
    }
}

class ParentViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ParentViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return ParentViewModel(container) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
