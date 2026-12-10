package com.example.p2p

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.example.util.FileScanHelper
import java.io.File

/**
 * Android-version-aware shared storage browser with strict path canonicalization
 * and Android-restricted directory protection.
 *
 * Never accesses another app's private data (/data/data, Android/data, Android/obb, Android/sandbox)
 * and returns metadata only during browsing (zero file content / Base64 previews).
 */
class SharedStorageBrowser(
    private val storageRootProvider: () -> File = {
        Environment.getExternalStorageDirectory() ?: File("/storage/emulated/0")
    },
    private val permissionChecker: () -> Boolean = { true },
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT }
) {

    companion object {
        private val RESTRICTED_SUBPATHS = listOf(
            "Android/data",
            "Android/obb",
            "Android/sandbox"
        )

        fun createForContext(context: Context): SharedStorageBrowser {
            val appContext = context.applicationContext
            return SharedStorageBrowser(
                storageRootProvider = {
                    Environment.getExternalStorageDirectory() ?: File("/storage/emulated/0")
                },
                permissionChecker = { hasSharedStoragePermission(appContext) },
                sdkIntProvider = { Build.VERSION.SDK_INT }
            )
        }

        fun hasSharedStoragePermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    fun getRootDirectory(): File = storageRootProvider().canonicalFile

    fun getStorageStatus(): P2pStorageStatus {
        val granted = permissionChecker()
        val root = getRootDirectory()
        val sdk = sdkIntProvider()
        val message = when {
            granted && root.exists() && root.canRead() ->
                "Shared storage access granted."
            !granted && sdk >= Build.VERSION_CODES.R ->
                "All Files Access (MANAGE_EXTERNAL_STORAGE) is not enabled on the child device."
            !granted ->
                "Storage read permission (READ_EXTERNAL_STORAGE) is not granted on the child device."
            else ->
                "Shared storage is currently unavailable or unmounted."
        }
        return P2pStorageStatus(
            hasPermission = granted && root.exists() && root.canRead(),
            rootPath = root.absolutePath,
            androidSdk = sdk,
            message = message
        )
    }

    /**
     * Validates that [target] resolves inside the shared storage root and does NOT point to
     * Android-restricted directories (Android/data, Android/obb, Android/sandbox) or private paths.
     */
    fun isPathAllowed(target: File): Boolean {
        return try {
            val rootCanonical = getRootDirectory().canonicalPath.trimEnd(File.separatorChar)
            val targetCanonical = target.canonicalPath.trimEnd(File.separatorChar)
            if (targetCanonical != rootCanonical &&
                !targetCanonical.startsWith("$rootCanonical${File.separator}")
            ) {
                return false
            }
            val relative = if (targetCanonical == rootCanonical) {
                ""
            } else {
                targetCanonical.removePrefix("$rootCanonical${File.separator}")
                    .replace('\\', '/')
            }
            for (restricted in RESTRICTED_SUBPATHS) {
                if (relative.equals(restricted, ignoreCase = true) ||
                    relative.startsWith("$restricted/", ignoreCase = true)
                ) {
                    return false
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Resolves a requested file path for download, enforcing permission and path restrictions.
     */
    fun resolveReadableFile(requestedPath: String): Pair<File?, Pair<String, String>?> {
        if (!permissionChecker()) {
            return null to ("PERMISSION_DENIED" to "Storage permission has been denied or revoked on the child device.")
        }
        if (requestedPath.isBlank()) {
            return null to ("INVALID_PATH" to "File path cannot be empty.")
        }
        val candidate = try {
            File(requestedPath).canonicalFile
        } catch (_: Exception) {
            return null to ("INVALID_PATH" to "Invalid file path.")
        }
        if (!isPathAllowed(candidate)) {
            return null to ("RESTRICTED_PATH" to "Access to Android-restricted or private app directories is not permitted.")
        }
        if (!candidate.exists()) {
            return null to ("NOT_FOUND" to "The requested file no longer exists on the child device.")
        }
        if (candidate.isDirectory) {
            return null to ("IS_DIRECTORY" to "Cannot download a directory directly.")
        }
        if (!candidate.canRead()) {
            return null to ("PERMISSION_DENIED" to "Cannot read file due to Android storage permissions.")
        }
        return candidate to null
    }

    /**
     * Lists a directory with pagination, returning metadata only.
     */
    fun listDirectory(
        requestId: String,
        requestedPath: String,
        page: Int = 0,
        pageSize: Int = P2pFileProtocol.DEFAULT_PAGE_SIZE
    ): P2pDirectoryPage {
        val root = getRootDirectory()
        val safePage = page.coerceAtLeast(0)
        val safePageSize = pageSize.coerceIn(10, 200)

        if (!permissionChecker()) {
            return P2pDirectoryPage(
                requestId = requestId,
                path = requestedPath.ifBlank { root.absolutePath },
                parentPath = null,
                rootPath = root.absolutePath,
                page = safePage,
                pageSize = safePageSize,
                totalCount = 0,
                hasMore = false,
                permissionDenied = true,
                error = "Storage permission is not granted on the child device. Open the Child app and allow storage access."
            )
        }

        val target = try {
            if (requestedPath.isBlank()) root else File(requestedPath).canonicalFile
        } catch (_: Exception) {
            return P2pDirectoryPage(
                requestId = requestId,
                path = requestedPath,
                parentPath = root.absolutePath,
                rootPath = root.absolutePath,
                page = safePage,
                pageSize = safePageSize,
                totalCount = 0,
                hasMore = false,
                error = "Invalid directory path."
            )
        }

        if (!isPathAllowed(target)) {
            return P2pDirectoryPage(
                requestId = requestId,
                path = target.absolutePath,
                parentPath = root.absolutePath,
                rootPath = root.absolutePath,
                page = safePage,
                pageSize = safePageSize,
                totalCount = 0,
                hasMore = false,
                permissionDenied = true,
                error = "Restricted Android system or private app folder cannot be browsed."
            )
        }

        if (!target.exists() || !target.isDirectory) {
            return P2pDirectoryPage(
                requestId = requestId,
                path = target.absolutePath,
                parentPath = resolveSafeParentPath(target, root),
                rootPath = root.absolutePath,
                page = safePage,
                pageSize = safePageSize,
                totalCount = 0,
                hasMore = false,
                error = "Folder does not exist on the child device."
            )
        }

        val rawChildren = try {
            target.listFiles()
        } catch (_: SecurityException) {
            null
        }

        if (rawChildren == null) {
            return P2pDirectoryPage(
                requestId = requestId,
                path = target.absolutePath,
                parentPath = resolveSafeParentPath(target, root),
                rootPath = root.absolutePath,
                page = safePage,
                pageSize = safePageSize,
                totalCount = 0,
                hasMore = false,
                permissionDenied = true,
                error = "Permission denied while reading this directory on the child device."
            )
        }

        val visibleSorted = rawChildren
            .asSequence()
            .filter { child ->
                !child.name.startsWith(".") && isPathAllowed(child)
            }
            .sortedWith(
                compareByDescending<File> { it.isDirectory }
                    .thenBy { it.name.lowercase() }
            )
            .toList()

        val totalCount = visibleSorted.size
        val startIndex = safePage * safePageSize
        val slice = if (startIndex >= totalCount) {
            emptyList()
        } else {
            val endIndex = (startIndex + safePageSize).coerceAtMost(totalCount)
            visibleSorted.subList(startIndex, endIndex).map { child ->
                val isDir = child.isDirectory
                P2pFileItem(
                    name = child.name,
                    path = child.canonicalPath,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else child.length(),
                    lastModified = child.lastModified(),
                    mimeType = if (isDir) "directory" else FileScanHelper.getFileMimeType(child.name)
                )
            }
        }

        return P2pDirectoryPage(
            requestId = requestId,
            path = target.absolutePath,
            parentPath = resolveSafeParentPath(target, root),
            rootPath = root.absolutePath,
            page = safePage,
            pageSize = safePageSize,
            totalCount = totalCount,
            hasMore = (startIndex + slice.size) < totalCount,
            permissionDenied = false,
            error = null,
            entries = slice
        )
    }

    private fun resolveSafeParentPath(current: File, root: File): String? {
        if (current.canonicalPath == root.canonicalPath) return null
        val parent = current.parentFile?.canonicalFile ?: return null
        return if (isPathAllowed(parent)) parent.absolutePath else root.absolutePath
    }
}
