package com.example.ui.parent

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.repository.ParentalSafetyRepository
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pDownloadState
import com.example.p2p.P2pDownloadStatus
import com.example.p2p.P2pFileItem
import com.example.p2p.ParentP2pFileClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteFileExplorerDialog(
    childId: String,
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

    val client = remember(childId, repository, appHub) {
        appHub?.getOrCreateClient(childId, parentId)
            ?: ParentP2pFileClient(
                context = context,
                childId = childId,
                parentId = parentId,
                repository = repository
            )
    }

    val connectionState by client.connectionState.collectAsState()

    LaunchedEffect(client) {
        client.ensureConnected()
    }

    LaunchedEffect(client, connectionState) {
        if (connectionState == P2pConnectionState.CONNECTED_DIRECT) {
            client.refresh()
        }
    }

    DisposableEffect(client, appHub) {
        onDispose {
            if (appHub == null) {
                client.close()
            } else {
                val dl = client.activeDownload.value?.status
                if (dl == P2pDownloadStatus.REQUESTING || dl == P2pDownloadStatus.TRANSFERRING) {
                    client.cancelDownload()
                }
            }
        }
    }

    val connectionDetail by client.connectionDetail.collectAsState()
    val currentPath by client.currentPath.collectAsState()
    val parentPath by client.parentPath.collectAsState()
    val rootPath by client.rootPath.collectAsState()
    val entries by client.entries.collectAsState()
    val isLoadingDir by client.isLoadingDir.collectAsState()
    val isLoadingMore by client.isLoadingMore.collectAsState()
    val hasMorePages by client.hasMorePages.collectAsState()
    val totalItemCount by client.totalItemCount.collectAsState()
    val directoryError by client.directoryError.collectAsState()
    val permissionDenied by client.permissionDenied.collectAsState()
    val activeDownload by client.activeDownload.collectAsState()

    var searchQuery by remember { mutableStateOf("") }

    val filteredEntries = remember(entries, searchQuery) {
        if (searchQuery.isBlank()) {
            entries
        } else {
            val q = searchQuery.trim()
            entries.filter { it.name.contains(q, ignoreCase = true) }
        }
    }

    val displayBreadcrumb = remember(currentPath, rootPath) {
        when {
            currentPath.isBlank() -> "Shared Storage"
            rootPath.isNotBlank() && currentPath == rootPath -> "Shared Storage"
            rootPath.isNotBlank() && currentPath.startsWith("$rootPath/") ->
                "Shared Storage / " + currentPath.removePrefix("$rootPath/").replace("/", " / ")
            else -> currentPath
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        BackHandler(enabled = true) {
            if (connectionState == P2pConnectionState.CONNECTED_DIRECT && parentPath != null) {
                searchQuery = ""
                client.navigateUp()
            } else {
                onDismiss()
            }
        }

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .testTag("remote_file_explorer_dialog"),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Remote File Explorer",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = connectionState.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = when (connectionState) {
                                    P2pConnectionState.CONNECTED_DIRECT -> MaterialTheme.colorScheme.primary
                                    P2pConnectionState.CONNECTION_FAILED,
                                    P2pConnectionState.CHILD_OFFLINE -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (connectionState == P2pConnectionState.CONNECTED_DIRECT && parentPath != null) {
                                    searchQuery = ""
                                    client.navigateUp()
                                } else {
                                    onDismiss()
                                }
                            },
                            modifier = Modifier.testTag("p2p_files_back_button")
                        ) {
                            Icon(
                                imageVector = if (connectionState == P2pConnectionState.CONNECTED_DIRECT && parentPath != null) {
                                    Icons.AutoMirrored.Filled.ArrowBack
                                } else {
                                    Icons.Filled.Close
                                },
                                contentDescription = if (parentPath != null) "Navigate up" else "Close file explorer"
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                searchQuery = ""
                                client.refresh()
                            },
                            modifier = Modifier.testTag("p2p_files_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Refresh or reconnect"
                            )
                        }
                        if (connectionState == P2pConnectionState.CONNECTED_DIRECT && parentPath != null) {
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("p2p_files_close_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Close explorer"
                                )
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
                ConnectionStatusBanner(
                    state = connectionState,
                    detail = connectionDetail,
                    onReconnect = { client.connect(isManualRetry = true) }
                )

                activeDownload?.let { downloadState ->
                    DownloadProgressCard(
                        download = downloadState,
                        onCancel = { client.cancelDownload() },
                        onRetry = { client.retryDownload() },
                        onDismiss = { client.dismissCompletedDownload() },
                        onOpen = { openDownloadedFile(context, downloadState) },
                        onShare = { shareDownloadedFile(context, downloadState) }
                    )
                }

                when (connectionState) {
                    P2pConnectionState.CONNECTING,
                    P2pConnectionState.RECONNECTING -> {
                        P2pStateMessagePane(
                            icon = null,
                            showSpinner = true,
                            title = connectionState.label,
                            message = connectionDetail,
                            actionLabel = null,
                            onAction = null
                        )
                    }

                    P2pConnectionState.CHILD_OFFLINE -> {
                        P2pStateMessagePane(
                            icon = Icons.Filled.CloudOff,
                            showSpinner = false,
                            title = P2pConnectionState.CHILD_OFFLINE.label,
                            message = connectionDetail,
                            actionLabel = "Try Connecting Again",
                            onAction = { client.connect(isManualRetry = true) }
                        )
                    }

                    P2pConnectionState.CONNECTION_FAILED -> {
                        P2pStateMessagePane(
                            icon = Icons.Filled.WifiOff,
                            showSpinner = false,
                            title = P2pConnectionState.CONNECTION_FAILED.label,
                            message = connectionDetail,
                            actionLabel = "Reconnect Direct P2P",
                            onAction = { client.connect(isManualRetry = true) }
                        )
                    }

                    P2pConnectionState.CONNECTED_DIRECT -> {
                        // Breadcrumb + folder count bar
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.FolderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = displayBreadcrumb,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (totalItemCount > 0) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${entries.size}/$totalItemCount",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        // Filter input when folder has entries
                        if (!permissionDenied && directoryError == null && entries.isNotEmpty()) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("Filter items in this folder...") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Search, contentDescription = null)
                                },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(Icons.Filled.Close, contentDescription = "Clear filter")
                                        }
                                    }
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .testTag("p2p_files_search_input")
                            )
                        }

                        when {
                            isLoadingDir && entries.isEmpty() -> {
                                P2pStateMessagePane(
                                    icon = null,
                                    showSpinner = true,
                                    title = "Loading Folder",
                                    message = "Fetching directory metadata directly from child device over WebRTC DataChannel...",
                                    actionLabel = null,
                                    onAction = null
                                )
                            }

                            permissionDenied -> {
                                P2pStateMessagePane(
                                    icon = Icons.Filled.Lock,
                                    showSpinner = false,
                                    title = "Storage Permission Denied on Child",
                                    message = directoryError
                                        ?: "Storage access is not granted or was revoked on the Child device. Open the Child app and allow Shared Storage Access, then tap Refresh.",
                                    actionLabel = "Refresh After Granting",
                                    onAction = { client.refresh() }
                                )
                            }

                            directoryError != null -> {
                                P2pStateMessagePane(
                                    icon = Icons.Filled.ErrorOutline,
                                    showSpinner = false,
                                    title = "Unable to Open Folder",
                                    message = directoryError ?: "Directory listing failed.",
                                    actionLabel = if (parentPath != null) "Go Up One Folder" else "Retry",
                                    onAction = {
                                        if (parentPath != null) {
                                            client.navigateUp()
                                        } else {
                                            client.refresh()
                                        }
                                    }
                                )
                            }

                            filteredEntries.isEmpty() -> {
                                P2pStateMessagePane(
                                    icon = Icons.Filled.FolderOff,
                                    showSpinner = false,
                                    title = if (searchQuery.isNotBlank()) "No Matching Files" else "Empty Folder",
                                    message = if (searchQuery.isNotBlank()) {
                                        "No items in this folder match \"$searchQuery\"."
                                    } else {
                                        "This folder on the Child device contains no visible files or subfolders."
                                    },
                                    actionLabel = if (searchQuery.isNotBlank()) "Clear Filter" else "Refresh",
                                    onAction = {
                                        if (searchQuery.isNotBlank()) searchQuery = "" else client.refresh()
                                    }
                                )
                            }

                            else -> {
                                LazyColumn(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .testTag("p2p_files_list"),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(filteredEntries, key = { it.path }) { item ->
                                        P2pFileRow(
                                            item = item,
                                            isDownloadingThis = activeDownload?.item?.path == item.path &&
                                                (activeDownload?.status == P2pDownloadStatus.REQUESTING ||
                                                    activeDownload?.status == P2pDownloadStatus.TRANSFERRING ||
                                                    activeDownload?.status == P2pDownloadStatus.VERIFYING),
                                            onOpenFolder = {
                                                searchQuery = ""
                                                client.browseDirectory(item.path, page = 0, append = false)
                                            },
                                            onDownload = {
                                                client.downloadFile(item)
                                            }
                                        )
                                    }

                                    if (hasMorePages) {
                                        item(key = "load_more_footer") {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 12.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (isLoadingMore) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                    ) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(20.dp),
                                                            strokeWidth = 2.dp
                                                        )
                                                        Text(
                                                            text = "Loading next page...",
                                                            style = MaterialTheme.typography.bodySmall
                                                        )
                                                    }
                                                } else {
                                                    FilledTonalButton(
                                                        onClick = { client.loadNextPage() },
                                                        modifier = Modifier.testTag("p2p_files_load_more_button")
                                                    ) {
                                                        Text("Load More (${entries.size} of $totalItemCount loaded)")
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
        }
    }
}

