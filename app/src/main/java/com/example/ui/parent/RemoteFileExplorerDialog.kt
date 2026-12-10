package com.example.ui.parent

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.util.Base64
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.Child
import com.example.data.model.RemoteFileEntry
import com.example.data.repository.ParentalSafetyRepository
import com.example.util.FileScanHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteFileExplorerDialog(
    childId: String,
    repository: ParentalSafetyRepository,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val childInfoFlow = remember(childId) { repository.getChildInfo(childId) }
    val remoteFilesFlow = remember(childId) { repository.getRemoteFiles(childId) }
    val cloudBrowseFlow = remember(childId) { repository.observeDirectoryBrowse(childId) }
    val childInfo by childInfoFlow.collectAsStateWithLifecycle(initialValue = null)
    val remoteFiles by remoteFilesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val cloudBrowseResult by cloudBrowseFlow.collectAsStateWithLifecycle(initialValue = null)

    var currentPath by remember { mutableStateOf<String?>(null) } // null = Root overview
    var liveDirectoryFiles by remember { mutableStateOf<List<RemoteFileEntry>>(emptyList()) }
    var localTestFiles by remember { mutableStateOf<List<RemoteFileEntry>>(emptyList()) }
    var selectedFilterCategory by remember { mutableStateOf("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    var isSyncing by remember { mutableStateOf(false) }
    var syncBannerText by remember { mutableStateOf<String?>(null) }
    var isP2pDirectActive by remember { mutableStateOf(false) }
    var activeLocalIp by remember { mutableStateOf("") }

    var selectedFileForPreview by remember { mutableStateOf<RemoteFileEntry?>(null) }
    var isDownloadingFile by remember { mutableStateOf(false) }
    var downloadProgressText by remember { mutableStateOf("") }
    var downloadedFileUri by remember { mutableStateOf<Uri?>(null) }

    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()) }

    // Real storage file explorer initialized without hardcoded root folders

    // Check P2P Reachability when childInfo changes
    LaunchedEffect(childInfo?.activeLocalIp) {
        val ipUrl = childInfo?.activeLocalIp ?: ""
        if (ipUrl.isNotBlank()) {
            withContext(Dispatchers.IO) {
                try {
                    val conn = (URL("$ipUrl/ping").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 1200
                        readTimeout = 1200
                        requestMethod = "GET"
                    }
                    if (conn.responseCode == 200) {
                        isP2pDirectActive = true
                        activeLocalIp = ipUrl
                    } else {
                        isP2pDirectActive = false
                    }
                    conn.disconnect()
                } catch (e: Exception) {
                    isP2pDirectActive = false
                }
            }
        } else {
            isP2pDirectActive = false
        }
    }

    // Helper functions for file classification
    fun isImageFile(name: String) = name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) ||
            name.endsWith(".png", true) || name.endsWith(".webp", true) || name.endsWith(".gif", true)

    fun isVideoFile(name: String) = name.endsWith(".mp4", true) || name.endsWith(".mkv", true) ||
            name.endsWith(".3gp", true) || name.endsWith(".avi", true) || name.endsWith(".mov", true)

    fun isDocFile(name: String) = name.endsWith(".pdf", true) || name.endsWith(".doc", true) ||
            name.endsWith(".docx", true) || name.endsWith(".txt", true) || name.endsWith(".xlsx", true) ||
            name.endsWith(".pptx", true) || name.endsWith(".log", true) || name.endsWith(".json", true)

    fun isAudioFile(name: String) = name.endsWith(".mp3", true) || name.endsWith(".m4a", true) ||
            name.endsWith(".wav", true) || name.endsWith(".aac", true) || name.endsWith(".ogg", true)

    // Function to load a specific folder (P2P direct, Cloud relay, or Local scan)
    fun loadDirectory(path: String) {
        val normalized = path.trimEnd('/')
        currentPath = normalized
        isSyncing = true
        val folderTitle = normalized.substringAfterLast("/").ifEmpty { "Storage" }
        syncBannerText = "Opening $folderTitle from child..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 1. Try P2P Direct first if on same Wi-Fi / local network
                if (isP2pDirectActive && activeLocalIp.isNotEmpty()) {
                    val encoded = URLEncoder.encode(normalized, "UTF-8")
                    val conn = (URL("$activeLocalIp/browse?path=$encoded").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 5000
                    }
                    if (conn.responseCode == 200) {
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        val arr = JSONArray(text)
                        val list = mutableListOf<RemoteFileEntry>()
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            list.add(
                                RemoteFileEntry(
                                    id = obj.optString("id"),
                                    name = obj.optString("name"),
                                    path = obj.optString("path"),
                                    parentPath = obj.optString("parentPath"),
                                    isDirectory = obj.optBoolean("isDirectory"),
                                    sizeBytes = obj.optLong("sizeBytes"),
                                    lastModified = obj.optLong("lastModified"),
                                    mimeType = obj.optString("mimeType"),
                                    previewBase64 = obj.optString("previewBase64")
                                )
                            )
                        }
                        withContext(Dispatchers.Main) {
                            liveDirectoryFiles = list
                            isSyncing = false
                            syncBannerText = null
                        }
                        conn.disconnect()
                        return@launch
                    }
                    conn.disconnect()
                }

                // 2. Request via Cloud Relay (1 lightweight browse request — zero full-telemetry cascade)
                repository.requestBrowseDirectory(childId, normalized)

                // 3. Match any known files from remoteFiles or local storage
                val pool = if (remoteFiles.isNotEmpty()) remoteFiles else localTestFiles
                val matched = pool.filter {
                    it.parentPath.trimEnd('/') == normalized ||
                            (it.path.startsWith(normalized) && it.path.trimEnd('/') != normalized)
                }
                if (matched.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        liveDirectoryFiles = matched
                    }
                }

                // Automatically timeout the syncing spinner after 6 seconds if no cloud reply
                delay(6000L)
                withContext(Dispatchers.Main) {
                    if (isSyncing) {
                        isSyncing = false
                        syncBannerText = null
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isSyncing = false
                    syncBannerText = null
                }
            }
        }
    }

    // When cloud browse result updates, sync to liveDirectoryFiles with normalized path comparison
    LaunchedEffect(cloudBrowseResult) {
        val result = cloudBrowseResult
        if (result != null) {
            val currentNorm = currentPath?.trimEnd('/') ?: ""
            val resultNorm = result.directoryPath.trimEnd('/')
            if (currentNorm.isNotEmpty() && (currentNorm == resultNorm || currentNorm.equals(resultNorm, ignoreCase = true))) {
                liveDirectoryFiles = result.files
                isSyncing = false
                syncBannerText = null
            }
        }
    }

    // Scan local device storage directly (Instant Test Mode)
    fun loadLocalStorageDirectly() {
        isSyncing = true
        syncBannerText = "Indexing device storage..."
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val scanned = FileScanHelper.scanDeviceFiles(context)
                withContext(Dispatchers.Main) {
                    localTestFiles = scanned
                    syncBannerText = "Loaded ${scanned.size} files from device storage!"
                    delay(1500)
                    syncBannerText = null
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    syncBannerText = "Storage scan note: ${e.message}"
                }
            } finally {
                withContext(Dispatchers.Main) {
                    isSyncing = false
                }
            }
        }
    }

    fun triggerSync() {
        isSyncing = true
        syncBannerText = "Requesting file index from child..."
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Only request compact single-document remote file index (no full telemetry sync)
                repository.requestRemoteFileSync(childId)

                if (currentPath != null) {
                    loadDirectory(currentPath!!)
                } else {
                    delay(1500)
                }
            } finally {
                withContext(Dispatchers.Main) {
                    isSyncing = false
                    syncBannerText = if (remoteFiles.isNotEmpty() || localTestFiles.isNotEmpty() || liveDirectoryFiles.isNotEmpty()) "Sync updated!" else "File index request sent to child!"
                    delay(2000)
                    syncBannerText = null
                }
            }
        }
    }

    LaunchedEffect(childId) {
        delay(900L)
        if (remoteFiles.isEmpty()) {
            triggerSync()
        }
    }

    // Combined active file pool
    val allKnownFiles = remember(remoteFiles, localTestFiles) {
        if (remoteFiles.isNotEmpty()) remoteFiles else localTestFiles
    }

    // Filter files based on Current Folder OR Category Filter
    val displayedFiles = remember(allKnownFiles, liveDirectoryFiles, currentPath, selectedFilterCategory, searchQuery) {
        when {
            searchQuery.isNotBlank() -> {
                allKnownFiles.filter {
                    it.name.contains(searchQuery, ignoreCase = true) || it.path.contains(searchQuery, ignoreCase = true)
                }.sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenByDescending { it.lastModified })
            }
            selectedFilterCategory == "PHOTOS" -> {
                val photos = allKnownFiles.filter { !it.isDirectory && isImageFile(it.name) }
                if (photos.isNotEmpty()) photos.sortedByDescending { it.lastModified }
                else liveDirectoryFiles.filter { !it.isDirectory && isImageFile(it.name) }
            }
            selectedFilterCategory == "VIDEOS" -> {
                val videos = allKnownFiles.filter { !it.isDirectory && isVideoFile(it.name) }
                if (videos.isNotEmpty()) videos.sortedByDescending { it.lastModified }
                else liveDirectoryFiles.filter { !it.isDirectory && isVideoFile(it.name) }
            }
            selectedFilterCategory == "DOCS" -> {
                val docs = allKnownFiles.filter { !it.isDirectory && isDocFile(it.name) }
                if (docs.isNotEmpty()) docs.sortedByDescending { it.lastModified }
                else liveDirectoryFiles.filter { !it.isDirectory && isDocFile(it.name) }
            }
            selectedFilterCategory == "DOWNLOADS" -> {
                val downloads = allKnownFiles.filter { it.path.contains("Download", ignoreCase = true) }
                if (downloads.isNotEmpty()) downloads.sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenByDescending { it.lastModified })
                else liveDirectoryFiles
            }
            selectedFilterCategory == "AUDIO" -> {
                val audio = allKnownFiles.filter { !it.isDirectory && isAudioFile(it.name) }
                if (audio.isNotEmpty()) audio.sortedByDescending { it.lastModified }
                else liveDirectoryFiles.filter { !it.isDirectory && isAudioFile(it.name) }
            }
            selectedFilterCategory == "WHATSAPP" -> {
                val wa = allKnownFiles.filter { it.path.contains("WhatsApp", ignoreCase = true) }
                if (wa.isNotEmpty()) wa.sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenByDescending { it.lastModified })
                else liveDirectoryFiles
            }
            currentPath != null -> {
                if (liveDirectoryFiles.isNotEmpty()) liveDirectoryFiles
                else {
                    val filtered = allKnownFiles.filter { it.parentPath == currentPath || (it.path.startsWith(currentPath!!) && it.path != currentPath) }
                    filtered.sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenByDescending { it.lastModified })
                }
            }
            else -> {
                // ROOT VIEW: Show only real directories and files discovered from device storage
                val existingPaths = HashSet<String>()
                val combinedRoots = mutableListOf<RemoteFileEntry>()

                // 1. Add directories from allKnownFiles
                for (f in allKnownFiles) {
                    if (f.isDirectory && !existingPaths.contains(f.path)) {
                        existingPaths.add(f.path)
                        combinedRoots.add(f)
                    }
                }

                // 2. Add root files
                val rootFiles = allKnownFiles.filter { !it.isDirectory && (it.parentPath.isEmpty() || it.parentPath.endsWith("/0")) }
                (combinedRoots + rootFiles).sortedWith(
                    compareByDescending<RemoteFileEntry> { it.isDirectory }
                        .thenBy { it.name.lowercase() }
                )
            }
        }
    }

    // Real File Download Handler (P2P Direct stream, Cloud chunked transfer, or local copy)
    fun downloadRealFile(file: RemoteFileEntry) {
        isDownloadingFile = true
        downloadProgressText = "Preparing ${file.name}..."
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    ?: context.cacheDir
                val destFile = File(downloadsDir, file.name)

                var success = false

                // 1. Try P2P Direct Download if local server is active
                if (isP2pDirectActive && activeLocalIp.isNotEmpty()) {
                    withContext(Dispatchers.Main) { downloadProgressText = "Downloading direct P2P (Wi-Fi)..." }
                    val encoded = URLEncoder.encode(file.path, "UTF-8")
                    val conn = (URL("$activeLocalIp/download?path=$encoded").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 30000
                    }
                    if (conn.responseCode == 200) {
                        FileOutputStream(destFile).use { fos ->
                            conn.inputStream.use { input ->
                                input.copyTo(fos)
                            }
                        }
                        success = true
                    }
                    conn.disconnect()
                }

                // 2. Try direct local file copy if running on same device / test mode
                if (!success) {
                    val localSource = File(file.path)
                    if (localSource.exists() && localSource.canRead() && !localSource.isDirectory) {
                        localSource.copyTo(destFile, overwrite = true)
                        success = true
                    }
                }

                // 3. Cloud Fallback if remote
                if (!success) {
                    withContext(Dispatchers.Main) { downloadProgressText = "Fetching via Cloud Relay..." }
                    val reqId = "req_${UUID.randomUUID().toString().take(8)}"
                    repository.requestFileTransfer(childId, file.path, reqId)

                    // Await packet from child
                    var attempts = 0
                    while (attempts < 20 && !success) {
                        delay(500)
                        attempts++
                        try {
                            val job = CoroutineScope(Dispatchers.IO).launch {
                                repository.observeFileTransfer(childId, reqId).collect { p ->
                                    if (p != null && p.requestId == reqId) {
                                        if (p.chunkDataBase64.isNotEmpty()) {
                                            val bytes = Base64.decode(p.chunkDataBase64, Base64.NO_WRAP)
                                            FileOutputStream(destFile).use { it.write(bytes) }
                                            success = true
                                        }
                                    }
                                }
                            }
                            delay(400)
                            job.cancel()
                        } catch (e: Exception) {}
                        if (success) break
                    }

                    // 4. Fallback if preview base64 exists
                    if (!success && file.previewBase64.isNotEmpty()) {
                        val bytes = Base64.decode(file.previewBase64, Base64.NO_WRAP)
                        FileOutputStream(destFile).use { it.write(bytes) }
                        success = true
                    }
                }

                withContext(Dispatchers.Main) {
                    isDownloadingFile = false
                    if (success && destFile.exists() && destFile.length() > 0) {
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            destFile
                        )
                        downloadedFileUri = uri
                        downloadProgressText = "Downloaded successfully!"
                        Toast.makeText(context, "Saved to Downloads: ${file.name}", Toast.LENGTH_LONG).show()

                        // Automatically launch share / open chooser
                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, file.mimeType.ifEmpty { "*/*" })
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        try {
                            context.startActivity(Intent.createChooser(viewIntent, "Open ${file.name}"))
                        } catch (e: Exception) {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = file.mimeType.ifEmpty { "*/*" }
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Share ${file.name}"))
                        }
                    } else {
                        Toast.makeText(context, "Could not fetch file. Child device might be offline.", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isDownloadingFile = false
                    Toast.makeText(context, "Download error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Detail & Preview Dialog
    if (selectedFileForPreview != null) {
        val file = selectedFileForPreview!!
        val previewBitmap = remember(file) {
            if (file.previewBase64.isNotEmpty() && isImageFile(file.name)) {
                try {
                    val decoded = Base64.decode(file.previewBase64, Base64.NO_WRAP)
                    BitmapFactory.decodeByteArray(decoded, 0, decoded.size)?.asImageBitmap()
                } catch (e: Exception) { null }
            } else if (isImageFile(file.name)) {
                // Try reading local file directly if available on device
                val f = File(file.path)
                if (f.exists() && f.canRead()) {
                    try { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() } catch (e: Exception) { null }
                } else null
            } else null
        }

        val previewText = remember(file) {
            if (file.previewBase64.isNotEmpty() && isDocFile(file.name)) {
                try { String(Base64.decode(file.previewBase64, Base64.NO_WRAP)) } catch (e: Exception) { null }
            } else if (isDocFile(file.name)) {
                val f = File(file.path)
                if (f.exists() && f.canRead() && f.length() < 200 * 1024) {
                    try { f.readText().take(500) } catch (e: Exception) { null }
                } else null
            } else null
        }

        AlertDialog(
            onDismissRequest = {
                if (!isDownloadingFile) {
                    selectedFileForPreview = null
                    downloadedFileUri = null
                }
            },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(file.name, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { selectedFileForPreview = null }) {
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }
                }
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (previewBitmap != null) {
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(200.dp)
                        ) {
                            Image(
                                bitmap = previewBitmap,
                                contentDescription = "Image Preview",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    } else if (previewText != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = previewText,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    // Metadata details
                    Text("File Path:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                    Text(file.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(8.dp))

                    Text("File Size:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                    Text(formatFileSize(file.sizeBytes), style = MaterialTheme.typography.bodySmall)
                    Spacer(modifier = Modifier.height(8.dp))

                    Text("Last Modified:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                    Text(if (file.lastModified > 0) dateFormat.format(Date(file.lastModified)) else "Unknown", style = MaterialTheme.typography.bodySmall)

                    if (isDownloadingFile) {
                        Spacer(modifier = Modifier.height(14.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(downloadProgressText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { downloadRealFile(file) },
                    enabled = !isDownloadingFile
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isDownloadingFile) "Downloading..." else "Download to Phone")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { selectedFileForPreview = null }, enabled = !isDownloadingFile) {
                    Text("Back")
                }
            }
        )
    }

    // Main Explorer Dialog
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Advanced File Explorer", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                        
                        // Live Child Status & Connection Mode
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                            val isOnline = childInfo?.isOnline == true || (childInfo?.lastSyncTime ?: 0L) > (System.currentTimeMillis() - 180_000L)
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        if (isP2pDirectActive) Color(0xFF00C853)
                                        else if (isOnline) Color(0xFF00C853)
                                        else Color(0xFFFF5252),
                                        CircleShape
                                    )
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = when {
                                    isP2pDirectActive -> "⚡ P2P Direct (Same Wi-Fi Active)"
                                    isOnline -> "🟢 Child Online (Cloud Remote Active)"
                                    else -> "🔴 Child Offline / Standby"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = when {
                                    isP2pDirectActive -> Color(0xFF00C853)
                                    isOnline -> Color(0xFF2E7D32)
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { triggerSync() }, enabled = !isSyncing) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = "Rescan Files", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Filled.Close, contentDescription = "Close")
                        }
                    }
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().height(520.dp)) {
                // If child is offline or no files uploaded yet, offer quick action bar
                if (allKnownFiles.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Testing on this device?",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            TextButton(
                                onClick = { loadLocalStorageDirectly() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Scan Device Storage", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Search Field
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search any file, photo, doc...") },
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

                Spacer(modifier = Modifier.height(8.dp))

                // Category Chips
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "ALL" && currentPath == null,
                            onClick = {
                                selectedFilterCategory = "ALL"
                                currentPath = null
                            },
                            label = { Text("📁 All Folders") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "PHOTOS",
                            onClick = {
                                selectedFilterCategory = "PHOTOS"
                                currentPath = null
                                // Auto load DCIM if empty
                                if (allKnownFiles.none { isImageFile(it.name) }) {
                                    loadDirectory("/storage/emulated/0/DCIM")
                                }
                            },
                            label = { Text("🖼️ Photos") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "VIDEOS",
                            onClick = {
                                selectedFilterCategory = "VIDEOS"
                                currentPath = null
                                if (allKnownFiles.none { isVideoFile(it.name) }) {
                                    loadDirectory("/storage/emulated/0/Movies")
                                }
                            },
                            label = { Text("🎬 Videos") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "DOWNLOADS",
                            onClick = {
                                selectedFilterCategory = "DOWNLOADS"
                                currentPath = null
                                loadDirectory("/storage/emulated/0/Download")
                            },
                            label = { Text("📥 Downloads") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "DOCS",
                            onClick = {
                                selectedFilterCategory = "DOCS"
                                currentPath = null
                                loadDirectory("/storage/emulated/0/Documents")
                            },
                            label = { Text("📄 Documents") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "WHATSAPP",
                            onClick = {
                                selectedFilterCategory = "WHATSAPP"
                                currentPath = null
                                loadDirectory("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media")
                            },
                            label = { Text("💬 WhatsApp") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = selectedFilterCategory == "AUDIO",
                            onClick = {
                                selectedFilterCategory = "AUDIO"
                                currentPath = null
                                loadDirectory("/storage/emulated/0/Music")
                            },
                            label = { Text("🎵 Audio") }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Breadcrumb Navigation Bar (Tailscale / Windows Explorer Style)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))

                        val displayPath = currentPath?.substringAfter("/storage/emulated/0/") ?: "Internal Storage"
                        Text(
                            text = displayPath,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )

                        if (currentPath != null) {
                            TextButton(
                                onClick = {
                                    val cur = currentPath!!.trimEnd('/')
                                    val parent = File(cur).parent
                                    if (parent != null && parent.length >= "/storage/emulated/0".length) {
                                        loadDirectory(parent)
                                    } else {
                                        currentPath = null
                                        liveDirectoryFiles = emptyList()
                                        selectedFilterCategory = "ALL"
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(2.dp))
                                Text("Up", fontSize = 12.sp)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Sync status banner
                if (syncBannerText != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                    ) {
                        Text(
                            text = syncBannerText!!,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                if (displayedFiles.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                            if (isSyncing) {
                                CircularProgressIndicator(modifier = Modifier.size(40.dp), strokeWidth = 3.dp)
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "Loading from child device...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Requesting remote files over cloud relay...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = if (currentPath != null) "Folder is empty" else "No files indexed yet",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (currentPath != null) "No files in this directory on child phone." else "Tap 'Rescan Child Phone' to index child device files.",
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (currentPath != null) {
                                        OutlinedButton(onClick = {
                                            currentPath = null
                                            liveDirectoryFiles = emptyList()
                                            selectedFilterCategory = "ALL"
                                        }) {
                                            Icon(Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("All Folders")
                                        }
                                    }
                                    Button(onClick = { triggerSync() }) {
                                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Rescan Child Phone")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(displayedFiles) { item ->
                            val isPhoto = isImageFile(item.name)
                            val isVideo = isVideoFile(item.name)
                            val isDoc = isDocFile(item.name)
                            val isAud = isAudioFile(item.name)

                            val iconVector = when {
                                item.isDirectory -> Icons.Filled.Folder
                                isPhoto -> Icons.Filled.Image
                                isVideo -> Icons.Filled.Videocam
                                isDoc -> Icons.Filled.Description
                                isAud -> Icons.Filled.MusicNote
                                else -> Icons.Filled.InsertDriveFile
                            }

                            val iconTint = when {
                                item.isDirectory -> Color(0xFF2E7D32)
                                isPhoto -> Color(0xFF1976D2)
                                isVideo -> Color(0xFF7B1FA2)
                                isDoc -> Color(0xFFE65100)
                                isAud -> Color(0xFF00796B)
                                else -> MaterialTheme.colorScheme.secondary
                            }

                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (item.isDirectory) {
                                            loadDirectory(item.path)
                                        } else {
                                            selectedFileForPreview = item
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = iconVector,
                                        contentDescription = null,
                                        tint = iconTint,
                                        modifier = Modifier.size(30.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        val sizeText = if (item.isDirectory) "Folder" else formatFileSize(item.sizeBytes)
                                        val dateText = if (item.lastModified > 0) dateFormat.format(Date(item.lastModified)) else "Ready"
                                        Text(
                                            text = "$sizeText • $dateText",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    // Action buttons for files
                                    if (!item.isDirectory) {
                                        IconButton(
                                            onClick = { selectedFileForPreview = item },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Filled.Visibility, contentDescription = "Preview", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                        }
                                        IconButton(
                                            onClick = { downloadRealFile(item) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Filled.Download, contentDescription = "Download", tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                                        }
                                    } else {
                                        Icon(
                                            Icons.Filled.ChevronRight,
                                            contentDescription = "Open Folder",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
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

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes >= 1024 * 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f GB", bytes.toDouble() / (1024 * 1024 * 1024))
        bytes >= 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f MB", bytes.toDouble() / (1024 * 1024))
        bytes >= 1024 -> "${bytes / 1024} KB"
        bytes > 0 -> "$bytes B"
        else -> "0 B"
    }
}
