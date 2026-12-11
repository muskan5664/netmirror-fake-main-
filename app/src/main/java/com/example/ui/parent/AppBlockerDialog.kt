package com.example.ui.parent

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.Child
import com.example.data.repository.ParentalSafetyRepository
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pInitialMode
import com.example.p2p.P2pInstalledApp
import com.example.p2p.ParentP2pFileClient
import com.example.util.AppUsageHelper

private enum class AppFilterTab(val label: String) {
    ALL("All"),
    BLOCKED("Blocked"),
    USED_TODAY("Used Today")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBlockerDialog(
    child: Child,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val parentId = remember(context) {
        context.getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
            .getString("unique_parent_id", null)
            ?.ifBlank { "parent" }
            ?: "parent"
    }

    val appHub = remember(context) {
        (context.applicationContext as? com.example.ParentalSafetyApplication)?.container?.p2pSessionHub
    }

    val client = remember(child.id, repository, appHub) {
        appHub?.getOrCreateClient(child.id, parentId)
            ?: ParentP2pFileClient(
                context = context,
                childId = child.id,
                parentId = parentId,
                repository = repository,
                initialMode = P2pInitialMode.APPS_AND_USAGE
            )
    }

    val connectionState by client.connectionState.collectAsState()

    LaunchedEffect(client) {
        client.ensureConnected()
    }

    LaunchedEffect(client, connectionState) {
        if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
            client.requestAppsAndUsage()
        }
    }

    DisposableEffect(client, appHub) {
        onDispose {
            if (appHub == null) {
                client.close()
            }
        }
    }

