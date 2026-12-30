package com.example.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.data.anicli.AnimeProviderManager
import com.example.data.database.AniCoreDatabase
import com.example.data.lists.AnimeListManager
import com.example.data.repository.AnimeRepository
import com.example.data.schedule.ReleaseScheduleRepository
import com.example.data.schedule.database.TrackedCalendarAnimeEntity
import com.example.network.AniCoreNetworkManager
import com.example.translation.security.SecureKeyStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Coordinates end-to-end encrypted backup creation, decryption, schema validation,
 * transactional restoration with rollback, and live repository reload.
 *
 * Included persistent stores:
 * - `animeko_settings` (Continue Watching, watch progress, known episodes metadata, audio choices, player & download settings)
 * - `anicore_user_lists` (Favorites & custom watchlists)
 * - `anicore_settings` (AI translation provider configs & defaults)
 * - `anicore_provider_settings` (Enabled content providers)
 * - `anicore_network` (Aether & VPN settings, presets, advanced tunnel parameters)
 * - `anicore_onboarding` (Onboarding completion & HiAnime prompt flags)
 * - `anicore_release_calendar` (Calendar schedule metadata)
 * - `SecureKeyStorage` (`anicore_secure_keys` — decrypted strictly in memory, encrypted in `.acbackup`, re-encrypted via Android Keystore on restore)
 * - Room DB `anicore_app.db` (`release_calendar_tracked`)
 *
 * Strictly excluded:
 * - Downloaded anime video/media files and `.part`/`.tmp` partial files
 * - `anicore_downloads_store` (local filesystem paths to downloaded videos)
 * - `anicore_translated_subs` & `filesDir/subtitles_cache` (regenerable local cache)
 * - Image caches and temporary files
 */
