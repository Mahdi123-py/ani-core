package com.example.data.models

enum class AiringStatus(val displayLabel: String) {
    RELEASING("Airing"),
    NOT_YET_RELEASED("Upcoming"),
    FINISHED("Completed"),
    HIATUS("On Hiatus"),
    CANCELLED("Cancelled"),
    UNKNOWN("Status Unknown")
}

enum class SchedulePrecision {
    /** Exact UTC timestamp known (e.g., AniList airingAt). Safe for live countdown & exact local time. */
    EXACT_UTC_INSTANT,
    /** Calendar date known (YYYY-MM-DD), but broadcast time/timezone is unknown. Never synthesize countdown. */
    DATE_ONLY_NO_TIME,
    /** Neither exact timestamp nor verified future release date is available. */
    UNAVAILABLE
}

data class ScheduledEpisodeEntry(
    val episodeNumber: Int,
    val airingAtUtcMillis: Long? = null,
    val localDateIso: String? = null,
    val precision: SchedulePrecision = SchedulePrecision.UNAVAILABLE
)

data class AnimeReleaseSchedule(
    val animeId: String,
    val matchedTitle: String = "",
    val airingStatus: AiringStatus = AiringStatus.UNKNOWN,
    val nextEpisodeNumber: Int? = null,
    val nextAiringAtUtcMillis: Long? = null,
    val nextLocalDateIso: String? = null,
    val totalEpisodes: Int? = null,
    val precision: SchedulePrecision = SchedulePrecision.UNAVAILABLE,
    val scheduleNodes: List<ScheduledEpisodeEntry> = emptyList(),
    val sourceName: String = "",
    val fetchedAtUtcMillis: Long = 0L,
    val isFromCache: Boolean = false,
    val statusNote: String = ""
)

data class TrackedCalendarEntry(
    val anime: AnimeItem,
    val addedAtUtcMillis: Long,
    val schedule: AnimeReleaseSchedule?
)

enum class CalendarBucket {
    TODAY,
    UPCOMING,
    UNAVAILABLE
}

enum class CalendarFilter(val label: String) {
    ALL("All"),
    TODAY("Today"),
    UPCOMING("Upcoming"),
    COUNTDOWN_ONLY("With Countdown")
}
