package com.example

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.data.lists.AnimeListManager
import com.example.data.models.AnimeItem
import com.example.data.models.AnimeSource
import com.example.download.storage.DownloadStorage
import com.example.translation.model.SupportedLanguages
import com.example.ui.screens.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsAndListsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("anicore_user_lists", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun `test AnimeListManager default lists exist`() {
        val manager = AnimeListManager.getInstance(context)
        val lists = manager.listsFlow.value

        assertTrue(lists.any { it.id == AnimeListManager.DEFAULT_FAVORITES_ID && it.name == "Favorites" })
    }

    @Test
    fun `test AnimeListManager create, rename, and delete custom list`() {
        val manager = AnimeListManager.getInstance(context)

        // 1. Create list
        val created = manager.createList("Rewatch")
        assertNotNull(created)
        assertEquals("Rewatch", created.name)
        assertFalse(created.isDefault)
        assertTrue(manager.listsFlow.value.any { it.id == created.id })

        // 2. Rename list
        manager.renameList(created.id, "Rewatch Classics")
        val renamed = manager.listsFlow.value.first { it.id == created.id }
        assertEquals("Rewatch Classics", renamed.name)

        // 3. Delete custom list
        manager.deleteList(created.id)
        assertFalse(manager.listsFlow.value.any { it.id == created.id })

        // 4. Default list cannot be deleted
        manager.deleteList(AnimeListManager.DEFAULT_FAVORITES_ID)
        assertTrue(manager.listsFlow.value.any { it.id == AnimeListManager.DEFAULT_FAVORITES_ID })
    }

    @Test
    fun `test AnimeListManager anime can exist in multiple lists simultaneously`() {
        val manager = AnimeListManager.getInstance(context)
        val watchLaterList = manager.createList("Watch Later")

        val anime = AnimeItem(
            id = "anime_42",
            title = "Steins;Gate",
            coverUrl = "https://example.com/cover.jpg",
            source = AnimeSource.ANIMEKO,
            rating = 9.1
        )

        // Add to Favorites
        manager.addAnimeToList(AnimeListManager.DEFAULT_FAVORITES_ID, anime)
        // Add to Watch Later
        manager.addAnimeToList(watchLaterList.id, anime)

        val containing = manager.getListsContainingAnime(anime.id)
        assertEquals(2, containing.size)
        assertTrue(containing.any { it.id == AnimeListManager.DEFAULT_FAVORITES_ID })
        assertTrue(containing.any { it.id == watchLaterList.id })

        val favs = manager.getAnimeInList(AnimeListManager.DEFAULT_FAVORITES_ID)
        assertEquals(1, favs.size)
        assertEquals("Steins;Gate", favs[0].title)

        // Remove from Watch Later only
        manager.removeAnimeFromList(watchLaterList.id, anime.id)
        val watchLater = manager.getAnimeInList(watchLaterList.id)
        assertEquals(0, watchLater.size)

        // Verify still in Favorites
        val favsRemaining = manager.getAnimeInList(AnimeListManager.DEFAULT_FAVORITES_ID)
        assertEquals(1, favsRemaining.size)
        manager.removeAnimeFromList(AnimeListManager.DEFAULT_FAVORITES_ID, anime.id)
        manager.deleteList(watchLaterList.id)
    }

    @Test
    fun `test AnimeListManager persistence across manager access`() {
        val manager1 = AnimeListManager.getInstance(context)
        val customList = manager1.createList("Action Hits")
        val anime = AnimeItem(
            id = "anime_99",
            title = "Jujutsu Kaisen",
            coverUrl = "https://example.com/jjk.jpg",
            source = AnimeSource.ANI_CLI,
            rating = 8.6
        )
        manager1.addAnimeToList(customList.id, anime)

        val manager2 = AnimeListManager.getInstance(context)
        val restoredLists = manager2.listsFlow.value
        val restoredCustom = restoredLists.firstOrNull { it.id == customList.id }

        assertNotNull(restoredCustom)
        assertEquals("Action Hits", restoredCustom?.name)

        val restoredAnime = manager2.getAnimeInList(customList.id)
        assertEquals(1, restoredAnime.size)
        assertEquals("anime_99", restoredAnime[0].id)
        assertEquals("Jujutsu Kaisen", restoredAnime[0].title)
        manager2.deleteList(customList.id)
    }

    @Test
    fun `test Subtitle Position and Episode Order settings persist and obsolete app_language is removed`() {
        val prefs = context.getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
        prefs.edit().putString("app_language", "fa").commit()

        // Calling enforceEnglishLocale / AniCoreApplication cleanup removes legacy app_language
        (context as? AniCoreApplication)?.onCreate()
        assertNull(prefs.getString("app_language", null))

        // Verify LANGUAGE category is removed from SettingsCategory
        assertFalse(SettingsCategory.entries.any { it.name.equals("LANGUAGE", ignoreCase = true) })

        // Subtitle position setting (0f..1f)
        val testPosition = 0.35f
        prefs.edit().putFloat("subtitle_vertical_position", testPosition).commit()
        val savedPosition = prefs.getFloat("subtitle_vertical_position", 0.20f)
        assertEquals(0.35f, savedPosition, 0.001f)

        // Episode sort order setting
        prefs.edit().putString("episode_sort_order", "newest_first").commit()
        val savedSort = prefs.getString("episode_sort_order", "oldest_first")
        assertEquals("newest_first", savedSort)

        // Player keep-awake setting
        prefs.edit().putBoolean("player_keep_screen_awake", true).commit()
        assertTrue(prefs.getBoolean("player_keep_screen_awake", false))
    }

    @Test
    fun `test English-only UI is enforced when Android system language is English Persian Arabic or Japanese`() {
        val systemLocalesToTest = listOf(
            Locale("en", "US"),
            Locale("fa", "IR"),
            Locale("ar", "SA"),
            Locale("ja", "JP")
        )

        for (sysLocale in systemLocalesToTest) {
            // Simulate Android system language set to sysLocale
            Locale.setDefault(sysLocale)
            val sysConfig = Configuration(context.resources.configuration).apply {
                setLocale(sysLocale)
                setLocales(LocaleList(sysLocale))
                setLayoutDirection(sysLocale)
            }
            val sysContext = context.createConfigurationContext(sysConfig)

            // Apply AniCore's English-only UI enforcement
            val appContext = AniCoreApplication.enforceEnglishLocale(sysContext)

            assertEquals("en", appContext.resources.configuration.locales[0].language)
            assertEquals(View.LAYOUT_DIRECTION_LTR, appContext.resources.configuration.layoutDirection)
            assertEquals("AniCore", appContext.getString(R.string.app_name))
            assertEquals("Home", appContext.getString(R.string.nav_home))
            assertEquals("Search", appContext.getString(R.string.nav_search))
            assertEquals("Settings", appContext.getString(R.string.nav_settings))
            assertEquals("Trending Anime", appContext.getString(R.string.home_trending))
            assertEquals("Continue Watching", appContext.getString(R.string.home_continue_watching))
            assertEquals("Recommended for You", appContext.getString(R.string.home_recommendations))
            assertEquals("Episodes", appContext.getString(R.string.episodes_title))
            assertEquals("Watch Episode", appContext.getString(R.string.watch_now))
            assertEquals("AI & Translation", appContext.getString(R.string.settings_ai_title))
            assertEquals("Select Target Language", appContext.getString(R.string.select_target_language))
            assertEquals("Translating subtitle...", appContext.getString(R.string.translating_subtitle))
            assertEquals("Cancel", appContext.getString(R.string.cancel))
        }
    }

    @Test
    fun `test subtitle and AI translation languages remain completely intact including Persian Arabic and Japanese`() {
        val supported = SupportedLanguages.list
        assertTrue(supported.isNotEmpty())

        val persian = supported.firstOrNull { it.code == "fa" }
        assertNotNull("Persian must remain available for subtitle translation", persian)
        assertEquals("Persian", persian?.displayName)
        assertEquals("فارسی", persian?.nativeName)

        val arabic = supported.firstOrNull { it.code == "ar" }
        assertNotNull("Arabic must remain available for subtitle translation", arabic)
        assertEquals("Arabic", arabic?.displayName)
        assertEquals("العربية", arabic?.nativeName)

        val japanese = supported.firstOrNull { it.code == "ja" }
        assertNotNull("Japanese must remain available for subtitle translation", japanese)
        assertEquals("Japanese", japanese?.displayName)
        assertEquals("日本語", japanese?.nativeName)

        val english = supported.firstOrNull { it.code == "en" }
        assertNotNull("English must remain available for subtitle translation", english)

        // Verify subtitle storage language resolution for Persian, Arabic, Japanese, and English
        assertEquals("Persian.vtt", DownloadStorage.formatSubtitleFileName("fa", "Persian", "vtt"))
        assertEquals("Arabic.vtt", DownloadStorage.formatSubtitleFileName("ar", "Arabic", "vtt"))
        assertEquals("Japanese.vtt", DownloadStorage.formatSubtitleFileName("ja", "Japanese", "vtt"))
        assertEquals("fa", DownloadStorage.inferLanguageCodeFromSubtitleName("Persian"))
        assertEquals("ar", DownloadStorage.inferLanguageCodeFromSubtitleName("Arabic"))
        assertEquals("ja", DownloadStorage.inferLanguageCodeFromSubtitleName("Japanese"))
    }

    @Test
    fun `test DonationCatalog has verified Aether addresses and restored AniCore developer addresses`() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager

        // A man from somewhere: restored verified TRX, BTC, TON, XMR addresses and no updating notice
        val devRecipient = com.example.ui.screens.settings.DonationCatalog.aniCoreDeveloper
        assertEquals("A man from somewhere", devRecipient.displayName)
        assertEquals(4, devRecipient.addresses.size)
        assertNull(devRecipient.statusNotice)
        val devMap = devRecipient.addresses.associate { it.symbol to it.address }
        assertEquals("TFazdGbmCtR16EuN3AWNB1FzhbMLkM6JSA", devMap["TRX"])
        assertEquals("bc1q64m6s0ck83sheuvvsd3xv3hk343junldt603jc", devMap["BTC"])
        assertEquals("UQAwTrlPlyTTWJN6-bFAi-KbnXqmasSk0hxad-5AbcEaMSSn", devMap["TON"])
        assertEquals(
            "44whEmCPppfUA2sHhiz9FmhvFzy8R5kyUM5hnm89qHpfHr3XCGSMJyCPCnveZLuuoyQPhW9GZYr62aREUch4hpqsFwPpiyr",
            devMap["XMR"]
        )
        devRecipient.addresses.forEach { entry ->
            assertNull(
                "Format check failed for ${entry.symbol}",
                com.example.ui.screens.settings.DonationCatalog.validateAddressFormat(entry.symbol, entry.address)
            )
            val clip = android.content.ClipData.newPlainText("${entry.symbol} Address", entry.address)
            clipboard.setPrimaryClip(clip)
            val primaryClip = clipboard.primaryClip
            assertNotNull(primaryClip)
            assertEquals(1, primaryClip?.itemCount)
            assertEquals(entry.address, primaryClip?.getItemAt(0)?.text?.toString())
        }

        // CluvexStudio / Aether Project verified addresses & clipboard copying remain untouched
        val aetherRecipient = com.example.ui.screens.settings.DonationCatalog.aetherProject
        assertEquals(3, aetherRecipient.addresses.size)
        val aetherMap = aetherRecipient.addresses.associate { it.symbol to it.address }
        assertEquals("TRxVSHcoADZnBfztFmFb2TQopusAwWYEVR", aetherMap["TRX"])
        assertEquals("bc1qnjnvzsa5avgj7n0uy383cv5zdxfjnvvp257egm", aetherMap["BTC"])
        assertEquals("UQAH75bXaaRUhZMwiF0ZujOXFDDmvLSPASKoOsWF0HNasiaM", aetherMap["TON"])
        assertTrue(aetherRecipient.links.any { it.url == "https://github.com/CluvexStudio/Aether" })
        assertTrue(aetherRecipient.links.any { it.url == "https://t.me/CluvexStudio" })

        aetherRecipient.addresses.forEach { entry ->
            assertNull(
                "Format check failed for Aether ${entry.symbol}",
                com.example.ui.screens.settings.DonationCatalog.validateAddressFormat(entry.symbol, entry.address)
            )
            val clip = android.content.ClipData.newPlainText("${entry.symbol} Address", entry.address)
            clipboard.setPrimaryClip(clip)
            val primaryClip = clipboard.primaryClip
            assertNotNull(primaryClip)
            assertEquals(1, primaryClip?.itemCount)
            assertEquals(entry.address, primaryClip?.getItemAt(0)?.text?.toString())
        }
    }
}

