package com.example

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.example.download.DownloadManager
import java.util.Locale

class AniCoreApplication : Application() {
    companion object {
        /**
         * Enforces English (`en`) as the sole application UI locale and LTR layout direction
         * regardless of the device's system language.
         */
        @Suppress("DEPRECATION")
        fun enforceEnglishLocale(context: Context): Context {
            val englishLocale = Locale.ENGLISH
            Locale.setDefault(englishLocale)
            val resources = context.resources
            val config = Configuration(resources.configuration).apply {
                setLocale(englishLocale)
                setLocales(LocaleList(englishLocale))
                setLayoutDirection(englishLocale)
            }
            runCatching {
                resources.updateConfiguration(config, resources.displayMetrics)
            }
            return context.createConfigurationContext(config)
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(enforceEnglishLocale(base))
    }

    override fun onCreate() {
        super.onCreate()
        enforceEnglishLocale(this)
        // Clean up any legacy persisted UI language preference
        getSharedPreferences("animeko_settings", Context.MODE_PRIVATE)
            .edit()
            .remove("app_language")
            .apply()
        DownloadManager.getInstance(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enforceEnglishLocale(this)
    }
}