class BackupRepository(
    private val context: Context,
    private val cryptoConfig: BackupCrypto.Argon2Config = BackupCrypto.Argon2Config(),
    private val databaseProvider: (Context) -> AniCoreDatabase = { AniCoreDatabase.getInstance(it) },
    private val afterRestoreHook: (Context) -> Unit = { ctx -> reloadAppState(ctx) }
) {
    private val appContext = context.applicationContext ?: context

    companion object {
        const val PAYLOAD_SCHEMA_VERSION = 1

        /**
         * Complete verified list of persistent user SharedPreferences files included in backups.
         * Excludes `anicore_downloads_store` (paths to local video files), `anicore_translated_subs`
         * (regenerable subtitle cache), and `anicore_secure_keys` (handled via [SecureKeyStorage]).
         */
        val INCLUDED_PREFS_FILES: List<String> = listOf(
            "animeko_settings",
            "anicore_user_lists",
            "anicore_settings",
            "anicore_provider_settings",
            "anicore_network",
            "anicore_onboarding",
            "anicore_release_calendar"
        )

        private const val FIELD_SCHEMA_VERSION = "schemaVersion"
        private const val FIELD_APP_VERSION = "appVersion"
        private const val FIELD_APP_VERSION_CODE = "appVersionCode"
        private const val FIELD_CREATED_AT = "createdAtEpochMs"
        private const val FIELD_SHARED_PREFS = "sharedPreferences"
        private const val FIELD_SECURE_KEYS = "secureApiKeys"
        private const val FIELD_ROOM_DB = "roomDatabase"
        private const val FIELD_TRACKED_CALENDAR = "release_calendar_tracked"

        private const val PREF_TYPE_KEY = "t"
        private const val PREF_VALUE_KEY = "v"

        fun reloadAppState(context: Context) {
            val appCtx = context.applicationContext ?: context
            runCatching { AnimeListManager.getInstance(appCtx).reloadFromPreferences() }
            runCatching { AnimeProviderManager.getInstance(appCtx).refreshFromPreferences() }
            runCatching { AniCoreNetworkManager.getInstance(appCtx).reloadSettingsFromPreferences() }
            runCatching { ReleaseScheduleRepository.getInstance(appCtx).reloadFromStorage() }
            runCatching {
                val repo = AnimeRepository()
                repo.initPersistence(appCtx)
                repo.reloadFromPreferences()
            }
        }
    }

    /**
     * Collects all persistent user data into memory, encrypts it into `.acbackup` bytes using
     * Argon2id + AES-256-GCM, and clears plaintext buffers before returning.
     */
    suspend fun createEncryptedBackupBytes(
        password: CharArray,
        confirmPassword: CharArray,
        createdAtMs: Long = System.currentTimeMillis()
    ): Pair<ByteArray, BackupSummary> = withContext(Dispatchers.IO) {
        BackupCrypto.validateNewPassword(password, confirmPassword)

        val prefsSnapshot = capturePreferencesSnapshot()
        val apiKeysSnapshot = SecureKeyStorage.getAllDecryptedKeys(appContext)
        val trackedEntities = databaseProvider(appContext).trackedCalendarAnimeDao().getAllOnce()
            .map { entity ->
                TrackedCalendarBackupRecord(
                    animeId = entity.animeId,
                    title = entity.title,
                    nativeTitle = entity.nativeTitle,
                    englishTitle = entity.englishTitle,
                    aliasesJson = entity.aliasesJson,
                    coverUrl = entity.coverUrl,
                    source = entity.source,
                    year = entity.year,
                    numericId = entity.numericId,
                    addedAtUtcMillis = entity.addedAtUtcMillis
                )
            }

        val summary = computeSummary(
            formatVersion = BackupCrypto.CURRENT_FORMAT_VERSION,
            appVersion = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            createdAtEpochMs = createdAtMs,
            prefs = prefsSnapshot,
            apiKeys = apiKeysSnapshot,
            trackedCount = trackedEntities.size
        )

        val jsonPayload = serializePayloadJson(
            appVersion = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            createdAtMs = createdAtMs,
            prefs = prefsSnapshot,
            apiKeys = apiKeysSnapshot,
            trackedEntities = trackedEntities
        )

        val plaintextBytes = jsonPayload.toByteArray(Charsets.UTF_8)
        val encryptedBytes = try {
            BackupCrypto.encrypt(plaintextBytes, password, cryptoConfig)
        } finally {
            plaintextBytes.fill(0)
        }

        encryptedBytes to summary
    }

    /**
     * Creates an encrypted backup and saves it to the preferred directory
     * (`/storage/emulated/0/ani-backups/` by default) using a dynamic dated filename.
     */
    suspend fun createAndSaveBackup(
        password: CharArray,
        confirmPassword: CharArray,
        targetDir: File = BackupStorageManager.getPreferredBackupDirectory(),
        createdAtMs: Long = System.currentTimeMillis()
    ): BackupSaveResult = withContext(Dispatchers.IO) {
        val (encryptedBytes, summary) = createEncryptedBackupBytes(password, confirmPassword, createdAtMs)
        val savedFile = BackupStorageManager.writeEncryptedBackupAtomic(
            encryptedBytes = encryptedBytes,
            directory = targetDir,
            timestampMs = createdAtMs
        )
        BackupSaveResult(
            displayPath = savedFile.absolutePath,
            fileName = savedFile.name,
            sizeBytes = savedFile.length(),
            summary = summary,
            savedViaSaf = false
        )
    }

    /**
     * Saves already-encrypted backup bytes to a user-selected SAF URI.
     */
    suspend fun saveEncryptedBytesToUri(
        uri: Uri,
        fileName: String,
        encryptedBytes: ByteArray,
        summary: BackupSummary
    ): BackupSaveResult = withContext(Dispatchers.IO) {
        BackupStorageManager.writeEncryptedBackupToUri(appContext, uri, encryptedBytes)
        BackupSaveResult(
            displayPath = fileName,
            fileName = fileName,
            sizeBytes = encryptedBytes.size.toLong(),
            summary = summary,
            savedViaSaf = true
        )
    }

    /**
     * Decrypts and strictly validates a backup from a local [file] without modifying any app data.
     */
    suspend fun decryptAndValidateFile(file: File, password: CharArray): BackupPayload =
        withContext(Dispatchers.IO) {
            val containerBytes = BackupStorageManager.readBackupFile(file)
            decryptAndValidateBytes(containerBytes, password)
        }

    /**
     * Decrypts and strictly validates a backup from a SAF [uri] without modifying any app data.
     */
    suspend fun decryptAndValidateUri(uri: Uri, password: CharArray): BackupPayload =
        withContext(Dispatchers.IO) {
            val containerBytes = BackupStorageManager.readBackupFromUri(appContext, uri)
            decryptAndValidateBytes(containerBytes, password)
        }

    /**
     * Decrypts and validates `.acbackup` container bytes strictly in memory.
     * Clears the decrypted byte array before returning.
     */
    fun decryptAndValidateBytes(containerBytes: ByteArray, password: CharArray): BackupPayload {
        val header = BackupCrypto.parseHeader(containerBytes)
        val plaintextBytes = BackupCrypto.decrypt(containerBytes, password)
        return try {
            val jsonString = String(plaintextBytes, Charsets.UTF_8)
            parseAndValidatePayloadJson(header.formatVersion, jsonString)
        } catch (e: BackupException) {
            throw e
        } catch (_: Exception) {
            throw BackupException.CorruptedBackupException(
                "Backup contents are damaged or unreadable."
            )
        } finally {
            plaintextBytes.fill(0)
        }
    }

    /**
     * Safely restores a pre-validated [payload] into SharedPreferences, [SecureKeyStorage],
     * and Room DB with in-memory snapshot staging and full rollback on any failure.
     */
    suspend fun restoreValidatedPayload(payload: BackupPayload) = withContext(Dispatchers.IO) {
        val db = databaseProvider(appContext)
        val dao = db.trackedCalendarAnimeDao()

        // Stage current state in memory for full rollback if any step fails
        val previousPrefs = capturePreferencesSnapshot()
        val previousKeys = SecureKeyStorage.getAllDecryptedKeys(appContext)
        val previousEntities = dao.getAllOnce()

        val appliedPrefFiles = mutableListOf<String>()
        var keysModified = false

        try {
            // 1. Restore SharedPreferences synchronously via commit()
            for (prefName in INCLUDED_PREFS_FILES) {
                val restoredEntries = payload.sharedPreferences[prefName]
                if (restoredEntries != null) {
                    val committed = writePreferencesAtomic(prefName, restoredEntries)
                    if (!committed) {
                        throw IllegalStateException("Failed to commit preferences: $prefName")
                    }
                    appliedPrefFiles.add(prefName)
                }
            }

            // 2. Restore API keys through SecureKeyStorage (re-encrypted via Android Keystore)
            val keysCommitted = SecureKeyStorage.replaceAllKeys(appContext, payload.secureApiKeys)
            if (!keysCommitted) {
                throw IllegalStateException("Failed to restore encrypted API keys.")
            }
            keysModified = true

            // 3. Transactional Room DB restoration
            val roomEntities = payload.trackedCalendarEntities.map { rec ->
                TrackedCalendarAnimeEntity(
                    animeId = rec.animeId,
                    title = rec.title,
                    nativeTitle = rec.nativeTitle,
                    englishTitle = rec.englishTitle,
                    aliasesJson = rec.aliasesJson,
                    coverUrl = rec.coverUrl,
                    source = rec.source,
                    year = rec.year,
                    numericId = rec.numericId,
                    addedAtUtcMillis = rec.addedAtUtcMillis
                )
            }
            db.withTransaction {
                dao.deleteAll()
                if (roomEntities.isNotEmpty()) {
                    dao.insertAll(roomEntities)
                }
            }

            // 4. Refresh live in-memory repositories so restored data appears immediately
            afterRestoreHook(appContext)
        } catch (e: Exception) {
            // Rollback everything that was touched
            for (prefName in appliedPrefFiles) {
                val oldEntries = previousPrefs[prefName].orEmpty()
                runCatching { writePreferencesAtomic(prefName, oldEntries) }
            }
            if (keysModified) {
                runCatching { SecureKeyStorage.replaceAllKeys(appContext, previousKeys) }
            }
            runCatching {
                db.withTransaction {
                    dao.deleteAll()
                    if (previousEntities.isNotEmpty()) {
                        dao.insertAll(previousEntities)
                    }
                }
            }
            runCatching { afterRestoreHook(appContext) }
            throw BackupException.RestoreFailedRolledBackException(cause = e)
        }
    }

    private fun capturePreferencesSnapshot(): Map<String, Map<String, TypedPrefValue>> {
        val result = LinkedHashMap<String, Map<String, TypedPrefValue>>()
        for (prefName in INCLUDED_PREFS_FILES) {
            val prefs = appContext.getSharedPreferences(prefName, Context.MODE_PRIVATE)
            val entries = LinkedHashMap<String, TypedPrefValue>()
            for ((key, value) in prefs.all) {
                val typed = toTypedPrefValue(value) ?: continue
                entries[key] = typed
            }
            result[prefName] = entries
        }
        return result
    }

    private fun writePreferencesAtomic(
        prefName: String,
        entries: Map<String, TypedPrefValue>
    ): Boolean {
        val prefs = appContext.getSharedPreferences(prefName, Context.MODE_PRIVATE)
        val editor: SharedPreferences.Editor = prefs.edit().clear()
        for ((key, typed) in entries) {
            when (typed) {
                is TypedPrefValue.BoolVal -> editor.putBoolean(key, typed.value)
                is TypedPrefValue.IntVal -> editor.putInt(key, typed.value)
                is TypedPrefValue.LongVal -> editor.putLong(key, typed.value)
                is TypedPrefValue.FloatVal -> editor.putFloat(key, typed.value)
                is TypedPrefValue.StringVal -> editor.putString(key, typed.value)
                is TypedPrefValue.StringSetVal -> editor.putStringSet(key, HashSet(typed.value))
            }
        }
        return editor.commit()
    }

    private fun toTypedPrefValue(value: Any?): TypedPrefValue? {
        return when (value) {
            is Boolean -> TypedPrefValue.BoolVal(value)
            is Int -> TypedPrefValue.IntVal(value)
            is Long -> TypedPrefValue.LongVal(value)
            is Float -> TypedPrefValue.FloatVal(value)
            is String -> TypedPrefValue.StringVal(value)
            is Set<*> -> {
                val strings = value.filterIsInstance<String>().toSet()
                TypedPrefValue.StringSetVal(strings)
            }
            else -> null
        }
    }

    private fun serializePayloadJson(
        appVersion: String,
        appVersionCode: Int,
        createdAtMs: Long,
        prefs: Map<String, Map<String, TypedPrefValue>>,
        apiKeys: Map<String, String>,
        trackedEntities: List<TrackedCalendarBackupRecord>
    ): String {
        val root = JSONObject()
        root.put(FIELD_SCHEMA_VERSION, PAYLOAD_SCHEMA_VERSION)
        root.put(FIELD_APP_VERSION, appVersion)
        root.put(FIELD_APP_VERSION_CODE, appVersionCode)
        root.put(FIELD_CREATED_AT, createdAtMs)

        val prefsObj = JSONObject()
        for ((prefName, entries) in prefs) {
            val fileObj = JSONObject()
            for ((key, typed) in entries) {
                val entryObj = JSONObject()
                when (typed) {
                    is TypedPrefValue.BoolVal -> {
                        entryObj.put(PREF_TYPE_KEY, "bool")
                        entryObj.put(PREF_VALUE_KEY, typed.value)
                    }
                    is TypedPrefValue.IntVal -> {
                        entryObj.put(PREF_TYPE_KEY, "int")
                        entryObj.put(PREF_VALUE_KEY, typed.value)
                    }
                    is TypedPrefValue.LongVal -> {
                        entryObj.put(PREF_TYPE_KEY, "long")
                        entryObj.put(PREF_VALUE_KEY, typed.value)
                    }
                    is TypedPrefValue.FloatVal -> {
                        entryObj.put(PREF_TYPE_KEY, "float")
                        entryObj.put(PREF_VALUE_KEY, typed.value.toDouble())
                    }
                    is TypedPrefValue.StringVal -> {
                        entryObj.put(PREF_TYPE_KEY, "string")
                        entryObj.put(PREF_VALUE_KEY, typed.value)
                    }
                    is TypedPrefValue.StringSetVal -> {
                        entryObj.put(PREF_TYPE_KEY, "string_set")
                        val arr = JSONArray()
                        typed.value.forEach { arr.put(it) }
                        entryObj.put(PREF_VALUE_KEY, arr)
                    }
                }
                fileObj.put(key, entryObj)
            }
            prefsObj.put(prefName, fileObj)
        }
        root.put(FIELD_SHARED_PREFS, prefsObj)

        val keysObj = JSONObject()
        for ((providerId, keyValue) in apiKeys) {
            keysObj.put(providerId, keyValue)
        }
        root.put(FIELD_SECURE_KEYS, keysObj)

        val roomObj = JSONObject()
        val trackedArr = JSONArray()
        for (item in trackedEntities) {
            trackedArr.put(
                JSONObject().apply {
                    put("animeId", item.animeId)
                    put("title", item.title)
                    put("nativeTitle", item.nativeTitle)
                    put("englishTitle", item.englishTitle)
                    put("aliasesJson", item.aliasesJson)
                    put("coverUrl", item.coverUrl)
                    put("source", item.source)
                    put("year", item.year)
                    put("numericId", item.numericId)
                    put("addedAtUtcMillis", item.addedAtUtcMillis)
                }
            )
        }
        roomObj.put(FIELD_TRACKED_CALENDAR, trackedArr)
        root.put(FIELD_ROOM_DB, roomObj)

        return root.toString()
    }

    private fun parseAndValidatePayloadJson(formatVersion: Int, jsonString: String): BackupPayload {
        val root = try {
            JSONObject(jsonString)
        } catch (_: Exception) {
            throw BackupException.CorruptedBackupException("Decrypted backup payload is not valid JSON.")
        }

        val schemaVersion = root.optInt(FIELD_SCHEMA_VERSION, -1)
        if (schemaVersion != PAYLOAD_SCHEMA_VERSION) {
            throw BackupException.UnsupportedBackupVersionException(
                if (schemaVersion > 0) schemaVersion else formatVersion
            )
        }

        val appVersion = root.optString(FIELD_APP_VERSION, "unknown")
        val appVersionCode = root.optInt(FIELD_APP_VERSION_CODE, 0)
        val createdAtMs = root.optLong(FIELD_CREATED_AT, 0L)
        if (createdAtMs <= 0L) {
            throw BackupException.CorruptedBackupException("Backup metadata timestamp is invalid.")
        }

        val prefsObj = root.optJSONObject(FIELD_SHARED_PREFS)
            ?: throw BackupException.CorruptedBackupException("Backup is missing preferences data.")

        val parsedPrefs = LinkedHashMap<String, Map<String, TypedPrefValue>>()
        val prefKeys = prefsObj.keys()
        while (prefKeys.hasNext()) {
            val prefName = prefKeys.next()
            // Strictly accept only allow-listed persistent preference files
            if (prefName !in INCLUDED_PREFS_FILES) continue
            val fileObj = prefsObj.optJSONObject(prefName) ?: continue
            val entryMap = LinkedHashMap<String, TypedPrefValue>()
            val itemKeys = fileObj.keys()
            while (itemKeys.hasNext()) {
                val key = itemKeys.next()
                val entryObj = fileObj.optJSONObject(key) ?: continue
                val type = entryObj.optString(PREF_TYPE_KEY, "")
                val typed = when (type) {
                    "bool" -> TypedPrefValue.BoolVal(entryObj.getBoolean(PREF_VALUE_KEY))
                    "int" -> TypedPrefValue.IntVal(entryObj.getInt(PREF_VALUE_KEY))
                    "long" -> TypedPrefValue.LongVal(entryObj.getLong(PREF_VALUE_KEY))
                    "float" -> TypedPrefValue.FloatVal(entryObj.getDouble(PREF_VALUE_KEY).toFloat())
                    "string" -> TypedPrefValue.StringVal(entryObj.getString(PREF_VALUE_KEY))
                    "string_set" -> {
                        val arr = entryObj.optJSONArray(PREF_VALUE_KEY) ?: JSONArray()
                        val set = LinkedHashSet<String>()
                        for (i in 0 until arr.length()) {
                            set.add(arr.optString(i))
                        }
                        TypedPrefValue.StringSetVal(set)
                    }
                    else -> continue
                }
                entryMap[key] = typed
            }
            parsedPrefs[prefName] = entryMap
        }

        val apiKeysObj = root.optJSONObject(FIELD_SECURE_KEYS) ?: JSONObject()
        val parsedApiKeys = LinkedHashMap<String, String>()
        val apiKeysIter = apiKeysObj.keys()
        while (apiKeysIter.hasNext()) {
            val providerId = apiKeysIter.next().trim()
            val value = apiKeysObj.optString(providerId, "").trim()
            if (providerId.isNotBlank() && value.isNotBlank()) {
                parsedApiKeys[providerId] = value
            }
        }

        val roomObj = root.optJSONObject(FIELD_ROOM_DB)
            ?: throw BackupException.CorruptedBackupException("Backup is missing database section.")
        val trackedArr = roomObj.optJSONArray(FIELD_TRACKED_CALENDAR) ?: JSONArray()
        val trackedEntities = mutableListOf<TrackedCalendarBackupRecord>()
        for (i in 0 until trackedArr.length()) {
            val obj = trackedArr.optJSONObject(i) ?: continue
            val animeId = obj.optString("animeId", "").trim()
            val title = obj.optString("title", "").trim()
            if (animeId.isBlank() || title.isBlank()) continue
            trackedEntities.add(
                TrackedCalendarBackupRecord(
                    animeId = animeId,
                    title = title,
                    nativeTitle = obj.optString("nativeTitle", ""),
                    englishTitle = obj.optString("englishTitle", ""),
                    aliasesJson = obj.optString("aliasesJson", "[]"),
                    coverUrl = obj.optString("coverUrl", ""),
                    source = obj.optString("source", "ANIMEKO"),
                    year = obj.optString("year", ""),
                    numericId = obj.optString("numericId", ""),
                    addedAtUtcMillis = obj.optLong("addedAtUtcMillis", createdAtMs)
                )
            )
        }

        val summary = computeSummary(
            formatVersion = formatVersion,
            appVersion = appVersion,
            appVersionCode = appVersionCode,
            createdAtEpochMs = createdAtMs,
            prefs = parsedPrefs,
            apiKeys = parsedApiKeys,
            trackedCount = trackedEntities.size
        )

        return BackupPayload(
            summary = summary,
            sharedPreferences = parsedPrefs,
            secureApiKeys = parsedApiKeys,
            trackedCalendarEntities = trackedEntities
        )
    }

    private fun computeSummary(
        formatVersion: Int,
        appVersion: String,
        appVersionCode: Int,
        createdAtEpochMs: Long,
        prefs: Map<String, Map<String, TypedPrefValue>>,
        apiKeys: Map<String, String>,
        trackedCount: Int
    ): BackupSummary {
        val listsPrefs = prefs["anicore_user_lists"].orEmpty()
        val listsCount = countJsonArrayElements(
            (listsPrefs["lists_meta"] as? TypedPrefValue.StringVal)?.value
        )
        var listItemsCount = 0
        for ((k, v) in listsPrefs) {
            if (k.startsWith("list_items_") && v is TypedPrefValue.StringVal) {
                listItemsCount += countJsonArrayElements(v.value)
            }
        }

        val mainPrefs = prefs["animeko_settings"].orEmpty()
        val continueWatchingCount = countJsonArrayElements(
            (mainPrefs["continue_watching_history"] as? TypedPrefValue.StringVal)?.value
        )
        val watchProgressCount = countJsonArrayElements(
            (mainPrefs["episode_watch_progress_v1"] as? TypedPrefValue.StringVal)?.value
        )

        val aiPrefs = prefs["anicore_settings"].orEmpty()
        val customProvidersCount = countJsonArrayElements(
            (aiPrefs["translation_custom_providers_v1"] as? TypedPrefValue.StringVal)?.value
        )
        val hasGoogleConfigured = apiKeys.containsKey("google_ai_studio") ||
            aiPrefs.containsKey("google_ai_model")
        val aiProvidersCount = customProvidersCount + if (hasGoogleConfigured) 1 else 0

        return BackupSummary(
            formatVersion = formatVersion,
            appVersion = appVersion,
            appVersionCode = appVersionCode,
            createdAtEpochMs = createdAtEpochMs,
            listsCount = listsCount,
            listItemsCount = listItemsCount,
            continueWatchingCount = continueWatchingCount,
            watchProgressCount = watchProgressCount,
            trackedCalendarCount = trackedCount,
            aiProvidersCount = aiProvidersCount,
            apiKeysCount = apiKeys.size,
            preferenceFilesCount = prefs.size
        )
    }

    private fun countJsonArrayElements(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        return try {
            JSONArray(raw).length()
        } catch (_: Exception) {
            0
        }
    }
}
