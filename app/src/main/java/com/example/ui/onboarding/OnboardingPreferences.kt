package com.example.ui.onboarding

import android.content.Context
import com.example.data.anicli.AnimeProviderManager

/**
 * Versioned persistence for Ani-Core's first-launch onboarding experience.
 *
 * Uses a dedicated SharedPreferences file so onboarding completion or future
 * tour version bumps never touch or overwrite user libraries, provider toggles,
 * player settings, download queues, or AI translation keys.
 */
object OnboardingPreferences {
    const val PREFS_NAME = "anicore_onboarding"
    const val KEY_COMPLETED_VERSION = "completed_onboarding_version"
    const val KEY_HIANIME_PROMPT_HANDLED = "hianime_onboarding_prompt_handled"

    /**
     * Increment only when a major product tour justifies re-introducing
     * significant new capabilities to returning users.
     */
    const val CURRENT_ONBOARDING_VERSION = 1

    fun shouldShowOnboarding(
        context: Context,
        currentVersion: Int = CURRENT_ONBOARDING_VERSION
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_COMPLETED_VERSION, 0) < currentVersion
    }

    fun getCompletedVersion(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_COMPLETED_VERSION, 0)
    }

    fun markCompleted(
        context: Context,
        version: Int = CURRENT_ONBOARDING_VERSION
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_COMPLETED_VERSION, version).apply()
    }

    fun isHiAnimePromptHandled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_HIANIME_PROMPT_HANDLED, false)
    }

    fun markHiAnimePromptHandled(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_HIANIME_PROMPT_HANDLED, true).apply()
    }

    /**
     * Returns `true` for existing users who completed an earlier onboarding version
     * without the HiAnime slide, have not been shown the one-time migration prompt yet,
     * and have not explicitly saved a HiAnime preference in Settings.
     */
    fun shouldShowHiAnimePrompt(
        context: Context,
        providerManager: AnimeProviderManager = AnimeProviderManager.getInstance(context)
    ): Boolean {
        if (shouldShowOnboarding(context)) return false
        if (isHiAnimePromptHandled(context)) return false
        if (providerManager.hasExplicitHiAnimeChoice()) return false
        return true
    }

    fun reset(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }
}
