package com.example.translation.model

object SupportedLanguages {
    val list: List<TargetLanguage> = listOf(
        TargetLanguage(code = "en", displayName = "English", nativeName = "English"),
        TargetLanguage(code = "fa", displayName = "Persian", nativeName = "فارسی"),
        TargetLanguage(code = "ar", displayName = "Arabic", nativeName = "العربية"),
        TargetLanguage(code = "tr", displayName = "Turkish", nativeName = "Türkçe"),
        TargetLanguage(code = "az", displayName = "Azerbaijani", nativeName = "Azərbaycan"),
        TargetLanguage(code = "ru", displayName = "Russian", nativeName = "Русский"),
        TargetLanguage(code = "de", displayName = "German", nativeName = "Deutsch"),
        TargetLanguage(code = "fr", displayName = "French", nativeName = "Français"),
        TargetLanguage(code = "es", displayName = "Spanish", nativeName = "Español"),
        TargetLanguage(code = "it", displayName = "Italian", nativeName = "Italiano"),
        TargetLanguage(code = "pt", displayName = "Portuguese", nativeName = "Português"),
        TargetLanguage(code = "nl", displayName = "Dutch", nativeName = "Nederlands"),
        TargetLanguage(code = "pl", displayName = "Polish", nativeName = "Polski"),
        TargetLanguage(code = "uk", displayName = "Ukrainian", nativeName = "Українська"),
        TargetLanguage(code = "el", displayName = "Greek", nativeName = "Ελληνικά"),
        TargetLanguage(code = "he", displayName = "Hebrew", nativeName = "עברית"),
        TargetLanguage(code = "hi", displayName = "Hindi", nativeName = "हिन्दी"),
        TargetLanguage(code = "ur", displayName = "Urdu", nativeName = "اردو"),
        TargetLanguage(code = "bn", displayName = "Bengali", nativeName = "বাংলা"),
        TargetLanguage(code = "id", displayName = "Indonesian", nativeName = "Bahasa Indonesia"),
        TargetLanguage(code = "ms", displayName = "Malay", nativeName = "Bahasa Melayu"),
        TargetLanguage(code = "vi", displayName = "Vietnamese", nativeName = "Tiếng Việt"),
        TargetLanguage(code = "th", displayName = "Thai", nativeName = "ไทย"),
        TargetLanguage(code = "zh-Hans", displayName = "Chinese (Simplified)", nativeName = "简体中文"),
        TargetLanguage(code = "zh-Hant", displayName = "Chinese (Traditional)", nativeName = "繁體中文"),
        TargetLanguage(code = "ja", displayName = "Japanese", nativeName = "日本語"),
        TargetLanguage(code = "ko", displayName = "Korean", nativeName = "한국어"),
        TargetLanguage(code = "sv", displayName = "Swedish", nativeName = "Svenska"),
        TargetLanguage(code = "cs", displayName = "Czech", nativeName = "Čeština"),
        TargetLanguage(code = "ro", displayName = "Romanian", nativeName = "Română"),
        TargetLanguage(code = "hu", displayName = "Hungarian", nativeName = "Magyar"),
        TargetLanguage(code = "tl", displayName = "Filipino", nativeName = "Tagalog")
    )

    fun findByCode(code: String): TargetLanguage? {
        val norm = code.trim().lowercase()
        if (norm == "zh" || norm == "zh-cn") return list.firstOrNull { it.code == "zh-Hans" }
        if (norm == "zh-tw" || norm == "zh-hk") return list.firstOrNull { it.code == "zh-Hant" }
        return list.firstOrNull { it.code.lowercase() == norm }
            ?: list.firstOrNull { norm.startsWith(it.code.lowercase()) }
    }
}