    val connectionDetail by client.connectionDetail.collectAsState()
    val payload by client.appsUsagePayload.collectAsState()
    val isLoading by client.isLoadingAppsUsage.collectAsState()
    val errorMsg by client.appsUsageError.collectAsState()
    val isSaving by client.isSavingBlockedApps.collectAsState()
    val statusMsg by client.blockedAppsStatusMessage.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(AppFilterTab.ALL) }
    var showSystemApps by remember { mutableStateOf(false) }
    var showCustomInput by remember { mutableStateOf(false) }
    var customPackageInput by remember { mutableStateOf("") }

    val allApps = payload?.apps ?: emptyList()
    val blockedPackages = payload?.blockedPackages ?: emptyList()

    val filteredApps = remember(allApps, searchQuery, selectedFilter, showSystemApps) {
        allApps.filter { app ->
            val passesSystem = showSystemApps || !app.isSystemApp || app.isLaunchable || app.isBlocked || app.usageTimeMs > 0L
            if (!passesSystem) return@filter false

            val passesTab = when (selectedFilter) {
                AppFilterTab.ALL -> true
                AppFilterTab.BLOCKED -> app.isBlocked
                AppFilterTab.USED_TODAY -> app.usageTimeMs > 0L
            }
            if (!passesTab) return@filter false

            if (searchQuery.isBlank()) {
                true
            } else {
                val q = searchQuery.trim()
                app.appName.contains(q, ignoreCase = true) ||
                    app.packageName.contains(q, ignoreCase = true)
            }
        }
    }

    fun toggleAppBlock(pkg: String, shouldBlock: Boolean) {
        val updated = blockedPackages.toMutableList()
        if (shouldBlock) {
            if (!updated.contains(pkg)) updated.add(pkg)
        } else {
            updated.remove(pkg)
        }
        client.updateBlockedAppsP2p(updated)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .testTag("p2p_app_blocker_dialog"),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Installed Apps & Blocker",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (payload != null) {
                                    "${blockedPackages.size} blocked • ${allApps.size} apps on ${child.name}"
                                } else {
                                    connectionState.label
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (blockedPackages.isNotEmpty()) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("app_blocker_close_button")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Close App Blocker")
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
                                    client.requestAppsAndUsage()
                                } else {
                                    client.connect(isManualRetry = true)
                                }
                            },
                            modifier = Modifier.testTag("app_blocker_refresh_button")
                        ) {
                            if (isLoading || isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = "Refresh installed apps")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                // Live P2P connection status strip
                Surface(
                    color = when (connectionState) {
                        P2pConnectionState.CONNECTED_DIRECT -> MaterialTheme.colorScheme.primaryContainer
                        P2pConnectionState.CONNECTING,
                        P2pConnectionState.RECONNECTING -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.errorContainer
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = when (connectionState) {
                                P2pConnectionState.CONNECTED_DIRECT -> Color(0xFF2E7D32)
                                P2pConnectionState.CONNECTING,
                                P2pConnectionState.RECONNECTING -> Color(0xFFEF6C00)
                                else -> MaterialTheme.colorScheme.error
                            },
                            modifier = Modifier.size(9.dp)
                        ) {}
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = statusMsg ?: "${connectionState.label} • Direct P2P (no Firestore storage)",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (connectionState == P2pConnectionState.CONNECTION_FAILED ||
                            connectionState == P2pConnectionState.CHILD_OFFLINE
                        ) {
                            TextButton(onClick = { client.connect(isManualRetry = true) }) {
                                Text("Retry", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                when {
                    connectionState == P2pConnectionState.CONNECTING ||
                        connectionState == P2pConnectionState.RECONNECTING -> {
                        AppBlockerStatusPane(
                            showSpinner = true,
                            icon = null,
                            title = connectionState.label,
                            message = connectionDetail,
                            actionLabel = null,
                            onAction = null
                        )
                    }

                    connectionState == P2pConnectionState.CHILD_OFFLINE -> {
                        AppBlockerStatusPane(
                            showSpinner = false,
                            icon = Icons.Filled.CloudOff,
                            title = P2pConnectionState.CHILD_OFFLINE.label,
                            message = connectionDetail,
                            actionLabel = "Reconnect",
                            onAction = { client.connect(isManualRetry = true) }
                        )
                    }

                    connectionState == P2pConnectionState.CONNECTION_FAILED -> {
                        AppBlockerStatusPane(
                            showSpinner = false,
                            icon = Icons.Filled.WifiOff,
                            title = P2pConnectionState.CONNECTION_FAILED.label,
                            message = connectionDetail,
                            actionLabel = "Try Again",
                            onAction = { client.connect(isManualRetry = true) }
                        )
                    }

                    isLoading && payload == null -> {
                        AppBlockerStatusPane(
                            showSpinner = true,
                            icon = null,
                            title = "Loading Installed Apps",
                            message = "Reading all installed apps and today's usage directly from ${child.name} over WebRTC P2P...",
                            actionLabel = null,
                            onAction = null
                        )
                    }

                    errorMsg != null && payload == null -> {
                        AppBlockerStatusPane(
                            showSpinner = false,
                            icon = Icons.Filled.Apps,
                            title = "Unable to Load Apps",
                            message = errorMsg ?: "Failed to fetch installed apps.",
                            actionLabel = "Retry",
                            onAction = { client.requestAppsAndUsage() }
                        )
                    }

                    else -> {
                        // Today's Screen Time quick summary strip
                        payload?.let { data ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Filled.Schedule,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (data.usagePermissionGranted) {
                                                "Today's Phone Screen Time: ${AppUsageHelper.formatDurationMs(data.totalScreenTimeMs)}"
                                            } else {
                                                "Usage Access OFF on Child (Enable in Child app for Screen Time)"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (data.usagePermissionGranted) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.error
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // Search bar
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search installed apps by name or package...") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("app_blocker_search_input")
                        )

                        // Filter chips
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(AppFilterTab.entries) { tab ->
                                val count = when (tab) {
                                    AppFilterTab.ALL -> allApps.count { showSystemApps || !it.isSystemApp || it.isLaunchable || it.isBlocked || it.usageTimeMs > 0L }
                                    AppFilterTab.BLOCKED -> blockedPackages.size
                                    AppFilterTab.USED_TODAY -> allApps.count { it.usageTimeMs > 0L }
                                }
                                FilterChip(
                                    selected = selectedFilter == tab,
                                    onClick = { selectedFilter = tab },
                                    label = { Text("${tab.label} ($count)") }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = showSystemApps,
                                    onClick = { showSystemApps = !showSystemApps },
                                    label = { Text("System Apps") }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        if (filteredApps.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        "No installed apps match \"$searchQuery\"."
                                    } else if (selectedFilter == AppFilterTab.BLOCKED) {
                                        "No apps are blocked yet. Switch to All to block any installed app."
                                    } else {
                                        "No apps found for this filter."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .testTag("app_blocker_list"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(filteredApps, key = { it.packageName }) { app ->
                                    InstalledAppBlockRow(
                                        app = app,
                                        onToggle = { shouldBlock -> toggleAppBlock(app.packageName, shouldBlock) }
                                    )
                                }
                            }
                        }

                        // Optional manual package fallback
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            TextButton(
                                onClick = { showCustomInput = !showCustomInput },
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                Icon(
                                    imageVector = if (showCustomInput) Icons.Filled.ExpandLess else Icons.Filled.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    if (showCustomInput) "Hide Manual Package Input"
                                    else "Block Package Manually"
                                )
                            }

                            if (showCustomInput) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = customPackageInput,
                                        onValueChange = { customPackageInput = it.trim() },
                                        placeholder = { Text("com.example.app") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(
                                        onClick = {
                                            if (customPackageInput.isNotBlank()) {
                                                toggleAppBlock(customPackageInput, true)
                                                customPackageInput = ""
                                            }
                                        },
                                        enabled = customPackageInput.isNotBlank() &&
                                            connectionState == P2pConnectionState.CONNECTED_DIRECT
                                    ) {
                                        Text("Block")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstalledAppBlockRow(
    app: P2pInstalledApp,
    onToggle: (Boolean) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (app.isBlocked) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (app.isBlocked) Icons.Filled.Block else Icons.Filled.CheckCircle,
                    contentDescription = if (app.isBlocked) "Blocked" else "Allowed",
                    tint = if (app.isBlocked) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = app.appName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (app.usageTimeMs > 0L) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = app.formattedDuration,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(if (app.isBlocked) "BLOCKED" else "Allowed")
                            if (app.isSystemApp) append(" • System")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (app.isBlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = app.isBlocked,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.error,
                    checkedTrackColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.testTag("app_block_switch_${app.packageName}")
            )
        }
    }
}

@Composable
private fun AppBlockerStatusPane(
    showSpinner: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    title: String,
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (showSpinner) {
                CircularProgressIndicator(modifier = Modifier.size(40.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(48.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}
