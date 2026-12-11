package com.example.ui.parent

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ParentalSafetyApplication
import com.example.data.model.CallLogEntry
import com.example.data.model.SmsLog
import com.example.data.repository.ParentalSafetyRepository
import com.example.p2p.P2pAutoPullTarget
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pInitialMode
import com.example.p2p.ParentP2pFileClient
import com.example.sync.local.LocalSyncRepository
import com.example.sync.local.SyncMetadataEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val HISTORY_PAGE_SIZE = 30

@Composable
fun SmsAndCallLogsDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    initialTab: Int = 1,
    onDismiss: () -> Unit
) {
    when (initialTab.coerceIn(0, 4)) {
        0 -> SmsHistoryDialog(childId = childId, repository = repository, onDismiss = onDismiss)
        1 -> CallHistoryDialog(childId = childId, repository = repository, onDismiss = onDismiss)
        2 -> AppUsageDialog(childId = childId, repository = repository, onDismiss = onDismiss)
        3 -> NotificationsHistoryDialog(childId = childId, repository = repository, onDismiss = onDismiss)
        else -> WebHistoryDialog(childId = childId, repository = repository, onDismiss = onDismiss)
    }
}

@Composable
internal fun P2pSingleHistoryPane(
    childId: String,
    repository: ParentalSafetyRepository,
    localSyncRepository: LocalSyncRepository,
    showingSmsTab: Boolean,
    smsLogs: List<SmsLog>,
    callLogs: List<CallLogEntry>,
    syncMeta: SyncMetadataEntity?,
    dateFormat: SimpleDateFormat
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
                initialMode = P2pInitialMode.SMS_AND_CALL_SYNC
            )
    }

    val connectionState by p2pClient.connectionState.collectAsState()

    val autoPullTarget = if (showingSmsTab) P2pAutoPullTarget.SMS_ONLY else P2pAutoPullTarget.CALLS_ONLY

    LaunchedEffect(p2pClient, autoPullTarget) {
        p2pClient.setAutoPullTarget(autoPullTarget)
        p2pClient.ensureConnected()
    }

    LaunchedEffect(p2pClient, connectionState, showingSmsTab) {
        if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
            if (showingSmsTab) {
                p2pClient.requestSmsSync()
            } else {
                p2pClient.requestCallLogSync()
            }
        }
    }

    DisposableEffect(p2pClient, appHub) {
        onDispose {
            p2pClient.setAutoPullTarget(P2pAutoPullTarget.NONE)
            if (appHub == null) {
                p2pClient.close()
            }
        }
    }

    val connectionDetail by p2pClient.connectionDetail.collectAsState()
    val isSyncingSms by p2pClient.isSyncingSms.collectAsState()
    val isSyncingCalls by p2pClient.isSyncingCalls.collectAsState()
    val smsSyncError by p2pClient.smsSyncError.collectAsState()
    val callSyncError by p2pClient.callSyncError.collectAsState()
    val childSyncStatus by p2pClient.childSyncStatus.collectAsState()
    val syncProgressMessage by p2pClient.syncProgressMessage.collectAsState()

    val isSyncing = if (showingSmsTab) isSyncingSms else isSyncingCalls

    var searchQuery by remember { mutableStateOf("") }
    var smsTypeFilter by remember { mutableStateOf("ALL") }
    var callTypeFilter by remember { mutableStateOf("ALL") }
    var visibleCount by remember(showingSmsTab, searchQuery, smsTypeFilter, callTypeFilter) {
        mutableStateOf(HISTORY_PAGE_SIZE)
    }

    val filteredSms = remember(smsLogs, searchQuery, smsTypeFilter) {
        val q = searchQuery.trim().lowercase(Locale.getDefault())
        smsLogs.filter { sms ->
            val typeOk = when (smsTypeFilter) {
                "INCOMING" -> sms.type.equals("INCOMING", ignoreCase = true)
                "SENT" -> sms.type.equals("SENT", ignoreCase = true) || sms.type.equals("OUTBOX", ignoreCase = true)
                else -> true
            }
            val queryOk = q.isEmpty() ||
                sms.sender.lowercase(Locale.getDefault()).contains(q) ||
                sms.body.lowercase(Locale.getDefault()).contains(q)
            typeOk && queryOk
        }
    }

    val filteredCalls = remember(callLogs, searchQuery, callTypeFilter) {
        val q = searchQuery.trim().lowercase(Locale.getDefault())
        callLogs.filter { call ->
            val upper = call.type.uppercase(Locale.getDefault())
            val typeOk = when (callTypeFilter) {
                "INCOMING" -> upper == "INCOMING"
                "OUTGOING" -> upper == "OUTGOING"
                "MISSED" -> upper == "MISSED"
                "OTHER" -> upper !in setOf("INCOMING", "OUTGOING", "MISSED")
                else -> true
            }
            val queryOk = q.isEmpty() ||
                call.number.lowercase(Locale.getDefault()).contains(q) ||
                call.name.lowercase(Locale.getDefault()).contains(q)
            typeOk && queryOk
        }
    }

    val effectiveBgSyncEnabled = childSyncStatus?.syncEnabled ?: syncMeta?.childSyncEnabled ?: true
    val effectiveSmsPerm = childSyncStatus?.smsPermissionGranted ?: syncMeta?.smsPermissionGranted ?: true
    val effectiveCallPerm = childSyncStatus?.callLogPermissionGranted ?: syncMeta?.callLogPermissionGranted ?: true
    val pendingCount = if (showingSmsTab) {
        childSyncStatus?.pendingSmsCount ?: syncMeta?.pendingSmsCount ?: 0
    } else {
        childSyncStatus?.pendingCallCount ?: syncMeta?.pendingCallCount ?: 0
    }
    val lastSyncedAt = if (showingSmsTab) {
        syncMeta?.lastSmsSyncAt ?: 0L
    } else {
        syncMeta?.lastCallSyncAt ?: 0L
    }
    val activeError: String? = (if (showingSmsTab) smsSyncError else callSyncError)
        ?: syncMeta?.lastErrorMessage?.takeIf { it.isNotBlank() }

    Column(modifier = Modifier.fillMaxSize()) {
        // 1. Live P2P Connection & Sync Status Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val dotColor = when (connectionState) {
                                P2pConnectionState.CONNECTED_DIRECT -> Color(0xFF2E7D32)
                                P2pConnectionState.CONNECTING, P2pConnectionState.RECONNECTING -> Color(0xFFF57C00)
                                P2pConnectionState.CONNECTION_FAILED, P2pConnectionState.CHILD_OFFLINE -> MaterialTheme.colorScheme.error
                            }
                            Icon(
                                imageVector = when (connectionState) {
                                    P2pConnectionState.CONNECTED_DIRECT -> Icons.Filled.CheckCircle
                                    P2pConnectionState.CONNECTING, P2pConnectionState.RECONNECTING -> Icons.Filled.Sync
                                    else -> Icons.Filled.CloudOff
                                },
                                contentDescription = connectionState.label,
                                tint = dotColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = connectionState.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = dotColor
                            )
                        }
                        Text(
                            text = if (lastSyncedAt > 0L) {
                                "Last synced: ${dateFormat.format(Date(lastSyncedAt))}"
                            } else {
                                "Never synced yet • Stored locally on this device"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    FilledTonalButton(
                        onClick = {
                            if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
                                if (showingSmsTab) {
                                    p2pClient.requestSmsSync(force = true)
                                } else {
                                    p2pClient.requestCallLogSync(force = true)
                                }
                            } else {
                                p2pClient.connect(isManualRetry = true)
                            }
                        },
                        enabled = !isSyncing,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("parent_sync_sms_calls_button")
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (connectionState == P2pConnectionState.CONNECTED_DIRECT) "Sync Now" else "Reconnect",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                // Connection / Sync Progress / Pending info
                val statusLine = when {
                    isSyncing && !syncProgressMessage.isNullOrBlank() -> syncProgressMessage!!
                    connectionState == P2pConnectionState.CONNECTION_FAILED ||
                        connectionState == P2pConnectionState.CHILD_OFFLINE -> connectionDetail
                    pendingCount > 0 -> "$pendingCount pending ${if (showingSmsTab) "SMS" else "call"} record(s) queued on Child device"
                    else -> null
                }
                if (statusLine != null) {
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (connectionState == P2pConnectionState.CONNECTION_FAILED || connectionState == P2pConnectionState.CHILD_OFFLINE) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }

                // Truthful Child Paused / Permission Denied / Error warnings
                if (!effectiveBgSyncEnabled) {
                    InlineWarningPill(
                        text = "Background Sync is OFF on the Child device. Ask the Child to turn ON Background Sync.",
                        isError = false
                    )
                } else if (showingSmsTab && !effectiveSmsPerm) {
                    InlineWarningPill(
                        text = "SMS permission (READ_SMS) is not granted on the Child device.",
                        isError = true
                    )
                } else if (!showingSmsTab && !effectiveCallPerm) {
                    InlineWarningPill(
                        text = "Call Log permission (READ_CALL_LOG) is not granted on the Child device.",
                        isError = true
                    )
                }

                if (activeError != null) {
                    InlineWarningPill(text = activeError, isError = true)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 2. Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = {
                Text(
                    if (showingSmsTab) "Search number or message text..." else "Search contact name or number...",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search", modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Filled.Clear, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("parent_history_search_input")
        )

        Spacer(modifier = Modifier.height(6.dp))

        // 3. Filter Chips
        if (showingSmsTab) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = smsTypeFilter == "ALL",
                        onClick = { smsTypeFilter = "ALL" },
                        modifier = Modifier.testTag("sms_filter_all"),
                        label = { Text("All (${smsLogs.size})", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                item {
                    FilterChip(
                        selected = smsTypeFilter == "INCOMING",
                        onClick = { smsTypeFilter = "INCOMING" },
                        modifier = Modifier.testTag("sms_filter_incoming"),
                        label = { Text("Incoming", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                item {
                    FilterChip(
                        selected = smsTypeFilter == "SENT",
                        onClick = { smsTypeFilter = "SENT" },
                        modifier = Modifier.testTag("sms_filter_sent"),
                        label = { Text("Sent", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(
                        selected = callTypeFilter == "ALL",
                        onClick = { callTypeFilter = "ALL" },
                        modifier = Modifier.testTag("calls_filter_all"),
                        label = { Text("All (${callLogs.size})", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                item {
                    FilterChip(
                        selected = callTypeFilter == "INCOMING",
                        onClick = { callTypeFilter = "INCOMING" },
                        modifier = Modifier.testTag("calls_filter_incoming"),
                        label = { Text("Incoming", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                item {
                    FilterChip(
                        selected = callTypeFilter == "OUTGOING",
                        onClick = { callTypeFilter = "OUTGOING" },
                        modifier = Modifier.testTag("calls_filter_outgoing"),
                        label = { Text("Outgoing", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                item {
                    FilterChip(
                        selected = callTypeFilter == "MISSED",
                        onClick = { callTypeFilter = "MISSED" },
                        modifier = Modifier.testTag("calls_filter_missed"),
                        label = { Text("Missed", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                item {
                    FilterChip(
                        selected = callTypeFilter == "OTHER",
                        onClick = { callTypeFilter = "OTHER" },
                        modifier = Modifier.testTag("calls_filter_other"),
                        label = { Text("Other", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 4. Paginated History List
        if (showingSmsTab) {
            if (filteredSms.isEmpty()) {
                EmptyStateNotice(
                    if (smsLogs.isEmpty()) {
                        "No SMS records saved locally yet.\nEnable Background Sync & SMS permission on the Child device, then tap 'Sync Now'."
                    } else {
                        "No SMS messages match your search or filter."
                    }
                )
            } else {
                val pagedSms = remember(filteredSms, visibleCount) { filteredSms.take(visibleCount) }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(pagedSms, key = { index, sms -> "${index}_${sms.id}" }) { _, sms ->
                        SmsHistoryCard(sms = sms, dateFormat = dateFormat)
                    }
                    if (pagedSms.size < filteredSms.size) {
                        item(key = "load_more_sms") {
                            LoadMoreButton(
                                shown = pagedSms.size,
                                total = filteredSms.size,
                                onLoadMore = { visibleCount += HISTORY_PAGE_SIZE }
                            )
                        }
                    }
                }
            }
        } else {
            if (filteredCalls.isEmpty()) {
                EmptyStateNotice(
                    if (callLogs.isEmpty()) {
                        "No Call Log records saved locally yet.\nEnable Background Sync & Call Log permission on the Child device, then tap 'Sync Now'."
                    } else {
                        "No call records match your search or filter."
                    }
                )
            } else {
                val pagedCalls = remember(filteredCalls, visibleCount) { filteredCalls.take(visibleCount) }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(pagedCalls, key = { index, call -> "${index}_${call.id}" }) { _, call ->
                        CallHistoryCard(call = call, dateFormat = dateFormat)
                    }
                    if (pagedCalls.size < filteredCalls.size) {
                        item(key = "load_more_calls") {
                            LoadMoreButton(
                                shown = pagedCalls.size,
                                total = filteredCalls.size,
                                onLoadMore = { visibleCount += HISTORY_PAGE_SIZE }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmsHistoryCard(sms: SmsLog, dateFormat: SimpleDateFormat) {
    val isSent = sms.type.equals("SENT", ignoreCase = true) || sms.type.equals("OUTBOX", ignoreCase = true)
    val badgeColor = when {
        sms.type.equals("FAILED", ignoreCase = true) -> MaterialTheme.colorScheme.error
        isSent -> Color(0xFF1976D2)
        else -> Color(0xFF2E7D32)
    }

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
                        imageVector = if (isSent) Icons.Filled.Send else Icons.Filled.Chat,
                        contentDescription = sms.type,
                        tint = badgeColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = sms.sender.ifBlank { "Unknown" },
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = sms.type.uppercase(Locale.getDefault()),
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = sms.body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = dateFormat.format(Date(sms.timestamp)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CallHistoryCard(call: CallLogEntry, dateFormat: SimpleDateFormat) {
    val upperType = call.type.uppercase(Locale.getDefault())
    val callBadgeColor = when (upperType) {
        "MISSED", "REJECTED", "BLOCKED" -> MaterialTheme.colorScheme.error
        "INCOMING" -> Color(0xFF2E7D32)
        "OUTGOING" -> Color(0xFF1976D2)
        else -> MaterialTheme.colorScheme.secondary
    }
    val callIcon = when (upperType) {
        "MISSED", "REJECTED", "BLOCKED" -> Icons.Filled.CallMissed
        "INCOMING" -> Icons.Filled.CallReceived
        "OUTGOING" -> Icons.Filled.CallMade
        else -> Icons.Filled.Call
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = callIcon,
                contentDescription = upperType,
                tint = callBadgeColor,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = call.name.ifBlank { call.number.ifBlank { "Unknown" } },
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = callBadgeColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = upperType,
                            color = callBadgeColor,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (call.name.isNotBlank() && call.name != call.number) {
                    Text(
                        text = call.number,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val durationText = if (upperType == "MISSED" && call.duration <= 0L) {
                        "Missed"
                    } else {
                        formatCallDuration(call.duration)
                    }
                    Text("Duration: $durationText", style = MaterialTheme.typography.labelSmall)
                    Text(
                        text = dateFormat.format(Date(call.timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineWarningPill(text: String, isError: Boolean) {
    Surface(
        color = if (isError) MaterialTheme.colorScheme.errorContainer else Color(0xFFFFF3E0),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else Color(0xFFE65100),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun LoadMoreButton(shown: Int, total: Int, onLoadMore: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        OutlinedButton(
            onClick = onLoadMore,
            modifier = Modifier.testTag("parent_history_load_more_button")
        ) {
            Text("Load More (Showing $shown of $total)", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun StatusStripBanner(message: String, isLoading: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(message, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun SectionRefreshHeader(
    title: String,
    count: Int,
    buttonText: String,
    isRefreshing: Boolean,
    onRefresh: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            Text(
                if (count > 0) "Showing $count records" else "Tap refresh to fetch",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        FilledTonalButton(
            onClick = onRefresh,
            enabled = !isRefreshing,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(buttonText, style = MaterialTheme.typography.labelSmall)
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
}

@Composable
internal fun EmptyStateNotice(message: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatCallDuration(seconds: Long): String {
    return when {
        seconds >= 3600 -> {
            val hrs = seconds / 3600
            val mins = (seconds % 3600) / 60
            val remSec = seconds % 60
            "${hrs}h ${mins}m ${remSec}s"
        }
        seconds >= 60 -> {
            val mins = seconds / 60
            val remSec = seconds % 60
            "${mins}m ${remSec}s"
        }
        seconds > 0 -> "${seconds}s"
        else -> "0s"
    }
}

@Composable
internal fun P2pAppUsageTab(
    childId: String,
    repository: ParentalSafetyRepository,
    dateFormat: SimpleDateFormat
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

    val client = remember(childId, repository, appHub) {
        appHub?.getOrCreateClient(childId, parentId)
            ?: ParentP2pFileClient(
                context = context,
                childId = childId,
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
    val blockedStatusMsg by client.blockedAppsStatusMessage.collectAsState()

    var showAllInstalled by remember { mutableStateOf(false) }

    val allApps = payload?.apps ?: emptyList()
    val usedTodayApps = remember(allApps) { allApps.filter { it.usageTimeMs > 0L } }
    val launchableApps = remember(allApps) { allApps.filter { it.isLaunchable || !it.isSystemApp || it.usageTimeMs > 0L || it.isBlocked } }
    val displayedApps = if (showAllInstalled) launchableApps else usedTodayApps
    val blockedPackages = payload?.blockedPackages ?: emptyList()

    fun toggleBlockFromUsage(pkg: String, shouldBlock: Boolean) {
        val updated = blockedPackages.toMutableList()
        if (shouldBlock) {
            if (!updated.contains(pkg)) updated.add(pkg)
        } else {
            updated.remove(pkg)
        }
        client.updateBlockedAppsP2p(updated)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header + Refresh
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Today's Screen Time", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = blockedStatusMsg ?: connectionState.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (connectionState) {
                        P2pConnectionState.CONNECTED_DIRECT -> MaterialTheme.colorScheme.primary
                        P2pConnectionState.CONNECTION_FAILED,
                        P2pConnectionState.CHILD_OFFLINE -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            FilledTonalButton(
                onClick = {
                    if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
                        client.requestAppsAndUsage(force = true)
                    } else {
                        client.connect(isManualRetry = true)
                    }
                },
                enabled = !isLoading,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    if (connectionState == P2pConnectionState.CONNECTED_DIRECT) "Refresh" else "Reconnect",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        when {
            payload == null && (connectionState == P2pConnectionState.CONNECTING ||
                connectionState == P2pConnectionState.RECONNECTING) -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                        Text(connectionState.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            connectionDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            payload == null && (connectionState == P2pConnectionState.CHILD_OFFLINE ||
                connectionState == P2pConnectionState.CONNECTION_FAILED) -> {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = if (connectionState == P2pConnectionState.CHILD_OFFLINE) Icons.Filled.CloudOff else Icons.Filled.WifiOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(connectionState.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        Text(
                            connectionDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Button(onClick = { client.connect(isManualRetry = true) }) {
                            Text("Reconnect P2P")
                        }
                    }
                }
            }

            isLoading && payload == null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(30.dp))
                        Text("Fetching today's screen time via Direct P2P...", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            errorMsg != null && payload == null -> {
                EmptyStateNotice(errorMsg ?: "Unable to fetch app usage over P2P.")
            }

            payload != null -> {
                val data = payload!!

                // Total Phone Screen Time Summary Card
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (data.usagePermissionGranted) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        }
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (data.usagePermissionGranted) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "Phone Used Today",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    )
                                    Text(
                                        text = com.example.util.AppUsageHelper.formatDurationMs(data.totalScreenTimeMs),
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = "${usedTodayApps.size} apps used",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = "${launchableApps.size} installed • ${blockedPackages.size} blocked",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Usage Access OFF on Child Device",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Child phone me app kholein -> 'App Usage & Screen Time Access' ke aage Allow dabayein -> Usage Access ON karein, phir Refresh karein.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Toggle between Used Today & All Installed Apps
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !showAllInstalled,
                        onClick = { showAllInstalled = false },
                        label = { Text("Used Today (${usedTodayApps.size})", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilterChip(
                        selected = showAllInstalled,
                        onClick = { showAllInstalled = true },
                        label = { Text("All Installed (${launchableApps.size})", style = MaterialTheme.typography.labelSmall) }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (displayedApps.isEmpty()) {
                    EmptyStateNotice(
                        if (!data.usagePermissionGranted && !showAllInstalled) {
                            "Enable Usage Access on the Child device to see per-app screen time, or tap 'All Installed' above to view installed apps."
                        } else {
                            "No app foreground usage recorded today yet."
                        }
                    )
                } else {
                    val maxMs = remember(displayedApps) {
                        displayedApps.maxOfOrNull { it.usageTimeMs } ?: 1L
                    }.coerceAtLeast(1L)
                    val totalMs = data.totalScreenTimeMs.coerceAtLeast(1L)

                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(displayedApps, key = { index, app -> "${index}_${app.packageName}" }) { _, app ->
                            val barProgress = (app.usageTimeMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
                            val pctOfTotal = if (data.totalScreenTimeMs > 0L && app.usageTimeMs > 0L) {
                                ((app.usageTimeMs * 100L) / totalMs).toInt().coerceIn(1, 100)
                            } else 0

                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (app.isBlocked) {
                                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    }
                                ),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = app.appName,
                                                fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1
                                            )
                                            Text(
                                                text = app.packageName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text(
                                                text = if (pctOfTotal > 0) "${app.formattedDuration} ($pctOfTotal%)" else app.formattedDuration,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }

                                    if (app.usageTimeMs > 0L) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        LinearProgressIndicator(
                                            progress = { barProgress },
                                            modifier = Modifier.fillMaxWidth().height(5.dp),
                                            color = MaterialTheme.colorScheme.primary,
                                            trackColor = MaterialTheme.colorScheme.surface
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (app.lastTimeUsed > 0L) {
                                                "Last active: ${dateFormat.format(Date(app.lastTimeUsed))}"
                                            } else {
                                                "Not opened today"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 11.sp
                                        )
                                        TextButton(
                                            onClick = { toggleBlockFromUsage(app.packageName, !app.isBlocked) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                text = if (app.isBlocked) "Unblock" else "Block",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = if (app.isBlocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                            )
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
}
