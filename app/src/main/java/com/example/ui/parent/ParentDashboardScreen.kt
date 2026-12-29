package com.example.ui.parent

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.example.data.model.Child
import com.example.data.repository.ParentalSafetyRepository
import com.example.di.AppContainer
import com.example.p2p.P2pConnectionState
import com.example.p2p.ParentP2pFileClient
import com.example.sync.local.ParentDeviceStatusEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParentDashboardScreen(
    appContainer: AppContainer,
    navController: NavController,
    onSwitchMode: () -> Unit = {}
) {
    val viewModel: ParentViewModel = viewModel(factory = ParentViewModelFactory(appContainer))
    val isAuth by viewModel.isUserAuthenticated.collectAsState()
    val authError by viewModel.authError.collectAsState()
    val children by viewModel.children.collectAsState()
    val pairingCode by viewModel.pairingCode.collectAsState()
    val isGeneratingCode by viewModel.isGeneratingCode.collectAsState()
    val isPairingCodeSynced by viewModel.isPairingCodeSynced.collectAsState()
    val pairingCodeCloudStatus by viewModel.pairingCodeCloudStatus.collectAsState()
    val generationError by viewModel.generationError.collectAsState()
    val context = LocalContext.current
    val selectedChildForLive by viewModel.selectedChildForLive.collectAsState()
    val activeLiveSession by viewModel.activeLiveSession.collectAsState()
    val userMessage by viewModel.userMessage.collectAsState()
    val isRemovingChild by viewModel.isRemovingChild.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }

    var selectedChildIdForLiveMap by remember { mutableStateOf<String?>(null) }
    val selectedChildForLiveMap = children.find { it.id == selectedChildIdForLiveMap }

    var childToRemove by remember { mutableStateOf<Child?>(null) }
    var childToRename by remember { mutableStateOf<Child?>(null) }
    var childForSafeZone by remember { mutableStateOf<Child?>(null) }
    var childForNotificationSettings by remember { mutableStateOf<Child?>(null) }
    var activeActivityDialog by remember { mutableStateOf<Pair<Child, ParentActivitySection>?>(null) }
    var childForAppBlocker by remember { mutableStateOf<Child?>(null) }
    var childForAppLock by remember { mutableStateOf<Child?>(null) }
    var childForRemoteFiles by remember { mutableStateOf<Child?>(null) }
    var childForRemoteControl by remember { mutableStateOf<Child?>(null) }
    var childForDowntime by remember { mutableStateOf<Child?>(null) }
    var childForSocialDetection by remember { mutableStateOf<Child?>(null) }
    var childForWebsiteRestrictions by remember { mutableStateOf<Child?>(null) }
    var childForDrivingDetection by remember { mutableStateOf<Child?>(null) }
    var childForPermissions by remember { mutableStateOf<Child?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }
    var showIconPickerDialog by remember { mutableStateOf(false) }

    // Live clock ticker to update relative last-seen timestamps every 15 seconds
    var currentTime by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(15_000L)
            currentTime = System.currentTimeMillis()
        }
    }

    // Shared reusable WebRTC P2P presence & battery hub (zero Firestore battery/online/heartbeat)
    val lifecycleOwner = LocalLifecycleOwner.current
    val parentId = remember(appContainer) { appContainer.getOrCreateParentId() }
    val sessionPrefs = remember(context) {
        context.getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
    }
    var selectedDashboardChildId by remember {
        mutableStateOf(sessionPrefs.getString("selected_dashboard_child_id", null))
    }
    val selectedChild: Child? = remember(children, selectedDashboardChildId) {
        children.find { it.id == selectedDashboardChildId } ?: children.firstOrNull()
    }
    LaunchedEffect(selectedChild?.id) {
        val resolvedId = selectedChild?.id
        if (resolvedId != null && resolvedId != selectedDashboardChildId) {
            selectedDashboardChildId = resolvedId
            sessionPrefs.edit().putString("selected_dashboard_child_id", resolvedId).apply()
        }
    }

    var isDashboardForeground by remember { mutableStateOf(true) }
    val hubVersion by appContainer.p2pSessionHub.hubVersion.collectAsState()

    val savedDeviceStatuses by remember(appContainer) {
        appContainer.localSyncRepository.observeAllParentDeviceStatuses()
    }.collectAsStateWithLifecycle(initialValue = emptyMap())

    DisposableEffect(lifecycleOwner, appContainer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isDashboardForeground = true
                    appContainer.p2pSessionHub.cancelScheduledPause()
                }
                Lifecycle.Event.ON_STOP -> {
                    isDashboardForeground = false
                    appContainer.p2pSessionHub.scheduleIdlePause()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            appContainer.p2pSessionHub.scheduleIdlePause()
        }
    }

    // Connect P2P strictly to the ONE currently selected child so multiple paired phones never connect all at once
    val activeChildIdsKey = remember(selectedChild?.id) {
        listOfNotNull(selectedChild?.id)
    }
    LaunchedEffect(activeChildIdsKey, parentId, isDashboardForeground, children.isEmpty()) {
        if (children.isEmpty()) {
            appContainer.p2pSessionHub.disconnectAll()
        } else if (isDashboardForeground && activeChildIdsKey.isNotEmpty()) {
            appContainer.p2pSessionHub.syncDashboardChildren(activeChildIdsKey, parentId)
        }
    }

    // Track P2P state for the currently selected child so the top selector and header stay in sync
    val selectedClient = remember(selectedChild?.id, hubVersion) {
        selectedChild?.id?.let { appContainer.p2pSessionHub.getExistingClient(it) }
    }
    val selectedClientOnline by (selectedClient?.isChildOnline ?: remember { MutableStateFlow(false) })
        .collectAsStateWithLifecycle()
    val selectedClientState by (selectedClient?.connectionState ?: remember { MutableStateFlow(P2pConnectionState.CHILD_OFFLINE) })
        .collectAsStateWithLifecycle()
    val onlineChildIds = remember(selectedChild?.id, selectedClientOnline) {
        if (selectedChild != null && selectedClientOnline) setOf(selectedChild.id) else emptySet()
    }

    LaunchedEffect(userMessage) {
        userMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearUserMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Parent Dashboard") },
                actions = {
                    IconButton(
                        onClick = { showIconPickerDialog = true },
                        modifier = Modifier.testTag("parent_icon_switcher_button")
                    ) {
                        Icon(Icons.Filled.Palette, contentDescription = "Change App Icon and Name")
                    }
                    IconButton(
                        onClick = { viewModel.generatePairingCode() },
                        modifier = Modifier.testTag("top_add_child_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Add Child Device")
                    }
                    if (children.isNotEmpty()) {
                        IconButton(
                            onClick = { showResetDialog = true }
                        ) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Reset All Devices")
                        }
                    }
                    FilledTonalButton(
                        onClick = onSwitchMode,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Child Mode", style = MaterialTheme.typography.labelMedium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { viewModel.generatePairingCode() },
                modifier = Modifier.testTag("fab_add_child_button")
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add Child")
            }
        }
    ) { paddingValues ->
        Column(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
            if (authError != null && children.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Firebase Cloud Sync Note",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Pairing is active on this device. To pair across two different mobile phones via internet, enable 'Anonymous' in Firebase Console > Authentication.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }

            if (showIconPickerDialog) {
                com.example.ui.common.AppIconPickerDialog(
                    onDismiss = { showIconPickerDialog = false }
                )
            }

            if (showResetDialog) {
                AlertDialog(
                    onDismissRequest = { showResetDialog = false },
                    icon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    title = { Text("Reset All Paired Devices?") },
                    text = { Text("This will clear all connected child devices from your parent dashboard and reset pairing data.") },
                    confirmButton = {
                        Button(
                            onClick = {
                                showResetDialog = false
                                viewModel.removeAllChildren()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Reset All", color = MaterialTheme.colorScheme.onError)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            if (pairingCode != null) {
                PairingCodeDialog(
                    code = pairingCode!!,
                    parentId = viewModel.getEffectiveUserId(),
                    isSyncing = isGeneratingCode,
                    cloudSyncActive = isPairingCodeSynced,
                    cloudStatusMessage = pairingCodeCloudStatus,
                    onRetrySync = { viewModel.retryPairingCodeSync() },
                    onDismiss = { viewModel.clearPairingCode() }
                )
            }

            if (generationError != null) {
                AlertDialog(
                    onDismissRequest = { viewModel.clearGenerationError() },
                    title = { Text("Pairing Error") },
                    text = { Text(generationError ?: "") },
                    confirmButton = {
                        Button(onClick = { viewModel.clearGenerationError() }) {
                            Text("OK")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            viewModel.clearGenerationError()
                            viewModel.generatePairingCode()
                        }) {
                            Text("Retry")
                        }
                    }
                )
            }

            // Remove Device Confirmation Dialog
            if (childToRemove != null) {
                val targetChild = childToRemove!!
                AlertDialog(
                    onDismissRequest = { if (!isRemovingChild) childToRemove = null },
                    icon = {
                        Icon(
                            Icons.Filled.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(32.dp)
                        )
                    },
                    title = { Text("Remove Child Device?") },
                    text = {
                        Text(
                            "Are you sure you want to remove \"${targetChild.name.ifEmpty { "Child Device" }}\"?\n\nThis device will be unlinked from parental monitoring, and live location tracking and camera streaming will be disconnected."
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                viewModel.removeChild(targetChild.id)
                                childToRemove = null
                            },
                            enabled = !isRemovingChild,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            if (isRemovingChild) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = MaterialTheme.colorScheme.onError,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text("Remove Device", color = MaterialTheme.colorScheme.onError)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { childToRemove = null },
                            enabled = !isRemovingChild
                        ) {
                            Text("Cancel")
                        }
                    }
                )
            }

            // Rename Device Dialog
            if (childToRename != null) {
                val targetChild = childToRename!!
                var newNameText by remember(targetChild.id) { mutableStateOf(targetChild.name.ifEmpty { "Child Device" }) }
                AlertDialog(
                    onDismissRequest = { childToRename = null },
                    icon = {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                    },
                    title = { Text("Rename Device") },
                    text = {
                        Column {
                            Text("Enter a custom name for this device (e.g. \"Aarav's Phone\"):")
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = newNameText,
                                onValueChange = { newNameText = it },
                                label = { Text("Device Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val trimmed = newNameText.trim()
                                if (trimmed.isNotEmpty()) {
                                    viewModel.renameChild(targetChild.id, trimmed)
                                    childToRename = null
                                }
                            },
                            enabled = newNameText.trim().isNotEmpty()
                        ) {
                            Text("Save")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { childToRename = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            if (children.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "No children paired yet",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Tap the '+' button or click below to generate a 6-digit code for your child's phone.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = {
                                if (!isGeneratingCode) {
                                    viewModel.generatePairingCode()
                                }
                            },
                            enabled = !isGeneratingCode
                        ) {
                            if (isGeneratingCode) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Generating...")
                            } else {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Generate Pairing Code")
                            }
                        }

                        Spacer(modifier = Modifier.height(24.dp))

                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.Security,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "24/7 Child Protection Guide",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "To ensure 24/7 live video & location tracking, configure these 4 settings on child's device in Child Mode:",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("✓ Accessibility Service (Prevents OS task kill)", style = MaterialTheme.typography.bodySmall)
                                Text("✓ Device Administrator (Protects from force-stop)", style = MaterialTheme.typography.bodySmall)
                                Text("✓ Battery Optimization (Unrestricted 24/7 power)", style = MaterialTheme.typography.bodySmall)
                                Text("✓ Display Over Other Apps (Instant video wake)", style = MaterialTheme.typography.bodySmall)
                                Spacer(modifier = Modifier.height(12.dp))
                                OutlinedButton(
                                    onClick = onSwitchMode,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Switch to Child Mode to Configure")
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (children.size >= 2) {
                        item(key = "device_selector_bar") {
                            DeviceSelectorBar(
                                children = children,
                                selectedChildId = selectedChild?.id,
                                selectedChildOnline = selectedClientOnline,
                                selectedChildState = selectedClientState,
                                savedDeviceStatuses = savedDeviceStatuses,
                                onSelectChild = { picked ->
                                    if (picked.id != selectedDashboardChildId) {
                                        selectedDashboardChildId = picked.id
                                        sessionPrefs.edit()
                                            .putString("selected_dashboard_child_id", picked.id)
                                            .apply()
                                    }
                                },
                                onAddDeviceClick = {
                                    if (!isGeneratingCode) {
                                        viewModel.generatePairingCode()
                                    }
                                }
                            )
                        }
                    }

                    item(key = "overview_card") {
                        DashboardOverviewCard(
                            childrenCount = children.size,
                            onlineCount = onlineChildIds.size,
                            selectedChildName = selectedChild?.name?.ifBlank { "Child Device" },
                            onAddDeviceClick = {
                                if (!isGeneratingCode) {
                                    viewModel.generatePairingCode()
                                }
                            }
                        )
                    }

                    selectedChild?.let { currentChild ->
                        item(key = "selected_child_container") {
                            AnimatedContent(
                                targetState = currentChild,
                                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                                label = "selected_child_switch"
                            ) { child ->
                                val sharedClient = remember(child.id, hubVersion) {
                                    appContainer.p2pSessionHub.getExistingClient(child.id)
                                }
                                ChildCard(
                                    child = child,
                                    currentTime = currentTime,
                                    repository = appContainer.repository,
                                    savedDeviceStatus = savedDeviceStatuses[child.id],
                                    p2pClient = sharedClient,
                                    onP2pReconnectClick = {
                                        appContainer.p2pSessionHub.reconnectChild(child.id, parentId)
                                    },
                                    onClick = {
                                        selectedChildIdForLiveMap = child.id
                                    },
                                    onLiveMapClick = {
                                        selectedChildIdForLiveMap = child.id
                                    },
                                    onLiveCameraClick = {
                                        viewModel.openLiveCamera(child)
                                    },
                                    onScreenMirrorClick = {
                                        viewModel.openScreenMirroring(child)
                                    },
                                    onOneWayAudioClick = {
                                        viewModel.openOneWayAudio(child)
                                    },
                                    onInstantBlockToggle = {
                                        viewModel.toggleInstantBlock(child)
                                    },
                                    onDowntimeClick = {
                                        childForDowntime = child
                                    },
                                    onSocialDetectionClick = {
                                        childForSocialDetection = child
                                    },
                                    onWebsiteRestrictionsClick = {
                                        childForWebsiteRestrictions = child
                                    },
                                    onDrivingDetectionClick = {
                                        childForDrivingDetection = child
                                    },
                                    onPermissionsClick = {
                                        childForPermissions = child
                                    },
                                    onOpenActivityTab = { tabIndex ->
                                        val section = when (tabIndex) {
                                            0 -> ParentActivitySection.SMS
                                            1 -> ParentActivitySection.CALLS
                                            2 -> ParentActivitySection.APP_USAGE
                                            3 -> ParentActivitySection.NOTIFICATIONS
                                            else -> ParentActivitySection.WEB_HISTORY
                                        }
                                        activeActivityDialog = child to section
                                    },
                                    onRenameClick = {
                                        childToRename = child
                                    },
                                    onRemoveClick = {
                                        childToRemove = child
                                    },
                                    onSyncRequestClick = {
                                        appContainer.p2pSessionHub.reconnectChild(child.id, parentId)
                                        viewModel.requestChildSync(child.id)
                                        Toast.makeText(context, "Reconnecting P2P & requesting device sync...", Toast.LENGTH_SHORT).show()
                                    },
                                    onToggleSiren = {
                                        viewModel.toggleSiren(child)
                                    },
                                    onSafeZoneClick = {
                                        childForSafeZone = child
                                    },
                                    onNotificationSettingsClick = {
                                        childForNotificationSettings = child
                                    },
                                    onSmsAndCallsClick = {
                                        activeActivityDialog = child to ParentActivitySection.SMS
                                    },
                                    onAppBlockerClick = {
                                        childForAppBlocker = child
                                    },
                                    onAppLockClick = {
                                        childForAppLock = child
                                    },
                                    onRemoteFilesClick = {
                                        childForRemoteFiles = child
                                    },
                                    onRemoteControlClick = {
                                        childForRemoteControl = child
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (selectedChildForLiveMap != null) {
                val mapChild = selectedChildForLiveMap!!
                LiveMapDialog(
                    child = mapChild,
                    onClose = { selectedChildIdForLiveMap = null },
                    onOpenLiveCamera = {
                        selectedChildIdForLiveMap = null
                        viewModel.openLiveCamera(mapChild)
                    },
                    onRefreshLocation = {
                        viewModel.requestChildSync(mapChild.id)
                    }
                )
            }

            if (selectedChildForLive != null) {
                LiveCameraDialog(
                    child = selectedChildForLive!!,
                    session = activeLiveSession,
                    onClose = { viewModel.closeLiveCamera() },
                    onSwitchCamera = { viewModel.switchCamera() },
                    onToggleTorch = { viewModel.toggleTorch() },
                    onSendAnswer = { sdp -> viewModel.sendRtcAnswer(selectedChildForLive!!.id, sdp) },
                    onSendIceCandidate = { cand -> viewModel.sendRtcCandidate(selectedChildForLive!!.id, cand) },
                    onSendIceCandidatesBatch = { cands -> viewModel.sendRtcCandidatesBatch(selectedChildForLive!!.id, cands) },
                    onRestartSession = { viewModel.restartLiveSession() }
                )
            }

            if (childForSafeZone != null) {
                SafeZoneDialog(
                    child = childForSafeZone!!,
                    onDismiss = { childForSafeZone = null },
                    onSave = { name, lat, lng, radius ->
                        viewModel.updateSafeZone(childForSafeZone!!.id, name, lat, lng, radius)
                    }
                )
            }

            if (childForNotificationSettings != null) {
                ChildNotificationCustomizationDialog(
                    child = childForNotificationSettings!!,
                    onDismiss = { childForNotificationSettings = null },
                    onSave = { title, message ->
                        val targetId = childForNotificationSettings!!.id
                        viewModel.updateChildNotification(targetId, title, message)
                        Toast.makeText(context, "Notification updated on child device!", Toast.LENGTH_SHORT).show()
                        childForNotificationSettings = null
                    }
                )
            }

            activeActivityDialog?.let { (targetChild, section) ->
                val dismiss = { activeActivityDialog = null }
                when (section) {
                    ParentActivitySection.SMS -> SmsHistoryDialog(
                        childId = targetChild.id,
                        repository = appContainer.repository,
                        onDismiss = dismiss
                    )
                    ParentActivitySection.CALLS -> CallHistoryDialog(
                        childId = targetChild.id,
                        repository = appContainer.repository,
                        onDismiss = dismiss
                    )
                    ParentActivitySection.APP_USAGE -> AppUsageDialog(
                        childId = targetChild.id,
                        repository = appContainer.repository,
                        onDismiss = dismiss
                    )
                    ParentActivitySection.NOTIFICATIONS -> NotificationsHistoryDialog(
                        childId = targetChild.id,
                        repository = appContainer.repository,
                        onDismiss = dismiss
                    )
                    ParentActivitySection.WEB_HISTORY -> WebHistoryDialog(
                        childId = targetChild.id,
                        repository = appContainer.repository,
                        onDismiss = dismiss
                    )
                }
            }

            if (childForAppBlocker != null) {
                AppBlockerDialog(
                    child = childForAppBlocker!!,
                    repository = appContainer.repository,
                    onDismiss = { childForAppBlocker = null }
                )
            }

            if (childForAppLock != null) {
                AppLockDialog(
                    child = childForAppLock!!,
                    repository = appContainer.repository,
                    onDismiss = { childForAppLock = null }
                )
            }

            if (childForRemoteFiles != null) {
                RemoteFileExplorerDialog(
                    childId = childForRemoteFiles!!.id,
                    repository = appContainer.repository,
                    onDismiss = { childForRemoteFiles = null }
                )
            }

            if (childForRemoteControl != null) {
                val target = children.find { it.id == childForRemoteControl!!.id } ?: childForRemoteControl!!
                RemoteDeviceControlDialog(
                    child = target,
                    onDismiss = { childForRemoteControl = null }
                )
            }

            if (childForDowntime != null) {
                val target = children.find { it.id == childForDowntime!!.id } ?: childForDowntime!!
                DowntimeScheduleDialog(
                    child = target,
                    onDismiss = { childForDowntime = null },
                    onSave = { enabled, sh, sm, eh, em ->
                        viewModel.updateDowntime(target.id, enabled, sh, sm, eh, em)
                        childForDowntime = null
                    }
                )
            }

            if (childForSocialDetection != null) {
                val target = children.find { it.id == childForSocialDetection!!.id } ?: childForSocialDetection!!
                SocialContentDetectionDialog(
                    child = target,
                    repository = appContainer.repository,
                    onDismiss = { childForSocialDetection = null },
                    onSaveKeywords = { kws -> viewModel.updateSocialKeywords(target.id, kws) }
                )
            }

            if (childForWebsiteRestrictions != null) {
                val target = children.find { it.id == childForWebsiteRestrictions!!.id } ?: childForWebsiteRestrictions!!
                WebsiteRestrictionsDialog(
                    child = target,
                    onDismiss = { childForWebsiteRestrictions = null },
                    onSaveWebsites = { sites -> viewModel.updateBlockedWebsites(target.id, sites) },
                    onOpenBrowsingHistory = {
                        childForWebsiteRestrictions = null
                        activeActivityDialog = target to ParentActivitySection.WEB_HISTORY
                    }
                )
            }

            if (childForDrivingDetection != null) {
                val target = children.find { it.id == childForDrivingDetection!!.id } ?: childForDrivingDetection!!
                DrivingDetectionDialog(
                    child = target,
                    onDismiss = { childForDrivingDetection = null },
                    onSave = { enabled, limit ->
                        viewModel.updateDrivingSettings(target.id, enabled, limit)
                        childForDrivingDetection = null
                    }
                )
            }

            if (childForPermissions != null) {
                val target = children.find { it.id == childForPermissions!!.id } ?: childForPermissions!!
                RequiredPermissionsDialog(
                    child = target,
                    onRefresh = {
                        viewModel.requestChildSync(target.id)
                        Toast.makeText(context, "Checking permissions on child device...", Toast.LENGTH_SHORT).show()
                    },
                    onDismiss = { childForPermissions = null }
                )
            }
        }
    }
}

@Composable
private fun DeviceSelectorBar(
    children: List<Child>,
    selectedChildId: String?,
    selectedChildOnline: Boolean,
    selectedChildState: P2pConnectionState,
    savedDeviceStatuses: Map<String, ParentDeviceStatusEntity>,
    onSelectChild: (Child) -> Unit,
    onAddDeviceClick: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Select Device (${children.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Only selected phone connects",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("device_selector_row")
        ) {
            items(children, key = { it.id }) { child ->
                val isSelected = child.id == selectedChildId
                val displayName = child.name.ifBlank { "Child Device" }
                val dotColor = when {
                    isSelected && selectedChildOnline -> Color(0xFF2E7D32)
                    isSelected && (selectedChildState == P2pConnectionState.CONNECTING || selectedChildState == P2pConnectionState.RECONNECTING) -> Color(0xFFEF6C00)
                    isSelected -> Color(0xFF9E9E9E)
                    else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                }
                val battery = savedDeviceStatuses[child.id]?.batteryLevel ?: child.batteryLevel
                val statusHint = when {
                    isSelected && selectedChildOnline -> "Live • $battery%"
                    isSelected && selectedChildState == P2pConnectionState.CONNECTING -> "Connecting..."
                    isSelected && selectedChildState == P2pConnectionState.RECONNECTING -> "Reconnecting..."
                    isSelected -> "Offline • $battery%"
                    else -> "Tap to view • $battery%"
                }

                Surface(
                    onClick = { onSelectChild(child) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    border = if (isSelected) {
                        null
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    },
                    tonalElevation = if (isSelected) 4.dp else 0.dp,
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("device_selector_${child.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(contentAlignment = Alignment.BottomEnd) {
                            Icon(
                                imageVector = Icons.Filled.PhoneAndroid,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(1.5.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                        }
                        Column {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp)
                            )
                            Text(
                                text = statusHint,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                },
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            item(key = "add_device_chip") {
                Surface(
                    onClick = onAddDeviceClick,
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("device_selector_add_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "Add Device", modifier = Modifier.size(18.dp))
                        Text(
                            text = "Add",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DashboardOverviewCard(
    childrenCount: Int,
    onlineCount: Int,
    selectedChildName: String? = null,
    onAddDeviceClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = if (childrenCount >= 2 && !selectedChildName.isNullOrBlank()) {
                                "Viewing: $selectedChildName"
                            } else {
                                "Family Protection Hub"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (childrenCount >= 2) {
                                "Active P2P • 3m quick-switch grace"
                            } else {
                                "WebRTC P2P • 3m quick-switch grace"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onAddDeviceClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add Device", style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.15f))
            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "$childrenCount",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (childrenCount == 1) "Paired Device" else "Paired Devices",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }

                VerticalDivider(
                    modifier = Modifier.height(36.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.15f)
                )

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (onlineCount > 0) "Online" else "Idle",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (onlineCount > 0) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = "Selected Phone",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }

                VerticalDivider(
                    modifier = Modifier.height(36.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.15f)
                )

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "3m",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Stay Warm",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

@Composable
fun ChildCard(
    child: Child,
    currentTime: Long,
    repository: ParentalSafetyRepository,
    savedDeviceStatus: ParentDeviceStatusEntity? = null,
    p2pClient: ParentP2pFileClient? = null,
    onP2pReconnectClick: () -> Unit = {},
    onClick: () -> Unit,
    onLiveMapClick: () -> Unit = {},
    onLiveCameraClick: () -> Unit = {},
    onScreenMirrorClick: () -> Unit = {},
    onOneWayAudioClick: () -> Unit = {},
    onInstantBlockToggle: () -> Unit = {},
    onDowntimeClick: () -> Unit = {},
    onSocialDetectionClick: () -> Unit = {},
    onWebsiteRestrictionsClick: () -> Unit = {},
    onDrivingDetectionClick: () -> Unit = {},
    onPermissionsClick: () -> Unit = {},
    onOpenActivityTab: (Int) -> Unit = {},
    onRenameClick: () -> Unit = {},
    onRemoveClick: () -> Unit = {},
    onSyncRequestClick: () -> Unit = {},
    onToggleSiren: () -> Unit = {},
    onSafeZoneClick: () -> Unit = {},
    onNotificationSettingsClick: () -> Unit = {},
    onSmsAndCallsClick: () -> Unit = {},
    onAppBlockerClick: () -> Unit = {},
    onAppLockClick: () -> Unit = {},
    onRemoteFilesClick: () -> Unit = {},
    onRemoteControlClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val fallbackOnlineFlow = remember { MutableStateFlow(false) }
    val fallbackConnFlow = remember { MutableStateFlow(P2pConnectionState.CHILD_OFFLINE) }
    val fallbackStatusFlow = remember { MutableStateFlow<com.example.p2p.P2pDeviceStatus?>(null) }
    val fallbackHeartbeatFlow = remember { MutableStateFlow(0L) }
    val fallbackNotifListenerFlow = remember { MutableStateFlow<Boolean?>(null) }
    val fallbackSyncingNotifFlow = remember { MutableStateFlow(false) }

    val isOnline by (p2pClient?.isChildOnline ?: fallbackOnlineFlow).collectAsStateWithLifecycle()
    val p2pConnState by (p2pClient?.connectionState ?: fallbackConnFlow).collectAsStateWithLifecycle()
    val liveDeviceStatus by (p2pClient?.liveDeviceStatus ?: fallbackStatusFlow).collectAsStateWithLifecycle()
    val liveHeartbeatAt by (p2pClient?.lastHeartbeatAt ?: fallbackHeartbeatFlow).collectAsStateWithLifecycle()
    val childNotifListenerEnabled by (p2pClient?.childNotifListenerEnabled ?: fallbackNotifListenerFlow).collectAsStateWithLifecycle()
    val isSyncingNotifications by (p2pClient?.isSyncingNotifications ?: fallbackSyncingNotifFlow).collectAsStateWithLifecycle()

    val isConnectingP2p = !isOnline && (
        p2pConnState == P2pConnectionState.CONNECTING ||
            p2pConnState == P2pConnectionState.RECONNECTING ||
            p2pConnState == P2pConnectionState.CONNECTED_DIRECT
        )
    val effectiveLastSeenAt = maxOf(liveHeartbeatAt, savedDeviceStatus?.lastSeenAt ?: 0L)
    val effectiveBatteryLevel = liveDeviceStatus?.batteryLevel?.takeIf { it in 0..100 }
        ?: savedDeviceStatus?.batteryLevel?.takeIf { it in 0..100 }
        ?: -1
    val effectiveIsCharging = liveDeviceStatus?.isCharging ?: savedDeviceStatus?.isCharging ?: false
    val effectiveChargingState = liveDeviceStatus?.chargingState ?: savedDeviceStatus?.chargingState ?: "UNKNOWN"
    val effectivePlugType = liveDeviceStatus?.plugType ?: savedDeviceStatus?.plugType ?: "NONE"

    val appUsageFlow = remember(child.id) { repository.getAppUsage(child.id) }
    val recentNotifsFlow = remember(child.id) { repository.getRecentNotificationLogs(child.id, limit = 3) }
    val notifCountFlow = remember(child.id) { repository.getNotificationLogCount(child.id) }
    val appUsage by appUsageFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val recentNotifs by recentNotifsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val notifTotalCount by notifCountFlow.collectAsStateWithLifecycle(initialValue = 0)

    val totalScreenMinutes = remember(appUsage) { appUsage.sumOf { it.timeInUseMinutes } }
    val missingPermissionsCount = remember(child.permissionStatus) {
        child.permissionStatus.values.count { !it }
    }

    val safeZoneDistance = remember(child.lastLocation, child.safeZoneLatitude, child.safeZoneLongitude) {
        if (child.safeZoneLatitude != 0.0 && child.safeZoneLongitude != 0.0 && child.lastLocation != null && child.lastLocation.latitude != 0.0) {
            val results = FloatArray(1)
            android.location.Location.distanceBetween(
                child.lastLocation.latitude,
                child.lastLocation.longitude,
                child.safeZoneLatitude,
                child.safeZoneLongitude,
                results
            )
            results[0]
        } else null
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header: Avatar, Name, Online Badge, and Delete button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = (child.name.ifEmpty { "C" }).take(1).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = child.name.ifEmpty { "Child Device" },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            IconButton(
                                onClick = onRenameClick,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = "Rename Device",
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        val presenceSubtitle = when {
                            isOnline -> "Online • Live P2P"
                            isConnectingP2p && effectiveLastSeenAt > 0L ->
                                "Connecting P2P • ${formatLastSeen(effectiveLastSeenAt, currentTime)}"
                            isConnectingP2p -> "Connecting P2P..."
                            else -> formatLastSeen(effectiveLastSeenAt, currentTime)
                        }
                        Text(
                            text = presenceSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isOnline) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("child_last_seen_text")
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StatusBadge(isOnline = isOnline, isConnecting = isConnectingP2p)
                    IconButton(
                        onClick = onRemoveClick,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Filled.DeleteOutline,
                            contentDescription = "Remove Device",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Direct P2P Battery & Live Speed Status Strip (strictly local Room + WebRTC P2P, zero Firestore)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        val hasBattery = effectiveBatteryLevel in 0..100
                        val batteryColor = when {
                            !hasBattery -> MaterialTheme.colorScheme.onSurfaceVariant
                            effectiveBatteryLevel <= 20 && !effectiveIsCharging -> MaterialTheme.colorScheme.error
                            effectiveBatteryLevel <= 50 -> Color(0xFFF57C00)
                            else -> Color(0xFF2E7D32)
                        }
                        Icon(
                            if (effectiveIsCharging) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryFull,
                            contentDescription = "Child Battery Status",
                            modifier = Modifier.size(18.dp),
                            tint = batteryColor
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        val chargingLabel = formatChargingStateLabel(
                            isCharging = effectiveIsCharging,
                            chargingState = effectiveChargingState,
                            plugType = effectivePlugType
                        )
                        val batteryText = if (hasBattery) {
                            val cachedSuffix = if (!isOnline) " (Last known)" else ""
                            "$effectiveBatteryLevel% • $chargingLabel$cachedSuffix"
                        } else if (isConnectingP2p) {
                            "Battery: Checking via P2P..."
                        } else {
                            "Battery: -- (Offline)"
                        }
                        Text(
                            text = batteryText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("child_battery_status_text")
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (child.sirenActive) {
                            Text(
                                text = "🚨 SIREN ACTIVE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFD32F2F)
                            )
                        } else if (child.lastSpeedKmh > 1f) {
                            Text(
                                text = "${child.lastSpeedKmh.toInt()} km/h",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (child.drivingAlertEnabled && child.lastSpeedKmh > child.drivingSpeedLimitKmh) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                        if (!isOnline && !isConnectingP2p) {
                            IconButton(
                                onClick = onP2pReconnectClick,
                                modifier = Modifier
                                    .size(32.dp)
                                    .testTag("child_p2p_reconnect_button")
                            ) {
                                Icon(
                                    Icons.Filled.Refresh,
                                    contentDescription = "Reconnect P2P Status",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Today's Screen Time Summary Card (AirDroid-style)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenActivityTab(2) }
                    .testTag("todays_screen_time_card")
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Today's Screen Time",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Icon(
                            Icons.Filled.ChevronRight,
                            contentDescription = "Open Usage Report",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    val screenTimeLabel = if (totalScreenMinutes >= 60) {
                        "${totalScreenMinutes / 60}h ${totalScreenMinutes % 60}m"
                    } else {
                        "${totalScreenMinutes}m"
                    }
                    Text(
                        text = screenTimeLabel,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (appUsage.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            appUsage.take(3).forEach { app ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                        Text(
                                            text = app.appName,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = app.formattedDuration.ifEmpty { "${app.timeInUseMinutes}m" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Tap Wakeup Child Device to sync today's app usage",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 3-Tile Live Monitoring Dock: Remote Camera | Screen Mirroring | One-Way Audio
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    QuickMonitorTile(
                        icon = Icons.Filled.Videocam,
                        label = "Remote\nCamera",
                        accentColor = Color(0xFF1E88E5),
                        testTagName = "remote_camera_tile",
                        onClick = onLiveCameraClick,
                        modifier = Modifier.weight(1f)
                    )
                    QuickMonitorTile(
                        icon = Icons.Filled.ScreenShare,
                        label = "Screen\nMirroring",
                        accentColor = Color(0xFFF57C00),
                        testTagName = "screen_mirroring_tile",
                        onClick = onScreenMirrorClick,
                        modifier = Modifier.weight(1f)
                    )
                    QuickMonitorTile(
                        icon = Icons.Filled.Headphones,
                        label = "One-Way\nAudio",
                        accentColor = Color(0xFF43A047),
                        testTagName = "one_way_audio_tile",
                        onClick = onOneWayAudioClick,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Prominent Remote Device Control P2P Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onRemoteControlClick() }
                    .testTag("remote_device_control_card")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Tune,
                            contentDescription = "Remote Device Control",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Remote Device Control",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Flashlight, Volume, DND, Brightness, Lock, Voice Alert & Nav",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Device Alerts Banner if any child permissions are missing
            if (missingPermissionsCount > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPermissionsClick() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Device Alert • $missingPermissionsCount Permissions Missing",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Tap to inspect disabled permissions on ${child.name.ifEmpty { "child phone" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                            )
                        }
                        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Section: SCREEN TIME & APPS
            DashboardSectionHeader("Screen Time & Apps")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onInstantBlockToggle() }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Lock,
                            contentDescription = null,
                            tint = if (child.isDeviceLocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Instant Block", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (child.isDeviceLocked) "Device currently locked (PIN: ${child.appLockPin.ifBlank { "1234" }})" else "Lock child apps immediately with one tap",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = child.isDeviceLocked,
                            onCheckedChange = { onInstantBlockToggle() },
                            modifier = Modifier.testTag("instant_block_switch")
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Schedule,
                        title = "Downtime",
                        subtitle = if (child.downtimeEnabled) {
                            String.format(Locale.getDefault(), "Active %02d:%02d – %02d:%02d", child.downtimeStartHour, child.downtimeStartMinute, child.downtimeEndHour, child.downtimeEndMinute)
                        } else "Schedule bedtime or study lock",
                        onClick = onDowntimeClick
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Apps,
                        title = "App Usage & Screen Time",
                        subtitle = "Today's phone usage & per-app screen time",
                        onClick = { onOpenActivityTab(2) }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Block,
                        title = "App Management",
                        subtitle = "${child.blockedApps.size} apps blocked",
                        onClick = onAppBlockerClick
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.LockReset,
                        title = "App Lock & PIN Settings",
                        subtitle = "Configure custom unlock PIN",
                        onClick = onAppLockClick
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Section: CONTENT SAFETY
            DashboardSectionHeader("Content Safety")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    val notifSubtitle = when {
                        childNotifListenerEnabled == false -> "Notification Access is OFF on child phone"
                        isSyncingNotifications -> "Syncing notifications via WebRTC P2P..."
                        notifTotalCount > 0 && isOnline -> "Live WebRTC P2P • Auto-updating"
                        notifTotalCount > 0 -> "Saved locally • Auto-syncs on P2P connect"
                        isOnline -> "Live WebRTC P2P • Waiting for new alerts"
                        else -> "Direct WebRTC P2P • Zero Firestore"
                    }
                    DashboardMenuRow(
                        icon = Icons.Filled.Notifications,
                        title = "Notification Monitoring",
                        subtitle = notifSubtitle,
                        badgeCount = notifTotalCount,
                        onClick = { onOpenActivityTab(3) }
                    )
                    if (recentNotifs.isNotEmpty()) {
                        val notifTimeFormat = remember {
                            java.text.SimpleDateFormat("hh:mm a", Locale.getDefault())
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                                .clickable { onOpenActivityTab(3) }
                                .testTag("dashboard_recent_notifications_card")
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (isOnline) "Recent Live Notifications" else "Recent Saved Notifications",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "View all ($notifTotalCount)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                recentNotifs.forEachIndexed { idx, item ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = buildString {
                                                append(formatNotificationAppName(item.packageName))
                                                if (item.title.isNotBlank()) {
                                                    append(" • ")
                                                    append(item.title)
                                                }
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = notifTimeFormat.format(java.util.Date(item.timestamp)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (item.text.isNotBlank()) {
                                        Text(
                                            text = item.text,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    } else if (childNotifListenerEnabled == false) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                                .clickable { onOpenActivityTab(3) }
                                .testTag("dashboard_notif_permission_hint")
                        ) {
                            Text(
                                text = "Enable Notification Access on the child phone to receive live notifications here.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Visibility,
                        title = "Social Content Detection",
                        subtitle = "${child.socialKeywords.size} watch keywords active",
                        onClick = onSocialDetectionClick
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Chat,
                        title = "Messages (SMS)",
                        subtitle = "Read synced incoming & sent SMS via P2P",
                        onClick = { onOpenActivityTab(0) }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Call,
                        title = "Call Logs",
                        subtitle = "View incoming, outgoing & missed calls via P2P",
                        onClick = { onOpenActivityTab(1) }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.FolderOpen,
                        title = "Remote File Explorer",
                        subtitle = "Browse real folders, photos & PDFs",
                        onClick = onRemoteFilesClick
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Section: SAFE BROWSING
            DashboardSectionHeader("Safe Browsing")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    DashboardMenuRow(
                        icon = Icons.Filled.Language,
                        title = "Website Restrictions",
                        subtitle = "${child.blockedWebsites.size} blocked websites",
                        onClick = onWebsiteRestrictionsClick
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.History,
                        title = "Browsing History",
                        subtitle = "View captured browser activity",
                        onClick = { onOpenActivityTab(4) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Section: LOCATION & SAFETY
            DashboardSectionHeader("Location & Safety")
            val hasRealLocation = child.lastLocation != null &&
                child.lastLocation.latitude != 0.0 &&
                child.lastLocation.longitude != 0.0 &&
                !(child.lastLocation.latitude == 28.6139 && child.lastLocation.longitude == 77.2090)

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    if (hasRealLocation && child.lastLocation != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.LocationOn,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "GPS: ${child.lastLocation.latitude.format(4)}, ${child.lastLocation.longitude.format(4)} (±${child.lastLocation.accuracy.toInt()}m)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        if (safeZoneDistance != null) {
                            val isInside = safeZoneDistance <= child.safeZoneRadiusMeters
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (isInside) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = if (isInside) Color(0xFF2E7D32) else Color(0xFFE65100),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isInside) {
                                        "Inside ${child.safeZoneName.ifEmpty { "Safe Zone" }} (${safeZoneDistance.toInt()}m)"
                                    } else {
                                        "${safeZoneDistance.toInt()}m away from ${child.safeZoneName.ifEmpty { "Safe Zone" }}"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isInside) Color(0xFF2E7D32) else Color(0xFFE65100)
                                )
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.LocationOn, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isOnline) "Tap Wakeup Child Device to fetch GPS fix" else "Device offline. Waiting for connection...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onLiveMapClick,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            enabled = hasRealLocation
                        ) {
                            Icon(Icons.Filled.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Live Map", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onSafeZoneClick,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (child.safeZoneLatitude != 0.0) "Safe Zone" else "Set Zone")
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.DirectionsCar,
                        title = "Driving Detection",
                        subtitle = if (child.drivingAlertEnabled) "Alert above ${child.drivingSpeedLimitKmh} km/h • Now ${child.lastSpeedKmh.toInt()} km/h" else "Monitor high-speed travel",
                        onClick = onDrivingDetectionClick
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (child.sirenActive) {
                            Button(
                                onClick = onToggleSiren,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Filled.NotificationsActive, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("STOP SIREN", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            OutlinedButton(
                                onClick = onToggleSiren,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Filled.NotificationsActive, contentDescription = null, tint = Color(0xFFD32F2F), modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Ring Siren", color = Color(0xFFD32F2F), fontWeight = FontWeight.SemiBold)
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                if (hasRealLocation && child.lastLocation != null) {
                                    val uri = Uri.parse("geo:${child.lastLocation.latitude},${child.lastLocation.longitude}?q=${child.lastLocation.latitude},${child.lastLocation.longitude}(${Uri.encode(child.name.ifEmpty { "Child" })}'s Location)")
                                    val intent = Intent(Intent.ACTION_VIEW, uri)
                                    context.startActivity(intent)
                                } else {
                                    Toast.makeText(context, "Location coordinates not yet acquired", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            enabled = hasRealLocation
                        ) {
                            Icon(Icons.Filled.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Directions")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Section: DEVICES & SUPPORT
            DashboardSectionHeader("Devices & Support")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    DashboardMenuRow(
                        icon = Icons.Filled.VerifiedUser,
                        title = "Check Required Permissions",
                        subtitle = if (missingPermissionsCount > 0) "$missingPermissionsCount disabled on child phone" else "Verify permissions on child device",
                        badgeCount = missingPermissionsCount,
                        badgeIsError = true,
                        onClick = onPermissionsClick
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    DashboardMenuRow(
                        icon = Icons.Filled.Notifications,
                        title = "Customize Notification & Disguise",
                        subtitle = "Change child status bar text",
                        onClick = onNotificationSettingsClick
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = onSyncRequestClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wakeup_child_device_button"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
            ) {
                Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("⚡ Wakeup Child Device (Save Quota)", fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }
}

@Composable
private fun DashboardSectionHeader(title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(bottom = 6.dp, start = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(14.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun QuickMonitorTile(
    icon: ImageVector,
    label: String,
    accentColor: Color,
    testTagName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp)
            .testTag(testTagName),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(accentColor.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label.replace("\n", " "),
                tint = accentColor,
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun DashboardMenuRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeCount: Int = 0,
    badgeIsError: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (badgeCount > 0) {
            Surface(
                shape = CircleShape,
                color = if (badgeIsError) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary
            ) {
                Text(
                    text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        Icon(
            Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChildNotificationCustomizationDialog(
    child: Child,
    onDismiss: () -> Unit,
    onSave: (title: String, message: String) -> Unit
) {
    var titleText by remember {
        mutableStateOf(
            child.notificationTitle.ifBlank { "Parental Safety Active" }
                .let { if (it == "NetMirror Active 🟢") "Parental Safety Active" else it }
        )
    }
    var messageText by remember {
        mutableStateOf(child.notificationMessage.ifBlank { "24/7 Safety & Background Protection Active" })
    }

    val presets = remember {
        listOf(
            Triple("Default", "Parental Safety Active", "24/7 Safety & Background Protection Active"),
            Triple("Google Play", "Google Play Services", "Checking for security updates..."),
            Triple("Battery Saver", "Battery Management", "Performance profile: Balanced"),
            Triple("Device Care", "Device Health Care", "Background memory and storage optimized"),
            Triple("Weather Sync", "Weather Service", "Syncing local weather forecast in background"),
            Triple("System Sync", "Android System", "Syncing account and device settings")
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Child Notification Settings")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Remotely customize what notification appears on ${child.name.ifEmpty { "Child" }}'s phone status bar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Live Notification Shade Preview
                Text(
                    text = "LIVE NOTIFICATION PREVIEW",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Filled.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = titleText.ifBlank { "Notification Title" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "now",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = messageText.ifBlank { "Notification description text..." },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Quick Disguise Presets
                Text(
                    text = "QUICK DISGUISE PRESETS",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                // Preset Row 1
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    presets.take(3).forEach { (label, presetTitle, presetMsg) ->
                        val isSelected = titleText == presetTitle && messageText == presetMsg
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                titleText = presetTitle
                                messageText = presetMsg
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                // Preset Row 2
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    presets.drop(3).take(3).forEach { (label, presetTitle, presetMsg) ->
                        val isSelected = titleText == presetTitle && messageText == presetMsg
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                titleText = presetTitle
                                messageText = presetMsg
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // Custom Inputs
                OutlinedTextField(
                    value = titleText,
                    onValueChange = { titleText = it },
                    label = { Text("Notification Title") },
                    placeholder = { Text("e.g. Parental Safety Active") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = messageText,
                    onValueChange = { messageText = it },
                    label = { Text("Notification Description") },
                    placeholder = { Text("e.g. 24/7 Safety & Background Protection Active") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        titleText.trim().ifEmpty { "Parental Safety Active" },
                        messageText.trim().ifEmpty { "24/7 Safety & Background Protection Active" }
                    )
                }
            ) {
                Text("Save & Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafeZoneDialog(
    child: Child,
    onDismiss: () -> Unit,
    onSave: (name: String, lat: Double, lng: Double, radius: Float) -> Unit
) {
    var zoneName by remember { mutableStateOf(child.safeZoneName.ifEmpty { "Home" }) }
    var latText by remember {
        mutableStateOf(
            if (child.safeZoneLatitude != 0.0) child.safeZoneLatitude.toString()
            else (child.lastLocation?.latitude?.toString() ?: "0.0")
        )
    }
    var lngText by remember {
        mutableStateOf(
            if (child.safeZoneLongitude != 0.0) child.safeZoneLongitude.toString()
            else (child.lastLocation?.longitude?.toString() ?: "0.0")
        )
    }
    var radiusMeters by remember {
        mutableStateOf(if (child.safeZoneRadiusMeters > 0f) child.safeZoneRadiusMeters else 200f)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
        },
        title = { Text("Smart Safe Zone (Geofence)", fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Configure a virtual safety perimeter for ${child.name.ifEmpty { "Child Device" }}. You will receive instant notifications if the device leaves this boundary.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = zoneName,
                    onValueChange = { zoneName = it },
                    label = { Text("Zone Label") },
                    placeholder = { Text("e.g. Home, School, Tuition") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                if (child.lastLocation != null && child.lastLocation.latitude != 0.0) {
                    FilledTonalButton(
                        onClick = {
                            latText = child.lastLocation.latitude.toString()
                            lngText = child.lastLocation.longitude.toString()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.LocationOn, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Use Child's Current Location", style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = latText,
                        onValueChange = { latText = it },
                        label = { Text("Latitude") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = lngText,
                        onValueChange = { lngText = it },
                        label = { Text("Longitude") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Perimeter Radius: ${radiusMeters.toInt()} meters",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(100f, 200f, 500f, 1000f).forEach { r ->
                        FilterChip(
                            selected = radiusMeters == r,
                            onClick = { radiusMeters = r },
                            label = { Text(if (r >= 1000f) "1 km" else "${r.toInt()}m") }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val lat = latText.toDoubleOrNull() ?: 0.0
                    val lng = lngText.toDoubleOrNull() ?: 0.0
                    val name = zoneName.trim().ifEmpty { "Safe Zone" }
                    onSave(name, lat, lng, radiusMeters)
                    onDismiss()
                }
            ) {
                Text("Save Safe Zone")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun Double.format(digits: Int) = "%.${digits}f".format(this)

fun formatLastSeen(lastSeenAt: Long, currentTime: Long): String {
    if (lastSeenAt <= 0L) return "Not connected yet"
    val diff = (currentTime - lastSeenAt).coerceAtLeast(0L)
    return when {
        diff < 60_000L -> "Last seen just now"
        diff < 3_600_000L -> "Last seen ${diff / 60_000L}m ago"
        diff < 86_400_000L -> "Last seen ${diff / 3_600_000L}h ago"
        else -> "Last seen ${SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(lastSeenAt))}"
    }
}

fun formatChargingStateLabel(
    isCharging: Boolean,
    chargingState: String,
    plugType: String
): String {
    val plugSuffix = when (plugType.uppercase(Locale.US)) {
        "AC" -> " (AC)"
        "USB" -> " (USB)"
        "WIRELESS" -> " (Wireless)"
        else -> ""
    }
    return when (chargingState.uppercase(Locale.US)) {
        "CHARGING" -> "Charging$plugSuffix"
        "FULL" -> if (isCharging || plugSuffix.isNotEmpty()) "Full$plugSuffix" else "Full"
        "NOT_CHARGING" -> "Not Charging"
        "DISCHARGING" -> "Not Charging"
        else -> if (isCharging) "Charging$plugSuffix" else "Not Charging"
    }
}

@Composable
fun StatusBadge(isOnline: Boolean, isConnecting: Boolean = false) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    val badgeBg = when {
        isOnline -> Color(0xFF1B5E20).copy(alpha = 0.15f)
        isConnecting -> Color(0xFFE65100).copy(alpha = 0.14f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val dotColor = when {
        isOnline -> Color(0xFF2E7D32).copy(alpha = alpha)
        isConnecting -> Color(0xFFE65100).copy(alpha = alpha)
        else -> Color.Gray
    }
    val labelText = when {
        isOnline -> "Online"
        isConnecting -> "Connecting"
        else -> "Offline"
    }
    val textColor = when {
        isOnline -> Color(0xFF2E7D32)
        isConnecting -> Color(0xFFE65100)
        else -> Color.Gray
    }

    Surface(
        color = badgeBg,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.testTag("child_online_status_badge")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = labelText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
        }
    }
}

@Composable
fun PairingCodeDialog(
    code: String,
    parentId: String,
    isSyncing: Boolean = false,
    cloudSyncActive: Boolean = false,
    cloudStatusMessage: String? = null,
    onRetrySync: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val needsRulesFix = !isSyncing && !cloudSyncActive && (
        cloudStatusMessage?.contains("PERMISSION_DENIED", ignoreCase = true) == true ||
            cloudStatusMessage?.contains("Rules", ignoreCase = true) == true ||
            cloudStatusMessage?.contains("UNAUTHENTICATED", ignoreCase = true) == true
        )

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Filled.LockReset, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        title = {
            Text("Connect Child Phone", textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    "Method 1: Enter this 6-digit code in Child Mode:",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(12.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("pairing_code_card")
                ) {
                    Text(
                        text = if (code.length == 6) "${code.take(3)} ${code.takeLast(3)}" else code,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 4.sp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        val clip = android.content.ClipData.newPlainText("Pairing Code", code)
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, "Pairing code copied to clipboard", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .height(40.dp)
                        .testTag("copy_pairing_code_button")
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy 6-Digit Code", style = MaterialTheme.typography.labelMedium)
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Live Cloud Sync Status Card
                Surface(
                    color = when {
                        isSyncing -> MaterialTheme.colorScheme.secondaryContainer
                        cloudSyncActive -> Color(0xFFE8F5E9)
                        else -> MaterialTheme.colorScheme.errorContainer
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            when {
                                isSyncing -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = cloudStatusMessage ?: "Syncing code to Firebase Cloud...",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                                cloudSyncActive -> {
                                    Icon(
                                        Icons.Filled.CheckCircle,
                                        contentDescription = "Synced",
                                        tint = Color(0xFF2E7D32),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = cloudStatusMessage ?: "Synced to Cloud — Ready for Child Phone",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF1B5E20)
                                    )
                                }
                                else -> {
                                    Icon(
                                        Icons.Filled.Warning,
                                        contentDescription = "Sync Issue",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = cloudStatusMessage ?: "Cloud sync failed. Check internet or Firebase Rules.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        if (!isSyncing && !cloudSyncActive) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilledTonalButton(
                                    onClick = onRetrySync,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .height(36.dp)
                                        .testTag("retry_pairing_sync_button")
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Retry Sync", style = MaterialTheme.typography.labelSmall)
                                }

                                if (needsRulesFix) {
                                    OutlinedButton(
                                        onClick = {
                                            val rulesSnippet = """
rules_version = '2';
service cloud.firestore {
  match /databases/{database}/documents {
    match /{document=**} {
      allow read, write, delete: if true;
    }
  }
}
                                            """.trimIndent()
                                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                            val clip = android.content.ClipData.newPlainText("Firestore Rules", rulesSnippet)
                                            clipboard?.setPrimaryClip(clip)
                                            Toast.makeText(context, "Firestore Rules copied! Paste in Firebase Console > Firestore > Rules", Toast.LENGTH_LONG).show()
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .height(36.dp)
                                            .testTag("copy_firestore_rules_button")
                                    ) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Copy Rules", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    "Method 2: Direct Parent ID (Always Works)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = parentId,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                val clip = android.content.ClipData.newPlainText("Parent ID", parentId)
                                clipboard?.setPrimaryClip(clip)
                                Toast.makeText(context, "Parent ID copied!", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("copy_parent_id_button")
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy Parent ID", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "If 6-digit code has network delay, simply paste this Parent ID on child's phone under 'Direct Parent ID'.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("pairing_dialog_done_button")
            ) {
                Text("Done")
            }
        }
    )
}
