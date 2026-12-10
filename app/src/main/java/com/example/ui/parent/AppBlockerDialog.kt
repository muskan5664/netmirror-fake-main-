package com.example.ui.parent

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Child
import com.example.data.repository.ParentalSafetyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

data class AppChoice(
    val name: String,
    val packageName: String,
    val category: String = "App"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBlockerDialog(
    child: Child,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val blockedAppsList = remember { mutableStateOf(child.blockedApps.toMutableList()) }
    val appUsageFlow = remember(child.id) { repository.getAppUsage(child.id) }
    val detectedAppUsage by appUsageFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var searchQuery by remember { mutableStateOf("") }
    var showCustomInput by remember { mutableStateOf(false) }
    var customPackageInput by remember { mutableStateOf("") }

    LaunchedEffect(child.id) {
        kotlinx.coroutines.delay(900L)
        if (detectedAppUsage.isEmpty()) {
            CoroutineScope(Dispatchers.IO).launch {
                repository.requestChildSync(child.id)
            }
        }
    }

    // Curated list of popular apps parents frequently want to block
    val defaultPopularApps = remember {
        listOf(
            AppChoice("WhatsApp", "com.whatsapp", "Social"),
            AppChoice("YouTube", "com.google.android.youtube", "Video"),
            AppChoice("Instagram", "com.instagram.android", "Social"),
            AppChoice("Facebook", "com.facebook.katana", "Social"),
            AppChoice("TikTok", "com.zhiliaoapp.musically", "Short Video"),
            AppChoice("Free Fire", "com.dts.freefireth", "Game"),
            AppChoice("Free Fire MAX", "com.dts.freefiremax", "Game"),
            AppChoice("BGMI / PUBG", "com.pubg.imobile", "Game"),
            AppChoice("PUBG Mobile", "com.tencent.ig", "Game"),
            AppChoice("Snapchat", "com.snapchat.android", "Social"),
            AppChoice("Roblox", "com.roblox.client", "Game"),
            AppChoice("Google Chrome", "com.android.chrome", "Browser"),
            AppChoice("Netflix", "com.netflix.mediaclient", "Entertainment"),
            AppChoice("Telegram", "org.telegram.messenger", "Social"),
            AppChoice("X / Twitter", "com.twitter.android", "Social")
        )
    }

    // Combine detected apps from child device with popular apps list
    val allSelectableApps = remember(detectedAppUsage, defaultPopularApps) {
        val map = linkedMapOf<String, AppChoice>()
        // Add detected apps first
        detectedAppUsage.forEach { usage ->
            if (usage.packageName.isNotBlank()) {
                val displayName = usage.appName.ifBlank { usage.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() } }
                map[usage.packageName] = AppChoice(displayName, usage.packageName, "Detected on Device")
            }
        }
        // Add popular apps
        defaultPopularApps.forEach { pop ->
            if (!map.containsKey(pop.packageName)) {
                map[pop.packageName] = pop
            }
        }
        map.values.toList()
    }

    val filteredApps = remember(allSelectableApps, searchQuery) {
        if (searchQuery.isBlank()) allSelectableApps
        else allSelectableApps.filter {
            it.name.contains(searchQuery, ignoreCase = true) ||
            it.packageName.contains(searchQuery, ignoreCase = true) ||
            it.category.contains(searchQuery, ignoreCase = true)
        }
    }

    fun toggleAppBlock(pkg: String, shouldBlock: Boolean) {
        val current = blockedAppsList.value.toMutableList()
        if (shouldBlock) {
            if (!current.contains(pkg)) current.add(pkg)
        } else {
            current.remove(pkg)
        }
        blockedAppsList.value = current
        val targetId = child.id
        CoroutineScope(Dispatchers.IO).launch {
            repository.updateBlockedApps(targetId, current)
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
                    Text("App Blocker", fontWeight = FontWeight.Bold)
                    Text(
                        "${blockedAppsList.value.size} apps blocked",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (blockedAppsList.value.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close")
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().height(440.dp)) {
                Text(
                    "Select any app below to instantly block it on child device (no typing needed):",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search apps (e.g. YouTube, Fire, Insta)...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredApps) { app ->
                        val isBlocked = blockedAppsList.value.contains(app.packageName)
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isBlocked) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (isBlocked) Icons.Filled.Block else Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = if (isBlocked) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            text = app.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${app.category} • ${if (isBlocked) "BLOCKED" else "Allowed"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isBlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Switch(
                                    checked = isBlocked,
                                    onCheckedChange = { toggleAppBlock(app.packageName, it) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = MaterialTheme.colorScheme.error,
                                        checkedTrackColor = MaterialTheme.colorScheme.errorContainer
                                    )
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Custom Package option toggle
                TextButton(
                    onClick = { showCustomInput = !showCustomInput },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Icon(
                        if (showCustomInput) Icons.Filled.ExpandLess else Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (showCustomInput) "Hide Manual Package Input" else "Add Other App Manually")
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
                            placeholder = { Text("package.name") },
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
                            enabled = customPackageInput.isNotBlank()
                        ) {
                            Text("Block")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}
