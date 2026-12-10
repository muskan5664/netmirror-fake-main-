package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.example.data.model.RemoteFileEntry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.*

/**
 * Lightweight embedded HTTP Micro Server running inside the Child Device.
 * Enables direct Peer-to-Peer (Tailscale / AirDroid style) file exploring and downloading
 * over Wi-Fi, Hotspot, or LAN with ZERO cloud storage and maximum local transfer speeds.
 */
object LocalDeviceFileServer {

    private const val TAG = "LocalDeviceFileServer"
    const val DEFAULT_PORT = 8989

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var isRunning = false

    @Volatile
    private var activeChildId = ""

    private var serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun getLocalIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (networkInterface.isLoopback || !networkInterface.isUp) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (!address.isLoopbackAddress && address is Inet4Address) {
                        val host = address.hostAddress
                        if (host != null && !host.startsWith("127.")) {
                            return host
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve local IP: ${e.message}")
        }
        return null
    }

    fun getServerUrl(): String? {
        val ip = getLocalIpAddress() ?: return null
        return if (isRunning && serverSocket != null) "http://$ip:${serverSocket?.localPort ?: DEFAULT_PORT}" else null
    }

    @Synchronized
    fun startServer(context: Context, childId: String): String? {
        activeChildId = childId
        if (isRunning && serverSocket != null) {
            return getServerUrl()
        }

        try {
            if (!serverScope.isActive) {
                serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            }
            serverSocket = ServerSocket(DEFAULT_PORT).apply {
                reuseAddress = true
                soTimeout = 0 // Infinite accept timeout
            }
            isRunning = true
            Log.d(TAG, "Local P2P File Server started on port ${serverSocket?.localPort}")

            serverScope.launch {
                while (isRunning && isActive) {
                    try {
                        val client = serverSocket?.accept() ?: break
                        launch {
                            handleClientSocket(client)
                        }
                    } catch (e: Exception) {
                        if (!isRunning) break
                    }
                }
            }
            return getServerUrl()
        } catch (e: Exception) {
            Log.w(TAG, "Could not bind port $DEFAULT_PORT, attempting any free port: ${e.message}")
            try {
                serverSocket = ServerSocket(0).apply { reuseAddress = true }
                isRunning = true
                serverScope.launch {
                    while (isRunning && isActive) {
                        try {
                            val client = serverSocket?.accept() ?: break
                            launch { handleClientSocket(client) }
                        } catch (ex: Exception) {
                            if (!isRunning) break
                        }
                    }
                }
                return getServerUrl()
            } catch (ex: Exception) {
                Log.e(TAG, "Failed to start local file server: ${ex.message}")
                return null
            }
        }
    }

    @Synchronized
    fun stopServer() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (e: Exception) {}
        serverSocket = null
        serverScope.cancel()
        Log.d(TAG, "Local P2P File Server stopped")
    }

    private fun handleClientSocket(socket: Socket) {
        try {
            socket.soTimeout = 15000
            val input = BufferedReader(InputStreamReader(socket.getInputStream()))
            val rawOutput = socket.getOutputStream()

            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return

            val method = parts[0]
            val fullUri = parts[1]

            // Drain headers
            var headerLine: String?
            while (input.readLine().also { headerLine = it } != null) {
                if (headerLine.isNullOrBlank()) break
            }

            if (!method.equals("GET", ignoreCase = true) && !method.equals("HEAD", ignoreCase = true)) {
                sendHttpResponse(rawOutput, 405, "Method Not Allowed", "text/plain", "Method Not Allowed".toByteArray())
                return
            }

            val uri = Uri.parse("http://localhost$fullUri")
            val path = uri.path ?: "/"

            when (path) {
                "/ping" -> {
                    val json = JSONObject().apply {
                        put("status", "OK")
                        put("childId", activeChildId)
                        put("protocol", "NetMirror-P2P-Direct")
                    }.toString()
                    sendHttpResponse(rawOutput, 200, "OK", "application/json", json.toByteArray())
                }
                "/browse" -> {
                    val dirPath = uri.getQueryParameter("path") ?: ""
                    val entries = FileScanHelper.scanDirectory(dirPath)
                    val jsonArray = JSONArray()
                    for (e in entries) {
                        val obj = JSONObject().apply {
                            put("id", e.id)
                            put("name", e.name)
                            put("path", e.path)
                            put("parentPath", e.parentPath)
                            put("isDirectory", e.isDirectory)
                            put("sizeBytes", e.sizeBytes)
                            put("lastModified", e.lastModified)
                            put("mimeType", e.mimeType)
                            put("previewBase64", e.previewBase64)
                        }
                        jsonArray.put(obj)
                    }
                    sendHttpResponse(rawOutput, 200, "OK", "application/json", jsonArray.toString().toByteArray())
                }
                "/download" -> {
                    val filePath = uri.getQueryParameter("path") ?: ""
                    val file = File(filePath)
                    if (!file.exists() || !file.canRead() || file.isDirectory) {
                        sendHttpResponse(rawOutput, 404, "Not Found", "text/plain", "File not found or unreadable".toByteArray())
                    } else {
                        val mime = FileScanHelper.getFileMimeType(file.name)
                        streamFileResponse(rawOutput, file, mime)
                    }
                }
                "/preview" -> {
                    val filePath = uri.getQueryParameter("path") ?: ""
                    val file = File(filePath)
                    if (!file.exists() || !file.canRead() || file.isDirectory) {
                        sendHttpResponse(rawOutput, 404, "Not Found", "text/plain", "File not found".toByteArray())
                    } else {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, bounds)
                        var sample = 1
                        val targetSize = 600
                        while (bounds.outWidth / sample > targetSize || bounds.outHeight / sample > targetSize) {
                            sample *= 2
                        }
                        val opts = BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts)
                        if (bitmap != null) {
                            val baos = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 75, baos)
                            bitmap.recycle()
                            sendHttpResponse(rawOutput, 200, "OK", "image/jpeg", baos.toByteArray())
                        } else {
                            sendHttpResponse(rawOutput, 400, "Bad Request", "text/plain", "Cannot decode image".toByteArray())
                        }
                    }
                }
                else -> {
                    sendHttpResponse(rawOutput, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                }
            }
        } catch (e: Exception) {
            // Client disconnect or timeout
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }

    private fun sendHttpResponse(
        output: OutputStream,
        code: Int,
        statusText: String,
        contentType: String,
        body: ByteArray
    ) {
        val writer = PrintWriter(output)
        writer.print("HTTP/1.1 $code $statusText\r\n")
        writer.print("Content-Type: $contentType\r\n")
        writer.print("Content-Length: ${body.size}\r\n")
        writer.print("Access-Control-Allow-Origin: *\r\n")
        writer.print("Connection: close\r\n")
        writer.print("\r\n")
        writer.flush()
        output.write(body)
        output.flush()
    }

    private fun streamFileResponse(output: OutputStream, file: File, contentType: String) {
        val writer = PrintWriter(output)
        writer.print("HTTP/1.1 200 OK\r\n")
        writer.print("Content-Type: $contentType\r\n")
        writer.print("Content-Length: ${file.length()}\r\n")
        writer.print("Content-Disposition: attachment; filename=\"${file.name}\"\r\n")
        writer.print("Access-Control-Allow-Origin: *\r\n")
        writer.print("Connection: close\r\n")
        writer.print("\r\n")
        writer.flush()

        FileInputStream(file).use { fis ->
            val buffer = ByteArray(64 * 1024)
            var read: Int
            while (fis.read(buffer).also { read = it } != -1) {
                output.write(buffer, 0, read)
            }
        }
        output.flush()
    }
}
