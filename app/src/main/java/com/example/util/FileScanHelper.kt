package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.example.data.model.RemoteFileEntry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.LinkedList

object FileScanHelper {

    fun generateImageThumbnail(file: File): String {
        return try {
            if (!file.exists() || !file.canRead() || file.length() > 15 * 1024 * 1024) return ""
            val boundsOnly = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, boundsOnly)
            val targetSize = 120
            var sampleSize = 1
            while (boundsOnly.outWidth / sampleSize > targetSize || boundsOnly.outHeight / sampleSize > targetSize) {
                sampleSize *= 2
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOptions) ?: return ""
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 45, out)
            bitmap.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            ""
        }
    }

    fun readTextSnippet(file: File): String {
        return try {
            if (!file.exists() || !file.canRead() || file.length() > 500 * 1024) return ""
            val text = file.readText().take(500)
            Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            ""
        }
    }

    fun scanDeviceFiles(context: Context): List<RemoteFileEntry> {
        val results = mutableListOf<RemoteFileEntry>()
        val seenPaths = HashSet<String>()

        fun addEntry(id: String, name: String, path: String, parentPath: String, isDir: Boolean, size: Long, modified: Long, mimeType: String, preview: String = "") {
            if (seenPaths.contains(path)) return
            seenPaths.add(path)
            results.add(
                RemoteFileEntry(
                    id = id,
                    name = name,
                    path = path,
                    parentPath = parentPath,
                    isDirectory = isDir,
                    sizeBytes = size,
                    lastModified = modified,
                    mimeType = mimeType,
                    previewBase64 = preview
                )
            )
        }

        // 1. Scan MediaStore Images (All Gallery Photos, Screenshots, WhatsApp Images)
        try {
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATA,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.MIME_TYPE
            )
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val dataIdx = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                val dateIdx = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)

                var thumbCount = 0
                var imgCount = 0
                while (cursor.moveToNext() && imgCount < 120) {
                    imgCount++
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "Photo" else "Photo"
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) ?: "" else ""
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) * 1000L else System.currentTimeMillis()
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "image/jpeg" else "image/jpeg"

                    if (path.isNotBlank()) {
                        val file = File(path)
                        val parentPath = file.parent ?: ""
                        val preview = if (thumbCount < 25 && file.exists()) {
                            thumbCount++
                            generateImageThumbnail(file)
                        } else ""

                        addEntry(
                            id = "img_${path.hashCode()}",
                            name = name,
                            path = path,
                            parentPath = parentPath,
                            isDir = false,
                            size = size,
                            modified = date,
                            mimeType = mime,
                            preview = preview
                        )
                    }
                }
            }
        } catch (e: Exception) {}

        // 2. Scan MediaStore Videos
        try {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATA,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.MIME_TYPE
            )
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val dataIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                val dateIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)

                var vidCount = 0
                while (cursor.moveToNext() && vidCount < 80) {
                    vidCount++
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "Video" else "Video"
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) ?: "" else ""
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) * 1000L else System.currentTimeMillis()
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "video/mp4" else "video/mp4"

                    if (path.isNotBlank()) {
                        val file = File(path)
                        addEntry(
                            id = "vid_${path.hashCode()}",
                            name = name,
                            path = path,
                            parentPath = file.parent ?: "",
                            isDir = false,
                            size = size,
                            modified = date,
                            mimeType = mime
                        )
                    }
                }
            }
        } catch (e: Exception) {}

        // 3. Scan MediaStore Audio
        try {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.MIME_TYPE
            )
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val dateIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)

                var audCount = 0
                while (cursor.moveToNext() && audCount < 60) {
                    audCount++
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "Audio" else "Audio"
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) ?: "" else ""
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) * 1000L else System.currentTimeMillis()
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "audio/mpeg" else "audio/mpeg"

                    if (path.isNotBlank()) {
                        val file = File(path)
                        addEntry(
                            id = "aud_${path.hashCode()}",
                            name = name,
                            path = path,
                            parentPath = file.parent ?: "",
                            isDir = false,
                            size = size,
                            modified = date,
                            mimeType = mime
                        )
                    }
                }
            }
        } catch (e: Exception) {}

        // 4. Full Storage Tree Traversal: Root, DCIM, Pictures, Downloads, Documents, Movies, Music, WhatsApp
        val rootDir = Environment.getExternalStorageDirectory()
        if (rootDir != null && rootDir.exists() && rootDir.canRead()) {
            addEntry("dir_root", "Internal Storage", rootDir.absolutePath, "", true, 0L, rootDir.lastModified(), "directory")

            val queue = LinkedList<File>()
            val initialDirs = rootDir.listFiles() ?: emptyArray()
            for (f in initialDirs) {
                if (f.name.startsWith(".")) continue
                if (f.isDirectory) {
                    addEntry("dir_${f.absolutePath.hashCode()}", f.name, f.absolutePath, rootDir.absolutePath, true, 0L, f.lastModified(), "directory")
                    if (f.name != "Android") {
                        queue.add(f)
                    }
                } else {
                    addEntry("file_${f.absolutePath.hashCode()}", f.name, f.absolutePath, rootDir.absolutePath, false, f.length(), f.lastModified(), "file")
                }
            }

            var processedFolders = 0
            while (queue.isNotEmpty() && processedFolders < 80 && results.size < 400) {
                val current = queue.poll() ?: break
                processedFolders++
                try {
                    val children = current.listFiles() ?: continue
                    for (child in children) {
                        if (child.name.startsWith(".")) continue
                        if (child.isDirectory) {
                            addEntry("dir_${child.absolutePath.hashCode()}", child.name, child.absolutePath, current.absolutePath, true, 0L, child.lastModified(), "directory")
                            if (queue.size < 50 && child.name != "Android") {
                                queue.add(child)
                            }
                        } else {
                            val isTxt = child.name.endsWith(".txt", true) || child.name.endsWith(".log", true) || child.name.endsWith(".json", true)
                            val snippet = if (isTxt) readTextSnippet(child) else ""
                            addEntry("file_${child.absolutePath.hashCode()}", child.name, child.absolutePath, current.absolutePath, false, child.length(), child.lastModified(), "file", snippet)
                        }
                    }
                } catch (e: Exception) {}
            }
        }

        return results.take(450)
    }

    fun scanDirectory(targetPath: String): List<RemoteFileEntry> {
        val path = if (targetPath.isBlank()) {
            Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"
        } else targetPath

        val folder = File(path)
        val entries = mutableListOf<RemoteFileEntry>()
        val seenPaths = HashSet<String>()

        fun add(entry: RemoteFileEntry) {
            if (!seenPaths.contains(entry.path)) {
                seenPaths.add(entry.path)
                entries.add(entry)
            }
        }

        // 1. Try standard File listFiles()
        if (folder.exists()) {
            val files = folder.listFiles()
            if (files != null) {
                for (file in files) {
                    if (file.name.startsWith(".")) continue
                    val isDir = file.isDirectory
                    val mime = getFileMimeType(file.name)
                    val preview = if (!isDir && isImageFile(file.name) && file.length() < 25 * 1024 * 1024) {
                        generateImageThumbnail(file)
                    } else if (!isDir && (file.name.endsWith(".txt", true) || file.name.endsWith(".json", true) || file.name.endsWith(".log", true))) {
                        readTextSnippet(file)
                    } else ""

                    add(
                        RemoteFileEntry(
                            id = "entry_${file.absolutePath.hashCode()}",
                            name = file.name,
                            path = file.absolutePath,
                            parentPath = folder.absolutePath,
                            isDirectory = isDir,
                            sizeBytes = if (isDir) 0L else file.length(),
                            lastModified = file.lastModified(),
                            mimeType = if (isDir) "directory" else mime,
                            previewBase64 = preview
                        )
                    )
                }
            }
        }



        return entries.sortedWith(
            compareByDescending<RemoteFileEntry> { it.isDirectory }
                .thenBy { it.name.lowercase() }
        )
    }

    fun isImageFile(name: String): Boolean =
        name.endsWith(".jpg", true) || name.endsWith(".jpeg", true) ||
        name.endsWith(".png", true) || name.endsWith(".webp", true) || name.endsWith(".gif", true)

    fun getFileMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast(".", "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "3gp" -> "video/3gpp"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            "pdf" -> "application/pdf"
            "doc", "docx" -> "application/msword"
            "txt" -> "text/plain"
            "json" -> "application/json"
            "apk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    fun readFileBytes(path: String, maxBytes: Int = 20 * 1024 * 1024): ByteArray? {
        val file = File(path)
        if (!file.exists() || !file.canRead()) return null
        return try {
            val length = file.length().coerceAtMost(maxBytes.toLong()).toInt()
            java.io.FileInputStream(file).use { input ->
                val buffer = ByteArray(length)
                var bytesRead = 0
                while (bytesRead < length) {
                    val read = input.read(buffer, bytesRead, length - bytesRead)
                    if (read == -1) break
                    bytesRead += read
                }
                if (bytesRead == length) buffer else buffer.copyOf(bytesRead)
            }
        } catch (e: Exception) {
            null
        }
    }

    fun readFileChunkBase64(path: String, offset: Long, chunkSize: Int = 250 * 1024): Pair<String, Boolean> {
        val file = File(path)
        if (!file.exists() || !file.canRead()) return Pair("", true)
        val fileLength = file.length()
        if (offset >= fileLength) return Pair("", true)

        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val remaining = fileLength - offset
                val toRead = remaining.coerceAtMost(chunkSize.toLong()).toInt()
                val buffer = ByteArray(toRead)
                raf.readFully(buffer)
                val base64 = Base64.encodeToString(buffer, Base64.NO_WRAP)
                val isComplete = (offset + toRead) >= fileLength
                Pair(base64, isComplete)
            }
        } catch (e: Exception) {
            Pair("", true)
        }
    }
}

