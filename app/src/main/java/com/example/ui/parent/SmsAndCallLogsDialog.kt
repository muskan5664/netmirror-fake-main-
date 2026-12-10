package com.example.ui.parent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AppUsageData
import com.example.data.model.CallLogEntry
import com.example.data.model.NotificationLog
import com.example.data.model.SmsLog
import com.example.data.model.WebHistory
import com.example.data.repository.ParentalSafetyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmsAndCallLogsDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    initialTab: Int = 1,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(initialTab) }
    val smsLogsFlow = remember(childId) { repository.getSmsLogs(childId) }
    val callLogsFlow = remember(childId) { repository.getCallLogs(childId) }
    val appUsageFlow = remember(childId) { repository.getAppUsage(childId) }
    val webHistoryFlow = remember(childId) { repository.getWebHistory(childId) }
    val notifLogsFlow = remember(childId) { repository.getNotificationLogs(childId) }

    val smsLogs by smsLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val callLogs by callLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val appUsage by appUsageFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val webHistory by webHistoryFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val notifLogs by notifLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val dateFormat = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }
    var isRefreshing by remember { mutableStateOf(false) }
    var refreshStatusMsg by remember { mutableStateOf<String?>(null) }

    fun triggerSectionRefresh(sectionName: String) {
        isRefreshing = true
        refreshStatusMsg = "Requesting $sectionName update from child device..."
        CoroutineScope(Dispatchers.IO).launch {
            try {
                repository.requestChildSync(childId)
                delay(1200L)
            } finally {
                isRefreshing = false
                refreshStatusMsg = "$sectionName refreshed! Showing latest records."
                delay(2000L)
                refreshStatusMsg = null
            }
        }
    }

    // Only auto-request sync if no cached logs exist yet (user can tap Refresh button anytime)
    LaunchedEffect(childId) {
        delay(900L)
        if (smsLogs.isEmpty() && callLogs.isEmpty() && appUsage.isEmpty() && notifLogs.isEmpty()) {
            triggerSectionRefresh("All Activity")
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Child Activity & Logs", fontWeight = FontWeight.Bold)
                    Text(
                        "Live telemetry from child device",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { triggerSectionRefresh("All Logs") },
                        enabled = !isRefreshing
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = "Sync All Now", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().height(480.dp)) {
                ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 0.dp) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("SMS (${smsLogs.size})") },
                        icon = { Icon(Icons.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Calls (${callLogs.size})") },
                        icon = { Icon(Icons.Filled.Call, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text("Usage (${appUsage.size})") },
                        icon = { Icon(Icons.Filled.Apps, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                        text = { Text("Notifs (${notifLogs.size})") },
                        icon = { Icon(Icons.Filled.Notifications, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    Tab(
                        selected = selectedTab == 4,
                        onClick = { selectedTab = 4 },
                        text = { Text("Web (${webHistory.size})") },
                        icon = { Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Refresh Status Banner
                if (refreshStatusMsg != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(refreshStatusMsg!!, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                when (selectedTab) {
                    // TAB 0: SMS Logs
                    0 -> {
                        SectionRefreshHeader(
                            title = "Recent SMS Logs",
                            count = smsLogs.size,
                            buttonText = "Refresh SMS",
                            isRefreshing = isRefreshing,
                            onRefresh = { triggerSectionRefresh("SMS Logs") }
                        )
                        if (smsLogs.isEmpty()) {
                            EmptyStateNotice("No SMS messages captured yet.\nTap 'Refresh SMS' above to sync latest 10+ messages.")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(smsLogs) { sms ->
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Filled.Chat, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(sms.sender, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                                }
                                                Text(dateFormat.format(Date(sms.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(sms.body, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // TAB 1: Calls
                    1 -> {
                        SectionRefreshHeader(
                            title = "Recent Call History",
                            count = callLogs.size,
                            buttonText = "Refresh Calls",
                            isRefreshing = isRefreshing,
                            onRefresh = { triggerSectionRefresh("Call Logs") }
                        )
                        if (callLogs.isEmpty()) {
                            EmptyStateNotice("No call logs received yet.\nTap 'Refresh Calls' above to pull the latest 10+ call logs from child phone.")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(callLogs) { call ->
                                    val isIncoming = call.type.equals("INCOMING", ignoreCase = true)
                                    val isMissed = call.type.equals("MISSED", ignoreCase = true)
                                    val callBadgeColor = when {
                                        isMissed -> MaterialTheme.colorScheme.error
                                        isIncoming -> Color(0xFF2E7D32)
                                        else -> Color(0xFF1976D2)
                                    }
                                    val callIcon = when {
                                        isMissed -> Icons.Filled.CallMissed
                                        isIncoming -> Icons.Filled.CallReceived
                                        else -> Icons.Filled.CallMade
                                    }

                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = callIcon,
                                                contentDescription = null,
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
                                                        text = call.name.ifEmpty { call.number },
                                                        fontWeight = FontWeight.Bold,
                                                        style = MaterialTheme.typography.bodyMedium
                                                    )
                                                    Surface(
                                                        color = callBadgeColor.copy(alpha = 0.15f),
                                                        shape = RoundedCornerShape(4.dp)
                                                    ) {
                                                        Text(
                                                            text = call.type.uppercase(),
                                                            color = callBadgeColor,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                                if (call.name.isNotEmpty() && call.name != call.number) {
                                                    Text(call.number, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    val durationText = if (isMissed) "Missed" else formatCallDuration(call.duration)
                                                    Text("Duration: $durationText", style = MaterialTheme.typography.labelSmall)
                                                    Text(dateFormat.format(Date(call.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // TAB 2: App Usage
                    2 -> {
                        SectionRefreshHeader(
                            title = "App Screen Time",
                            count = appUsage.size,
                            buttonText = "Refresh Usage",
                            isRefreshing = isRefreshing,
                            onRefresh = { triggerSectionRefresh("App Usage") }
                        )
                        if (appUsage.isEmpty()) {
                            EmptyStateNotice("No app usage tracked yet.\nTap 'Refresh Usage' to sync duration of apps used in last 24h.")
                        } else {
                            val maxMinutes = remember(appUsage) { appUsage.maxOfOrNull { it.timeInUseMinutes } ?: 1L }.coerceAtLeast(1L)
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(appUsage) { app ->
                                    val progress = (app.timeInUseMinutes.toFloat() / maxMinutes.toFloat()).coerceIn(0f, 1f)
                                    val formatted = if (app.formattedDuration.isNotEmpty()) app.formattedDuration else "${app.timeInUseMinutes}m"

                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                                    Icon(Icons.Filled.Apps, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Column {
                                                        Text(app.appName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                                        Text(app.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                                    }
                                                }
                                                Surface(
                                                    color = MaterialTheme.colorScheme.primaryContainer,
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Text(
                                                        text = formatted,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }

                                            Spacer(modifier = Modifier.height(8.dp))
                                            LinearProgressIndicator(
                                                progress = { progress },
                                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                                color = MaterialTheme.colorScheme.primary,
                                                trackColor = MaterialTheme.colorScheme.surface
                                            )

                                            if (app.lastTimeUsed > 0L) {
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = "Last active: ${dateFormat.format(Date(app.lastTimeUsed))}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // TAB 3: Notifications
                    3 -> {
                        SectionRefreshHeader(
                            title = "Captured Notifications",
                            count = notifLogs.size,
                            buttonText = "Refresh Notifs",
                            isRefreshing = isRefreshing,
                            onRefresh = { triggerSectionRefresh("Notifications") }
                        )
                        if (notifLogs.isEmpty()) {
                            EmptyStateNotice("No notifications captured yet.\nTap 'Refresh Notifs' to sync recent active alerts & incoming messages.")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(notifLogs) { notif ->
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Filled.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        text = notif.title.ifEmpty { notif.packageName },
                                                        fontWeight = FontWeight.Bold,
                                                        style = MaterialTheme.typography.bodyMedium
                                                    )
                                                }
                                                Text(dateFormat.format(Date(notif.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            if (notif.packageName.isNotEmpty()) {
                                                Text(notif.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
                                            }
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(notif.text, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // TAB 4: Web History
                    4 -> {
                        SectionRefreshHeader(
                            title = "Browsing History",
                            count = webHistory.size,
                            buttonText = "Refresh Web",
                            isRefreshing = isRefreshing,
                            onRefresh = { triggerSectionRefresh("Web History") }
                        )
                        if (webHistory.isEmpty()) {
                            EmptyStateNotice("No browsing history logged yet.\nTap 'Refresh Web' above to pull URLs opened by child.")
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(webHistory) { web ->
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Filled.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(web.url, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                            }
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(dateFormat.format(Date(web.timestamp)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun SectionRefreshHeader(
    title: String,
    count: Int,
    buttonText: String,
    isRefreshing: Boolean,
    onRefresh: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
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
private fun EmptyStateNotice(message: String) {
    Box(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatCallDuration(seconds: Long): String {
    return when {
        seconds >= 60 -> {
            val mins = seconds / 60
            val remSec = seconds % 60
            "${mins}m ${remSec}s"
        }
        seconds > 0 -> "${seconds}s"
        else -> "0s"
    }
}
