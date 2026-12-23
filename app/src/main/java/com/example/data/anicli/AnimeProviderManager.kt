package com.example.data.anicli

import android.content.Context
import android.content.SharedPreferences
import com.example.data.models.AnimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent settings manager controlling which ani-cli providers are active.
 *
 * Policy:
 * - Miruro ([AnimeSource.MIRURO]) is the default modern provider (ani-cli v5.2) and is always enabled.
 * - HiAnime ([AnimeSource.HIANIME] / legacy [AnimeSource.ANI_CLI]) is optional and strictly
 *   disabled by default, including on upgrades from older versions with no saved preference.
 * - Disabling HiAnime prevents future HiAnime initialization, searches, and background requests,
 *   while leaving any already-active playback session unaffected.
 */
class AnimeProviderManager internal constructor(
    private val prefs: SharedPreferences?
) {
    private val _isHiAnimeEnabled = MutableStateFlow(readHiAnimeEnabled())
    val isHiAnimeEnabled: StateFlow<Boolean> = _isHiAnimeEnabled.asStateFlow()

    val isMiruroEnabled: Boolean = true

    private fun readHiAnimeEnabled(): Boolean {
        return prefs?.getBoolean(KEY_HIANIME_ENABLED, false) ?: false
    }

    fun setHiAnimeEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_HIANIME_ENABLED, enabled)?.apply()
        _isHiAnimeEnabled.value = enabled
    }

    /**
     * Returns `true` when the user has already explicitly saved a HiAnime preference
     * (either via onboarding or Settings), `false` if no choice has been recorded yet.
     */
    fun hasExplicitHiAnimeChoice(): Boolean {
        return prefs?.contains(KEY_HIANIME_ENABLED) == true
    }

    fun isProviderEnabled(source: AnimeSource): Boolean = when (source) {
        AnimeSource.ANIMEKO -> true
        AnimeSource.MIRURO -> isMiruroEnabled
        AnimeSource.HIANIME, AnimeSource.ANI_CLI -> _isHiAnimeEnabled.value
    }

    /**
     * Reloads persisted preference state (useful after external prefs edits or test setup).
     */
    fun refreshFromPreferences() {
        _isHiAnimeEnabled.value = readHiAnimeEnabled()
    }

    companion object {
        const val PREFS_NAME = "anicore_provider_settings"
        const val KEY_HIANIME_ENABLED = "provider_hianime_enabled"

        const val MIRURO_ENGINE_VERSION = "ani-cli v5.2 (90238a89)"
        const val HIANIME_ENGINE_VERSION = "ani-cli v5.1.8 (7867d3b3)"

        @Volatile
        private var INSTANCE: AnimeProviderManager? = null

        fun getInstance(context: Context): AnimeProviderManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AnimeProviderManager(
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ).also { INSTANCE = it }
            }
        }

        fun createInMemory(hiAnimeEnabled: Boolean = false): AnimeProviderManager {
            return AnimeProviderManager(prefs = null).apply {
                if (hiAnimeEnabled) {
                    setHiAnimeEnabled(true)
                }
            }
        }

        fun resetForTesting() {
            synchronized(this) {
                INSTANCE = null
            }
        }
    }
}
