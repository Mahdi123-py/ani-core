package com.example.ui.onboarding

import android.content.Context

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

    fun reset(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }
}
