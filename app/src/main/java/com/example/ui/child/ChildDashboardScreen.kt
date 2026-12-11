package com.example.ui.child

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.SupervisorAccount
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import android.widget.Toast
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.example.di.AppContainer
import com.example.service.LocationTrackingService
import com.example.service.SafetyDeviceAdminReceiver
import com.example.util.BackgroundProtectionUtils
import com.example.webrtc.WebRtcManager
import com.google.accompanist.permissions.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun ChildDashboardScreen(
    appContainer: AppContainer,
    navController: NavController,
    onSwitchMode: () -> Unit = {}
) {
    val viewModel: ChildViewModel = viewModel(factory = ChildViewModelFactory(appContainer))
    val isAuth by viewModel.isUserAuthenticated.collectAsState()
    val authError by viewModel.authError.collectAsState()
    val childInfo by viewModel.childInfo.collectAsState()
    val pairingStatus by viewModel.pairingStatus.collectAsState()
    val liveStreamSession by viewModel.liveStreamSession.collectAsState()
    val childContext = LocalContext.current

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var isScreenResumed by remember {
        mutableStateOf(
            lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        )
    }

    var lastPromptedScreenSessionId by remember { mutableStateOf("") }
    LaunchedEffect(isScreenResumed, liveStreamSession?.active, liveStreamSession?.sessionId, liveStreamSession?.streamType) {
        // Strictly launch from Activity ONLY when ChildDashboardScreen is actually in foreground (RESUMED).
        // When app is minimized/backgrounded, LocationTrackingService handles the popup so we never steal the launch slot.
        if (!isScreenResumed) return@LaunchedEffect
        val session = liveStreamSession
        if (session?.active == true && session.streamType == "SCREEN") {
            val sid = session.sessionId.ifEmpty { session.requestedAt.toString() }
            if (sid.isNotEmpty() &&
                sid != lastPromptedScreenSessionId &&
                !com.example.service.ScreenMirrorService.isMirroringActive &&
                !com.example.service.ScreenCapturePermissionActivity.hasOpenedForSession(sid) &&
                com.example.service.ScreenCapturePermissionActivity.tryAcquireLaunchSlot(sid)
            ) {
                lastPromptedScreenSessionId = sid
                try {
                    val consentIntent = com.example.service.ScreenCapturePermissionActivity.createIntent(
                        childContext,
                        session.childId.ifEmpty { viewModel.getEffectiveChildId() },
                        sid
                    )
                    childContext.startActivity(consentIntent)
                } catch (_: Exception) {
                    lastPromptedScreenSessionId = ""
                    com.example.service.ScreenCapturePermissionActivity.resetSessionGuard(sid)
                }
            }
        } else {
            lastPromptedScreenSessionId = ""
        }
    }

    var pairingCode by remember { mutableStateOf("") }
    var directParentId by remember { mutableStateOf("") }
    var pairingMethodTab by remember { mutableStateOf(0) }
    var showUnpairDialog by remember { mutableStateOf(false) }
    var parentToUnpair by remember { mutableStateOf<String?>(null) }
    var showAddParentDialog by remember { mutableStateOf(false) }
    var showUnlockPinDialog by remember { mutableStateOf(false) }
    var showFileExplorer by remember { mutableStateOf(false) }
    var showIconPickerDialog by remember { mutableStateOf(false) }

    if (showFileExplorer) {
        com.example.ui.files.FileExplorerScreen(onBack = { showFileExplorer = false })
        return
    }

    val context = LocalContext.current
    val sessionPrefs = remember(context) {
        context.getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
    }
    var cachedDeviceLocked by remember {
        mutableStateOf(sessionPrefs.getBoolean("cached_device_locked", false))
    }
    var cachedDowntimeLocked by remember {
        mutableStateOf(isDowntimeCurrentlyActive(sessionPrefs))
    }
    DisposableEffect(sessionPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == "cached_device_locked") {
                cachedDeviceLocked = sp.getBoolean("cached_device_locked", false)
            }
            if (key != null && key.startsWith("cached_downtime_")) {
                cachedDowntimeLocked = isDowntimeCurrentlyActive(sp)
            }
        }
        sessionPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            sessionPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    LaunchedEffect(childInfo?.isDeviceLocked) {
        val remoteLocked = childInfo?.isDeviceLocked
        if (remoteLocked != null && remoteLocked != cachedDeviceLocked) {
            sessionPrefs.edit().putBoolean("cached_device_locked", remoteLocked).apply()
            cachedDeviceLocked = remoteLocked
        }
    }

    val isDeviceLocked = (childInfo?.isDeviceLocked == true) || cachedDeviceLocked || cachedDowntimeLocked

    if (isDeviceLocked) {
        ChildDeviceLockScreen(
            onUnlock = { pin, onResult ->
                viewModel.unlockDeviceWithPin(pin) { ok, msg ->
                    if (ok) {
                        cachedDeviceLocked = false
                    }
                    onResult(ok, msg)
                }
            },
            onSos = { viewModel.sendSos() }
        )
        return
    }
    fun checkHasLocation(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun checkHasCamera(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun checkHasAudio(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    var isStorageGranted by remember {
        mutableStateOf(BackgroundProtectionUtils.isStoragePermissionGranted(context))
    }
    var isLocationGranted by remember { mutableStateOf(checkHasLocation(context)) }
    var isCameraGranted by remember { mutableStateOf(checkHasCamera(context)) }
    var isAudioGranted by remember { mutableStateOf(checkHasAudio(context)) }

    val areCorePermissionsGranted = isLocationGranted && isCameraGranted && isAudioGranted
    var showStoragePermissionPrompt by remember {
        mutableStateOf(!isStorageGranted && !BackgroundProtectionUtils.wasStoragePromptDismissed(context))
    }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        isStorageGranted = granted || BackgroundProtectionUtils.isStoragePermissionGranted(context)
        if (isStorageGranted) {
            showStoragePermissionPrompt = false
            BackgroundProtectionUtils.setStoragePromptDismissed(context, false)
        } else {
            Toast.makeText(
                context,
                "Storage read permission denied. You can enable it later in App Settings.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val requestStorageAccess: () -> Unit = {
        if (BackgroundProtectionUtils.requiresAllFilesAccessSettings()) {
            BackgroundProtectionUtils.requestStoragePermission(context)
        } else {
            legacyStoragePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    isScreenResumed = true
                    isStorageGranted = BackgroundProtectionUtils.isStoragePermissionGranted(context)
                    isLocationGranted = checkHasLocation(context)
                    isCameraGranted = checkHasCamera(context)
                    isAudioGranted = checkHasAudio(context)
                    if (isStorageGranted) {
                        showStoragePermissionPrompt = false
                        BackgroundProtectionUtils.setStoragePromptDismissed(context, false)
                    }
                }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    isScreenResumed = false
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val permissions = remember {
        val list = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        list
    }

    val multiplePermissionsState = rememberMultiplePermissionsState(permissions)

    LaunchedEffect(Unit) {
        if (!areCorePermissionsGranted) {
            multiplePermissionsState.launchMultiplePermissionRequest()
        }
        if (!isStorageGranted && !BackgroundProtectionUtils.wasStoragePromptDismissed(context)) {
            showStoragePermissionPrompt = true
        }
    }

    val isPaired = childInfo != null && (!childInfo?.parentId.isNullOrEmpty() || childInfo?.parentIds?.isNotEmpty() == true)

    // Location Tracking & Background Safety Service Management: Keep service running 24/7 in Child Mode
    LaunchedEffect(Unit) {
        LocationTrackingService.startService(context)
    }

    LaunchedEffect(isPaired, isLocationGranted) {
        LocationTrackingService.startService(context)
    }

    // Removed active heartbeat from UI. Syncing is now strictly on-demand via the foreground service.

    // Unpair Confirmation Dialog (All Parents)
    if (showUnpairDialog) {
        AlertDialog(
            onDismissRequest = { showUnpairDialog = false },
            icon = {
                Icon(
                    Icons.Filled.LinkOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = { Text("Disconnect All Parents?") },
            text = {
                Text("Are you sure you want to disconnect this device from all parents? This will stop location sharing, camera streaming, and all parental safety features.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUnpairDialog = false
                        viewModel.unpair()
                        try {
                            val intent = Intent(context, LocationTrackingService::class.java)
                            context.stopService(intent)
                            com.example.service.LiveStreamingService.stopStreaming(context)
                        } catch (e: Exception) {
                            // Ignore
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Disconnect All", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnpairDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Unpair Specific Parent Dialog
    if (parentToUnpair != null) {
        val pid = parentToUnpair!!
        AlertDialog(
            onDismissRequest = { parentToUnpair = null },
            icon = {
                Icon(
                    Icons.Filled.PersonRemove,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = { Text("Unlink Parent Device?") },
            text = {
                Text("Are you sure you want to disconnect parent device '${pid.take(16)}...'? Other connected parents will still maintain monitoring.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = parentToUnpair
                        parentToUnpair = null
                        if (target != null) {
                            viewModel.unpairParent(target)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Unlink Parent", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(onClick = { parentToUnpair = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Add Additional Parent Dialog
    if (showAddParentDialog) {
        var newPairingCode by remember { mutableStateOf("") }
        var newDirectParentId by remember { mutableStateOf("") }
        var newMethodTab by remember { mutableStateOf(0) }

        AlertDialog(
            onDismissRequest = { showAddParentDialog = false },
            icon = {
                Icon(
                    Icons.Filled.GroupAdd,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = { Text("Connect Another Parent") },
            text = {
                Column {
                    Text(
                        "You can connect multiple parents (e.g. Mom & Dad). Enter the code or ID from the second parent's app:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    TabRow(
                        selectedTabIndex = newMethodTab,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Tab(
                            selected = newMethodTab == 0,
                            onClick = { newMethodTab = 0 },
                            text = { Text("6-Digit Code", style = MaterialTheme.typography.labelMedium) }
                        )
                        Tab(
                            selected = newMethodTab == 1,
                            onClick = { newMethodTab = 1 },
                            text = { Text("Parent ID", style = MaterialTheme.typography.labelMedium) }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (newMethodTab == 0) {
                        OutlinedTextField(
                            value = newPairingCode,
                            onValueChange = { input ->
                                if (input.length <= 6 && input.all { it.isDigit() }) {
                                    newPairingCode = input
                                }
                            },
                            label = { Text("6-Digit Code") },
                            placeholder = { Text("e.g. 123456") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = newDirectParentId,
                            onValueChange = { newDirectParentId = it.trim() },
                            label = { Text("Parent ID") },
                            placeholder = { Text("e.g. parent_...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newMethodTab == 0 && newPairingCode.length == 6) {
                            viewModel.pairWithParent(newPairingCode)
                            showAddParentDialog = false
                        } else if (newMethodTab == 1 && newDirectParentId.isNotBlank()) {
                            viewModel.pairWithParentId(newDirectParentId)
                            showAddParentDialog = false
                        }
                    },
                    enabled = (newMethodTab == 0 && newPairingCode.length == 6) || (newMethodTab == 1 && newDirectParentId.isNotBlank())
                ) {
                    Text("Connect")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddParentDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showUnlockPinDialog) {
        var pinInputText by remember { mutableStateOf("") }
        var pinErrorText by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showUnlockPinDialog = false },
            icon = {
                Icon(
                    Icons.Filled.LockReset,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Text("Unlock Device", fontWeight = FontWeight.Bold)
            },
            text = {
                Column {
                    Text(
                        "Parent ne phone ko remotely lock kiya hua hai. Device ko unlock karne ke liye Parent dwara set kiya gaya PIN daalein:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedTextField(
                        value = pinInputText,
                        onValueChange = {
                            pinInputText = it.trim()
                            pinErrorText = null
                        },
                        label = { Text("Parent PIN") },
                        placeholder = { Text("e.g. 1234") },
                        singleLine = true,
                        isError = pinErrorText != null,
                        supportingText = pinErrorText?.let { { Text(it, color = MaterialTheme.colorScheme.error) } },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.unlockDeviceWithPin(pinInputText) { success, msg ->
                            if (success) {
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                showUnlockPinDialog = false
                            } else {
                                pinErrorText = msg
                            }
                        }
                    }
                ) {
                    Text("Unlock Now")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnlockPinDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showStoragePermissionPrompt && !isStorageGranted) {
        AlertDialog(
            onDismissRequest = {
                BackgroundProtectionUtils.setStoragePromptDismissed(context, true)
                showStoragePermissionPrompt = false
            },
            icon = {
                Icon(
                    Icons.Filled.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
            },
            title = {
                Text(
                    "Allow Shared Storage Access",
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (BackgroundProtectionUtils.requiresAllFilesAccessSettings()) {
                            "To let the paired Parent browse and download files directly over peer-to-peer WebRTC, allow All Files Access on the next Android Settings screen."
                        } else {
                            "To let the paired Parent browse and download files directly over peer-to-peer WebRTC, grant Read Storage permission."
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Only accessible shared storage folders (such as Downloads, Documents, DCIM, and Pictures) are exposed. Other apps' private data and Android-restricted folders (Android/data, Android/obb) are never accessed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showStoragePermissionPrompt = false
                        requestStorageAccess()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("child_grant_storage_dialog_button")
                ) {
                    Text(
                        if (BackgroundProtectionUtils.requiresAllFilesAccessSettings()) {
                            "Open Android Storage Settings"
                        } else {
                            "Grant Storage Permission"
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        BackgroundProtectionUtils.setStoragePromptDismissed(context, true)
                        showStoragePermissionPrompt = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("child_dismiss_storage_dialog_button")
                ) {
                    Text("Not Now")
                }
            }
        )
    }

    if (showIconPickerDialog) {
        com.example.ui.common.AppIconPickerDialog(
            onDismiss = { showIconPickerDialog = false }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Child Mode") },
                actions = {
                    IconButton(
                        onClick = { showIconPickerDialog = true },
                        modifier = Modifier.testTag("child_icon_switcher_button")
                    ) {
                        Icon(
                            Icons.Filled.Palette,
                            contentDescription = "Change App Icon and Name"
                        )
                    }
                    if (isPaired) {
                        IconButton(onClick = { showUnpairDialog = true }) {
                            Icon(
                                Icons.Filled.LinkOff,
                                contentDescription = "Disconnect Device",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onSwitchMode,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Parent Mode", style = MaterialTheme.typography.labelMedium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (!areCorePermissionsGranted) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Permissions Needed",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Location, Camera, and Audio permissions are required for safety monitoring.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                try {
                                    multiplePermissionsState.launchMultiplePermissionRequest()
                                } catch (e: Exception) {}
                                if (!areCorePermissionsGranted) {
                                    BackgroundProtectionUtils.openAppDetailsSettings(context)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Grant Permissions")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }

            if (!isStorageGranted) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Shared Storage Access Needed",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            if (BackgroundProtectionUtils.requiresAllFilesAccessSettings()) {
                                "Grant All Files Access in Android Settings so the paired Parent can browse accessible shared folders directly over WebRTC P2P. Private app folders (Android/data, Android/obb) are never accessed."
                            } else {
                                "Grant Storage permission so the paired Parent can browse accessible shared folders directly over WebRTC P2P."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { requestStorageAccess() },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("child_storage_banner_button")
                        ) {
                            Text("Grant Storage Access")
                        }
                    }
                }
            }

            // 24/7 Background Running Status & Protection Settings Card (Always visible on child device)
            BackgroundProtectionCard(context = context, onRequestStorageAccess = requestStorageAccess)

            Spacer(modifier = Modifier.height(20.dp))

            if (!isPaired) {
                // Not paired View
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Connect to Parent",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Choose how to pair this child device:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (authError != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Security, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Setup Required: Enable 'Anonymous' authentication in Firebase Console to pair devices.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Method selection tabs
                        TabRow(
                            selectedTabIndex = pairingMethodTab,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Tab(
                                selected = pairingMethodTab == 0,
                                onClick = { pairingMethodTab = 0 },
                                text = { Text("6-Digit Code", fontWeight = if (pairingMethodTab == 0) FontWeight.Bold else FontWeight.Normal) }
                            )
                            Tab(
                                selected = pairingMethodTab == 1,
                                onClick = { pairingMethodTab = 1 },
                                text = { Text("Direct Parent ID", fontWeight = if (pairingMethodTab == 1) FontWeight.Bold else FontWeight.Normal) }
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        if (pairingMethodTab == 0) {
                            Text(
                                text = "Enter the 6-digit code from the Parent's phone:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = pairingCode,
                                onValueChange = { input ->
                                    if (input.length <= 6 && input.all { it.isDigit() }) {
                                        pairingCode = input
                                    }
                                },
                                label = { Text("6-Digit Code") },
                                placeholder = { Text("e.g. 123456") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                ),
                                modifier = Modifier.fillMaxWidth(0.9f)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            val isPairing = pairingStatus == "Pairing device..."
                            Button(
                                onClick = { viewModel.pairWithParent(pairingCode) },
                                enabled = pairingCode.length == 6 && !isPairing,
                                modifier = Modifier.fillMaxWidth(0.9f)
                            ) {
                                if (isPairing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Pairing...")
                                } else {
                                    Text("Pair with 6-Digit Code")
                                }
                            }
                        } else {
                            Text(
                                text = "Enter the Parent ID shown in the Parent app dialog:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = directParentId,
                                onValueChange = { directParentId = it.trim() },
                                label = { Text("Parent ID") },
                                placeholder = { Text("e.g. parent_...") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(0.9f)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            val isConnecting = pairingStatus == "Connecting to parent..."
                            Button(
                                onClick = { viewModel.pairWithParentId(directParentId) },
                                enabled = directParentId.isNotBlank() && !isConnecting,
                                modifier = Modifier.fillMaxWidth(0.9f)
                            ) {
                                if (isConnecting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Connecting...")
                                } else {
                                    Text("Connect via Parent ID")
                                }
                            }
                        }

                        if (pairingStatus != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = pairingStatus!!,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (pairingStatus!!.startsWith("Paired") || pairingStatus!!.startsWith("Connected")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                // Paired View
                val infiniteTransition = rememberInfiniteTransition(label = "childPulse")
                val alpha by infiniteTransition.animateFloat(
                    initialValue = 0.4f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(800),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "pulseAlpha"
                )

                // Connected Header Card (Multi-Parent Display)
                val currentChild = childInfo
                val allParents = remember(currentChild) {
                    val list = mutableListOf<String>()
                    currentChild?.parentIds?.let { list.addAll(it) }
                    val pId = currentChild?.parentId
                    if (!pId.isNullOrBlank() && !list.contains(pId)) {
                        list.add(0, pId)
                    }
                    list.distinct()
                }

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF2E7D32).copy(alpha = alpha))
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Device Connected & Active",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "Device: ${childInfo?.name?.ifEmpty { "Child Device" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            // Button to link another parent device
                            FilledTonalButton(
                                onClick = { showAddParentDialog = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("+ Parent", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.2f))
                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Connected Parents (${allParents.size}):",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        allParents.forEachIndexed { index, pid ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.SupervisorAccount,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Parent ${index + 1}: ${pid.take(16)}...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                TextButton(
                                    onClick = { parentToUnpair = pid },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Text("Unlink", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                if (childInfo?.sirenActive == true) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = Color(0xFFD32F2F)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Filled.NotificationsActive,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = "🚨 EMERGENCY SIREN RINGING",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Triggered by Parent Device",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.9f)
                                    )
                                }
                            }
                            Button(
                                onClick = { viewModel.stopSiren() },
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White)
                            ) {
                                Text("STOP", color = Color(0xFFD32F2F), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }

                if (childInfo?.isDeviceLocked == true) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "🔒 Device Locked by Parent",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        text = "Other apps are disabled remotely. Tap below to enter Parent PIN and unlock.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = { showUnlockPinDialog = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Filled.LockReset, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Unlock with Parent PIN", color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }

                if (liveStreamSession?.active == true) {
                    val activeType = liveStreamSession?.streamType?.ifEmpty { "CAMERA" } ?: "CAMERA"
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                when (activeType) {
                                    "SCREEN" -> Icons.Filled.ScreenShare
                                    "AUDIO" -> Icons.Filled.Headphones
                                    else -> Icons.Filled.Videocam
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when (activeType) {
                                        "SCREEN" -> "🖥️ Live Screen Mirroring Active"
                                        "AUDIO" -> "🎧 One-Way Audio Active"
                                        else -> "🔴 Live Safety Camera Active"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = when (activeType) {
                                        "SCREEN" -> if (com.example.service.ScreenMirrorService.isMirroringActive) {
                                            "Sharing live screen with parent"
                                        } else {
                                            "Tap Share Now to grant screen access"
                                        }
                                        "AUDIO" -> "Streaming microphone audio to parent"
                                        else -> "Streaming ${if (liveStreamSession?.lensFacing == "FRONT") "front" else "rear"} camera to parent"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            if (activeType == "SCREEN" && !com.example.service.ScreenMirrorService.isMirroringActive) {
                                FilledTonalButton(
                                    onClick = {
                                        val sid = liveStreamSession?.sessionId?.ifEmpty {
                                            liveStreamSession?.requestedAt?.toString().orEmpty()
                                        }.orEmpty()
                                        com.example.service.ScreenCapturePermissionActivity.resetSessionGuard(sid)
                                        try {
                                            val consentIntent = com.example.service.ScreenCapturePermissionActivity.createIntent(
                                                childContext,
                                                liveStreamSession?.childId?.ifEmpty { viewModel.getEffectiveChildId() }
                                                    ?: viewModel.getEffectiveChildId(),
                                                sid
                                            )
                                            childContext.startActivity(consentIntent)
                                        } catch (_: Exception) {}
                                    }
                                ) {
                                    Text("Share Now")
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                }

                // SOS Button
                Button(
                    onClick = { viewModel.sendSos() },
                    modifier = Modifier.size(140.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 8.dp)
                ) {
                    Text(
                        "SOS",
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onError
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedButton(
                    onClick = { showFileExplorer = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Local File Manager (View, Download, Delete)", fontWeight = FontWeight.Bold)
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Device Status Summary Card
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Device Status & Monitoring",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (childInfo?.isCharging == true) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryFull,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Battery: ${childInfo?.batteryLevel ?: 100}% ${if (childInfo?.isCharging == true) "(Charging)" else ""}")
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("• Location tracking: ${if (isLocationGranted) "Active" else "Permission Required"}")
                        Text("• Background Location: ${if (isLocationGranted) "Active" else "Pending"}")
                        Text("• Camera Safety: ${if (isCameraGranted) "Ready" else "Action Required"}")
                        Text("• Audio Safety: ${if (isAudioGranted) "Ready" else "Action Required"}")
                        Text("• Storage & Files: ${if (isStorageGranted) "Active" else "Action Required"}")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Disconnect / Unpair Button
                OutlinedButton(
                    onClick = { showUnpairDialog = true },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Filled.LinkOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Disconnect from Parent")
                }
            }
        }
    }
}

@Composable
fun BackgroundProtectionCard(
    context: Context,
    onRequestStorageAccess: () -> Unit = { BackgroundProtectionUtils.requestStoragePermission(context) }
) {
    var isIgnoringBattery by remember {
        mutableStateOf(BackgroundProtectionUtils.isBatteryOptimizationIgnored(context))
    }
    var isAccessibilityEnabled by remember {
        mutableStateOf(BackgroundProtectionUtils.isAccessibilityServiceEnabled(context))
    }
    var isDeviceAdminActive by remember {
        mutableStateOf(BackgroundProtectionUtils.isDeviceAdminActive(context))
    }
    var isOverlayAllowed by remember {
        mutableStateOf(BackgroundProtectionUtils.isOverlayPermissionGranted(context))
    }
    var isNotificationsAllowed by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    var isServiceRunning by remember {
        mutableStateOf(LocationTrackingService.isServiceRunning)
    }
    var isStorageAllowed by remember {
        mutableStateOf(BackgroundProtectionUtils.isStoragePermissionGranted(context))
    }
    var isUsageAccessAllowed by remember {
        mutableStateOf(com.example.util.AppUsageHelper.hasUsageAccessPermission(context))
    }
    var isBgSyncEnabled by remember {
        mutableStateOf(com.example.sync.BackgroundSyncPreferences.isBackgroundSyncEnabled(context))
    }
    var isSmsPermGranted by remember {
        mutableStateOf(com.example.sync.BackgroundSyncPreferences.hasSmsPermission(context))
    }
    var isCallLogPermGranted by remember {
        mutableStateOf(com.example.sync.BackgroundSyncPreferences.hasCallLogPermission(context))
    }
    var isWriteSettingsAllowed by remember {
        mutableStateOf(Settings.System.canWrite(context))
    }
    var isDndAccessAllowed by remember {
        mutableStateOf(
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)
                ?.isNotificationPolicyAccessGranted == true
        )
    }
    val localSyncRepo = remember(context) {
        (context.applicationContext as? com.example.ParentalSafetyApplication)?.container?.localSyncRepository
            ?: com.example.sync.local.LocalSyncRepository(context.applicationContext)
    }
    val pendingSmsCount by remember(localSyncRepo) {
        localSyncRepo.observeChildPendingSmsCount()
    }.collectAsStateWithLifecycle(initialValue = 0)
    val pendingCallCount by remember(localSyncRepo) {
        localSyncRepo.observeChildPendingCallCount()
    }.collectAsStateWithLifecycle(initialValue = 0)

    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        isSmsPermGranted = com.example.sync.BackgroundSyncPreferences.hasSmsPermission(context)
        LocationTrackingService.refreshBackgroundSync(context)
        if (isSmsPermGranted && isBgSyncEnabled) {
            com.example.sync.ChildSyncQueueWorker.enqueueImmediateScan(context)
        }
        if (!isSmsPermGranted) {
            Toast.makeText(
                context,
                "SMS permission denied. You can allow it anytime in App Settings.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val callLogPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        isCallLogPermGranted = com.example.sync.BackgroundSyncPreferences.hasCallLogPermission(context)
        LocationTrackingService.refreshBackgroundSync(context)
        if (isCallLogPermGranted && isBgSyncEnabled) {
            com.example.sync.ChildSyncQueueWorker.enqueueImmediateScan(context)
        }
        if (!isCallLogPermGranted) {
            Toast.makeText(
                context,
                "Call Log permission denied. You can allow it anytime in App Settings.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    var showDeviceAdminHelp by remember {
        mutableStateOf(false)
    }
    var showBrandHelp by remember {
        mutableStateOf(false)
    }
    val brandName = remember {
        BackgroundProtectionUtils.getDeviceBrand()
    }
    val brandAdvice = remember {
        BackgroundProtectionUtils.getBrandSpecificAdvice()
    }
    var showRecentAppsLockHelp by remember {
        mutableStateOf(false)
    }
    val lockInstructions = remember {
        BackgroundProtectionUtils.getRecentAppsLockInstructions()
    }

    val deviceAdminLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isDeviceAdminActive = BackgroundProtectionUtils.isDeviceAdminActive(context)
        LocationTrackingService.startService(context)
        isServiceRunning = true
    }

    fun launchDeviceAdmin() {
        try {
            val adminComponent = ComponentName(context, SafetyDeviceAdminReceiver::class.java)
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Activate Device Admin for Parental Safety to prevent accidental app termination and guarantee 24/7 background child protection."
                )
            }
            deviceAdminLauncher.launch(intent)
        } catch (e: Exception) {
            val opened = BackgroundProtectionUtils.openDeviceAdminSettings(context)
            if (!opened) {
                showDeviceAdminHelp = true
            }
        }
    }

    val lifecycleState = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycleState) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                isIgnoringBattery = BackgroundProtectionUtils.isBatteryOptimizationIgnored(context)
                isAccessibilityEnabled = BackgroundProtectionUtils.isAccessibilityServiceEnabled(context)
                isDeviceAdminActive = BackgroundProtectionUtils.isDeviceAdminActive(context)
                isOverlayAllowed = BackgroundProtectionUtils.isOverlayPermissionGranted(context)
                isNotificationsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
                isServiceRunning = LocationTrackingService.isServiceRunning
                isStorageAllowed = BackgroundProtectionUtils.isStoragePermissionGranted(context)
                isUsageAccessAllowed = com.example.util.AppUsageHelper.hasUsageAccessPermission(context)
                isBgSyncEnabled = com.example.sync.BackgroundSyncPreferences.isBackgroundSyncEnabled(context)
                isSmsPermGranted = com.example.sync.BackgroundSyncPreferences.hasSmsPermission(context)
                isCallLogPermGranted = com.example.sync.BackgroundSyncPreferences.hasCallLogPermission(context)
                isWriteSettingsAllowed = Settings.System.canWrite(context)
                isDndAccessAllowed = (context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)
                    ?.isNotificationPolicyAccessGranted == true
            }
        }
        lifecycleState.addObserver(observer)
        onDispose {
            lifecycleState.removeObserver(observer)
        }
    }

    if (showDeviceAdminHelp) {
        AlertDialog(
            onDismissRequest = { showDeviceAdminHelp = false },
            icon = { Icon(Icons.Filled.AdminPanelSettings, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Device Admin Activation Guide") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Device Admin app ko background me RAM cleaner ya swipe se kill hone se protect karta hai.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "Kaise On Karein:\n" +
                        "1. 'Direct Activate' dabayein aur screen par 'Activate this device admin app' select karein.\n\n" +
                        "2. Agar popup screen par nahi aata, toh 'Open Settings' dabayein aur 'Device admin apps' list me 'Parental Safety Protection' ko ON karein.\n\n" +
                        "3. Android 13/14 Restricted Settings: Agar setting disable dikh rahi ho, toh 'App Info' dabayein -> top right 3-dots par click karein -> 'Allow restricted settings' select karein.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showDeviceAdminHelp = false
                    launchDeviceAdmin()
                }) {
                    Text("Direct Activate")
                }
            },
            dismissButton = {
                Row {
                    OutlinedButton(onClick = {
                        showDeviceAdminHelp = false
                        BackgroundProtectionUtils.openDeviceAdminSettings(context)
                    }) {
                        Text("Open Settings")
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    TextButton(onClick = {
                        showDeviceAdminHelp = false
                        BackgroundProtectionUtils.openAppDetailsSettings(context)
                    }) {
                        Text("App Info")
                    }
                }
            }
        )
    }

    if (showBrandHelp) {
        AlertDialog(
            onDismissRequest = { showBrandHelp = false },
            icon = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("$brandName Background Settings") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "$brandName aur doosre phones me battery saving apps ko background me close kar deta hai. 24/7 continuous safety ke liye ye zaroori hai:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = brandAdvice,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "Universal 24/7 Tips:\n" +
                        "• AutoStart: 'Open Settings' dabayein aur Parental Safety ko ON karein.\n" +
                        "• Battery Saver: App Info -> Battery me 'Unrestricted' ya 'No restrictions' karein.\n" +
                        "• Recent Apps Lock: App switch screen (Recent Apps) par Parental Safety ko niche swipe karke Lock icon dabayein.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showBrandHelp = false
                    BackgroundProtectionUtils.openBrandAutoStartSettings(context)
                }) {
                    Text("Open Settings")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    showBrandHelp = false
                    BackgroundProtectionUtils.openAppDetailsSettings(context)
                }) {
                    Text("App Info")
                }
            }
        )
    }

    if (showRecentAppsLockHelp) {
        AlertDialog(
            onDismissRequest = { showRecentAppsLockHelp = false },
            icon = { Icon(Icons.Filled.LockReset, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Recent Apps Me Lock Kaise Karein 🔒") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Recent apps se hatane par bhi app 100% active rahe aur kabhi disconnect na ho, iske liye apne mobile ($brandName) me ye zaroor karein:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = lockInstructions,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "3 Zaroori Settings (Sabhi Mobiles ke liye):\n" +
                        "1. Accessibility Service: Is app ka Accessibility service ON rakhein. Is se Android OS recent apps swipe par bhi service ko dobara turant start kar deta hai.\n\n" +
                        "2. Battery Optimization: Battery setting me 'Unrestricted' ya 'No restrictions' karein.\n\n" +
                        "3. AutoStart (Xiaomi/Vivo/Oppo/Realme): AutoStart allow karein taaki background me app sleep na ho.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showRecentAppsLockHelp = false }) {
                    Text("Theek Hai / Understood")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    showRecentAppsLockHelp = false
                    BackgroundProtectionUtils.openBrandAutoStartSettings(context)
                }) {
                    Text("OEM Settings")
                }
            }
        )
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isAccessibilityEnabled && isIgnoringBattery) Color(0xFFE8F5E9) else Color(0xFFFFF8E1)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isAccessibilityEnabled && isIgnoringBattery) Icons.Filled.CheckCircle else Icons.Filled.Security,
                    contentDescription = null,
                    tint = if (isAccessibilityEnabled && isIgnoringBattery) Color(0xFF2E7D32) else Color(0xFFF57C00),
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = if (isAccessibilityEnabled && isIgnoringBattery)
                            "24/7 Background Protection Active"
                        else
                            "Keep App Alive in Background (Recommended)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isAccessibilityEnabled && isIgnoringBattery) Color(0xFF1B5E20) else Color(0xFFE65100)
                    )
                    Text(
                        text = "Enable Accessibility & Device Admin so recent apps swipe never kills tracking.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isAccessibilityEnabled && isIgnoringBattery) Color(0xFF2E7D32) else Color(0xFF8D6E63)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = Color.Black.copy(alpha = 0.08f))
            Spacer(modifier = Modifier.height(12.dp))

            // Status Bar Notification & Background Service Status
            Surface(
                color = if (isServiceRunning && isNotificationsAllowed) Color(0xFFE8F5E9) else Color(0xFFFFF3E0),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isServiceRunning && isNotificationsAllowed) Icons.Filled.CheckCircle else Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = if (isServiceRunning && isNotificationsAllowed) Color(0xFF2E7D32) else Color(0xFFE65100),
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isServiceRunning) "Status Bar Notification: Active 🟢" else "Background Service: Inactive 🔴",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isServiceRunning && isNotificationsAllowed) Color(0xFF1B5E20) else Color(0xFFBF360C)
                            )
                            Text(
                                text = if (!isNotificationsAllowed)
                                    "⚠️ Notification setting is OFF! Tap 'Fix Notification' to show icon at top."
                                else if (isServiceRunning)
                                    "Notification visible in top tray ('${com.example.util.AppIconManager.getSelectedPreset(context).defaultNotificationTitle}')"
                                else
                                    "Tap 'Start Service' to show notification and start 24/7 protection",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isServiceRunning && isNotificationsAllowed) Color(0xFF2E7D32) else Color(0xFFD84315)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                LocationTrackingService.startService(context)
                                isServiceRunning = true
                                Toast.makeText(context, "Background Service Started! Check top status bar 🟢", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (isServiceRunning) "Restart Service" else "Start Service")
                        }

                        if (!isNotificationsAllowed) {
                            OutlinedButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                    try {
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        BackgroundProtectionUtils.openAppDetailsSettings(context)
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Fix Notification")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = Color.Black.copy(alpha = 0.08f))
            // 0. Storage & Files Access Option (Manage All Files Access)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Folder,
                    contentDescription = null,
                    tint = if (isStorageAllowed) Color(0xFF2E7D32) else Color(0xFFE65100),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Storage & Files Access",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isStorageAllowed) {
                            "Active • Shared storage accessible via WebRTC P2P"
                        } else if (BackgroundProtectionUtils.requiresAllFilesAccessSettings()) {
                            "Not granted • Tap Allow to open Android All Files Access Settings"
                        } else {
                            "Not granted • Tap Allow to grant Read Storage permission"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isStorageAllowed) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isStorageAllowed) {
                    Button(
                        onClick = { onRequestStorageAccess() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("child_bg_card_storage_allow_button")
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Enabled ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 0.6 App Usage & Screen Time Access (Required for exact daily Screen Time & per-app usage)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.PhoneAndroid,
                    contentDescription = null,
                    tint = if (isUsageAccessAllowed) Color(0xFF2E7D32) else Color(0xFFE65100),
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "App Usage & Screen Time Access",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isUsageAccessAllowed) {
                            "Active • Today's phone & app usage available via P2P"
                        } else {
                            "Not granted • Tap Allow to enable Usage Access in Settings"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isUsageAccessAllowed) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isUsageAccessAllowed) {
                    Button(
                        onClick = { com.example.util.AppUsageHelper.openUsageAccessSettings(context) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("child_bg_card_usage_access_allow_button")
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Enabled ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = Color.Black.copy(alpha = 0.08f))
            Spacer(modifier = Modifier.height(10.dp))

            // 0.7 Background SMS & Call Log Sync (Direct WebRTC P2P — Zero Firestore Storage)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Sync,
                            contentDescription = "Background SMS and Call Log Sync",
                            tint = if (isBgSyncEnabled) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Background SMS & Call Log Sync (P2P)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (isBgSyncEnabled) {
                                    "ON • Queued locally & sent directly to paired Parent over P2P"
                                } else {
                                    "OFF • Paused (no SMS or Call Log records are collected)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isBgSyncEnabled) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isBgSyncEnabled,
                            onCheckedChange = { enabled ->
                                isBgSyncEnabled = enabled
                                com.example.sync.BackgroundSyncPreferences.setBackgroundSyncEnabled(context, enabled)
                                if (enabled) {
                                    com.example.sync.ChildSyncQueueWorker.schedulePeriodic(context)
                                    com.example.sync.ChildSyncQueueWorker.enqueueImmediateScan(context)
                                    LocationTrackingService.refreshBackgroundSync(context)
                                    Toast.makeText(
                                        context,
                                        "Background P2P SMS & Call Log Sync enabled",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    com.example.sync.ChildSyncQueueWorker.cancelAll(context)
                                    LocationTrackingService.refreshBackgroundSync(context)
                                    Toast.makeText(
                                        context,
                                        "Background P2P SMS & Call Log Sync paused",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            modifier = Modifier.testTag("child_bg_sync_toggle")
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Disclosure: When enabled with your permission, accessible SMS and Call Log records are encrypted locally and sent directly to your paired Parent over WebRTC P2P. Nothing is stored in Firestore or cloud storage. Android battery/Doze restrictions or offline periods may delay sync until connectivity resumes.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // SMS Permission Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Chat,
                            contentDescription = "SMS Permission",
                            tint = if (isSmsPermGranted) Color(0xFF2E7D32) else Color(0xFFE65100),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SMS Access (Read & Receive)",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (isSmsPermGranted) "Permission granted" else "Not granted • Required to sync SMS records",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSmsPermGranted) Color(0xFF2E7D32) else Color.Gray
                            )
                        }
                        if (!isSmsPermGranted) {
                            OutlinedButton(
                                onClick = {
                                    try {
                                        smsPermissionLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.READ_SMS,
                                                Manifest.permission.RECEIVE_SMS
                                            )
                                        )
                                    } catch (_: Exception) {
                                        BackgroundProtectionUtils.openAppDetailsSettings(context)
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("child_bg_card_sms_allow_button")
                            ) {
                                Text("Allow", style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            Text("Granted ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // Call Log Permission Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Call,
                            contentDescription = "Call Log Permission",
                            tint = if (isCallLogPermGranted) Color(0xFF2E7D32) else Color(0xFFE65100),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Call Log Access",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (isCallLogPermGranted) "Permission granted" else "Not granted • Required to sync call history",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isCallLogPermGranted) Color(0xFF2E7D32) else Color.Gray
                            )
                        }
                        if (!isCallLogPermGranted) {
                            OutlinedButton(
                                onClick = {
                                    try {
                                        callLogPermissionLauncher.launch(Manifest.permission.READ_CALL_LOG)
                                    } catch (_: Exception) {
                                        BackgroundProtectionUtils.openAppDetailsSettings(context)
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("child_bg_card_call_log_allow_button")
                            ) {
                                Text("Allow", style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            Text("Granted ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Pending Local Queue Footer
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Pending P2P queue: $pendingSmsCount SMS • $pendingCallCount Calls",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                        if (isBgSyncEnabled && (isSmsPermGranted || isCallLogPermGranted)) {
                            TextButton(
                                onClick = {
                                    com.example.sync.ChildSyncQueueWorker.enqueueImmediateScan(context)
                                    LocationTrackingService.refreshBackgroundSync(context)
                                    Toast.makeText(context, "Scanning new SMS & Call Logs into local queue...", Toast.LENGTH_SHORT).show()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.testTag("child_bg_sync_scan_now_button")
                            ) {
                                Text("Scan Now", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 1. Accessibility Service Option (Downloaded Apps -> Parental Safety)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.AccessibilityNew,
                    contentDescription = null,
                    tint = if (isAccessibilityEnabled) Color(0xFF2E7D32) else Color(0xFFE65100),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Accessibility Service",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isAccessibilityEnabled) "Active • OS will never stop this service" else "Tap Enable -> Downloaded apps -> Turn ON",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isAccessibilityEnabled) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isAccessibilityEnabled) {
                    Button(
                        onClick = { BackgroundProtectionUtils.openAccessibilitySettings(context) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Enable", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Enabled ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. Device Administrator Option (Prevents force stop / task killer)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.AdminPanelSettings,
                    contentDescription = null,
                    tint = if (isDeviceAdminActive) Color(0xFF2E7D32) else Color(0xFF1976D2),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Device Administrator",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(
                            onClick = { showDeviceAdminHelp = true },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Filled.HelpOutline,
                                contentDescription = "Help",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Text(
                        text = if (isDeviceAdminActive) "Active • Protected against force kill" else "Activate to protect app from closing",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isDeviceAdminActive) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isDeviceAdminActive) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(
                            onClick = { launchDeviceAdmin() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("Activate", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { BackgroundProtectionUtils.openDeviceAdminSettings(context) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Settings", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else {
                    Text("Active ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 3. Battery Optimization (Unrestricted background power)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (isIgnoringBattery) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryAlert,
                    contentDescription = null,
                    tint = if (isIgnoringBattery) Color(0xFF2E7D32) else Color(0xFFE65100),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Battery Optimization",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isIgnoringBattery) "Unrestricted • Runs 24/7 smoothly" else "Allow background activity without sleep",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isIgnoringBattery) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isIgnoringBattery) {
                    OutlinedButton(
                        onClick = { BackgroundProtectionUtils.requestIgnoreBatteryOptimizations(context) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Allowed ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 4. Display Over Other Apps (Instant 24/7 video wake)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Layers,
                    contentDescription = null,
                    tint = if (isOverlayAllowed) Color(0xFF2E7D32) else Color(0xFF673AB7),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Display Over Other Apps",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isOverlayAllowed) "Allowed • Instant 24/7 camera stream" else "Allow to stream even while using other apps",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isOverlayAllowed) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isOverlayAllowed) {
                    OutlinedButton(
                        onClick = { BackgroundProtectionUtils.requestOverlayPermission(context) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Allowed ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 4.5 Modify System Settings (Remote Brightness, Auto-Rotate & Screen Timeout)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.PhoneAndroid,
                    contentDescription = "Modify System Settings",
                    tint = if (isWriteSettingsAllowed) Color(0xFF2E7D32) else Color(0xFF1976D2),
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Modify System Settings",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isWriteSettingsAllowed) "Allowed • Remote Brightness, Rotate & Timeout ready" else "Required for remote display & brightness control",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isWriteSettingsAllowed) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isWriteSettingsAllowed) {
                    OutlinedButton(
                        onClick = {
                            try {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                BackgroundProtectionUtils.openAppDetailsSettings(context)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("child_bg_card_write_settings_allow_button")
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Allowed ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 4.6 Do Not Disturb Access (Remote DND & Silent Mode)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.NotificationsActive,
                    contentDescription = "Do Not Disturb Access",
                    tint = if (isDndAccessAllowed) Color(0xFF2E7D32) else Color(0xFF1976D2),
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Do Not Disturb Access",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (isDndAccessAllowed) "Allowed • Remote DND & Silent mode ready" else "Required for remote DND and Silent profile",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isDndAccessAllowed) Color(0xFF2E7D32) else Color.Gray
                    )
                }
                if (!isDndAccessAllowed) {
                    OutlinedButton(
                        onClick = {
                            try {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                            } catch (_: Exception) {
                                BackgroundProtectionUtils.openAppDetailsSettings(context)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("child_bg_card_dnd_allow_button")
                    ) {
                        Text("Allow", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Text("Allowed ✓", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                val canFullScreen = nm?.canUseFullScreenIntent() == true
                if (!canFullScreen) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = Color(0xFFE65100),
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Full-Screen Alerts (Android 14+)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Required to pop up Screen Mirroring prompt over other apps",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                try {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } catch (_: Exception) {}
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Allow", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 5. Brand AutoStart (Xiaomi, Samsung, Vivo, Oppo, Realme, etc.)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.PhoneAndroid,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "AutoStart & OEM Settings",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(
                            onClick = { showBrandHelp = true },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Filled.HelpOutline,
                                contentDescription = "Help",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Text(
                        text = "Detected: $brandName • Tap to configure background run",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(
                        onClick = { BackgroundProtectionUtils.openBrandAutoStartSettings(context) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("Open", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = { showBrandHelp = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text("Guide", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 6. Lock in Recent Apps (Anti-Disconnect)
            Surface(
                color = Color(0xFFE3F2FD),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = null,
                        tint = Color(0xFF1565C0),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Lock in Recent Apps (Anti-Disconnect) 🔒",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0D47A1)
                        )
                        Text(
                            text = "Swipe karne par bhi disconnect na ho, iske liye Recent Apps me Lock karein.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF1976D2)
                        )
                    }
                    Button(
                        onClick = { showRecentAppsLockHelp = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("Kaise Karein", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 7. App Icon & Name Preset Switcher
            var showCardIconPicker by remember { mutableStateOf(false) }
            val observedPreset by com.example.util.AppIconManager.selectedPresetFlow.collectAsState()
            val currentIconPreset = observedPreset ?: remember { com.example.util.AppIconManager.getSelectedPreset(context) }
            if (showCardIconPicker) {
                com.example.ui.common.AppIconPickerDialog(
                    onDismiss = { showCardIconPicker = false }
                )
            }
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("child_icon_switcher_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    com.example.ui.common.AppIconPreviewBadge(preset = currentIconPreset, size = 48.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "App Icon & Name Change",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Active: ${currentIconPreset.displayName} (${currentIconPreset.subtitle})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { showCardIconPicker = true },
                        modifier = Modifier.testTag("child_change_icon_button")
                    ) {
                        Text("Change")
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 8. Hide App Icon (Stealth Mode) - Always accessible without permission restriction
            var isIconHidden by remember { mutableStateOf(BackgroundProtectionUtils.isAppIconHidden(context)) }
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isIconHidden) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isIconHidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                            contentDescription = null,
                            tint = if (isIconHidden) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Stealth Mode (App Hide / Unhide)",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (isIconHidden) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = if (isIconHidden) "Current status: App Icon is HIDDEN 🔒" else "Current status: App Icon is VISIBLE 📱",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isIconHidden) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Aap is app ke icon ko launcher screen se gayab (hide) kar sakte hain. App background me 24/7 bina ruke chalta rahega. Wapas open karne ke liye upar persistent notification par tap karein ya yahan se Unhide karein.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isIconHidden) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                BackgroundProtectionUtils.hideAppIcon(context)
                                isIconHidden = true
                                Toast.makeText(context, "App icon screen se gayab ho gaya! Background me chalta rahega.", Toast.LENGTH_LONG).show()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Hide App Icon")
                        }

                        OutlinedButton(
                            onClick = {
                                BackgroundProtectionUtils.unhideAppIcon(context)
                                isIconHidden = false
                                Toast.makeText(context, "App icon wapas screen par aa gaya!", Toast.LENGTH_LONG).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Unhide Icon")
                        }
                    }
                }
            }
        }
    }
}

private fun isDowntimeCurrentlyActive(prefs: android.content.SharedPreferences): Boolean {
    if (!prefs.getBoolean("cached_downtime_enabled", false)) return false
    val startH = prefs.getInt("cached_downtime_start_h", 22)
    val startM = prefs.getInt("cached_downtime_start_m", 0)
    val endH = prefs.getInt("cached_downtime_end_h", 7)
    val endM = prefs.getInt("cached_downtime_end_m", 0)

    val cal = java.util.Calendar.getInstance()
    val nowMinutes = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
    val startMinutes = startH * 60 + startM
    val endMinutes = endH * 60 + endM

    return if (startMinutes <= endMinutes) {
        nowMinutes in startMinutes until endMinutes
    } else {
        nowMinutes >= startMinutes || nowMinutes < endMinutes
    }
}
