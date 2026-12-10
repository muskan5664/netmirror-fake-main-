package com.example.ui.parent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Child
import com.example.data.repository.ParentalSafetyRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DowntimeScheduleDialog(
    child: Child,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, startH: Int, startM: Int, endH: Int, endM: Int) -> Unit
) {
    var enabled by remember { mutableStateOf(child.downtimeEnabled) }
    var startHour by remember { mutableIntStateOf(child.downtimeStartHour) }
    var endHour by remember { mutableIntStateOf(child.downtimeEndHour) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Downtime Schedule", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Automatically pause apps on ${child.name.ifEmpty { "Child Device" }} during sleep or study hours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Enable Downtime", fontWeight = FontWeight.SemiBold)
                        Switch(
                            checked = enabled,
                            onCheckedChange = { enabled = it },
                            modifier = Modifier.testTag("downtime_enable_switch")
                        )
                    }
                }

                // Start Hour Picker Row
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Start Time", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(String.format(Locale.getDefault(), "%02d:00", startHour), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilledTonalIconButton(onClick = { startHour = (startHour + 23) % 24 }) {
                                Icon(Icons.Filled.Remove, contentDescription = "Decrease Start Hour")
                            }
                            FilledTonalIconButton(onClick = { startHour = (startHour + 1) % 24 }) {
                                Icon(Icons.Filled.Add, contentDescription = "Increase Start Hour")
                            }
                        }
                    }
                }

                // End Hour Picker Row
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("End Time", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(String.format(Locale.getDefault(), "%02d:00", endHour), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilledTonalIconButton(onClick = { endHour = (endHour + 23) % 24 }) {
                                Icon(Icons.Filled.Remove, contentDescription = "Decrease End Hour")
                            }
                            FilledTonalIconButton(onClick = { endHour = (endHour + 1) % 24 }) {
                                Icon(Icons.Filled.Add, contentDescription = "Increase End Hour")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(enabled, startHour, 0, endHour, 0) },
                modifier = Modifier.testTag("save_downtime_button")
            ) {
                Text("Save Schedule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun SocialContentDetectionDialog(
    child: Child,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit,
    onSaveKeywords: (List<String>) -> Unit
) {
    val notifLogsFlow = remember(child.id) { repository.getNotificationLogs(child.id) }
    val smsLogsFlow = remember(child.id) { repository.getSmsLogs(child.id) }
    val notifLogs by notifLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val smsLogs by smsLogsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var keywords by remember(child.socialKeywords) { mutableStateOf(child.socialKeywords) }
    var newKeyword by remember { mutableStateOf("") }
    val dateFormat = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

    val flaggedAlerts = remember(notifLogs, smsLogs, keywords) {
        if (keywords.isEmpty()) emptyList()
        else {
            val notifMatches = notifLogs.mapNotNull { log ->
                val hit = keywords.firstOrNull { kw ->
                    log.title.contains(kw, ignoreCase = true) || log.text.contains(kw, ignoreCase = true)
                }
                hit?.let {
                    Triple("Notification • ${log.packageName.substringAfterLast('.')}", "${log.title}: ${log.text}", Pair(it, log.timestamp))
                }
            }
            val smsMatches = smsLogs.mapNotNull { sms ->
                val hit = keywords.firstOrNull { kw -> sms.body.contains(kw, ignoreCase = true) }
                hit?.let {
                    Triple("SMS • ${sms.sender}", sms.body, Pair(it, sms.timestamp))
                }
            }
            (notifMatches + smsMatches).sortedByDescending { it.third.second }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Visibility, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Social Content Detection", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Scan child's social notifications & SMS for sensitive keywords.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = newKeyword,
                        onValueChange = { newKeyword = it },
                        placeholder = { Text("Add keyword...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val clean = newKeyword.trim().lowercase()
                            if (clean.isNotEmpty() && !keywords.contains(clean)) {
                                val updated = keywords + clean
                                keywords = updated
                                onSaveKeywords(updated)
                                newKeyword = ""
                            }
                        },
                        modifier = Modifier.testTag("add_keyword_button")
                    ) {
                        Text("Add")
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(keywords) { kw ->
                        InputChip(
                            selected = true,
                            onClick = {
                                val updated = keywords.filter { it != kw }
                                keywords = updated
                                onSaveKeywords(updated)
                            },
                            label = { Text(kw) },
                            trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "Remove $kw", modifier = Modifier.size(14.dp)) }
                        )
                    }
                }

                HorizontalDivider()

                Text(
                    text = "Flagged Alerts (${flaggedAlerts.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (flaggedAlerts.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )

                if (flaggedAlerts.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "No sensitive keywords detected in synced messages or social notifications.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(flaggedAlerts) { (source, content, meta) ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(source, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                        Text("Matched: ${meta.first}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(content, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                                    Text(dateFormat.format(Date(meta.second)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
fun WebsiteRestrictionsDialog(
    child: Child,
    onDismiss: () -> Unit,
    onSaveWebsites: (List<String>) -> Unit,
    onOpenBrowsingHistory: () -> Unit
) {
    var websites by remember(child.blockedWebsites) { mutableStateOf(child.blockedWebsites) }
    var domainInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Website Restrictions", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Block specific domains in Chrome and mobile browsers on ${child.name.ifEmpty { "Child Device" }}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = domainInput,
                        onValueChange = { domainInput = it },
                        placeholder = { Text("e.g. youtube.com") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val clean = domainInput.trim().lowercase().removePrefix("https://").removePrefix("http://").removePrefix("www.")
                            if (clean.isNotEmpty() && !websites.contains(clean)) {
                                val updated = websites + clean
                                websites = updated
                                onSaveWebsites(updated)
                                domainInput = ""
                            }
                        },
                        modifier = Modifier.testTag("add_blocked_website_button")
                    ) {
                        Text("Block")
                    }
                }

                if (websites.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("No blocked websites configured yet.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(websites) { domain ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Block, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(domain, fontWeight = FontWeight.Medium)
                                    }
                                    IconButton(onClick = {
                                        val updated = websites.filter { it != domain }
                                        websites = updated
                                        onSaveWebsites(updated)
                                    }) {
                                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Remove $domain", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenBrowsingHistory()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("View Browsing History")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
fun DrivingDetectionDialog(
    child: Child,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, speedLimitKmh: Int) -> Unit
) {
    var enabled by remember { mutableStateOf(child.drivingAlertEnabled) }
    var speedLimit by remember { mutableFloatStateOf(child.drivingSpeedLimitKmh.toFloat().coerceIn(40f, 140f)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.DirectionsCar, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Driving Detection", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Last Reported GPS Speed", style = MaterialTheme.typography.labelMedium)
                            Text(
                                "${child.lastSpeedKmh.toInt()} km/h",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (child.lastSpeedKmh > speedLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                        Icon(Icons.Filled.Speed, contentDescription = null, modifier = Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Enable High-Speed Alerts", fontWeight = FontWeight.SemiBold)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }

                Text("Speed Alert Threshold: ${speedLimit.toInt()} km/h", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Slider(
                    value = speedLimit,
                    onValueChange = { speedLimit = it },
                    valueRange = 40f..140f,
                    steps = 9
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(enabled, speedLimit.toInt()) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun RequiredPermissionsDialog(
    child: Child,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val orderedKeys = listOf("Location", "Camera", "Microphone", "Accessibility", "Notifications", "Usage Access", "Overlay")
    val statusMap = child.permissionStatus

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Required Permissions", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Live permission status reported by ${child.name.ifEmpty { "Child Device" }}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (statusMap.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Tap 'Sync Now' to fetch live permission status from child device.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    orderedKeys.forEach { perm ->
                        val granted = statusMap[perm] == true
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(perm, fontWeight = FontWeight.SemiBold)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (granted) Color(0xFF2E7D32) else Color(0xFFD32F2F))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (granted) "Enabled" else "Missing",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (granted) Color(0xFF2E7D32) else Color(0xFFD32F2F)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onRefresh) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Sync Now")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
