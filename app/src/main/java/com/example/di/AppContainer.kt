package com.example.di

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.repository.ParentalSafetyRepository
import com.example.data.repository.ParentalSafetyRepositoryImpl
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.storage.FirebaseStorage

private val Context.dataStore by preferencesDataStore(name = "parental_safety_prefs")

class AppContainer(val context: Context) {
    val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }
    val firestore: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }
    val storage: FirebaseStorage by lazy { FirebaseStorage.getInstance() }
    val dataStore = context.dataStore

    private val sessionPrefs by lazy {
        context.applicationContext.getSharedPreferences("parental_safety_session", Context.MODE_PRIVATE)
    }

    @Synchronized
    fun getOrCreateParentId(): String {
        val existing = sessionPrefs.getString("unique_parent_id", null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val generated = "parent_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        sessionPrefs.edit().putString("unique_parent_id", generated).commit()
        return generated
    }

    @Synchronized
    fun getOrCreateChildId(): String {
        val existing = sessionPrefs.getString("unique_child_id", null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val generated = "child_" + java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        sessionPrefs.edit().putString("unique_child_id", generated).commit()
        return generated
    }

    fun saveAppModeSync(modeName: String) {
        sessionPrefs.edit().putString("cached_app_mode", modeName).apply()
    }

    fun isChildModeSync(): Boolean {
        return sessionPrefs.getString("cached_app_mode", "") == "CHILD"
    }

    val localSyncRepository: com.example.sync.local.LocalSyncRepository by lazy {
        com.example.sync.local.LocalSyncRepository(context.applicationContext)
    }

    val repository: ParentalSafetyRepository by lazy {
        ParentalSafetyRepositoryImpl(context.applicationContext, firestore, storage, localSyncRepository)
    }

    val p2pSessionHub: com.example.p2p.ParentP2pSessionHub by lazy {
        com.example.p2p.ParentP2pSessionHub(
            context = context.applicationContext,
            repository = repository,
            localSyncRepository = localSyncRepository
        )
    }
}