@Composable
private fun ConnectionStatusBanner(
    state: P2pConnectionState,
    detail: String,
    onReconnect: () -> Unit
) {
    val containerColor = when (state) {
        P2pConnectionState.CONNECTED_DIRECT -> MaterialTheme.colorScheme.primaryContainer
        P2pConnectionState.CONNECTING,
        P2pConnectionState.RECONNECTING -> MaterialTheme.colorScheme.secondaryContainer
        P2pConnectionState.CONNECTION_FAILED,
        P2pConnectionState.CHILD_OFFLINE -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when (state) {
        P2pConnectionState.CONNECTED_DIRECT -> MaterialTheme.colorScheme.onPrimaryContainer
        P2pConnectionState.CONNECTING,
        P2pConnectionState.RECONNECTING -> MaterialTheme.colorScheme.onSecondaryContainer
        P2pConnectionState.CONNECTION_FAILED,
        P2pConnectionState.CHILD_OFFLINE -> MaterialTheme.colorScheme.onErrorContainer
    }

    Surface(
        color = containerColor,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("p2p_connection_status_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = when (state) {
                    P2pConnectionState.CONNECTED_DIRECT -> Color(0xFF2E7D32)
                    P2pConnectionState.CONNECTING,
                    P2pConnectionState.RECONNECTING -> Color(0xFFEF6C00)
                    else -> MaterialTheme.colorScheme.error
                },
                modifier = Modifier.size(10.dp)
            ) {}
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = contentColor
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.9f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (state == P2pConnectionState.CONNECTION_FAILED || state == P2pConnectionState.CHILD_OFFLINE) {
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(
                    onClick = onReconnect,
                    modifier = Modifier.testTag("p2p_banner_reconnect_button")
                ) {
                    Text("Retry", color = contentColor, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun DownloadProgressCard(
    download: P2pDownloadState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit
) {
    val progress = remember(download.receivedBytes, download.totalBytes, download.status) {
        when {
            download.status == P2pDownloadStatus.COMPLETED -> 1f
            download.totalBytes > 0L -> (download.receivedBytes.toFloat() / download.totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
    }
    val percent = (progress * 100).toInt()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("p2p_download_progress_card"),
        colors = CardDefaults.cardColors(
            containerColor = when (download.status) {
                P2pDownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                P2pDownloadStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when (download.status) {
                        P2pDownloadStatus.COMPLETED -> Icons.Filled.CheckCircle
                        P2pDownloadStatus.FAILED -> Icons.Filled.ErrorOutline
                        P2pDownloadStatus.CANCELLED -> Icons.Filled.Cancel
                        else -> Icons.Filled.Download
                    },
                    contentDescription = null,
                    tint = when (download.status) {
                        P2pDownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primary
                        P2pDownloadStatus.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = download.item.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when (download.status) {
                        P2pDownloadStatus.REQUESTING -> "Requesting file from Child via DataChannel..."
                        P2pDownloadStatus.TRANSFERRING ->
                            "$percent% • ${formatFileSize(download.receivedBytes)} / ${formatFileSize(download.totalBytes)} (chunk ${download.receivedChunks}/${download.totalChunks})"
                        P2pDownloadStatus.VERIFYING -> "Verifying file size & SHA-256 checksum..."
                        P2pDownloadStatus.COMPLETED ->
                            "Verified & saved to ${download.savedResult?.displayLocation ?: "Downloads/ParentalSafety"}"
                        P2pDownloadStatus.FAILED -> download.errorMessage ?: "Download failed."
                        P2pDownloadStatus.CANCELLED -> "Download cancelled."
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (download.status == P2pDownloadStatus.COMPLETED ||
                    download.status == P2pDownloadStatus.FAILED ||
                    download.status == P2pDownloadStatus.CANCELLED
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss download card")
                    }
                }
            }

            if (download.status == P2pDownloadStatus.REQUESTING || download.status == P2pDownloadStatus.VERIFYING) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (download.status == P2pDownloadStatus.TRANSFERRING) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (download.status) {
                    P2pDownloadStatus.REQUESTING,
                    P2pDownloadStatus.TRANSFERRING -> {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.testTag("p2p_download_cancel_button")
                        ) {
                            Text("Cancel")
                        }
                    }

                    P2pDownloadStatus.FAILED,
                    P2pDownloadStatus.CANCELLED -> {
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.testTag("p2p_download_retry_button")
                        ) {
                            Text("Retry Download")
                        }
                    }

                    P2pDownloadStatus.COMPLETED -> {
                        OutlinedButton(
                            onClick = onShare,
                            modifier = Modifier.testTag("p2p_download_share_button")
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Share")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onOpen,
                            modifier = Modifier.testTag("p2p_download_open_button")
                        ) {
                            Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open")
                        }
                    }

                    P2pDownloadStatus.VERIFYING -> {}
                }
            }
        }
    }
}

@Composable
private fun P2pFileRow(
    item: P2pFileItem,
    isDownloadingThis: Boolean,
    onOpenFolder: () -> Unit,
    onDownload: () -> Unit
) {
    val icon: ImageVector = when {
        item.isDirectory -> Icons.Filled.Folder
        item.mimeType.startsWith("image/") -> Icons.Filled.Image
        item.mimeType.startsWith("video/") -> Icons.Filled.VideoFile
        item.mimeType.startsWith("audio/") -> Icons.Filled.AudioFile
        item.mimeType == "application/pdf" -> Icons.Filled.PictureAsPdf
        item.mimeType.startsWith("text/") -> Icons.Filled.Description
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }

    val iconTint = when {
        item.isDirectory -> MaterialTheme.colorScheme.primary
        item.mimeType.startsWith("image/") -> Color(0xFF00897B)
        item.mimeType.startsWith("video/") -> Color(0xFFE65100)
        item.mimeType.startsWith("audio/") -> Color(0xFF6A1B9A)
        item.mimeType == "application/pdf" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                if (item.isDirectory) onOpenFolder() else onDownload()
            },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = iconTint.copy(alpha = 0.14f),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = if (item.isDirectory) "Folder" else item.mimeType,
                        tint = iconTint,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                val metaLine = if (item.isDirectory) {
                    "Folder • ${formatTimestamp(item.lastModified)}"
                } else {
                    "${formatFileSize(item.sizeBytes)} • ${shortMimeLabel(item.mimeType)} • ${formatTimestamp(item.lastModified)}"
                }
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!item.isDirectory) {
                Spacer(modifier = Modifier.width(8.dp))
                if (isDownloadingThis) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp
                    )
                } else {
                    IconButton(
                        onClick = onDownload,
                        modifier = Modifier.testTag("p2p_download_item_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = "Download ${item.name}",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun P2pStateMessagePane(
    icon: ImageVector?,
    showSpinner: Boolean,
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
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(52.dp)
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
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onAction,
                    modifier = Modifier.testTag("p2p_state_action_button")
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

private fun openDownloadedFile(context: Context, download: P2pDownloadState) {
    val saved = download.savedResult ?: return
    val mime = download.item.mimeType.ifBlank { "*/*" }
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(saved.uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Open ${saved.fileName}"))
    } catch (_: Exception) {
        Toast.makeText(
            context,
            "Saved to ${saved.displayLocation} (no viewer app found for $mime)",
            Toast.LENGTH_LONG
        ).show()
    }
}

private fun shareDownloadedFile(context: Context, download: P2pDownloadState) {
    val saved = download.savedResult ?: return
    val mime = download.item.mimeType.ifBlank { "*/*" }
    try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, saved.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share ${saved.fileName}"))
    } catch (_: Exception) {
        Toast.makeText(context, "Unable to open share sheet.", Toast.LENGTH_SHORT).show()
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

private fun formatTimestamp(ts: Long): String {
    if (ts <= 0L) return ""
    return try {
        SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(ts))
    } catch (_: Exception) {
        ""
    }
}

private fun shortMimeLabel(mime: String): String {
    return when {
        mime.startsWith("image/") -> mime.removePrefix("image/").uppercase(Locale.US)
        mime.startsWith("video/") -> mime.removePrefix("video/").uppercase(Locale.US)
        mime.startsWith("audio/") -> mime.removePrefix("audio/").uppercase(Locale.US)
        mime == "application/pdf" -> "PDF"
        mime == "application/vnd.android.package-archive" -> "APK"
        mime.startsWith("text/") -> "TEXT"
        else -> "FILE"
    }
}
