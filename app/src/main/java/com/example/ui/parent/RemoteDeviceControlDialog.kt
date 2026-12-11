package com.example.ui.parent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ParentalSafetyApplication
import com.example.data.model.Child
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pRemoteControlState
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Full-featured, 100% WebRTC P2P Remote Device Control Panel for Parent.
 * Zero Firestore writes for controls or device state.
 */
@Composable
fun RemoteDeviceControlDialog(
    child: Child,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val appContainer = remember(context) {
        (context.applicationContext as ParentalSafetyApplication).container
    }
    val parentId = remember(appContainer) { appContainer.getOrCreateParentId() }
    val p2pClient = remember(child.id, parentId) {
        appContainer.p2pSessionHub.ensureConnected(child.id, parentId)
    }

    val connState by p2pClient.connectionState.collectAsStateWithLifecycle()
    val connDetail by p2pClient.connectionDetail.collectAsStateWithLifecycle()
    val remoteState by p2pClient.remoteControlState.collectAsStateWithLifecycle()
    val isLoading by p2pClient.isLoadingRemoteControl.collectAsStateWithLifecycle()
    val isExecuting by p2pClient.isExecutingRemoteCommand.collectAsStateWithLifecycle()
    val lastResult by p2pClient.lastRemoteControlResult.collectAsStateWithLifecycle()

    val isConnected = connState == P2pConnectionState.CONNECTED_DIRECT

    LaunchedEffect(connState) {
        if (connState == P2pConnectionState.CONNECTED_DIRECT) {
            p2pClient.requestRemoteControlStatus()
        }
    }

    DisposableEffect(p2pClient) {
        onDispose {
            p2pClient.clearRemoteControlFeedback()
        }
    }

    var voiceMessage by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .widthIn(max = 600.dp)
                .fillMaxHeight(0.92f),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Tune,
                            contentDescription = "Remote Device Control",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Remote Device Control",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${child.name.ifBlank { "Child Device" }} • ${connState.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isConnected) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            if (isConnected) {
                                p2pClient.requestRemoteControlStatus()
                            } else {
                                p2pClient.connect(isManualRetry = true)
                            }
                        },
                        modifier = Modifier.testTag("remote_ctrl_refresh_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh Child Device Controls")
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("remote_ctrl_close_button")
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Close Remote Control")
                    }
                }

                if (isLoading || isExecuting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                // Scrollable Body
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Connection Status Banner if not connected
                    if (!isConnected) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                            ),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = connState.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        text = connDetail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { p2pClient.connect(isManualRetry = true) },
                                    modifier = Modifier.testTag("remote_ctrl_reconnect_button")
                                ) {
                                    Text("Connect")
                                }
                            }
                        }
                    }

                    // Live Command Feedback Banner
                    AnimatedVisibility(visible = lastResult != null) {
                        lastResult?.let { feedback ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (feedback.success) {
                                    Color(0xFF2E7D32).copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (feedback.success) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                                        contentDescription = null,
                                        tint = if (feedback.success) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = feedback.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (feedback.success) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { p2pClient.clearRemoteControlFeedback() },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = "Dismiss status",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val st = remoteState
                    if (st == null && isLoading) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "Reading live hardware status via WebRTC P2P...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        // 1. Live Hardware Status Strip
                        LiveHardwareStatusCard(state = st)

                        // 2. Quick Hardware Controls (Flashlight, Lock Screen, Find Phone Ring, Vibrate)
                        QuickActionsCard(
                            state = st,
                            enabled = isConnected && !isExecuting,
                            onToggleTorch = { nextOn ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_TORCH,
                                    JSONObject().put("on", nextOn)
                                )
                            },
                            onLockScreen = {
                                p2pClient.sendRemoteControlCommand(P2pFileProtocol.CMD_LOCK_SCREEN)
                            },
                            onToggleFindPhone = { startRing ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_RING_FIND_PHONE,
                                    JSONObject().put("active", startRing)
                                )
                            },
                            onVibrateOnce = {
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_VIBRATE_ONCE,
                                    JSONObject().put("durationMs", 900L)
                                )
                            }
                        )

                        // 3. Sound Profile, DND & Volume Sliders
                        SoundAndVolumeCard(
                            state = st,
                            enabled = isConnected && !isExecuting,
                            onSetRingerMode = { mode ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_RINGER_MODE,
                                    JSONObject().put("mode", mode)
                                )
                            },
                            onSetDnd = { enable ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_DND,
                                    JSONObject().put("enabled", enable)
                                )
                            },
                            onSetVolume = { stream, level ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_VOLUME,
                                    JSONObject().put("stream", stream).put("level", level)
                                )
                            },
                            onOpenDndPermission = {
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_OPEN_SETTINGS_PANEL,
                                    JSONObject().put("panel", "DND")
                                )
                            }
                        )

                        // 4. Display Controls (Brightness, Auto-Brightness, Auto-Rotate, Screen Timeout)
                        DisplayControlsCard(
                            state = st,
                            enabled = isConnected && !isExecuting,
                            onSetBrightness = { pct, auto ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_BRIGHTNESS,
                                    JSONObject().put("percent", pct).put("auto", auto)
                                )
                            },
                            onSetAutoRotate = { enable ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_AUTO_ROTATE,
                                    JSONObject().put("enabled", enable)
                                )
                            },
                            onSetScreenTimeout = { sec ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SET_SCREEN_TIMEOUT,
                                    JSONObject().put("seconds", sec)
                                )
                            },
                            onOpenWriteSettingsPermission = {
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_OPEN_SETTINGS_PANEL,
                                    JSONObject().put("panel", "WRITE_SETTINGS")
                                )
                            }
                        )

                        // 5. Voice Announcement (Text-to-Speech on Child Phone)
                        VoiceAnnouncementCard(
                            message = voiceMessage,
                            onMessageChange = { voiceMessage = it },
                            enabled = isConnected && !isExecuting,
                            onSpeak = { textToSpeak ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_SPEAK_TTS,
                                    JSONObject().put("text", textToSpeak)
                                )
                            }
                        )

                        // 6. Remote Navigation (Accessibility) & System Settings Panels
                        RemoteNavigationCard(
                            state = st,
                            enabled = isConnected && !isExecuting,
                            onNavAction = { nav ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_NAV_ACTION,
                                    JSONObject().put("action", nav)
                                )
                            },
                            onOpenSettingsPanel = { panel ->
                                p2pClient.sendRemoteControlCommand(
                                    P2pFileProtocol.CMD_OPEN_SETTINGS_PANEL,
                                    JSONObject().put("panel", panel)
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveHardwareStatusCard(state: P2pRemoteControlState?) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "Live Device Status",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill(
                    icon = Icons.Filled.Smartphone,
                    label = if (state == null) "Screen --" else if (state.screenInteractive) "Screen ON" else "Screen OFF",
                    active = state?.screenInteractive == true,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    icon = Icons.Filled.Wifi,
                    label = if (state == null) "Wi-Fi --" else if (state.wifiEnabled) "Wi-Fi ON" else "Wi-Fi OFF",
                    active = state?.wifiEnabled == true,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    icon = Icons.Filled.Bluetooth,
                    label = when (state?.bluetoothEnabled) {
                        true -> "BT ON"
                        false -> "BT OFF"
                        null -> "BT N/A"
                    },
                    active = state?.bluetoothEnabled == true,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun StatusPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QuickActionsCard(
    state: P2pRemoteControlState?,
    enabled: Boolean,
    onToggleTorch: (Boolean) -> Unit,
    onLockScreen: () -> Unit,
    onToggleFindPhone: (Boolean) -> Unit,
    onVibrateOnce: () -> Unit
) {
    val torchOn = state?.flashlightOn == true
    val ringing = state?.findPhoneRinging == true

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Instant Hardware Actions",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteActionTileButton(
                    icon = if (torchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                    title = if (torchOn) "Flashlight ON" else "Flashlight OFF",
                    active = torchOn,
                    enabled = enabled && (state?.flashlightSupported != false),
                    testTag = "remote_ctrl_torch_button",
                    onClick = { onToggleTorch(!torchOn) },
                    modifier = Modifier.weight(1f)
                )
                RemoteActionTileButton(
                    icon = Icons.Filled.Lock,
                    title = "Lock Screen",
                    active = false,
                    enabled = enabled,
                    testTag = "remote_ctrl_lock_button",
                    onClick = onLockScreen,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteActionTileButton(
                    icon = Icons.Filled.PhonelinkRing,
                    title = if (ringing) "Stop Ringing" else "Find Phone Ring",
                    active = ringing,
                    isDestructiveActive = ringing,
                    enabled = enabled,
                    testTag = "remote_ctrl_ring_button",
                    onClick = { onToggleFindPhone(!ringing) },
                    modifier = Modifier.weight(1f)
                )
                RemoteActionTileButton(
                    icon = Icons.Filled.Vibration,
                    title = "Vibrate Alert",
                    active = false,
                    enabled = enabled,
                    testTag = "remote_ctrl_vibrate_button",
                    onClick = onVibrateOnce,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun RemoteActionTileButton(
    icon: ImageVector,
    title: String,
    active: Boolean,
    isDestructiveActive: Boolean = false,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = when {
        active && isDestructiveActive -> MaterialTheme.colorScheme.error
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surface
    }
    val contentColor = when {
        active && isDestructiveActive -> MaterialTheme.colorScheme.onError
        active -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
        modifier = modifier.testTag(testTag)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SoundAndVolumeCard(
    state: P2pRemoteControlState?,
    enabled: Boolean,
    onSetRingerMode: (String) -> Unit,
    onSetDnd: (Boolean) -> Unit,
    onSetVolume: (String, Int) -> Unit,
    onOpenDndPermission: () -> Unit
) {
    val ringerMode = state?.ringerMode ?: "NORMAL"
    val mediaMax = (state?.mediaMaxVolume ?: 15).coerceAtLeast(1)
    val ringMax = (state?.ringMaxVolume ?: 7).coerceAtLeast(1)
    val alarmMax = (state?.alarmMaxVolume ?: 7).coerceAtLeast(1)

    var mediaSlider by remember(state?.mediaVolume) { mutableFloatStateOf((state?.mediaVolume ?: 0).toFloat()) }
    var ringSlider by remember(state?.ringVolume) { mutableFloatStateOf((state?.ringVolume ?: 0).toFloat()) }
    var alarmSlider by remember(state?.alarmVolume) { mutableFloatStateOf((state?.alarmVolume ?: 0).toFloat()) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Sound Profile, DND & Volumes",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            // Sound Mode Chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = ringerMode == "NORMAL",
                    onClick = { onSetRingerMode("NORMAL") },
                    enabled = enabled,
                    label = { Text("Ring") },
                    leadingIcon = { Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("remote_ctrl_mode_normal")
                )
                FilterChip(
                    selected = ringerMode == "VIBRATE",
                    onClick = { onSetRingerMode("VIBRATE") },
                    enabled = enabled,
                    label = { Text("Vibrate") },
                    leadingIcon = { Icon(Icons.Filled.Vibration, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("remote_ctrl_mode_vibrate")
                )
                FilterChip(
                    selected = ringerMode == "SILENT",
                    onClick = { onSetRingerMode("SILENT") },
                    enabled = enabled,
                    label = { Text("Silent") },
                    leadingIcon = { Icon(Icons.Filled.NotificationsOff, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("remote_ctrl_mode_silent")
                )
            }

            // Do Not Disturb Row
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.DoNotDisturbOn,
                            contentDescription = null,
                            tint = if (state?.dndEnabled == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Do Not Disturb (DND)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (state?.dndPermissionGranted == false) {
                                    "Needs DND Access permission on Child phone"
                                } else if (state?.dndEnabled == true) {
                                    "DND is currently ON"
                                } else {
                                    "DND is OFF"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state?.dndEnabled == true,
                            onCheckedChange = { onSetDnd(it) },
                            enabled = enabled && (state?.dndPermissionGranted != false),
                            modifier = Modifier.testTag("remote_ctrl_dnd_switch")
                        )
                    }
                    if (state?.dndPermissionGranted == false) {
                        TextButton(
                            onClick = onOpenDndPermission,
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                        ) {
                            Text("Open DND Permission on Child Phone", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Volume Sliders
            VolumeSliderRow(
                icon = Icons.Filled.VolumeUp,
                label = "Media Volume",
                value = mediaSlider,
                max = mediaMax,
                enabled = enabled,
                testTag = "remote_ctrl_media_volume_slider",
                onValueChange = { mediaSlider = it },
                onValueChangeFinished = { onSetVolume("MEDIA", mediaSlider.roundToInt()) }
            )
            VolumeSliderRow(
                icon = Icons.Filled.Notifications,
                label = "Ring Volume",
                value = ringSlider,
                max = ringMax,
                enabled = enabled,
                testTag = "remote_ctrl_ring_volume_slider",
                onValueChange = { ringSlider = it },
                onValueChangeFinished = { onSetVolume("RING", ringSlider.roundToInt()) }
            )
            VolumeSliderRow(
                icon = Icons.Filled.Alarm,
                label = "Alarm Volume",
                value = alarmSlider,
                max = alarmMax,
                enabled = enabled,
                testTag = "remote_ctrl_alarm_volume_slider",
                onValueChange = { alarmSlider = it },
                onValueChangeFinished = { onSetVolume("ALARM", alarmSlider.roundToInt()) }
            )
        }
    }
}

@Composable
private fun VolumeSliderRow(
    icon: ImageVector,
    label: String,
    value: Float,
    max: Int,
    enabled: Boolean,
    testTag: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            }
            Text(
                text = "${value.roundToInt()} / $max",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        }
        Slider(
            value = value.coerceIn(0f, max.toFloat()),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = 0f..max.toFloat(),
            enabled = enabled,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun DisplayControlsCard(
    state: P2pRemoteControlState?,
    enabled: Boolean,
    onSetBrightness: (Int, Boolean) -> Unit,
    onSetAutoRotate: (Boolean) -> Unit,
    onSetScreenTimeout: (Int) -> Unit,
    onOpenWriteSettingsPermission: () -> Unit
) {
    val canWrite = state?.writeSettingsPermissionGranted != false
    var brightnessSlider by remember(state?.brightnessPercent) {
        mutableFloatStateOf((state?.brightnessPercent ?: 50).toFloat())
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Display & Screen Controls",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            if (!canWrite) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Grant 'Modify System Settings' on Child device to change Brightness, Auto-Rotate & Screen Timeout.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onOpenWriteSettingsPermission,
                            enabled = enabled
                        ) {
                            Text("Open")
                        }
                    }
                }
            }

            // Auto-Brightness + Slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.BrightnessHigh, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Auto-Brightness",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = state?.autoBrightness == true,
                    onCheckedChange = { auto -> onSetBrightness(brightnessSlider.roundToInt(), auto) },
                    enabled = enabled && canWrite,
                    modifier = Modifier.testTag("remote_ctrl_auto_brightness_switch")
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Brightness", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${brightnessSlider.roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = brightnessSlider.coerceIn(5f, 100f),
                    onValueChange = { brightnessSlider = it },
                    onValueChangeFinished = { onSetBrightness(brightnessSlider.roundToInt(), false) },
                    valueRange = 5f..100f,
                    enabled = enabled && canWrite,
                    modifier = Modifier.testTag("remote_ctrl_brightness_slider")
                )
            }

            // Auto-Rotate
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.ScreenRotation, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Auto-Rotate Screen",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = state?.autoRotate == true,
                    onCheckedChange = onSetAutoRotate,
                    enabled = enabled && canWrite,
                    modifier = Modifier.testTag("remote_ctrl_auto_rotate_switch")
                )
            }

            // Screen Timeout Chips
            Text("Screen Timeout", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            val currentSec = state?.screenTimeoutSec ?: 60
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(30 to "30s", 60 to "1m", 120 to "2m", 300 to "5m").forEach { (sec, label) ->
                    FilterChip(
                        selected = currentSec == sec,
                        onClick = { onSetScreenTimeout(sec) },
                        enabled = enabled && canWrite,
                        label = { Text(label) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceAnnouncementCard(
    message: String,
    onMessageChange: (String) -> Unit,
    enabled: Boolean,
    onSpeak: (String) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Campaign, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Voice Announcement (Speak on Child Phone)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            OutlinedTextField(
                value = message,
                onValueChange = { if (it.length <= 200) onMessageChange(it) },
                placeholder = { Text("Type message to speak aloud on Child phone...") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("remote_ctrl_tts_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("Phone rakh do", "Call me now", "Study time").forEach { preset ->
                    OutlinedButton(
                        onClick = {
                            onMessageChange(preset)
                            onSpeak(preset)
                        },
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(preset, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Button(
                onClick = {
                    val trimmed = message.trim()
                    if (trimmed.isNotEmpty()) onSpeak(trimmed)
                },
                enabled = enabled && message.trim().isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("remote_ctrl_tts_speak_button")
            ) {
                Icon(Icons.Filled.Campaign, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Speak Loudly on Child Phone")
            }
        }
    }
}

@Composable
private fun RemoteNavigationCard(
    state: P2pRemoteControlState?,
    enabled: Boolean,
    onNavAction: (String) -> Unit,
    onOpenSettingsPanel: (String) -> Unit
) {
    val a11yReady = state?.accessibilityActive != false

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Remote Navigation (Accessibility)",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            if (!a11yReady) {
                Text(
                    text = "Accessibility Service is OFF on Child device. Enable it in Child Mode to use Back/Home/Recents.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { onNavAction("BACK") },
                    enabled = enabled && a11yReady,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("remote_ctrl_nav_back")
                ) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Back", style = MaterialTheme.typography.labelSmall)
                }
                FilledTonalButton(
                    onClick = { onNavAction("HOME") },
                    enabled = enabled && a11yReady,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("remote_ctrl_nav_home")
                ) {
                    Icon(Icons.Filled.Home, contentDescription = "Home", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Home", style = MaterialTheme.typography.labelSmall)
                }
                FilledTonalButton(
                    onClick = { onNavAction("RECENTS") },
                    enabled = enabled && a11yReady,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("remote_ctrl_nav_recents")
                ) {
                    Icon(Icons.Filled.ViewCarousel, contentDescription = "Recents", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Recents", style = MaterialTheme.typography.labelSmall)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { onNavAction("NOTIFICATIONS") },
                    enabled = enabled && a11yReady,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Notifications, contentDescription = "Notifications", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Shade", style = MaterialTheme.typography.labelSmall)
                }
                FilledTonalButton(
                    onClick = { onNavAction("QUICK_SETTINGS") },
                    enabled = enabled && a11yReady,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = "Quick Settings", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Quick Set", style = MaterialTheme.typography.labelSmall)
                }
                FilledTonalButton(
                    onClick = { onNavAction("TAKE_SCREENSHOT") },
                    enabled = enabled && a11yReady,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Screenshot, contentDescription = "Screenshot", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Snap", style = MaterialTheme.typography.labelSmall)
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
                text = "Open System Settings on Child Screen",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Android OS blocks silent Wi-Fi, Bluetooth & Hotspot toggles on Android 10+. These shortcuts open the official panel on the Child screen.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onOpenSettingsPanel("WIFI") },
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Wi-Fi", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onOpenSettingsPanel("BLUETOOTH") },
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Bluetooth", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onOpenSettingsPanel("HOTSPOT") },
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.WifiTethering, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Hotspot", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
