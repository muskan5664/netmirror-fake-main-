package com.example.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.Alert
import com.example.data.model.AppUsageData
import com.example.data.model.AppUsageSnapshot
import com.example.data.model.CallLogEntry
import com.example.data.model.CallLogsSnapshot
import com.example.data.model.Child
import com.example.data.model.LiveStreamSession
import com.example.data.model.LocationData
import com.example.data.model.DirectoryBrowseResult
import com.example.data.model.FileTransferPacket
import com.example.data.model.NotificationLog
import com.example.data.model.NotificationLogsSnapshot
import com.example.data.model.PairingCode
import com.example.data.model.RemoteFileEntry
import com.example.data.model.RemoteFilesSnapshot
import com.example.data.model.SafeZone
import com.example.data.model.SmsLog
import com.example.data.model.SmsLogsSnapshot
import com.example.data.model.WebHistory
import com.example.data.model.WebHistorySnapshot
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

class ParentalSafetyRepositoryImpl(
    private val context: Context,
    private val firestore: FirebaseFirestore,
    private val storage: FirebaseStorage
) : ParentalSafetyRepository {

    private val localPrefs: SharedPreferences by lazy {
        context.getSharedPreferences("local_pairing_prefs", Context.MODE_PRIVATE)
    }

    private val lastSyncRequestSentAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lastFileSyncRequestSentAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun getFirebaseIdToken(): String? {
        return try {
            val auth = com.google.firebase.auth.FirebaseAuth.getInstance()
            val user = auth.currentUser ?: try {
                withTimeout(4000L) { auth.signInAnonymously().await().user }
            } catch (_: Exception) {
                null
            }
            if (user != null) {
                withTimeout(4000L) { user.getIdToken(false).await()?.token }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun childToJson(child: Child): String {
        val obj = JSONObject()
        obj.put("id", child.id)
        obj.put("name", child.name)
        obj.put("parentId", child.parentId)
        val parentsArr = JSONArray()
        for (pid in child.parentIds) {
            parentsArr.put(pid)
        }
        obj.put("parentIds", parentsArr)
        obj.put("isOnline", child.isOnline)
        obj.put("batteryLevel", child.batteryLevel)
        obj.put("isCharging", child.isCharging)
        obj.put("lastSyncTime", child.lastSyncTime)
        obj.put("sirenActive", child.sirenActive)
        obj.put("safeZoneName", child.safeZoneName)
        obj.put("safeZoneLatitude", child.safeZoneLatitude)
        obj.put("safeZoneLongitude", child.safeZoneLongitude)
        obj.put("safeZoneRadiusMeters", child.safeZoneRadiusMeters.toDouble())
        obj.put("notificationTitle", child.notificationTitle)
        obj.put("notificationMessage", child.notificationMessage)
        if (child.lastLocation != null) {
            val loc = JSONObject()
            loc.put("latitude", child.lastLocation.latitude)
            loc.put("longitude", child.lastLocation.longitude)
            loc.put("timestamp", child.lastLocation.timestamp)
            loc.put("accuracy", child.lastLocation.accuracy.toDouble())
            obj.put("lastLocation", loc)
        }
        return obj.toString()
    }

    private fun jsonToChild(jsonStr: String): Child? {
        return try {
            val obj = JSONObject(jsonStr)
            var locData: LocationData? = null
            if (obj.has("lastLocation") && !obj.isNull("lastLocation")) {
                val loc = obj.getJSONObject("lastLocation")
                locData = LocationData(
                    latitude = loc.optDouble("latitude", 0.0),
                    longitude = loc.optDouble("longitude", 0.0),
                    timestamp = loc.optLong("timestamp", 0L),
                    accuracy = loc.optDouble("accuracy", 0.0).toFloat()
                )
            }
            val legacyParentId = obj.optString("parentId", "")
            val parentIdsList = mutableListOf<String>()
            if (obj.has("parentIds")) {
                val arr = obj.optJSONArray("parentIds")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val p = arr.optString(i, "")
                        if (p.isNotEmpty() && !parentIdsList.contains(p)) {
                            parentIdsList.add(p)
                        }
                    }
                }
            }
            if (legacyParentId.isNotEmpty() && !parentIdsList.contains(legacyParentId)) {
                parentIdsList.add(legacyParentId)
            }
            Child(
                id = obj.optString("id", ""),
                name = obj.optString("name", "Child Device"),
                parentId = legacyParentId.ifEmpty { parentIdsList.firstOrNull() ?: "" },
                parentIds = parentIdsList,
                isOnline = obj.optBoolean("isOnline", false),
                batteryLevel = obj.optInt("batteryLevel", 100),
                isCharging = obj.optBoolean("isCharging", false),
                lastSyncTime = obj.optLong("lastSyncTime", 0L),
                lastLocation = locData,
                sirenActive = obj.optBoolean("sirenActive", false),
                safeZoneName = obj.optString("safeZoneName", ""),
                safeZoneLatitude = obj.optDouble("safeZoneLatitude", 0.0),
                safeZoneLongitude = obj.optDouble("safeZoneLongitude", 0.0),
                safeZoneRadiusMeters = obj.optDouble("safeZoneRadiusMeters", 200.0).toFloat(),
                notificationTitle = obj.optString("notificationTitle", "Parental Safety Active"),
                notificationMessage = obj.optString("notificationMessage", "24/7 Safety & Background Protection Active")
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun saveChildLocally(child: Child) {
        localPrefs.edit()
            .putString("child_${child.id}", childToJson(child))
            .apply()
    }

    private fun getLocalChild(childId: String): Child? {
        val json = localPrefs.getString("child_$childId", null) ?: return null
        return jsonToChild(json)
    }

    private fun removeLocalChild(childId: String) {
        localPrefs.edit().remove("child_$childId").apply()
    }

    private fun getLocalChildren(parentId: String): List<Child> {
        if (parentId.isEmpty()) return emptyList()
        val list = mutableListOf<Child>()
        for ((key, value) in localPrefs.all) {
            if (key.startsWith("child_") && value is String) {
                val c = jsonToChild(value)
                if (c != null && (c.parentId == parentId || c.parentIds.contains(parentId))) {
                    list.add(c)
                }
            }
        }
        return list
    }

    private fun parseChildSnapshot(doc: com.google.firebase.firestore.DocumentSnapshot): Child? {
        val parsed = doc.toObject(Child::class.java) ?: return null
        val onlineField = doc.getBoolean("isOnline") ?: doc.getBoolean("online") ?: parsed.isOnline
        val chargingField = doc.getBoolean("isCharging") ?: doc.getBoolean("charging") ?: parsed.isCharging
        val lockedField = doc.getBoolean("isDeviceLocked") ?: doc.getBoolean("deviceLocked") ?: parsed.isDeviceLocked
        val resolvedId = parsed.id.ifEmpty { doc.id }
        return parsed.copy(
            id = resolvedId,
            isOnline = onlineField,
            isCharging = chargingField,
            isDeviceLocked = lockedField
        )
    }

    private fun describeFirestoreError(e: Exception, action: String): String {
        val ffe = e as? com.google.firebase.firestore.FirebaseFirestoreException
            ?: e.cause as? com.google.firebase.firestore.FirebaseFirestoreException
        return when (ffe?.code) {
            com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                "Firebase PERMISSION_DENIED while $action. Update Firestore Rules in Firebase Console."
            com.google.firebase.firestore.FirebaseFirestoreException.Code.NOT_FOUND ->
                "Cloud Firestore database is not created yet in Firebase Console (NOT_FOUND)."
            com.google.firebase.firestore.FirebaseFirestoreException.Code.FAILED_PRECONDITION ->
                "Firestore precondition failed while $action. Check Firebase Console setup."
            com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                "Firebase Rules require authentication (UNAUTHENTICATED). Allow read/write in Firestore Rules."
            com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAVAILABLE ->
                "Cannot reach Firebase Cloud while $action. Check internet connection."
            com.google.firebase.firestore.FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
                "Firebase daily free quota exceeded (RESOURCE_EXHAUSTED). Quota resets at 12:30 PM IST."
            com.google.firebase.firestore.FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                "Firebase Cloud timed out while $action. Check mobile data/Wi-Fi and retry."
            else -> if (e is kotlinx.coroutines.TimeoutCancellationException) {
                "Connection timed out while $action. Check internet and try again."
            } else {
                "Cloud sync failed while $action: ${e.localizedMessage ?: e.message ?: "Unknown error"}"
            }
        }
    }

    private suspend fun writePairingCodeViaFirestoreRest(
        code: String,
        parentId: String,
        createdAt: Long
    ): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
        try {
            val options = FirebaseApp.getInstance().options
            val projectId = options.projectId?.takeIf { it.isNotBlank() } ?: return@withContext Pair(false, null)
            val apiKey = options.apiKey.takeIf { it.isNotBlank() } ?: return@withContext Pair(false, null)
            val idToken = getFirebaseIdToken()
            val url = "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/pairingCodes/$code?key=$apiKey"
            val fields = JSONObject().apply {
                put("code", JSONObject().put("stringValue", code))
                put("parentId", JSONObject().put("stringValue", parentId))
                put("createdAt", JSONObject().put("integerValue", createdAt.toString()))
            }
            val bodyJson = JSONObject().put("fields", fields).toString()
            val reqBuilder = Request.Builder()
                .url(url)
                .patch(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (!idToken.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $idToken")
            }
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (response.isSuccessful) {
                    android.util.Log.d("ParentalSafetyRepo", "Pairing code $code synced via Firestore HTTPS REST")
                    Pair(true, null)
                } else {
                    android.util.Log.w("ParentalSafetyRepo", "Firestore REST write HTTP ${response.code}")
                    val errHint = when (response.code) {
                        401, 403 -> "Firebase PERMISSION_DENIED (HTTP ${response.code}). Check Firestore Rules & Anonymous Auth."
                        404 -> "Firestore database not found (HTTP 404). Create Firestore Database in Firebase Console."
                        429 -> "Firebase daily free quota exceeded (HTTP 429)."
                        else -> "Firebase HTTP ${response.code} error. Check internet and retry."
                    }
                    Pair(false, errHint)
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "Firestore REST write failed: ${e.message}")
            Pair(false, null)
        }
    }

    private suspend fun readPairingCodeViaFirestoreRest(code: String): Pair<String, Long>? = withContext(Dispatchers.IO) {
        try {
            val options = FirebaseApp.getInstance().options
            val projectId = options.projectId?.takeIf { it.isNotBlank() } ?: return@withContext null
            val apiKey = options.apiKey.takeIf { it.isNotBlank() } ?: return@withContext null
            val idToken = getFirebaseIdToken()
            val url = "https://firestore.googleapis.com/v1/projects/$projectId/databases/(default)/documents/pairingCodes/$code?key=$apiKey"
            val reqBuilder = Request.Builder().url(url).get()
            if (!idToken.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $idToken")
            }
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val raw = response.body?.string() ?: return@withContext null
                val root = JSONObject(raw)
                val fields = root.optJSONObject("fields") ?: return@withContext null
                val parentId = fields.optJSONObject("parentId")?.optString("stringValue", "")
                    ?.replace(Regex("\\s+"), "") ?: ""
                if (parentId.isEmpty()) return@withContext null
                val createdObj = fields.optJSONObject("createdAt")
                val createdAt = createdObj?.optString("integerValue")?.toLongOrNull()
                    ?: createdObj?.optLong("integerValue", 0L)
                    ?: createdObj?.optDouble("doubleValue", 0.0)?.toLong()
                    ?: 0L
                Pair(parentId, createdAt)
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "Firestore REST read failed: ${e.message}")
            null
        }
    }

    private suspend fun writePairingCodeViaRtdbRest(
        code: String,
        parentId: String,
        createdAt: Long
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val dbUrl = FirebaseApp.getInstance().options.databaseUrl?.trimEnd('/')
                ?.takeIf { it.isNotBlank() } ?: return@withContext false
            val url = "$dbUrl/pairingCodes/$code.json"
            val payload = JSONObject().apply {
                put("code", code)
                put("parentId", parentId)
                put("createdAt", createdAt)
            }.toString()
            val request = Request.Builder()
                .url(url)
                .put(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    android.util.Log.d("ParentalSafetyRepo", "Pairing code $code synced via Realtime DB REST")
                    true
                } else {
                    android.util.Log.w("ParentalSafetyRepo", "RTDB REST write HTTP ${response.code}")
                    false
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "RTDB REST write failed: ${e.message}")
            false
        }
    }

    private suspend fun readPairingCodeViaRtdbRest(code: String): Pair<String, Long>? = withContext(Dispatchers.IO) {
        try {
            val dbUrl = FirebaseApp.getInstance().options.databaseUrl?.trimEnd('/')
                ?.takeIf { it.isNotBlank() } ?: return@withContext null
            val url = "$dbUrl/pairingCodes/$code.json"
            val request = Request.Builder().url(url).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val raw = response.body?.string()?.trim() ?: return@withContext null
                if (raw.isEmpty() || raw == "null") return@withContext null
                val obj = JSONObject(raw)
                val parentId = obj.optString("parentId", "").replace(Regex("\\s+"), "")
                if (parentId.isEmpty()) return@withContext null
                val createdAt = obj.optLong("createdAt", 0L)
                Pair(parentId, createdAt)
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "RTDB REST read failed: ${e.message}")
            null
        }
    }

    private suspend fun deletePairingCodeViaRtdbRest(code: String) = withContext(Dispatchers.IO) {
        try {
            val dbUrl = FirebaseApp.getInstance().options.databaseUrl?.trimEnd('/')
                ?.takeIf { it.isNotBlank() } ?: return@withContext
            val request = Request.Builder().url("$dbUrl/pairingCodes/$code.json").delete().build()
            httpClient.newCall(request).execute().close()
        } catch (_: Exception) {
        }
    }

    override suspend fun syncPairingCodeToCloud(code: String, parentId: String): Result<String> {
        val cleanCode = code.replace(Regex("\\s+"), "")
        val cleanParentId = parentId.replace(Regex("\\s+"), "")
        val now = System.currentTimeMillis()

        // Always cache locally immediately (supports same-device testing & instant state)
        localPrefs.edit()
            .putString("active_code", cleanCode)
            .putString("code_parent_id", cleanParentId)
            .putLong("code_created_at", now)
            .apply()

        // Ensure silent auth has settled before writing to Firestore (prevents cold-start stalls)
        try {
            val auth = com.google.firebase.auth.FirebaseAuth.getInstance()
            if (auth.currentUser == null) {
                withTimeout(4000L) { auth.signInAnonymously().await() }
            }
        } catch (_: Exception) {}

        var primaryError: Exception? = null

        // Tier 1: Cloud Firestore SDK using plain Map (12s timeout for slow mobile 4G networks)
        try {
            val payload = mapOf(
                "code" to cleanCode,
                "parentId" to cleanParentId,
                "createdAt" to now
            )
            withTimeout(12000L) {
                firestore.collection("pairingCodes").document(cleanCode).set(payload).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "Pairing code $cleanCode synced to Firestore SDK for $cleanParentId")
            return Result.success("Firebase Cloud")
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "Firestore SDK pairing code write failed: ${e.message}", e)
            primaryError = e
        }

        // Tier 2: Firestore HTTPS REST API fallback (works when gRPC is stalled on 4G/hotspot networks)
        val (restOk, restErrHint) = writePairingCodeViaFirestoreRest(cleanCode, cleanParentId, now)
        if (restOk) {
            return Result.success("Firebase Cloud (HTTPS)")
        }

        // Tier 3: Firebase Realtime Database HTTPS REST fallback
        if (writePairingCodeViaRtdbRest(cleanCode, cleanParentId, now)) {
            return Result.success("Firebase Realtime DB")
        }

        val detail = restErrHint ?: if (primaryError != null) {
            describeFirestoreError(primaryError, "syncing pairing code")
        } else {
            "Cloud sync failed while syncing pairing code. Check internet or Firebase Rules."
        }
        return Result.failure(IllegalStateException(detail, primaryError))
    }

    override suspend fun generatePairingCode(parentId: String): String {
        val cleanParentId = parentId.replace(Regex("\\s+"), "")
        val code = (100000..999999).random().toString()
        syncPairingCodeToCloud(code, cleanParentId)
        return code
    }

    override fun getChildren(parentId: String): Flow<List<Child>> = callbackFlow {
        val cleanParentId = parentId.replace(Regex("\\s+"), "")
        val legacyChildrenMap = java.util.concurrent.ConcurrentHashMap<String, Child>()
        val arrayChildrenMap = java.util.concurrent.ConcurrentHashMap<String, Child>()
        var legacySyncedFromServer = false
        var arraySyncedFromServer = false

        fun emitMerged() {
            val map = linkedMapOf<String, Child>()
            // Only merge local cache BEFORE server confirms the live list; once server responds, Firestore is source of truth
            if (!legacySyncedFromServer && !arraySyncedFromServer) {
                for (c in getLocalChildren(cleanParentId)) {
                    map[c.id] = c
                }
            }
            for ((id, c) in legacyChildrenMap) {
                map[id] = c
            }
            for ((id, c) in arrayChildrenMap) {
                map[id] = c
            }
            trySend(map.values.sortedByDescending { it.lastSyncTime })
        }

        emitMerged()

        var listenerLegacy: com.google.firebase.firestore.ListenerRegistration? = null
        var listenerArray: com.google.firebase.firestore.ListenerRegistration? = null

        try {
            listenerLegacy = firestore.collection("children")
                .whereEqualTo("parentId", cleanParentId)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        android.util.Log.e("ParentalSafetyRepo", "getChildren legacy listener error: ${error.code} ${error.message}")
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (!snapshot.metadata.isFromCache) {
                            legacySyncedFromServer = true
                        }
                        legacyChildrenMap.clear()
                        for (doc in snapshot.documents) {
                            val c = parseChildSnapshot(doc)
                            if (c != null) {
                                legacyChildrenMap[c.id] = c
                            }
                        }
                        emitMerged()
                    }
                }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "Firestore getChildren legacy listener: ${e.message}")
        }

        try {
            listenerArray = firestore.collection("children")
                .whereArrayContains("parentIds", cleanParentId)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        android.util.Log.e("ParentalSafetyRepo", "getChildren array listener error: ${error.code} ${error.message}")
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (!snapshot.metadata.isFromCache) {
                            arraySyncedFromServer = true
                        }
                        arrayChildrenMap.clear()
                        for (doc in snapshot.documents) {
                            val c = parseChildSnapshot(doc)
                            if (c != null) {
                                arrayChildrenMap[c.id] = c
                            }
                        }
                        emitMerged()
                    }
                }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "Firestore getChildren array listener: ${e.message}")
        }

        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith("child_")) {
                emitMerged()
            }
        }
        localPrefs.registerOnSharedPreferenceChangeListener(prefListener)

        awaitClose {
            listenerLegacy?.remove()
            listenerArray?.remove()
            localPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        }
    }

    override suspend fun removeChild(childId: String) {
        removeLocalChild(childId)
        try {
            firestore.collection("liveStreams").document(childId).delete()
        } catch (e: Exception) {
            // Ignore
        }
        try {
            val docRef = firestore.collection("children").document(childId)
            docRef.delete().await()
        } catch (e: Exception) {
            try {
                val updates = mapOf(
                    "parentId" to "",
                    "parentIds" to emptyList<String>(),
                    "isOnline" to false
                )
                firestore.collection("children").document(childId).update(updates).await()
            } catch (e2: Exception) {
                // Ignore
            }
        }
    }

    override suspend fun renameChild(childId: String, newName: String) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(name = newName))
        }
        try {
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(mapOf("name" to newName), SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "renameChild cloud sync failed: ${e.message}")
        }
    }

    override fun getChildAlerts(childId: String): Flow<List<Alert>> = callbackFlow {
        val listener = firestore.collection("children").document(childId).collection("alerts")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(50)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    android.util.Log.w("ParentalSafetyRepo", "getChildAlerts error: ${error.message}")
                    return@addSnapshotListener
                }
                val alerts = snapshot?.documents?.mapNotNull { it.toObject(Alert::class.java) } ?: emptyList()
                trySend(alerts)
            }
        awaitClose { listener.remove() }
    }

    override fun getChildSafeZones(childId: String): Flow<List<SafeZone>> = callbackFlow {
        val listener = firestore.collection("children").document(childId).collection("safeZones")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    android.util.Log.w("ParentalSafetyRepo", "getChildSafeZones error: ${error.message}")
                    return@addSnapshotListener
                }
                val zones = snapshot?.documents?.mapNotNull { it.toObject(SafeZone::class.java) } ?: emptyList()
                trySend(zones)
            }
        awaitClose { listener.remove() }
    }

    override suspend fun addSafeZone(childId: String, safeZone: SafeZone) {
        val id = if (safeZone.id.isEmpty()) UUID.randomUUID().toString() else safeZone.id
        val zoneToSave = safeZone.copy(id = id)
        firestore.collection("children").document(childId).collection("safeZones").document(id).set(zoneToSave).await()
    }

    override suspend fun removeSafeZone(childId: String, zoneId: String) {
        firestore.collection("children").document(childId).collection("safeZones").document(zoneId).delete().await()
    }

    override fun getChildLocations(childId: String): Flow<List<LocationData>> = callbackFlow {
        val listener = firestore.collection("children").document(childId).collection("locations")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(100)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    android.util.Log.w("ParentalSafetyRepo", "getChildLocations error: ${error.message}")
                    return@addSnapshotListener
                }
                val locations = snapshot?.documents?.mapNotNull { it.toObject(LocationData::class.java) } ?: emptyList()
                trySend(locations)
            }
        awaitClose { listener.remove() }
    }

    override suspend fun triggerSiren(childId: String, active: Boolean) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(sirenActive = active))
        }
        try {
            firestore.collection("children").document(childId)
                .set(mapOf("sirenActive" to active), SetOptions.merge())
                .await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "triggerSiren cloud sync failed: ${e.message}")
        }
    }

    override suspend fun updateSafeZone(childId: String, name: String, lat: Double, lng: Double, radius: Float) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(
                safeZoneName = name,
                safeZoneLatitude = lat,
                safeZoneLongitude = lng,
                safeZoneRadiusMeters = radius
            ))
        }
        try {
            val map = mapOf(
                "safeZoneName" to name,
                "safeZoneLatitude" to lat,
                "safeZoneLongitude" to lng,
                "safeZoneRadiusMeters" to radius
            )
            firestore.collection("children").document(childId)
                .set(map, SetOptions.merge())
                .await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateSafeZone cloud sync failed: ${e.message}")
        }
    }

    override suspend fun updateChildNotification(childId: String, title: String, message: String) {
        val cleanTitle = title.trim().ifEmpty { "Parental Safety Active" }
        val cleanMessage = message.trim().ifEmpty { "24/7 Safety & Background Protection Active" }
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(
                notificationTitle = cleanTitle,
                notificationMessage = cleanMessage
            ))
        }
        try {
            val map = mapOf(
                "notificationTitle" to cleanTitle,
                "notificationMessage" to cleanMessage
            )
            firestore.collection("children").document(childId)
                .set(map, SetOptions.merge())
                .await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateChildNotification cloud sync failed: ${e.message}")
        }
    }

    override suspend fun pairWithParent(childId: String, code: String): Boolean {
        val cleanCode = code.replace(Regex("\\s+"), "")
        if (cleanCode.length != 6) return false

        var foundParentId: String? = null
        var cloudLookupFailed: Exception? = null

        fun isFresh(createdAt: Long): Boolean =
            createdAt == 0L || (System.currentTimeMillis() - createdAt) < 3600_000L

        // Tier 1: Fetch live from Cloud Firestore Server SDK
        try {
            val codeDoc = withTimeout(6000L) {
                firestore.collection("pairingCodes")
                    .document(cleanCode)
                    .get(com.google.firebase.firestore.Source.SERVER)
                    .await()
            }
            if (codeDoc.exists()) {
                val rawParentId = codeDoc.getString("parentId")
                    ?: codeDoc.toObject(PairingCode::class.java)?.parentId
                val createdAt = codeDoc.getLong("createdAt")
                    ?: codeDoc.toObject(PairingCode::class.java)?.createdAt
                    ?: 0L
                if (!rawParentId.isNullOrBlank() && isFresh(createdAt)) {
                    foundParentId = rawParentId.replace(Regex("\\s+"), "")
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "Firestore SDK code lookup failed: ${e.message}", e)
            cloudLookupFailed = e
        }

        // Tier 2: Firestore HTTPS REST fallback
        if (foundParentId == null) {
            val restResult = readPairingCodeViaFirestoreRest(cleanCode)
            if (restResult != null && isFresh(restResult.second)) {
                foundParentId = restResult.first
                cloudLookupFailed = null
            }
        }

        // Tier 3: Firebase Realtime Database HTTPS REST fallback
        if (foundParentId == null) {
            val rtdbResult = readPairingCodeViaRtdbRest(cleanCode)
            if (rtdbResult != null && isFresh(rtdbResult.second)) {
                foundParentId = rtdbResult.first
                cloudLookupFailed = null
            }
        }

        // Tier 4: Same-device local cache fallback
        if (foundParentId == null) {
            val localCode = localPrefs.getString("active_code", null)
            val localParentId = localPrefs.getString("code_parent_id", null)
            val createdAt = localPrefs.getLong("code_created_at", 0L)
            if (localCode == cleanCode && !localParentId.isNullOrEmpty() && isFresh(createdAt)) {
                foundParentId = localParentId.replace(Regex("\\s+"), "")
            }
        }

        // If all cloud lookups failed due to network/permission error and no match was found, surface real error
        if (foundParentId == null && cloudLookupFailed != null) {
            throw IllegalStateException(describeFirestoreError(cloudLookupFailed, "checking pairing code"), cloudLookupFailed)
        }

        if (foundParentId == null) {
            return false
        }

        val paired = pairWithParentId(childId, foundParentId)
        if (paired) {
            // Delete used code only AFTER pairing succeeded so retries still work if network hiccups
            try {
                firestore.collection("pairingCodes").document(cleanCode).delete()
            } catch (_: Exception) {}
            deletePairingCodeViaRtdbRest(cleanCode)
        }
        return paired
    }

    override suspend fun pairWithParentId(childId: String, parentId: String): Boolean {
        val cleanParentId = parentId.replace(Regex("\\s+"), "")
        if (cleanParentId.isEmpty()) return false

        try {
            val docRef = firestore.collection("children").document(childId)
            val snap = try {
                withTimeout(8000L) {
                    docRef.get(com.google.firebase.firestore.Source.SERVER).await()
                }
            } catch (e: Exception) {
                try {
                    withTimeout(4000L) { docRef.get().await() }
                } catch (_: Exception) {
                    null
                }
            }
            val existingRemote = if (snap != null && snap.exists()) parseChildSnapshot(snap) else null
            val existingLocal = getLocalChild(childId)

            val existing = existingRemote ?: existingLocal
            val currentParents = existing?.parentIds?.toMutableList() ?: mutableListOf()
            if (existing?.parentId?.isNotBlank() == true && !currentParents.contains(existing.parentId)) {
                currentParents.add(existing.parentId)
            }
            if (!currentParents.contains(cleanParentId)) {
                currentParents.add(cleanParentId)
            }

            val defaultDeviceName = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Child Device"
            val child = existing?.copy(
                id = childId,
                name = existing.name.ifBlank { defaultDeviceName },
                parentId = currentParents.firstOrNull() ?: cleanParentId,
                parentIds = currentParents,
                isOnline = true,
                lastSyncTime = System.currentTimeMillis()
            ) ?: Child(
                id = childId,
                name = defaultDeviceName,
                parentId = cleanParentId,
                parentIds = listOf(cleanParentId),
                isOnline = true,
                lastSyncTime = System.currentTimeMillis()
            )

            // Require confirmed Cloud Firestore write so Parent Dashboard immediately receives the paired child
            try {
                withTimeout(12000L) {
                    docRef.set(child, SetOptions.merge()).await()
                }
                android.util.Log.d("ParentalSafetyRepo", "Child doc $childId paired and synced to Firestore for parent $cleanParentId")
            } catch (e: Exception) {
                android.util.Log.e("ParentalSafetyRepo", "Firestore child pair sync failed: ${e.message}", e)
                throw IllegalStateException(describeFirestoreError(e, "connecting to parent"), e)
            }

            // Persist local cache only after cloud confirmation
            saveChildLocally(child)
            return true
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "Pairing set error: ${e.message}", e)
            throw e
        }
    }

    override suspend fun resetAllLocalPairing() {
        localPrefs.edit().clear().apply()
    }

    override suspend fun unpairChild(childId: String) {
        removeLocalChild(childId)
        try {
            firestore.collection("liveStreams").document(childId).delete()
        } catch (e: Exception) {
            // Ignore
        }
        try {
            firestore.collection("children").document(childId).delete()
        } catch (e: Exception) {
            try {
                val updates = mapOf(
                    "parentId" to "",
                    "parentIds" to emptyList<String>(),
                    "isOnline" to false
                )
                firestore.collection("children").document(childId).update(updates)
            } catch (e2: Exception) {
                // Ignore
            }
        }
    }

    override suspend fun unpairParent(childId: String, parentId: String) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            val updatedList = existing.parentIds.filter { it != parentId }
            val newMainParent = if (existing.parentId == parentId) updatedList.firstOrNull() ?: "" else existing.parentId
            saveChildLocally(existing.copy(parentId = newMainParent, parentIds = updatedList))
        }
        try {
            val docRef = firestore.collection("children").document(childId)
            val snap = docRef.get().await()
            if (snap.exists()) {
                val remoteChild = snap.toObject(Child::class.java)
                val updatedParents = (remoteChild?.parentIds ?: emptyList()).filter { it != parentId }
                val newMain = if (remoteChild?.parentId == parentId) updatedParents.firstOrNull() ?: "" else (remoteChild?.parentId ?: "")
                val updates = mapOf(
                    "parentId" to newMain,
                    "parentIds" to updatedParents
                )
                docRef.update(updates)
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "unpairParent error: ${e.message}")
        }
    }

    override suspend fun updateChildStatus(childId: String, batteryLevel: Int, isCharging: Boolean) {
        val now = System.currentTimeMillis()
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(
                batteryLevel = batteryLevel,
                isCharging = isCharging,
                isOnline = true,
                lastSyncTime = now
            ))
        }
        val updates = mapOf(
            "id" to childId,
            "batteryLevel" to batteryLevel,
            "isCharging" to isCharging,
            "isOnline" to true,
            "lastSyncTime" to now
        )
        try {
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateChildStatus notice: ${e.message}")
        }
    }

    override suspend fun updateChildOffline(childId: String) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(isOnline = false))
        }
        try {
            withTimeout(6000L) {
                firestore.collection("children").document(childId)
                    .set(mapOf("isOnline" to false), SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateChildOffline notice: ${e.message}")
        }
    }

    override suspend fun updateLocation(childId: String, location: LocationData) {
        val ts = if (location.timestamp > 0L) location.timestamp else System.currentTimeMillis()
        val normalizedLoc = location.copy(timestamp = ts)
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(
                lastLocation = normalizedLoc,
                isOnline = true,
                lastSyncTime = ts
            ))
        }
        try {
            val updates = mapOf(
                "id" to childId,
                "lastLocation" to normalizedLoc,
                "isOnline" to true,
                "lastSyncTime" to ts
            )
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateLocation notice: ${e.message}")
        }
    }

    override suspend fun requestChildSync(childId: String) {
        val now = System.currentTimeMillis()
        val lastSent = lastSyncRequestSentAt[childId] ?: 0L
        if (now - lastSent < 8_000L) {
            android.util.Log.d("ParentalSafetyRepo", "Debounced duplicate requestChildSync for $childId")
            return
        }
        lastSyncRequestSentAt[childId] = now
        try {
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(mapOf("syncRequestTime" to now), SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "Failed to request sync: ${e.message}", e)
        }
    }

    override suspend fun sendSosAlert(childId: String, location: LocationData?, mediaUrl: String?) {
        val alert = Alert(
            id = UUID.randomUUID().toString(),
            type = "SOS",
            timestamp = System.currentTimeMillis(),
            message = "SOS Alert Triggered!",
            location = location,
            mediaUrl = mediaUrl
        )
        try {
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .collection("alerts").document(alert.id).set(alert).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "sendSosAlert notice: ${e.message}")
        }
    }

    override fun getChildInfo(childId: String): Flow<Child?> = callbackFlow {
        fun emitCurrent() {
            trySend(getLocalChild(childId))
        }
        emitCurrent()

        var listener: com.google.firebase.firestore.ListenerRegistration? = null
        try {
            listener = firestore.collection("children").document(childId)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        android.util.Log.e("ParentalSafetyRepo", "getChildInfo listener error: ${error.code} ${error.message}")
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        if (snapshot.exists()) {
                            val child = parseChildSnapshot(snapshot)
                            if (child != null && (child.parentId.isNotBlank() || child.parentIds.isNotEmpty())) {
                                saveChildLocally(child)
                                trySend(child)
                                return@addSnapshotListener
                            } else if (!snapshot.metadata.isFromCache) {
                                // Parent unlinked this child on server
                                removeLocalChild(childId)
                                trySend(null)
                                return@addSnapshotListener
                            }
                        } else if (!snapshot.metadata.isFromCache) {
                            // Parent removed this child doc on server
                            removeLocalChild(childId)
                            trySend(null)
                            return@addSnapshotListener
                        }
                    }
                    emitCurrent()
                }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "getChildInfo listener: ${e.message}")
        }

        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "child_$childId") {
                emitCurrent()
            }
        }
        localPrefs.registerOnSharedPreferenceChangeListener(prefListener)

        awaitClose {
            listener?.remove()
            localPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        }
    }

    override suspend fun uploadSosMedia(childId: String, bytes: ByteArray, fileName: String): String {
        return try {
            val ref = storage.reference.child("media/$childId/$fileName")
            ref.putBytes(bytes).await()
            ref.downloadUrl.await().toString()
        } catch (e: Exception) {
            ""
        }
    }

    override fun getLiveStreamSession(childId: String): Flow<LiveStreamSession?> = callbackFlow {
        val listener = firestore.collection("liveStreams").document(childId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    android.util.Log.w("ParentalSafetyRepo", "getLiveStreamSession error: ${error.message}")
                    return@addSnapshotListener
                }
                val session = snapshot?.toObject(LiveStreamSession::class.java)
                trySend(session)
            }
        awaitClose { listener.remove() }
    }

    override suspend fun startLiveStream(childId: String, lensFacing: String, sessionId: String, streamType: String) {
        val effectiveSessionId = if (sessionId.isNotEmpty()) sessionId else UUID.randomUUID().toString()
        val initialStatus = when (streamType) {
            "SCREEN" -> "Requesting Screen Mirroring..."
            "AUDIO" -> "Connecting One-Way Audio..."
            else -> "Connecting WebRTC video call..."
        }
        val session = mapOf(
            "childId" to childId,
            "active" to true,
            "sessionId" to effectiveSessionId,
            "streamType" to streamType,
            "lensFacing" to lensFacing,
            "torchOn" to false,
            "offerSdp" to "",
            "answerSdp" to "",
            "latestFrameBase64" to "",
            "frameTimestamp" to 0L,
            "callerCandidates" to emptyList<Map<String, Any>>(),
            "calleeCandidates" to emptyList<Map<String, Any>>(),
            "requestedAt" to System.currentTimeMillis(),
            "statusMessage" to initialStatus
        )
        try {
            withTimeout(10000L) {
                firestore.collection("liveStreams").document(childId).set(session).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "Fresh LiveStreamSession ($streamType) created with sessionId: $effectiveSessionId")
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "startLiveStream failed: ${e.message}", e)
            throw IllegalStateException(describeFirestoreError(e, "starting live stream"), e)
        }
    }

    override suspend fun stopLiveStream(childId: String) {
        val updates = mapOf(
            "active" to false,
            "sessionId" to "",
            "torchOn" to false,
            "offerSdp" to "",
            "answerSdp" to "",
            "latestFrameBase64" to "",
            "frameTimestamp" to 0L,
            "callerCandidates" to emptyList<Map<String, Any>>(),
            "calleeCandidates" to emptyList<Map<String, Any>>(),
            "statusMessage" to "Stopped"
        )
        try {
            withTimeout(6000L) {
                firestore.collection("liveStreams").document(childId).set(updates, SetOptions.merge()).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "LiveStreamSession stopped for child: $childId")
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "stopLiveStream error: ${e.message}")
        }
    }

    override suspend fun switchCamera(childId: String, lensFacing: String) {
        try {
            withTimeout(6000L) {
                firestore.collection("liveStreams").document(childId)
                    .set(mapOf("lensFacing" to lensFacing), SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "switchCamera error: ${e.message}")
        }
    }

    override suspend fun toggleTorch(childId: String, torchOn: Boolean) {
        try {
            withTimeout(6000L) {
                firestore.collection("liveStreams").document(childId)
                    .set(mapOf("torchOn" to torchOn), SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "toggleTorch error: ${e.message}")
        }
    }

    override suspend fun sendRtcOffer(childId: String, sdp: String) {
        val updates = mapOf(
            "offerSdp" to sdp,
            "statusMessage" to "WebRTC offer ready"
        )
        try {
            withTimeout(8000L) {
                firestore.collection("liveStreams").document(childId).set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "sendRtcOffer error: ${e.message}")
        }
    }

    override suspend fun sendRtcAnswer(childId: String, sdp: String) {
        val updates = mapOf(
            "answerSdp" to sdp,
            "statusMessage" to "WebRTC answer ready"
        )
        try {
            withTimeout(8000L) {
                firestore.collection("liveStreams").document(childId).set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "sendRtcAnswer error: ${e.message}")
        }
    }

    override suspend fun sendRtcCandidate(childId: String, candidate: Map<String, Any>, isCaller: Boolean) {
        sendRtcCandidatesBatch(childId, listOf(candidate), isCaller)
    }

    override suspend fun sendRtcCandidatesBatch(childId: String, candidates: List<Map<String, Any>>, isCaller: Boolean) {
        if (candidates.isEmpty()) return
        val field = if (isCaller) "callerCandidates" else "calleeCandidates"
        try {
            withTimeout(6000L) {
                firestore.collection("liveStreams").document(childId)
                    .update(field, com.google.firebase.firestore.FieldValue.arrayUnion(*candidates.toTypedArray()))
                    .await()
            }
        } catch (e: Exception) {
            try {
                val initial = mapOf(field to candidates)
                firestore.collection("liveStreams").document(childId).set(initial, SetOptions.merge())
            } catch (e2: Exception) {
                android.util.Log.w("ParentalSafetyRepo", "sendRtcCandidatesBatch error: ${e2.message}")
            }
        }
    }

    override suspend fun pushLivePacket(childId: String, frameBase64: String?, audioBase64: String?, statusMessage: String) {
        val now = System.currentTimeMillis()
        val updates = mutableMapOf<String, Any>(
            "statusMessage" to statusMessage
        )
        if (!frameBase64.isNullOrEmpty()) {
            updates["latestFrameBase64"] = frameBase64
            updates["frameTimestamp"] = now
        }
        if (!audioBase64.isNullOrEmpty()) {
            updates["audioChunkBase64"] = audioBase64
            updates["audioTimestamp"] = now
        }
        try {
            withTimeout(5000L) {
                firestore.collection("liveStreams").document(childId).set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "pushLivePacket error: ${e.message}")
        }
    }

    override suspend fun pushLiveFrame(childId: String, frameBase64: String, statusMessage: String) {
        pushLivePacket(childId, frameBase64 = frameBase64, audioBase64 = null, statusMessage = statusMessage)
    }

    override suspend fun pushLiveAudioChunk(childId: String, audioBase64: String) {
        pushLivePacket(childId, frameBase64 = null, audioBase64 = audioBase64, statusMessage = "Streaming")
    }

    override suspend fun uploadSmsLog(childId: String, smsLog: SmsLog) {
        // Single-document snapshot mode: individual background SMS writes are disabled to save quota.
        uploadSmsLogs(childId, listOf(smsLog))
    }

    override suspend fun uploadSmsLogs(childId: String, smsLogs: List<SmsLog>) {
        if (smsLogs.isEmpty()) return
        try {
            val compact = smsLogs
                .sortedByDescending { it.timestamp }
                .take(25)
                .map { it.copy(body = it.body.take(300)) }
            val snapshot = SmsLogsSnapshot(items = compact, updatedAt = System.currentTimeMillis())
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("telemetry").document("smsLogs")
                    .set(snapshot).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "Uploaded ${compact.size} SMS logs in 1 Firestore write for $childId")
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "uploadSmsLogs error: ${e.message}", e)
        }
    }

    override suspend fun uploadCallLog(childId: String, callLog: CallLogEntry) {
        uploadCallLogs(childId, listOf(callLog))
    }

    override suspend fun uploadCallLogs(childId: String, callLogs: List<CallLogEntry>) {
        if (callLogs.isEmpty()) return
        try {
            val compact = callLogs
                .sortedByDescending { it.timestamp }
                .take(25)
            val snapshot = CallLogsSnapshot(items = compact, updatedAt = System.currentTimeMillis())
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("telemetry").document("callLogs")
                    .set(snapshot).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "Uploaded ${compact.size} call logs in 1 Firestore write for $childId")
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "uploadCallLogs error: ${e.message}", e)
        }
    }

    override fun getSmsLogs(childId: String): Flow<List<SmsLog>> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("telemetry").document("smsLogs")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val items = snapshot.toObject(SmsLogsSnapshot::class.java)?.items ?: emptyList()
                trySend(items.sortedByDescending { it.timestamp })
            }
        awaitClose { listener.remove() }
    }

    override fun getCallLogs(childId: String): Flow<List<CallLogEntry>> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("telemetry").document("callLogs")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val items = snapshot.toObject(CallLogsSnapshot::class.java)?.items ?: emptyList()
                trySend(items.sortedByDescending { it.timestamp })
            }
        awaitClose { listener.remove() }
    }

    override suspend fun uploadAppUsage(childId: String, usageList: List<AppUsageData>) {
        if (usageList.isEmpty()) return
        try {
            val compact = usageList
                .sortedByDescending { it.timeInUseMinutes }
                .take(20)
            val snapshot = AppUsageSnapshot(items = compact, updatedAt = System.currentTimeMillis())
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("telemetry").document("appUsage")
                    .set(snapshot).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "uploadAppUsage error: ${e.message}")
        }
    }

    override fun getAppUsage(childId: String): Flow<List<AppUsageData>> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("telemetry").document("appUsage")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val items = snapshot.toObject(AppUsageSnapshot::class.java)?.items ?: emptyList()
                trySend(items.sortedByDescending { it.timeInUseMinutes })
            }
        awaitClose { listener.remove() }
    }

    override suspend fun uploadWebHistory(childId: String, history: WebHistory) {
        try {
            val snapshot = WebHistorySnapshot(items = listOf(history), updatedAt = System.currentTimeMillis())
            firestore.collection("children").document(childId)
                .collection("telemetry").document("webHistory")
                .set(snapshot).await()
        } catch (e: Exception) {
            // Ignore
        }
    }

    override suspend fun setAppLock(childId: String, pin: String, locked: Boolean) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(appLockPin = pin, isDeviceLocked = locked))
        }
        try {
            localPrefs.edit()
                .putBoolean("cached_device_locked", locked)
                .putString("cached_app_lock_pin", pin)
                .apply()
        } catch (e: Exception) {}

        try {
            val updates = mapOf(
                "appLockPin" to pin,
                "isDeviceLocked" to locked
            )
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "setAppLock error: ${e.message}")
        }
    }

    override suspend fun updateBlockedApps(childId: String, blockedApps: List<String>) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(blockedApps = blockedApps))
        }
        try {
            localPrefs.edit()
                .putString("cached_blocked_apps", blockedApps.joinToString(","))
                .apply()
        } catch (e: Exception) {}

        try {
            val updates = mapOf(
                "blockedApps" to blockedApps
            )
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateBlockedApps error: ${e.message}")
        }
    }

    override suspend fun updateDowntime(
        childId: String,
        enabled: Boolean,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int
    ) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(
                existing.copy(
                    downtimeEnabled = enabled,
                    downtimeStartHour = startHour,
                    downtimeStartMinute = startMinute,
                    downtimeEndHour = endHour,
                    downtimeEndMinute = endMinute
                )
            )
        }
        try {
            val updates = mapOf(
                "downtimeEnabled" to enabled,
                "downtimeStartHour" to startHour,
                "downtimeStartMinute" to startMinute,
                "downtimeEndHour" to endHour,
                "downtimeEndMinute" to endMinute
            )
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateDowntime error: ${e.message}")
        }
    }

    override suspend fun updateBlockedWebsites(childId: String, websites: List<String>) {
        val cleanList = websites.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(blockedWebsites = cleanList))
        }
        try {
            val updates = mapOf(
                "blockedWebsites" to cleanList
            )
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateBlockedWebsites error: ${e.message}")
        }
    }

    override suspend fun updateSocialKeywords(childId: String, keywords: List<String>) {
        val cleanList = keywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(socialKeywords = cleanList))
        }
        try {
            firestore.collection("children").document(childId)
                .set(mapOf("socialKeywords" to cleanList), SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateSocialKeywords error: ${e.message}")
        }
    }

    override suspend fun updateDrivingSettings(childId: String, enabled: Boolean, speedLimitKmh: Int) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(drivingAlertEnabled = enabled, drivingSpeedLimitKmh = speedLimitKmh))
        }
        try {
            val updates = mapOf(
                "drivingAlertEnabled" to enabled,
                "drivingSpeedLimitKmh" to speedLimitKmh
            )
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateDrivingSettings error: ${e.message}")
        }
    }

    override suspend fun updateChildPermissionsAndSpeed(
        childId: String,
        permissionStatus: Map<String, Boolean>,
        speedKmh: Float
    ) {
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(permissionStatus = permissionStatus, lastSpeedKmh = speedKmh))
        }
        try {
            val updates = mapOf(
                "permissionStatus" to permissionStatus,
                "lastSpeedKmh" to speedKmh
            )
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateChildPermissionsAndSpeed error: ${e.message}")
        }
    }

    override suspend fun updateChildFullSnapshot(
        childId: String,
        batteryLevel: Int,
        isCharging: Boolean,
        permissionStatus: Map<String, Boolean>,
        speedKmh: Float,
        localIp: String?,
        location: LocationData?
    ) {
        val now = System.currentTimeMillis()
        val normalizedLoc = location?.let {
            val ts = if (it.timestamp > 0L) it.timestamp else now
            it.copy(timestamp = ts)
        }
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(
                existing.copy(
                    batteryLevel = batteryLevel,
                    isCharging = isCharging,
                    isOnline = true,
                    lastSyncTime = now,
                    permissionStatus = permissionStatus,
                    lastSpeedKmh = speedKmh,
                    activeLocalIp = localIp ?: existing.activeLocalIp,
                    lastLocation = normalizedLoc ?: existing.lastLocation
                )
            )
        }
        val updates = mutableMapOf<String, Any>(
            "id" to childId,
            "batteryLevel" to batteryLevel,
            "isCharging" to isCharging,
            "isOnline" to true,
            "lastSyncTime" to now,
            "permissionStatus" to permissionStatus,
            "lastSpeedKmh" to speedKmh
        )
        if (!localIp.isNullOrEmpty()) {
            updates["activeLocalIp"] = localIp
        }
        if (normalizedLoc != null) {
            updates["lastLocation"] = normalizedLoc
        }
        try {
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateChildFullSnapshot notice: ${e.message}")
        }
    }

    override fun getWebHistory(childId: String): Flow<List<WebHistory>> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("telemetry").document("webHistory")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val items = snapshot.toObject(WebHistorySnapshot::class.java)?.items ?: emptyList()
                trySend(items.sortedByDescending { it.timestamp })
            }
        awaitClose { listener.remove() }
    }

    override suspend fun uploadNotificationLog(childId: String, log: NotificationLog) {
        uploadNotificationLogs(childId, listOf(log))
    }

    override suspend fun uploadNotificationLogs(childId: String, logs: List<NotificationLog>) {
        if (logs.isEmpty()) return
        try {
            val compact = logs
                .sortedByDescending { it.timestamp }
                .take(25)
                .map { it.copy(title = it.title.take(120), text = it.text.take(240)) }
            val snapshot = NotificationLogsSnapshot(items = compact, updatedAt = System.currentTimeMillis())
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("telemetry").document("notificationLogs")
                    .set(snapshot).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "Uploaded ${compact.size} notifications in 1 Firestore write for $childId")
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "uploadNotificationLogs error: ${e.message}")
        }
    }

    override fun getNotificationLogs(childId: String): Flow<List<NotificationLog>> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("telemetry").document("notificationLogs")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val items = snapshot.toObject(NotificationLogsSnapshot::class.java)?.items ?: emptyList()
                trySend(items.sortedByDescending { it.timestamp })
            }
        awaitClose { listener.remove() }
    }

    override suspend fun requestRemoteFileSync(childId: String) {
        val now = System.currentTimeMillis()
        val lastSent = lastFileSyncRequestSentAt[childId] ?: 0L
        if (now - lastSent < 15_000L) {
            android.util.Log.d("ParentalSafetyRepo", "Debounced duplicate requestRemoteFileSync for $childId")
            return
        }
        lastFileSyncRequestSentAt[childId] = now
        val existing = getLocalChild(childId)
        if (existing != null) {
            saveChildLocally(existing.copy(fileSyncRequestTime = now))
        }
        try {
            val updates = mapOf("fileSyncRequestTime" to now)
            firestore.collection("children").document(childId)
                .set(updates, SetOptions.merge()).await()
        } catch (e: Exception) {
            // Ignore
        }
    }

    override suspend fun uploadRemoteFiles(childId: String, files: List<RemoteFileEntry>) {
        if (files.isEmpty()) return
        try {
            // Pack up to 120 most recent files into 1 single Firestore document (1 write + 1 read instead of 500!)
            val compact = files
                .sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenByDescending { it.lastModified })
                .take(120)
                .map { it.copy(previewBase64 = "") }
            val snapshot = RemoteFilesSnapshot(items = compact, updatedAt = System.currentTimeMillis())
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("telemetry").document("remoteFiles")
                    .set(snapshot).await()
            }
            android.util.Log.d("ParentalSafetyRepo", "Uploaded ${compact.size} remote files in 1 Firestore write for $childId")
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "uploadRemoteFiles error: ${e.message}", e)
        }
    }

    override fun getRemoteFiles(childId: String): Flow<List<RemoteFileEntry>> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("telemetry").document("remoteFiles")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(emptyList())
                    return@addSnapshotListener
                }
                val items = snapshot.toObject(RemoteFilesSnapshot::class.java)?.items ?: emptyList()
                trySend(items.sortedBy { it.name.lowercase() })
            }
        awaitClose { listener.remove() }
    }

    override suspend fun updateChildLocalIp(childId: String, localIp: String) {
        try {
            firestore.collection("children").document(childId)
                .set(mapOf("activeLocalIp" to localIp), SetOptions.merge()).await()
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateChildLocalIp notice: ${e.message}")
        }
    }

    override suspend fun requestBrowseDirectory(childId: String, directoryPath: String) {
        val now = System.currentTimeMillis()
        try {
            val updates = mapOf(
                "requestedBrowsePath" to directoryPath,
                "requestedBrowseTime" to now
            )
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "requestBrowseDirectory error: ${e.message}")
        }
    }

    override fun observeDirectoryBrowse(childId: String): Flow<DirectoryBrowseResult?> = callbackFlow {
        if (childId.isEmpty()) {
            trySend(null)
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("directoryBrowse").document("current")
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(null)
                    return@addSnapshotListener
                }
                val result = snapshot.toObject(DirectoryBrowseResult::class.java)
                trySend(result)
            }
        awaitClose { listener.remove() }
    }

    override suspend fun publishDirectoryBrowse(childId: String, result: DirectoryBrowseResult) {
        try {
            val compactFiles = result.files.take(150).map { it.copy(previewBase64 = "") }
            val compactResult = result.copy(files = compactFiles)
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("directoryBrowse").document("current")
                    .set(compactResult).await()
            }
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "publishDirectoryBrowse error: ${e.message}")
        }
    }

    override suspend fun requestFileTransfer(childId: String, filePath: String, requestId: String) {
        val now = System.currentTimeMillis()
        try {
            val updates = mapOf(
                "requestedFilePath" to filePath,
                "requestedFileId" to requestId,
                "requestedFileTime" to now
            )
            withTimeout(8000L) {
                firestore.collection("children").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "requestFileTransfer error: ${e.message}")
        }
    }

    override suspend fun publishFileTransferPacket(childId: String, packet: FileTransferPacket) {
        try {
            withTimeout(10000L) {
                firestore.collection("children").document(childId)
                    .collection("fileTransfers").document(packet.requestId)
                    .set(packet, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "publishFileTransferPacket error: ${e.message}")
        }
    }

    override fun observeFileTransfer(childId: String, requestId: String): Flow<FileTransferPacket?> = callbackFlow {
        if (childId.isEmpty() || requestId.isEmpty()) {
            trySend(null)
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("children").document(childId)
            .collection("fileTransfers").document(requestId)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || !snapshot.exists()) {
                    trySend(null)
                    return@addSnapshotListener
                }
                val packet = snapshot.toObject(FileTransferPacket::class.java)
                trySend(packet)
            }
        awaitClose { listener.remove() }
    }

    override fun observeP2pFileSession(childId: String): Flow<com.example.data.model.P2pFileSignalingSession?> = callbackFlow {
        if (childId.isBlank()) {
            trySend(null)
            awaitClose {}
            return@callbackFlow
        }
        val listener = firestore.collection("p2pFileSessions").document(childId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    android.util.Log.w("ParentalSafetyRepo", "observeP2pFileSession error: ${error.message}")
                    return@addSnapshotListener
                }
                val session = snapshot?.toObject(com.example.data.model.P2pFileSignalingSession::class.java)
                trySend(session)
            }
        awaitClose { listener.remove() }
    }

    override suspend fun startP2pFileSession(
        childId: String,
        sessionId: String,
        parentId: String,
        offerSdp: String
    ) {
        val now = System.currentTimeMillis()
        val doc = mapOf(
            "sessionId" to sessionId,
            "childId" to childId,
            "parentId" to parentId,
            "active" to true,
            "status" to "OFFERING",
            "offerSdp" to offerSdp,
            "answerSdp" to "",
            "parentIceCandidates" to emptyList<Map<String, Any>>(),
            "childIceCandidates" to emptyList<Map<String, Any>>(),
            "errorMessage" to "",
            "requestedAt" to now,
            "updatedAt" to now
        )
        try {
            withTimeout(10_000L) {
                firestore.collection("p2pFileSessions").document(childId).set(doc).await()
            }
        } catch (e: Exception) {
            android.util.Log.e("ParentalSafetyRepo", "startP2pFileSession failed: ${e.message}", e)
            throw IllegalStateException(describeFirestoreError(e, "starting P2P file session"), e)
        }
    }

    override suspend fun sendP2pFileAnswer(childId: String, sessionId: String, answerSdp: String) {
        val now = System.currentTimeMillis()
        val updates = mapOf(
            "sessionId" to sessionId,
            "answerSdp" to answerSdp,
            "status" to "ANSWERED",
            "updatedAt" to now
        )
        try {
            withTimeout(8_000L) {
                firestore.collection("p2pFileSessions").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "sendP2pFileAnswer error: ${e.message}")
        }
    }

    override suspend fun sendP2pFileIceCandidates(
        childId: String,
        sessionId: String,
        candidates: List<Map<String, Any>>,
        isParent: Boolean
    ) {
        if (candidates.isEmpty()) return
        val field = if (isParent) "parentIceCandidates" else "childIceCandidates"
        val updates = mapOf(
            "sessionId" to sessionId,
            field to com.google.firebase.firestore.FieldValue.arrayUnion(*candidates.toTypedArray()),
            "updatedAt" to System.currentTimeMillis()
        )
        try {
            withTimeout(8_000L) {
                firestore.collection("p2pFileSessions").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "sendP2pFileIceCandidates error: ${e.message}")
        }
    }

    override suspend fun updateP2pFileSessionStatus(
        childId: String,
        sessionId: String,
        status: String,
        errorMessage: String
    ) {
        val updates = mapOf(
            "sessionId" to sessionId,
            "status" to status,
            "errorMessage" to errorMessage,
            "updatedAt" to System.currentTimeMillis()
        )
        try {
            withTimeout(6_000L) {
                firestore.collection("p2pFileSessions").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "updateP2pFileSessionStatus notice: ${e.message}")
        }
    }

    override suspend fun closeP2pFileSession(childId: String, sessionId: String) {
        val updates = mapOf(
            "active" to false,
            "status" to "CLOSED",
            "offerSdp" to "",
            "answerSdp" to "",
            "parentIceCandidates" to emptyList<Map<String, Any>>(),
            "childIceCandidates" to emptyList<Map<String, Any>>(),
            "errorMessage" to "",
            "updatedAt" to System.currentTimeMillis()
        )
        try {
            withTimeout(6_000L) {
                firestore.collection("p2pFileSessions").document(childId)
                    .set(updates, SetOptions.merge()).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ParentalSafetyRepo", "closeP2pFileSession notice: ${e.message}")
        }
    }

    override suspend fun runConnectionDiagnostic(deviceId: String): com.example.data.model.ConnectionDiagnosticResult {
        val safeId = deviceId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifEmpty { "device" }
        val docRef = firestore.collection("diagnostics").document("ping_$safeId")
        val startMs = System.currentTimeMillis()
        return try {
            val payload = mapOf(
                "deviceId" to safeId,
                "timestamp" to startMs
            )
            withTimeout(10000L) {
                docRef.set(payload).await()
                docRef.get(com.google.firebase.firestore.Source.SERVER).await()
            }
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            com.example.data.model.ConnectionDiagnosticResult(
                firestoreReachable = true,
                latencyMs = latency,
                firestoreStatusMessage = "Connected (${latency} ms)",
                firestoreErrorDetail = null
            )
        } catch (e: Exception) {
            val detail = describeFirestoreError(e, "testing Firebase Cloud connection")
            android.util.Log.e("ParentalSafetyRepo", "Connection diagnostic failed: $detail", e)
            com.example.data.model.ConnectionDiagnosticResult(
                firestoreReachable = false,
                latencyMs = System.currentTimeMillis() - startMs,
                firestoreStatusMessage = "Cloud Sync Failed",
                firestoreErrorDetail = detail
            )
        }
    }
}

