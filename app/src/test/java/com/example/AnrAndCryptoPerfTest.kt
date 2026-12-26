package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.NotificationLog
import com.example.sync.local.LocalCryptoHelper
import com.example.sync.local.LocalSyncRepository
import com.example.sync.local.SyncLocalDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AnrAndCryptoPerfTest {

    private lateinit var context: Context
    private lateinit var db: SyncLocalDatabase
    private lateinit var crypto: LocalCryptoHelper
    private lateinit var localRepo: LocalSyncRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SyncLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        crypto = LocalCryptoHelper(context)
        localRepo = LocalSyncRepository(db, crypto)
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun localCryptoHelper_usesWrappedDekV2AndStaysFastAndV1Compatible() {
        val sample = "WhatsApp: Mom called you at 10:30 AM"
        val encrypted = crypto.encrypt(sample)
        assertTrue("Expected v2 DEK payload prefix", encrypted.startsWith("v2:"))

        // A fresh instance must unwrap the persisted DEK and decrypt identically
        val freshCrypto = LocalCryptoHelper(context)
        assertEquals(sample, freshCrypto.decrypt(encrypted))

        // Batch of 400 encrypt/decrypt cycles using in-memory DEK must stay fast
        val startMs = System.currentTimeMillis()
        val encryptedBatch = (1..200).map { idx ->
            crypto.encrypt("Title $idx") to crypto.encrypt("Message payload #$idx")
        }
        val decryptedBatch = encryptedBatch.map { (t, b) ->
            freshCrypto.decrypt(t) to freshCrypto.decrypt(b)
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals("Title 200", decryptedBatch.last().first)
        assertEquals("Message payload #200", decryptedBatch.last().second)
        assertTrue("Expected batch crypto to complete quickly, took ${elapsedMs}ms", elapsedMs < 3000L)

        // Legacy v1 ciphertext encrypted with fallback key must remain readable
        val prefs = context.getSharedPreferences("parental_safety_crypto_fallback", Context.MODE_PRIVATE)
        val fallbackKeyB64 = prefs.getString("aes_fallback_k1", null)
            ?: ByteArray(32).also { SecureRandom().nextBytes(it) }.let { raw ->
                Base64.encodeToString(raw, Base64.NO_WRAP).also {
                    prefs.edit().putString("aes_fallback_k1", it).apply()
                }
            }
        val keySpec = SecretKeySpec(Base64.decode(fallbackKeyB64, Base64.NO_WRAP), "AES")
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
        val legacyCt = cipher.doFinal("Legacy v1 Alert".toByteArray(Charsets.UTF_8))
        val legacyStored = "v1:${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(legacyCt, Base64.NO_WRAP)}"

        assertEquals("Legacy v1 Alert", freshCrypto.decrypt(legacyStored))
    }

    @Test
    fun observeRecentParentNotifications_capsPreviewWhileCountStaysAccurate() = runBlocking {
        val childId = "child_multi_1"
        val items = (1..10).map { idx ->
            NotificationLog(
                id = "n_$idx",
                packageName = "com.whatsapp",
                title = "Sender $idx",
                text = "Body $idx",
                timestamp = 1_700_000_000_000L + idx * 1000L
            )
        }
        localRepo.saveParentNotificationBatch(childId, items)

        val recent = localRepo.observeRecentParentNotifications(childId, limit = 3).first()
        val count = localRepo.observeParentNotificationCount(childId).first()

        assertEquals(10, count)
        assertEquals(3, recent.size)
        assertEquals("Sender 10", recent.first().title)
        assertEquals("Sender 8", recent.last().title)
    }
}
