package com.example.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.network.AniCoreNetworkManager
import com.example.ui.screens.settings.DonationCatalog
import com.example.ui.screens.settings.DonationsSettingsPage
import com.example.ui.screens.settings.HelpSettingsPage
import com.example.ui.screens.settings.VpnNetworkSettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SettingsRefinementUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("anicore_network", Context.MODE_PRIVATE).edit().clear().commit()
        AniCoreNetworkManager.resetForTesting()
    }

    @Test
    fun donationsPage_displaysCluvexStudioUnchanged_andRestoredAniCoreDeveloperAddressesWithIndependentCopy() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        composeTestRule.setContent {
            DonationsSettingsPage(onBack = {})
        }
        composeTestRule.waitForIdle()

        // CluvexStudio verified section remains untouched
        composeTestRule.onNodeWithTag("donation_card_${DonationCatalog.aetherProject.id}").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("CluvexStudio — Aether Project").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("TRxVSHcoADZnBfztFmFb2TQopusAwWYEVR").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("bc1qnjnvzsa5avgj7n0uy383cv5zdxfjnvvp257egm").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("UQAH75bXaaRUhZMwiF0ZujOXFDDmvLSPASKoOsWF0HNasiaM").performScrollTo().assertIsDisplayed()

        // Verify CluvexStudio copy button still copies CluvexStudio address independently
        composeTestRule.onNodeWithTag("copy_donation_${DonationCatalog.aetherProject.id}_trx")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(
            "TRxVSHcoADZnBfztFmFb2TQopusAwWYEVR",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )
        composeTestRule.onNodeWithText("TRX address copied").assertIsDisplayed()

        // AniCore developer section: updating notice removed, all 4 restored methods displayed cleanly
        val devId = DonationCatalog.aniCoreDeveloper.id
        composeTestRule.onNodeWithTag("donation_card_$devId").performScrollTo()
        composeTestRule.onNodeWithText("A man from somewhere").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("donation_updating_notice_$devId").assertDoesNotExist()
        composeTestRule.onNodeWithTag("donation_row_${devId}_etc").assertDoesNotExist()

        val expectedDeveloperAddresses = listOf(
            "TRX" to Pair("TRX • TRON", "TFazdGbmCtR16EuN3AWNB1FzhbMLkM6JSA"),
            "BTC" to Pair("BTC • Bitcoin", "bc1q64m6s0ck83sheuvvsd3xv3hk343junldt603jc"),
            "TON" to Pair("TON • The Open Network", "UQAwTrlPlyTTWJN6-bFAi-KbnXqmasSk0hxad-5AbcEaMSSn"),
            "XMR" to Pair("XMR • Monero", "44whEmCPppfUA2sHhiz9FmhvFzy8R5kyUM5hnm89qHpfHr3XCGSMJyCPCnveZLuuoyQPhW9GZYr62aREUch4hpqsFwPpiyr")
        )

        expectedDeveloperAddresses.forEach { (symbol, labelAndAddress) ->
            val (headerLabel, fullAddress) = labelAndAddress
            assertNull(DonationCatalog.validateAddressFormat(symbol, fullAddress))

            val rowTag = "donation_row_${devId}_${symbol.lowercase()}"
            val copyTag = "copy_donation_${devId}_${symbol.lowercase()}"

            composeTestRule.onNodeWithTag(rowTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains(headerLabel)
                .assertTextContains(fullAddress)
            composeTestRule.onNodeWithText(fullAddress).performScrollTo().assertIsDisplayed()

            composeTestRule.onNodeWithTag(copyTag).performScrollTo().performClick()
            composeTestRule.waitForIdle()

            assertEquals(
                "$symbol copy button must copy the exact full address",
                fullAddress,
                clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            )
            composeTestRule.onNodeWithText("$symbol address copied").assertIsDisplayed()
        }
    }

    @Test
    fun helpPage_showsExpandableAiStudioGuideWithLinks_andOtherCategories() {
        composeTestRule.setContent {
            HelpSettingsPage(onBack = {})
        }
        composeTestRule.waitForIdle()

        // Google AI Studio section expanded by default
        composeTestRule.onNodeWithText("Google AI Studio API Key Setup").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("help_link_aistudio").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("help_link_gemini_limits").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Keep Your API Key Private").performScrollTo().assertIsDisplayed()

        // Expand All reveals Release Calendar & Donations documentation
        composeTestRule.onNodeWithTag("help_toggle_all_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("help_section_release_calendar").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Independent from Favorites & Watchlists", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("help_section_donations_info").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun vpnNetworkPage_showsAll5ScanModes_omitsDeadStreamPrefs_andNavigatesToAdvancedSettings() {
        composeTestRule.setContent {
            VpnNetworkSettingsPage(onBack = {})
        }
        composeTestRule.waitForIdle()

        // All 5 Aether v2.5.0 scan modes visible
        composeTestRule.onNodeWithTag("scan_mode_balanced").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("scan_mode_turbo").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("scan_mode_thorough").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("scan_mode_verified").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("scan_mode_ironclad").performScrollTo().assertIsDisplayed()

        // Dead stream settings removed
        composeTestRule.onNodeWithText("Smart Stream Buffering").assertDoesNotExist()
        composeTestRule.onNodeWithText("Aggressive Connection Retry").assertDoesNotExist()

        // Open Advanced Aether Settings
        composeTestRule.onNodeWithTag("open_advanced_aether_settings_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("adv_mode_master_switch").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("section_mim").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("section_psiphon").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("section_diagnostics").performScrollTo().assertIsDisplayed()
    }
}
