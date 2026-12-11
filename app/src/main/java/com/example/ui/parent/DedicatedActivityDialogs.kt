package com.example.ui.parent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.data.repository.ParentalSafetyRepository
import com.example.sync.local.LocalSyncRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ParentActivitySection {
    SMS,
    CALLS,
    APP_USAGE,
    NOTIFICATIONS,
    WEB_HISTORY
}

@Composable
fun SmsHistoryDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val localSyncRepository = remember(context) {
        (context.applicationContext as? ParentalSafetyApplication)?.container?.localSyncRepository
            ?: LocalSyncRepository(context.applicationContext)
    }
    val smsLogsFlow = remember(childId, localSyncRepository) {
        localSyncRepository.observeParentSms(childId)
    }
    val syncMetaFlow = remember(childId, localSyncRepository) {
        localSyncRepository.observeSyncMetadata(childId)
    }
    val smsLogs by smsLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val syncMeta by syncMetaFlow.collectAsStateWithLifecycle(initialValue = null)
    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }

    DedicatedActivityDialogShell(
        title = "Messages (SMS)",
        subtitle = "${smsLogs.size} saved locally • Direct WebRTC P2P",
        icon = Icons.Filled.Chat,
        closeTestTag = "sms_dialog_close_button",
        onDismiss = onDismiss
    ) {
        P2pSingleHistoryPane(
            childId = childId,
            repository = repository,
            localSyncRepository = localSyncRepository,
            showingSmsTab = true,
            smsLogs = smsLogs,
            callLogs = emptyList(),
            syncMeta = syncMeta,
            dateFormat = dateFormat
        )
    }
}

@Composable
fun CallHistoryDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val localSyncRepository = remember(context) {
        (context.applicationContext as? ParentalSafetyApplication)?.container?.localSyncRepository
            ?: LocalSyncRepository(context.applicationContext)
    }
    val callLogsFlow = remember(childId, localSyncRepository) {
        localSyncRepository.observeParentCalls(childId)
    }
    val syncMetaFlow = remember(childId, localSyncRepository) {
        localSyncRepository.observeSyncMetadata(childId)
    }
    val callLogs by callLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val syncMeta by syncMetaFlow.collectAsStateWithLifecycle(initialValue = null)
    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }

    DedicatedActivityDialogShell(
        title = "Call Logs",
        subtitle = "${callLogs.size} saved locally • Direct WebRTC P2P",
        icon = Icons.Filled.Call,
        closeTestTag = "calls_dialog_close_button",
        onDismiss = onDismiss
    ) {
        P2pSingleHistoryPane(
            childId = childId,
            repository = repository,
            localSyncRepository = localSyncRepository,
            showingSmsTab = false,
            smsLogs = emptyList(),
            callLogs = callLogs,
            syncMeta = syncMeta,
            dateFormat = dateFormat
        )
    }
}

@Composable
fun AppUsageDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val shortDateFormat = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

    DedicatedActivityDialogShell(
        title = "App Usage & Screen Time",
        subtitle = "Live Direct WebRTC P2P • Zero Firestore",
        icon = Icons.Filled.Apps,
        closeTestTag = "usage_dialog_close_button",
        onDismiss = onDismiss
    ) {
        P2pAppUsageTab(
            childId = childId,
            repository = repository,
            dateFormat = shortDateFormat
        )
    }
}

@Composable
fun NotificationsHistoryDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val localSyncRepository = remember(context) {
        (context.applicationContext as? ParentalSafetyApplication)?.container?.localSyncRepository
            ?: LocalSyncRepository(context.applicationContext)
    }
    val notifLogsFlow = remember(childId, localSyncRepository) {
        localSyncRepository.observeParentNotifications(childId)
    }
    val notifLogs by notifLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val shortDateFormat = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

    DedicatedActivityDialogShell(
        title = "Live Notifications",
        subtitle = "${notifLogs.size} captured • Direct WebRTC P2P",
        icon = Icons.Filled.Notifications,
        closeTestTag = "notifications_dialog_close_button",
        onDismiss = onDismiss
    ) {
        P2pNotificationsTab(
            childId = childId,
            repository = repository,
            localSyncRepository = localSyncRepository,
            notifLogs = notifLogs,
            shortDateFormat = shortDateFormat
        )
    }
}

@Composable
fun WebHistoryDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val webHistoryFlow = remember(childId) { repository.getWebHistory(childId) }
    val webHistory by webHistoryFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val shortDateFormat = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }
    val uiScope = rememberCoroutineScope()

    var isRefreshing by remember { mutableStateOf(false) }
    var refreshMessage by remember { mutableStateOf<String?>(null) }

    DedicatedActivityDialogShell(
        title = "Browsing History",
        subtitle = "${webHistory.size} captured websites",
        icon = Icons.Filled.Language,
        closeTestTag = "web_history_dialog_close_button",
        onDismiss = onDismiss
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (refreshMessage != null) {
                StatusStripBanner(refreshMessage!!, isLoading = isRefreshing)
            }
            SectionRefreshHeader(
                title = "Captured URLs",
                count = webHistory.size,
                buttonText = "Refresh Web",
                isRefreshing = isRefreshing,
                onRefresh = {
                    if (isRefreshing) return@SectionRefreshHeader
                    isRefreshing = true
                    refreshMessage = "Requesting Web History update from child device..."
                    uiScope.launch(Dispatchers.IO) {
                        try {
                            repository.requestChildSync(childId)
                            delay(1200L)
                        } finally {
                            isRefreshing = false
                            refreshMessage = "Web History refreshed."
                            delay(1800L)
                            refreshMessage = null
                        }
                    }
                }
            )
            if (webHistory.isEmpty()) {
                EmptyStateNotice("No browsing history logged yet.\nTap 'Refresh Web' above to pull URLs opened by child.")
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("web_history_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        items = webHistory,
                        key = { index, web -> "${index}_${web.url}_${web.timestamp}" }
                    ) { _, web ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.Language,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = web.url,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = shortDateFormat.format(Date(web.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DedicatedActivityDialogShell(
    title: String,
    subtitle: String,
    icon: ImageVector,
    closeTestTag: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 640.dp)
                .fillMaxHeight(0.90f),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag(closeTestTag)
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Close $title")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    content()
                }
            }
        }
    }
}
