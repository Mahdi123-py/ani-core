package com.example.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.AniCoreDatabase
import com.example.data.schedule.database.TrackedCalendarAnimeEntity
import com.example.translation.security.SecureKeyStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedBackupRestoreTest {

    private lateinit var context: Context
    private lateinit var db: AniCoreDatabase
    private lateinit var tempBackupDir: File
    private lateinit var repository: BackupRepository
    private var reloadHookCount = 0

    // Fast safe Argon2id config strictly for unit test speed (still real Argon2id + AES-256-GCM)
    private val testCryptoConfig = BackupCrypto.Argon2Config(
        memoryKiB = 8192,
        iterations = 1,
        parallelism = 1
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        reloadHookCount = 0
        db = Room.inMemoryDatabaseBuilder(context, AniCoreDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempBackupDir = File(context.cacheDir, "test_ani_backups_${System.nanoTime()}").apply { mkdirs() }
        repository = BackupRepository(
            context = context,
            cryptoConfig = testCryptoConfig,
            databaseProvider = { db },
            afterRestoreHook = { reloadHookCount++ }
        )
        clearAllTestStores()
    }

    @After
    fun tearDown() {
        db.close()
        tempBackupDir.deleteRecursively()
        clearAllTestStores()
    }

    private fun clearAllTestStores() {
        BackupRepository.INCLUDED_PREFS_FILES.forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.getSharedPreferences("anicore_downloads_store", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("anicore_translated_subs", Context.MODE_PRIVATE).edit().clear().commit()
        SecureKeyStorage.replaceAllKeys(context, emptyMap())
    }

    @Test
    fun `backup encrypts secrets, excludes media caches, and round-trips all persistent stores`() = runBlocking {
        // Seed representative user data across EVERY included store
        context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("player_keep_screen_awake", false)
            .putBoolean("player_auto_next_episode", true)
            .putFloat("subtitle_vertical_position", 0.35f)
            .putBoolean("download_wifi_only", true)
            .putInt("download_max_concurrent", 3)
            .putString("continue_watching_history", """[{"animeId":"frieren","episodeNumber":"5"}]""")
            .putString("episode_watch_progress_v1", """[{"animeId":"frieren","episodeNumber":"5","positionMs":12000}]""")
            .commit()

        context.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE).edit()
            .putString("lists_meta", """[{"id":"favorites","name":"Favorites","isDefault":true}]""")
            .putString("list_items_favorites", """[{"id":"frieren","title":"Frieren"}]""")
            .commit()

        context.getSharedPreferences("anicore_settings", Context.MODE_PRIVATE).edit()
            .putString("google_ai_model", "gemini-2.5-pro")
            .putString("translation_custom_providers_v1", """[{"id":"prov_1","displayName":"NIM"}]""")
            .commit()

        context.getSharedPreferences("anicore_provider_settings", Context.MODE_PRIVATE).edit()
            .putBoolean("provider_hianime_enabled", true)
            .commit()

        context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE).edit()
            .putBoolean("internal_vpn_enabled", true)
            .putString("aether_scan_mode", "AGGRESSIVE")
            .commit()

        context.getSharedPreferences("anicore_onboarding", Context.MODE_PRIVATE).edit()
            .putInt("completed_onboarding_version", 1)
            .putBoolean("hianime_onboarding_prompt_handled", true)
            .commit()

        // Seed sensitive API keys
        val secretGeminiKey = "AIzaSy-SUPER-SECRET-GEMINI-KEY-98765"
        val secretNimKey = "nvapi-SUPER-SECRET-NIM-KEY-12345"
        SecureKeyStorage.saveGoogleApiKey(context, secretGeminiKey)
        SecureKeyStorage.saveProviderApiKey(context, "prov_1", secretNimKey)

        // Seed excluded data (must NOT appear in backup!)
        context.getSharedPreferences("anicore_downloads_store", Context.MODE_PRIVATE).edit()
            .putString("download_records_v1", """[{"filePath":"/storage/emulated/0/Download/secret_video.ts"}]""")
            .commit()
        context.getSharedPreferences("anicore_translated_subs", Context.MODE_PRIVATE).edit()
            .putString("meta_frieren_1", """[{"filePath":"/data/cache/cached_sub.vtt"}]""")
            .commit()

        // Seed Room database row
        db.trackedCalendarAnimeDao().insertAll(
            listOf(
                TrackedCalendarAnimeEntity(
                    animeId = "frieren",
                    title = "Sousou no Frieren",
                    englishTitle = "Frieren",
                    source = "ANIMEKO",
                    year = "2023",
                    addedAtUtcMillis = 1700000000000L
                )
            )
        )

        val password = "StrongBackupPassword!2026".toCharArray()
        val saveResult = repository.createAndSaveBackup(
            password = password,
            confirmPassword = password,
            targetDir = tempBackupDir,
            createdAtMs = 1767000000000L
        )

        val backupFile = File(saveResult.displayPath)
        assertTrue(backupFile.exists())
        val expectedDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(1767000000000L))
        assertEquals("AniCore_Backup_$expectedDate.acbackup", saveResult.fileName)

        // Verify NO plaintext secrets or excluded cache paths exist in encrypted file bytes
        val rawBytes = backupFile.readBytes()
        val rawAsString = String(rawBytes, Charsets.ISO_8859_1)
        assertFalse("Gemini key must NEVER appear in plaintext", rawAsString.contains(secretGeminiKey))
        assertFalse("NIM key must NEVER appear in plaintext", rawAsString.contains(secretNimKey))
        assertFalse("Video download records must be excluded", rawAsString.contains("secret_video.ts"))
        assertFalse("Subtitle cache must be excluded", rawAsString.contains("cached_sub.vtt"))

        // Verify magic bytes & header
        assertEquals('A'.code.toByte(), rawBytes[0])
        assertEquals('C'.code.toByte(), rawBytes[1])
        assertEquals('B'.code.toByte(), rawBytes[2])
        assertEquals('K'.code.toByte(), rawBytes[3])

        // Wipe local stores completely to simulate fresh install
        clearAllTestStores()
        db.trackedCalendarAnimeDao().deleteAll()
        assertEquals("", SecureKeyStorage.getGoogleApiKey(context))
        assertTrue(db.trackedCalendarAnimeDao().getAllOnce().isEmpty())

        // Decrypt, validate summary, and restore
        val payload = repository.decryptAndValidateFile(backupFile, password)
        assertEquals(1, payload.summary.listsCount)
        assertEquals(1, payload.summary.listItemsCount)
        assertEquals(1, payload.summary.continueWatchingCount)
        assertEquals(1, payload.summary.watchProgressCount)
        assertEquals(1, payload.summary.trackedCalendarCount)
        assertEquals(2, payload.summary.apiKeysCount)

        repository.restoreValidatedPayload(payload)
        assertEquals(1, reloadHookCount)

        // Verify restored values across ALL stores
        val restoredMain = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        assertFalse(restoredMain.getBoolean("player_keep_screen_awake", true))
        assertTrue(restoredMain.getBoolean("download_wifi_only", false))
        assertEquals(3, restoredMain.getInt("download_max_concurrent", 1))
        assertEquals(0.35f, restoredMain.getFloat("subtitle_vertical_position", 0f), 0.001f)

        assertTrue(
            context.getSharedPreferences("anicore_provider_settings", Context.MODE_PRIVATE)
                .getBoolean("provider_hianime_enabled", false)
        )
        assertEquals(
            "AGGRESSIVE",
            context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE)
                .getString("aether_scan_mode", "")
        )
        assertEquals(secretGeminiKey, SecureKeyStorage.getGoogleApiKey(context))
        assertEquals(secretNimKey, SecureKeyStorage.getProviderApiKey(context, "prov_1"))

        val restoredRows = db.trackedCalendarAnimeDao().getAllOnce()
        assertEquals(1, restoredRows.size)
        assertEquals("Sousou no Frieren", restoredRows[0].title)

        // Excluded stores must NOT have been restored
        assertTrue(
            context.getSharedPreferences("anicore_downloads_store", Context.MODE_PRIVATE)
                .getString("download_records_v1", "").isNullOrEmpty()
        )
    }

    @Test(expected = BackupException.WrongPasswordException::class)
    fun `wrong password is rejected by AES-GCM tag verification`() {
        val encrypted = BackupCrypto.encrypt(
            plaintext = """{"schemaVersion":1}""".toByteArray(),
            password = "CorrectPassword123".toCharArray(),
            config = testCryptoConfig
        )
        BackupCrypto.decrypt(encrypted, "WrongPassword123".toCharArray())
    }

    @Test(expected = BackupException.WrongPasswordException::class)
    fun `tampered ciphertext is rejected`() {
        val encrypted = BackupCrypto.encrypt(
            plaintext = """{"schemaVersion":1}""".toByteArray(),
            password = "CorrectPassword123".toCharArray(),
            config = testCryptoConfig
        )
        encrypted[encrypted.lastIndex] = (encrypted[encrypted.lastIndex].toInt() xor 0xFF).toByte()
        BackupCrypto.decrypt(encrypted, "CorrectPassword123".toCharArray())
    }

    @Test(expected = BackupException.WrongPasswordException::class)
    fun `tampered header metadata is rejected via GCM AAD`() {
        val encrypted = BackupCrypto.encrypt(
            plaintext = """{"schemaVersion":1}""".toByteArray(),
            password = "CorrectPassword123".toCharArray(),
            config = testCryptoConfig
        )
        // Flip a bit in the salt inside the header
        encrypted[24] = (encrypted[24].toInt() xor 0x01).toByte()
        BackupCrypto.decrypt(encrypted, "CorrectPassword123".toCharArray())
    }

    @Test(expected = BackupException.UnsupportedBackupVersionException::class)
    fun `unsupported format version is rejected with typed error`() {
        val encrypted = BackupCrypto.encrypt(
            plaintext = """{"schemaVersion":1}""".toByteArray(),
            password = "CorrectPassword123".toCharArray(),
            config = testCryptoConfig
        )
        // Change version bytes [4..5] from 1 to 99
        encrypted[4] = 0
        encrypted[5] = 99
        BackupCrypto.decrypt(encrypted, "CorrectPassword123".toCharArray())
    }

    @Test(expected = BackupException.InvalidBackupFormatException::class)
    fun `non-backup file is rejected cleanly`() {
        BackupCrypto.decrypt("not a backup file".toByteArray(), "CorrectPassword123".toCharArray())
    }

    @Test
    fun `dynamic filename avoids overwriting same-day backup`() {
        val ts = 1767000000000L
        val first = BackupStorageManager.generateBackupFileName(ts, tempBackupDir)
        File(tempBackupDir, first).writeBytes(byteArrayOf(1, 2, 3))
        val second = BackupStorageManager.generateBackupFileName(ts, tempBackupDir)
        assertFalse("Second same-day backup must get collision-safe suffix", first == second)
        assertTrue(second.endsWith(".acbackup"))
    }
}
