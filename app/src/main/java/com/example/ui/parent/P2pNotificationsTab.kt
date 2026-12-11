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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ParentalSafetyApplication
import com.example.data.model.NotificationLog
import com.example.data.repository.ParentalSafetyRepository
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pInitialMode
import com.example.p2p.ParentP2pFileClient
import com.example.sync.local.LocalSyncRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val NOTIF_PAGE_SIZE = 30

@Composable
fun P2pNotificationsTab(
    childId: String,
    repository: ParentalSafetyRepository,
    localSyncRepository: LocalSyncRepository,
    notifLogs: List<NotificationLog>,
    shortDateFormat: SimpleDateFormat
) {
    val context = LocalContext.current
    val parentId = remember(context) {
        context.getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
            .getString("unique_parent_id", null)
            ?.ifBlank { "parent" }
            ?: "parent"
    }

    val appHub = remember(context) {
        (context.applicationContext as? ParentalSafetyApplication)?.container?.p2pSessionHub
    }

    val p2pClient = remember(childId, repository, localSyncRepository, appHub) {
        appHub?.getOrCreateClient(childId, parentId)
            ?: ParentP2pFileClient(
                context = context,
                childId = childId,
                parentId = parentId,
                repository = repository,
                localSyncRepository = localSyncRepository,
                initialMode = P2pInitialMode.STATUS_MONITOR
            )
    }

    val connectionState by p2pClient.connectionState.collectAsState()
    val connectionDetail by p2pClient.connectionDetail.collectAsState()
    val isChildOnline by p2pClient.isChildOnline.collectAsState()
    val isSyncing by p2pClient.isSyncingNotifications.collectAsState()
    val syncError by p2pClient.notifSyncError.collectAsState()
    val listenerEnabled by p2pClient.childNotifListenerEnabled.collectAsState()

    LaunchedEffect(p2pClient) {
        p2pClient.ensureConnected()
    }

    LaunchedEffect(p2pClient, connectionState) {
        if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
            p2pClient.requestNotificationsSync()
        }
    }

    DisposableEffect(p2pClient, appHub) {
        onDispose {
            // Never close the shared ParentP2pSessionHub client; only close if standalone fallback.
            if (appHub == null) {
                p2pClient.close()
            }
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedPackage by remember { mutableStateOf<String?>(null) }
    var visibleCount by remember(searchQuery, selectedPackage) { mutableIntStateOf(NOTIF_PAGE_SIZE) }

    val distinctApps = remember(notifLogs) {
        notifLogs
            .map { it.packageName }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(8)
            .map { it.key }
    }

    val filteredNotifs = remember(notifLogs, searchQuery, selectedPackage) {
        val q = searchQuery.trim().lowercase(Locale.getDefault())
        notifLogs.filter { notif ->
            val pkgOk = selectedPackage == null || notif.packageName == selectedPackage
            val queryOk = q.isEmpty() ||
                notif.title.lowercase(Locale.getDefault()).contains(q) ||
                notif.text.lowercase(Locale.getDefault()).contains(q) ||
                notif.packageName.lowercase(Locale.getDefault()).contains(q)
            pkgOk && queryOk
        }
    }

    val visibleNotifs = remember(filteredNotifs, visibleCount) {
        filteredNotifs.take(visibleCount)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Live WebRTC P2P Status & Sync Strip
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val statusLabel = when {
                        isSyncing -> "Syncing notifications via WebRTC P2P..."
                        isChildOnline || connectionState == P2pConnectionState.CONNECTED_DIRECT ->
                            "Live WebRTC P2P • Auto-updating"
                        connectionState == P2pConnectionState.CONNECTING ||
                            connectionState == P2pConnectionState.RECONNECTING ->
                            "Connecting to child device..."
                        else -> "Child offline • Showing local saved notifications"
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isChildOnline || connectionState == P2pConnectionState.CONNECTED_DIRECT) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${notifLogs.size} stored locally • Zero Firestore",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
                    Button(
                        onClick = { p2pClient.requestNotificationsSync(force = true) },
                        enabled = !isSyncing,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("notif_p2p_sync_button")
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = "Sync Notifications Now",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isSyncing) "Syncing" else "Sync Now", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    OutlinedButton(
                        onClick = { p2pClient.connect(isManualRetry = true) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("notif_p2p_reconnect_button")
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Reconnect P2P",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reconnect", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        if (listenerEnabled == false) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("notif_listener_disabled_banner")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Notification Access is OFF on the child phone. Enable Notification Access in the Child app so notifications stream live over P2P.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        if (!syncError.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = syncError!!,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        } else if (connectionDetail.isNotBlank() && connectionState != P2pConnectionState.CONNECTED_DIRECT && notifLogs.isEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = connectionDetail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Search input
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search app, sender, or message...") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Filled.Close, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("notif_search_input")
        )

        // Optional App Filter Chips
        if (distinctApps.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item {
                    FilterChip(
                        selected = selectedPackage == null,
                        onClick = { selectedPackage = null },
                        label = { Text("All (${notifLogs.size})") }
                    )
                }
                items(distinctApps) { pkg ->
                    FilterChip(
                        selected = selectedPackage == pkg,
                        onClick = { selectedPackage = if (selectedPackage == pkg) null else pkg },
                        label = { Text(formatNotificationAppName(pkg), maxLines = 1) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (visibleNotifs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (notifLogs.isEmpty()) {
                        "No notifications captured yet.\nNew notifications on the child phone will appear here live via WebRTC P2P."
                    } else {
                        "No notifications match your search filter."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("p2p_notifications_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    items = visibleNotifs,
                    key = { index, notif -> "${index}_${notif.id}_${notif.timestamp}" }
                ) { _, notif ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        Icons.Filled.Notifications,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = notif.title.ifBlank { formatNotificationAppName(notif.packageName) },
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = shortDateFormat.format(Date(notif.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (notif.packageName.isNotBlank()) {
                                Text(
                                    text = "${formatNotificationAppName(notif.packageName)} • ${notif.packageName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (notif.text.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = notif.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                if (filteredNotifs.size > visibleNotifs.size) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            OutlinedButton(
                                onClick = { visibleCount += NOTIF_PAGE_SIZE },
                                modifier = Modifier.testTag("notif_load_more_button")
                            ) {
                                Text("Load more (${filteredNotifs.size - visibleNotifs.size} remaining)")
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun formatNotificationAppName(packageName: String): String {
    if (packageName.isBlank()) return "App"
    val lower = packageName.lowercase(Locale.getDefault())
    return when {
        lower.contains("whatsapp") -> "WhatsApp"
        lower.contains("instagram") -> "Instagram"
        lower.contains("facebook.orca") -> "Messenger"
        lower.contains("facebook.katana") -> "Facebook"
        lower.contains("snapchat") -> "Snapchat"
        lower.contains("telegram") -> "Telegram"
        lower.contains("youtube") -> "YouTube"
        lower.contains("gmail") || lower == "com.google.android.gm" -> "Gmail"
        lower.contains("messaging") || lower.contains("mms") -> "Messages"
        lower.contains("chrome") -> "Chrome"
        lower.contains("discord") -> "Discord"
        else -> packageName.substringAfterLast('.')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }
}
