package com.example.ui.files

import android.os.Environment
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class FileItem(
    val file: File,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long
)

class FileExplorerViewModel : ViewModel() {
    private val storageBrowser = com.example.p2p.SharedStorageBrowser()
    private val rootDir = storageBrowser.getRootDirectory()
    private val _currentDir = MutableStateFlow(rootDir)
    val currentDir: StateFlow<File> = _currentDir.asStateFlow()

    private val _filesList = MutableStateFlow<List<FileItem>>(emptyList())
    val filesList: StateFlow<List<FileItem>> = _filesList.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    init {
        loadFiles(rootDir)
    }

    fun loadFiles(directory: File) {
        if (!directory.exists()) return
        if (!storageBrowser.isPathAllowed(directory)) {
            _statusMessage.value = "Access to Android-restricted or private app directories is not allowed."
            return
        }
        _currentDir.value = directory
        val items = mutableListOf<FileItem>()
        try {
            directory.listFiles()?.let { files ->
                for (f in files) {
                    if (f.name.startsWith(".") || !storageBrowser.isPathAllowed(f)) continue
                    items.add(
                        FileItem(
                            file = f,
                            name = f.name,
                            isDirectory = f.isDirectory,
                            sizeBytes = if (f.isFile) f.length() else 0L,
                            lastModified = f.lastModified()
                        )
                    )
                }
            }
        } catch (e: Exception) {
            _statusMessage.value = "Error reading directory: ${e.message}"
        }
        _filesList.value = items.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    fun navigateTo(directory: File) {
        if (!storageBrowser.isPathAllowed(directory)) {
            _statusMessage.value = "Restricted Android directory cannot be opened."
            return
        }
        if (directory.isDirectory && directory.canRead()) {
            loadFiles(directory)
        } else {
            _statusMessage.value = "Cannot open directory (Permission denied or restricted)"
        }
    }

    fun navigateUp(): Boolean {
        val parent = _currentDir.value.parentFile
        if (parent != null && storageBrowser.isPathAllowed(parent) && parent.exists() && parent.canRead()) {
            loadFiles(parent)
            return true
        }
        return false
    }

    fun deleteFile(fileItem: FileItem): Boolean {
        try {
            val success = if (fileItem.isDirectory) {
                fileItem.file.deleteRecursively()
            } else {
                fileItem.file.delete()
            }
            if (success) {
                loadFiles(_currentDir.value)
                _statusMessage.value = "Deleted successfully"
            } else {
                _statusMessage.value = "Failed to delete"
            }
            return success
        } catch (e: Exception) {
            _statusMessage.value = "Delete error: ${e.message}"
            return false
        }
    }

    fun copyOrDownloadFile(fileItem: FileItem): Boolean {
        if (fileItem.isDirectory) return false
        try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!downloadsDir.exists()) downloadsDir.mkdirs()
            val dest = File(downloadsDir, fileItem.name)
            fileItem.file.copyTo(dest, overwrite = true)
            _statusMessage.value = "Saved copy to Downloads: ${dest.name}"
            return true
        } catch (e: Exception) {
            _statusMessage.value = "Download error: ${e.message}"
            return false
        }
    }

    fun clearMessage() {
        _statusMessage.value = null
    }
}
