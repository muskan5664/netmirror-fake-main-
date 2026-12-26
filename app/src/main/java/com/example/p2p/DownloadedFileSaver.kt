package com.example.p2p

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class SavedDownloadResult(
    val uri: Uri,
    val displayLocation: String,
    val fileName: String,
    val sizeBytes: Long
)

/**
 * Saves verified downloaded files to a user-visible location using Android-version-compatible APIs:
 * - Android 10+ (API 29+): MediaStore.Downloads (Downloads/ParentalSafety/) — zero storage permission needed!
 * - Android 7–9 (API 24–28): Public Downloads/ParentalSafety/ (or app external Downloads fallback) via FileProvider.
 */
object DownloadedFileSaver {

    private const val SUBFOLDER_NAME = "ParentalSafety"

    fun sanitizeFileName(rawName: String): String {
        val stripped = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        if (stripped.isEmpty() || stripped == "." || stripped == "..") {
            return "downloaded_file_${System.currentTimeMillis()}"
        }
        val base = stripped
            .replace("..", "_")
            .replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_")
            .trim()
            .trimStart('.')
        return if (base.isEmpty() || base.all { it == '.' || it == '_' }) {
            "downloaded_file_${System.currentTimeMillis()}"
        } else {
            base.take(180)
        }
    }

    fun saveVerifiedTempFile(
        context: Context,
        tempFile: File,
        originalFileName: String,
        mimeType: String
    ): SavedDownloadResult {
        val safeName = sanitizeFileName(originalFileName)
        val effectiveMime = mimeType.ifBlank { "application/octet-stream" }
        val fileSize = tempFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, effectiveMime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create MediaStore download entry")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(tempFile).use { input ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                    }
                    out.flush()
                } ?: throw IllegalStateException("Unable to open MediaStore output stream")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                return SavedDownloadResult(
                    uri = uri,
                    displayLocation = "Downloads/$SUBFOLDER_NAME/$safeName",
                    fileName = safeName,
                    sizeBytes = fileSize
                )
            } catch (e: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {}
                throw e
            }
        }

        // Android 7–9 (API 24–28)
        val baseDir = try {
            val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val sub = File(pub, SUBFOLDER_NAME)
            if (sub.exists() || sub.mkdirs()) sub else null
        } catch (_: Exception) {
            null
        } ?: File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, SUBFOLDER_NAME).apply {
            mkdirs()
        }

        val destFile = resolveUniqueFile(baseDir, safeName)
        val baseCanonical = baseDir.canonicalPath.trimEnd(File.separatorChar)
        val destCanonical = destFile.canonicalPath
        if (!destCanonical.startsWith("$baseCanonical${File.separator}")) {
            throw SecurityException("Refused to write download outside target directory.")
        }
        FileInputStream(tempFile).use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
                output.flush()
            }
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            destFile
        )
        return SavedDownloadResult(
            uri = uri,
            displayLocation = "Downloads/$SUBFOLDER_NAME/${destFile.name}",
            fileName = destFile.name,
            sizeBytes = destFile.length()
        )
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dotIdx = fileName.lastIndexOf('.')
        val stem = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var counter = 1
        while (candidate.exists() && counter < 999) {
            candidate = File(dir, "$stem ($counter)$ext")
            counter++
        }
        return candidate
    }
}
