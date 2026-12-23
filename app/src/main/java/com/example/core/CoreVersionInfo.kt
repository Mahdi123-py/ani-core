package com.example.core

import com.example.BuildConfig
import com.example.data.anicli.AnimeProviderManager
import com.example.data.anicli.MiruroGeckoManager
import com.example.network.AetherNativeBridge

/**
 * Single source of truth for Ani-Core's installed app, engine, provider,
 * browser, native core, and key library versions.
 *
 * All values reflect the actual build configuration, runtime constants,
 * or verified native binaries shipped with this build.
 */
object CoreVersionInfo {
    const val APP_NAME = "Ani-Core"
    val APP_VERSION: String get() = BuildConfig.VERSION_NAME
    val APP_VERSION_CODE: Int get() = BuildConfig.VERSION_CODE
    val APPLICATION_ID: String get() = BuildConfig.APPLICATION_ID

    // Content providers (native Kotlin adaptations — no bundled shell binary)
    val MIRURO_ENGINE: String get() = AnimeProviderManager.MIRURO_ENGINE_VERSION
    val HIANIME_ENGINE: String get() = AnimeProviderManager.HIANIME_ENGINE_VERSION
    const val ANIMEKO_CATALOG = "Bangumi API (api.bgm.tv) • open-ani/animeko lineage"

    // Embedded browser engine
    val GECKOVIEW_VERSION: String get() = MiruroGeckoManager.GECKOVIEW_VERSION
    const val GECKOVIEW_BRIDGE = "Built-in miruro_bridge WebExtension"

    // Native tunnel binaries
    val AETHER_VERSION: String get() = AetherNativeBridge.AETHER_VERSION
    val AETHER_COMMIT: String get() = AetherNativeBridge.AETHER_COMMIT
    const val PSIPHON_VERSION_NOTE = "Built with go1.26.11 (upstream release tag not embedded in binary)"
    const val SUPPORTED_ABIS = "arm64-v8a, armeabi-v7a, x86_64"

    // Core media, networking, persistence & UI libraries (synced with gradle/libs.versions.toml)
    const val MEDIA3_VERSION = "1.5.1"
    const val OKHTTP_VERSION = "4.10.0"
    const val RETROFIT_VERSION = "2.12.0"
    const val MOSHI_VERSION = "1.15.2"
    const val ROOM_VERSION = "2.7.0"
    const val COIL_VERSION = "2.7.0"
    const val LOTTIE_VERSION = "6.7.1"
    const val COMPOSE_BOM_VERSION = "2024.09.00"
    const val KOTLIN_VERSION = "2.2.10"

    // AI translation defaults
    const val GEMINI_DEFAULT_MODEL = "gemini-2.5-flash"
    const val NVIDIA_NIM_ENDPOINT = "https://integrate.api.nvidia.com/v1"

    // Local tunnel loopback ports
    val PROVIDER_TUNNEL_PORT: Int get() = AetherNativeBridge.PROVIDER_PORT
    val API_TUNNEL_PORT: Int get() = AetherNativeBridge.API_PORT

    // Supported NAT64 country codes verified for Aether v2.5.0
    val SUPPORTED_NAT64_COUNTRIES = listOf("NL", "GB", "FI", "US")

    data class ComponentEntry(
        val name: String,
        val role: String,
        val version: String,
        val notes: String = ""
    )

    val allComponents: List<ComponentEntry>
        get() = listOf(
            ComponentEntry(
                name = APP_NAME,
                role = "Host Android App",
                version = "$APP_VERSION (code $APP_VERSION_CODE)",
                notes = "Package: $APPLICATION_ID • ABIs: $SUPPORTED_ABIS"
            ),
            ComponentEntry(
                name = "Miruro Provider",
                role = "Default Content Provider",
                version = MIRURO_ENGINE,
                notes = "Native Kotlin adaptation, browser-backed via GeckoView when verification is required."
            ),
            ComponentEntry(
                name = "Animeko / Bangumi",
                role = "Metadata, Catalog & Schedule",
                version = "api.bgm.tv",
                notes = "Adapted from open-ani/animeko (AGPL-3.0); supplies catalog metadata, ratings, descriptions, and schedules."
            ),
            ComponentEntry(
                name = "HiAnime",
                role = "Optional Additional Provider (Recommended)",
                version = HIANIME_ENGINE,
                notes = "Can be enabled during onboarding or toggled anytime in Settings -> Sources & Providers."
            ),
            ComponentEntry(
                name = "Mozilla GeckoView",
                role = "Embedded Browser Engine",
                version = GECKOVIEW_VERSION,
                notes = "$GECKOVIEW_BRIDGE • MPL-2.0 • Retained locally for Miruro verification."
            ),
            ComponentEntry(
                name = "Aether Core",
                role = "Native Tunnel Engine (libaether.so)",
                version = "v$AETHER_VERSION",
                notes = "$AETHER_COMMIT • CluvexStudio (AGPL-3.0) • Local SOCKS5 on 127.0.0.1:$PROVIDER_TUNNEL_PORT."
            ),
            ComponentEntry(
                name = "Psiphon Tunnel Core",
                role = "Secondary API Tunnel (libpsiphon.so)",
                version = "Tag unavailable",
                notes = "$PSIPHON_VERSION_NOTE • GPL-3.0 • Optional chain on 127.0.0.1:$API_TUNNEL_PORT."
            ),
            ComponentEntry(
                name = "Media3 / ExoPlayer",
                role = "Video Playback Engine",
                version = MEDIA3_VERSION,
                notes = "Includes HLS playback and OkHttpDataSource tunnel routing."
            ),
            ComponentEntry(
                name = "OkHttp / Retrofit / Moshi",
                role = "HTTP & JSON Stack",
                version = "$OKHTTP_VERSION / $RETROFIT_VERSION / $MOSHI_VERSION",
                notes = "Used for provider APIs, Bangumi metadata, and AI translation requests."
            ),
            ComponentEntry(
                name = "Room / Coil / Lottie",
                role = "Storage, Images & Animation",
                version = "$ROOM_VERSION / $COIL_VERSION / $LOTTIE_VERSION",
                notes = "Compose BOM $COMPOSE_BOM_VERSION • Kotlin $KOTLIN_VERSION."
            ),
            ComponentEntry(
                name = "AI Subtitle Backends",
                role = "External Translation APIs",
                version = "User-supplied keys",
                notes = "Google AI Studio (default $GEMINI_DEFAULT_MODEL), custom NVIDIA NIM ($NVIDIA_NIM_ENDPOINT), or OpenAI-compatible endpoints."
            )
        )

    fun appVersionSummary(): String = "Version $APP_VERSION (Build $APP_VERSION_CODE)"
    fun appVersionWithCoreSummary(): String = "Version $APP_VERSION • Aether v$AETHER_VERSION • GeckoView ${GECKOVIEW_VERSION.substringBefore('.')}"
}
