package com.example

import com.example.p2p.DownloadedFileSaver
import com.example.p2p.P2pConnectionState
import com.example.p2p.P2pDirectoryPage
import com.example.p2p.P2pFileComplete
import com.example.p2p.P2pFileItem
import com.example.p2p.P2pFileMetadata
import com.example.p2p.P2pFileProtocol
import com.example.p2p.P2pStorageStatus
import com.example.p2p.SharedStorageBrowser
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P2pFileTransferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `small and large chunked binary transfer roundtrip verifies size and SHA-256`() {
        val payloads = listOf(
            ByteArray(0),
            "Hello WebRTC P2P!".toByteArray(Charsets.UTF_8),
            Random(42).nextBytes(410 * 1024 + 333) // ~410 KB -> 26 chunks @ 16 KB
        )

        for ((idx, originalBytes) in payloads.withIndex()) {
            val transferId = P2pFileProtocol.normalizeTransferId("tx-$idx-abcdef1234567890")
            val chunkSize = P2pFileProtocol.DEFAULT_CHUNK_SIZE
            val expectedChunks = P2pFileProtocol.calculateTotalChunks(originalBytes.size.toLong(), chunkSize)

            val senderDigest = MessageDigest.getInstance("SHA-256")
            val receiverDigest = MessageDigest.getInstance("SHA-256")
            val reassembled = ByteArrayOutputStream(originalBytes.size)

            var chunkIndex = 0
            var offset = 0
            while (offset < originalBytes.size) {
                val len = minOf(chunkSize, originalBytes.size - offset)
                val slice = originalBytes.copyOfRange(offset, offset + len)
                senderDigest.update(slice)

                val wireFrame = P2pFileProtocol.encodeChunkFrame(
                    transferId = transferId,
                    chunkIndex = chunkIndex,
                    totalChunks = expectedChunks,
                    payload = slice,
                    payloadLength = len
                )
                val decoded = P2pFileProtocol.decodeChunkFrame(wireFrame)
                assertNotNull("Decoded frame should not be null", decoded)
                assertEquals(transferId, decoded!!.transferId)
                assertEquals(chunkIndex, decoded.chunkIndex)
                assertEquals(expectedChunks, decoded.totalChunks)
                assertEquals(len, decoded.payload.size)

                reassembled.write(decoded.payload)
                receiverDigest.update(decoded.payload)

                offset += len
                chunkIndex++
            }

            assertEquals(expectedChunks, chunkIndex)
            assertArrayEquals(originalBytes, reassembled.toByteArray())
            val senderSha = P2pFileProtocol.sha256Hex(senderDigest)
            val receiverSha = P2pFileProtocol.sha256Hex(receiverDigest)
            assertEquals(senderSha, receiverSha)

            // Verify corruption detection
            if (originalBytes.isNotEmpty()) {
                val corrupted = reassembled.toByteArray().copyOf()
                corrupted[0] = (corrupted[0].toInt() xor 0xFF).toByte()
                val badDigest = MessageDigest.getInstance("SHA-256").apply { update(corrupted) }
                assertNotEquals(senderSha, P2pFileProtocol.sha256Hex(badDigest))
            }
        }
    }

    @Test
    fun `control messages JSON roundtrip carries metadata only without base64 file payloads`() {
        val dirPage = P2pDirectoryPage(
            requestId = "req-100",
            path = "/storage/emulated/0/Documents",
            parentPath = "/storage/emulated/0",
            rootPath = "/storage/emulated/0",
            page = 1,
            pageSize = 60,
            totalCount = 125,
            hasMore = true,
            permissionDenied = false,
            error = null,
            entries = listOf(
                P2pFileItem("Notes", "/storage/emulated/0/Documents/Notes", true, 0L, 1700000000L, "directory"),
                P2pFileItem("report.pdf", "/storage/emulated/0/Documents/report.pdf", false, 204800L, 1700000500L, "application/pdf")
            )
        )
        val rawDirJson = P2pFileProtocol.buildListDirRes(dirPage)
        assertFalse(rawDirJson.contains("base64", ignoreCase = true))
        val parsedDir = P2pFileProtocol.parseListDirRes(JSONObject(rawDirJson))
        assertEquals(dirPage, parsedDir)

        val status = P2pStorageStatus(true, "/storage/emulated/0", 34, "Granted")
        assertEquals(status, P2pFileProtocol.parseStorageStatusRes(JSONObject(P2pFileProtocol.buildStorageStatusRes(status))))

        val meta = P2pFileMetadata(
            transferId = P2pFileProtocol.normalizeTransferId("abc123"),
            fileName = "video.mp4",
            path = "/storage/emulated/0/Movies/video.mp4",
            mimeType = "video/mp4",
            totalSize = 5_000_000L,
            chunkSize = P2pFileProtocol.DEFAULT_CHUNK_SIZE,
            totalChunks = P2pFileProtocol.calculateTotalChunks(5_000_000L, P2pFileProtocol.DEFAULT_CHUNK_SIZE)
        )
        assertEquals(meta, P2pFileProtocol.parseFileMeta(JSONObject(P2pFileProtocol.buildFileMeta(meta))))

        val complete = P2pFileComplete(
            transferId = meta.transferId,
            totalChunks = meta.totalChunks,
            totalBytesSent = meta.totalSize,
            sha256 = "deadbeef"
        )
        assertEquals(complete, P2pFileProtocol.parseFileComplete(JSONObject(P2pFileProtocol.buildFileComplete(complete))))
    }

    @Test
    fun `shared storage browser supports nested folders, empty folders, and pagination`() {
        val root = tempFolder.newFolder("shared_root")
        val nested = File(root, "DCIM/Camera").apply { mkdirs() }
        val emptyDir = File(root, "EmptyFolder").apply { mkdirs() }
        File(root, ".hidden_secret.txt").writeText("hidden")

        // Create 135 files in nested folder for pagination testing (pageSize = 60 -> 60 + 60 + 15)
        for (i in 1..135) {
            File(nested, "photo_%03d.jpg".format(i)).writeBytes(ByteArray(128))
        }

        val browser = SharedStorageBrowser(
            storageRootProvider = { root },
            permissionChecker = { true },
            sdkIntProvider = { 34 }
        )

        // Root listing
        val rootPage = browser.listDirectory("r1", "", page = 0, pageSize = 60)
        assertNull(rootPage.error)
        assertFalse(rootPage.permissionDenied)
        assertNull(rootPage.parentPath)
        assertEquals(2, rootPage.totalCount) // DCIM and EmptyFolder (hidden file excluded)
        assertTrue(rootPage.entries.all { it.isDirectory })
        assertEquals(listOf("DCIM", "EmptyFolder"), rootPage.entries.map { it.name })

        // Empty folder
        val emptyPage = browser.listDirectory("r2", emptyDir.absolutePath, page = 0, pageSize = 60)
        assertNull(emptyPage.error)
        assertFalse(emptyPage.permissionDenied)
        assertEquals(0, emptyPage.totalCount)
        assertTrue(emptyPage.entries.isEmpty())
        assertEquals(root.canonicalPath, emptyPage.parentPath)

        // Paginated large directory
        val p0 = browser.listDirectory("r3", nested.absolutePath, page = 0, pageSize = 60)
        assertEquals(135, p0.totalCount)
        assertEquals(60, p0.entries.size)
        assertTrue(p0.hasMore)
        assertEquals(File(root, "DCIM").canonicalPath, p0.parentPath)

        val p1 = browser.listDirectory("r4", nested.absolutePath, page = 1, pageSize = 60)
        assertEquals(60, p1.entries.size)
        assertTrue(p1.hasMore)

        val p2 = browser.listDirectory("r5", nested.absolutePath, page = 2, pageSize = 60)
        assertEquals(15, p2.entries.size)
        assertFalse(p2.hasMore)

        val allNames = (p0.entries + p1.entries + p2.entries).map { it.name }
        assertEquals(135, allNames.toSet().size)
    }

    @Test
    fun `shared storage browser blocks Android restricted folders and path traversal`() {
        val outerPrivate = tempFolder.newFolder("private_app_data")
        val privateFile = File(outerPrivate, "secret.db").apply { writeText("top-secret") }

        val root = tempFolder.newFolder("shared_root_restricted")
        val androidData = File(root, "Android/data/com.other.app").apply { mkdirs() }
        val androidDataFile = File(androidData, "token.txt").apply { writeText("private") }
        val androidObb = File(root, "Android/obb/com.game").apply { mkdirs() }
        val androidSandbox = File(root, "Android/sandbox").apply { mkdirs() }
        val allowedDocs = File(root, "Documents").apply { mkdirs() }
        val allowedFile = File(allowedDocs, "homework.txt").apply { writeText("math") }

        val browser = SharedStorageBrowser(
            storageRootProvider = { root },
            permissionChecker = { true },
            sdkIntProvider = { 34 }
        )

        assertTrue(browser.isPathAllowed(allowedDocs))
        assertTrue(browser.isPathAllowed(allowedFile))
        assertFalse(browser.isPathAllowed(androidData))
        assertFalse(browser.isPathAllowed(androidDataFile))
        assertFalse(browser.isPathAllowed(androidObb))
        assertFalse(browser.isPathAllowed(androidSandbox))
        assertFalse(browser.isPathAllowed(privateFile))

        // Path traversal attempt
        val traversal = File(root, "../private_app_data/secret.db")
        val (resolvedTraversal, traversalErr) = browser.resolveReadableFile(traversal.path)
        assertNull(resolvedTraversal)
        assertEquals("RESTRICTED_PATH", traversalErr?.first)

        // Restricted Android/data browse attempt
        val restrictedBrowse = browser.listDirectory("r_bad", androidData.absolutePath)
        assertTrue(restrictedBrowse.permissionDenied)
        assertTrue(restrictedBrowse.entries.isEmpty())

        // Restricted Android/data file read attempt
        val (resolvedRestricted, restrictedErr) = browser.resolveReadableFile(androidDataFile.absolutePath)
        assertNull(resolvedRestricted)
        assertEquals("RESTRICTED_PATH", restrictedErr?.first)

        // Allowed file succeeds
        val (resolvedAllowed, allowedErr) = browser.resolveReadableFile(allowedFile.absolutePath)
        assertNotNull(resolvedAllowed)
        assertNull(allowedErr)
    }

    @Test
    fun `shared storage browser handles permission denial and dynamic permission revocation`() {
        val root = tempFolder.newFolder("shared_perm_root")
        val sampleFile = File(root, "notes.txt").apply { writeText("hello") }
        var isPermissionGranted = false

        val browser = SharedStorageBrowser(
            storageRootProvider = { root },
            permissionChecker = { isPermissionGranted },
            sdkIntProvider = { 34 }
        )

        // Initially denied
        assertFalse(browser.getStorageStatus().hasPermission)
        val deniedList = browser.listDirectory("p1", "")
        assertTrue(deniedList.permissionDenied)
        assertTrue(deniedList.entries.isEmpty())
        val (deniedFile, deniedErr) = browser.resolveReadableFile(sampleFile.absolutePath)
        assertNull(deniedFile)
        assertEquals("PERMISSION_DENIED", deniedErr?.first)

        // Permission granted
        isPermissionGranted = true
        assertTrue(browser.getStorageStatus().hasPermission)
        val allowedList = browser.listDirectory("p2", "")
        assertFalse(allowedList.permissionDenied)
        assertEquals(1, allowedList.entries.size)
        val (okFile, okErr) = browser.resolveReadableFile(sampleFile.absolutePath)
        assertNotNull(okFile)
        assertNull(okErr)

        // Permission revoked mid-session
        isPermissionGranted = false
        val revokedList = browser.listDirectory("p3", "")
        assertTrue(revokedList.permissionDenied)
        val (revokedFile, revokedErr) = browser.resolveReadableFile(sampleFile.absolutePath)
        assertNull(revokedFile)
        assertEquals("PERMISSION_DENIED", revokedErr?.first)
    }

    @Test
    fun `downloaded file saver sanitizes unsafe filenames`() {
        assertEquals("report.pdf", DownloadedFileSaver.sanitizeFileName("/storage/emulated/0/report.pdf"))
        assertEquals("my_file_2026_.txt", DownloadedFileSaver.sanitizeFileName("my:file*2026?.txt"))
        assertTrue(DownloadedFileSaver.sanitizeFileName("   ").startsWith("downloaded_file_"))
    }

    @Test
    fun `connection states expose all required truthful labels`() {
        assertEquals("Connecting", P2pConnectionState.CONNECTING.label)
        assertEquals("Connected (Direct P2P)", P2pConnectionState.CONNECTED_DIRECT.label)
        assertEquals("Reconnecting", P2pConnectionState.RECONNECTING.label)
        assertEquals("Connection Failed", P2pConnectionState.CONNECTION_FAILED.label)
        assertEquals("Child Offline", P2pConnectionState.CHILD_OFFLINE.label)
    }
}
