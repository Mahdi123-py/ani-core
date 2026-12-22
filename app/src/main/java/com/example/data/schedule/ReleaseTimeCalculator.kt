package com.example.data.schedule

import com.example.data.models.AnimeReleaseSchedule
import com.example.data.models.CalendarBucket
import com.example.data.models.SchedulePrecision
import com.example.data.models.ScheduledEpisodeEntry
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

data class CountdownDisplay(
    val remainingMillis: Long,
    val isReleased: Boolean,
    val days: Long,
    val hours: Long,
    val minutes: Long,
    val seconds: Long,
    val compactText: String,
    val verboseText: String
)

data class DayTimelineSlot(
    val dateIso: String,
    val shortDayName: String,
    val dayOfMonth: String,
    val isToday: Boolean,
    val releaseCount: Int
)

/**
 * Timezone- and DST-safe UTC timestamp calculator and formatter compatible with minSdk 24+.
 * All persisted timestamps use UTC epoch milliseconds; calendar day bucketing and human
 * formatting always resolve against the active device TimeZone.
 */
object ReleaseTimeCalculator {

    private const val ONE_SECOND_MS = 1_000L
    private const val ONE_MINUTE_MS = 60_000L
    private const val ONE_HOUR_MS = 3_600_000L
    private const val ONE_DAY_MS = 86_400_000L

    fun calculateCountdown(
        targetUtcMillis: Long,
        nowUtcMillis: Long
    ): CountdownDisplay {
        val rawDiff = targetUtcMillis - nowUtcMillis
        if (rawDiff <= 0L) {
            return CountdownDisplay(
                remainingMillis = 0L,
                isReleased = true,
                days = 0L,
                hours = 0L,
                minutes = 0L,
                seconds = 0L,
                compactText = "Released",
                verboseText = "Released"
            )
        }

        val totalSeconds = rawDiff / ONE_SECOND_MS
        val days = totalSeconds / 86_400L
        val hours = (totalSeconds % 86_400L) / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L

        val compactText = when {
            days > 0L -> String.format(Locale.US, "%dd %02dh %02dm", days, hours, minutes)
            hours > 0L -> String.format(Locale.US, "%dh %02dm", hours, minutes)
            minutes > 0L -> String.format(Locale.US, "%dm %02ds", minutes, seconds)
            else -> String.format(Locale.US, "%ds", seconds.coerceAtLeast(1L))
        }

        val verboseText = when {
            days > 0L -> {
                val dLabel = if (days == 1L) "1 day" else "$days days"
                val hLabel = if (hours == 1L) "1 hr" else "$hours hrs"
                val mLabel = if (minutes == 1L) "1 min" else "$minutes mins"
                "$dLabel, $hLabel, $mLabel"
            }
            hours > 0L -> {
                val hLabel = if (hours == 1L) "1 hour" else "$hours hours"
                val mLabel = if (minutes == 1L) "1 min" else "$minutes mins"
                "$hLabel, $mLabel"
            }
            minutes > 0L -> String.format(Locale.US, "%d min %02d sec", minutes, seconds)
            else -> String.format(Locale.US, "%d sec", seconds.coerceAtLeast(1L))
        }

        return CountdownDisplay(
            remainingMillis = rawDiff,
            isReleased = false,
            days = days,
            hours = hours,
            minutes = minutes,
            seconds = seconds,
            compactText = compactText,
            verboseText = verboseText
        )
    }

    /**
     * Returns the local calendar date ISO string ("yyyy-MM-dd") for [utcMillis] in [timeZone].
     */
    fun toLocalDateIso(
        utcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val cal = GregorianCalendar(timeZone, Locale.US).apply {
            timeInMillis = utcMillis
        }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
    }

    /**
     * Parses "yyyy-MM-dd" into (year, zeroBasedMonth, dayOfMonth) or null if invalid.
     */
    fun parseIsoDate(isoDate: String?): Triple<Int, Int, Int>? {
        val trimmed = isoDate?.trim().orEmpty()
        val match = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").matchEntire(trimmed) ?: return null
        val y = match.groupValues[1].toIntOrNull() ?: return null
        val m = match.groupValues[2].toIntOrNull()?.minus(1) ?: return null
        val d = match.groupValues[3].toIntOrNull() ?: return null
        if (m !in 0..11 || d !in 1..31) return null
        return Triple(y, m, d)
    }

    /**
     * Computes day difference in calendar days in [timeZone] from [nowUtcMillis]'s local date
     * to [targetDateIso]. Positive = future days, 0 = today, negative = past days.
     * Uses GregorianCalendar date arithmetic so DST 23h/25h days are handled accurately.
     */
    fun calendarDaysFromToday(
        targetDateIso: String,
        nowUtcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int? {
        val targetParts = parseIsoDate(targetDateIso) ?: return null
        val nowCal = GregorianCalendar(timeZone, Locale.US).apply {
            timeInMillis = nowUtcMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val targetCal = GregorianCalendar(timeZone, Locale.US).apply {
            clear()
            set(Calendar.YEAR, targetParts.first)
            set(Calendar.MONTH, targetParts.second)
            set(Calendar.DAY_OF_MONTH, targetParts.third)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // Normalize at noon UTC for exact calendar day delta immune to DST hour shifts
        val nowDaysEpoch = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(nowCal.get(Calendar.YEAR), nowCal.get(Calendar.MONTH), nowCal.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
        }.timeInMillis / ONE_DAY_MS
        val targetDaysEpoch = GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(targetCal.get(Calendar.YEAR), targetCal.get(Calendar.MONTH), targetCal.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
        }.timeInMillis / ONE_DAY_MS

        return (targetDaysEpoch - nowDaysEpoch).toInt()
    }

    /**
     * Selects the primary display episode for an anime schedule at [nowUtcMillis] in [timeZone]:
     * - Prefers an episode airing today (even if it already aired earlier today, if no future one today is nearer),
     *   or the next upcoming episode in [nowUtcMillis, +infinity).
     * - Returns null if no actionable episode exists.
     */
    fun resolveDisplayEpisode(
        schedule: AnimeReleaseSchedule,
        nowUtcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): ScheduledEpisodeEntry? {
        val todayIso = toLocalDateIso(nowUtcMillis, timeZone)

        if (schedule.precision == SchedulePrecision.EXACT_UTC_INSTANT) {
            val exactNodes = schedule.scheduleNodes
                .filter { it.precision == SchedulePrecision.EXACT_UTC_INSTANT && it.airingAtUtcMillis != null }
                .sortedBy { it.airingAtUtcMillis }

            // 1. If there is an episode scheduled for TODAY (either upcoming or released earlier today),
            // prefer the next upcoming today or the latest released today when no future today episode exists.
            val todayUpcoming = exactNodes.firstOrNull { node ->
                val ts = node.airingAtUtcMillis!!
                toLocalDateIso(ts, timeZone) == todayIso && ts > nowUtcMillis
            }
            if (todayUpcoming != null) return todayUpcoming

            val todayReleased = exactNodes.lastOrNull { node ->
                val ts = node.airingAtUtcMillis!!
                toLocalDateIso(ts, timeZone) == todayIso && ts <= nowUtcMillis
            }
            if (todayReleased != null) return todayReleased

            // 2. Otherwise pick earliest future episode from scheduleNodes or nextAiringAtUtcMillis
            val nextFuture = exactNodes.firstOrNull { it.airingAtUtcMillis!! > nowUtcMillis }
            if (nextFuture != null) return nextFuture

            val directNext = schedule.nextAiringAtUtcMillis
            val directEp = schedule.nextEpisodeNumber
            if (directNext != null && directEp != null) {
                return ScheduledEpisodeEntry(
                    episodeNumber = directEp,
                    airingAtUtcMillis = directNext,
                    localDateIso = toLocalDateIso(directNext, timeZone),
                    precision = SchedulePrecision.EXACT_UTC_INSTANT
                )
            }
        }

        if (schedule.precision == SchedulePrecision.DATE_ONLY_NO_TIME) {
            val dateNodes = schedule.scheduleNodes
                .filter { it.precision == SchedulePrecision.DATE_ONLY_NO_TIME && !it.localDateIso.isNullOrBlank() }
                .sortedBy { it.localDateIso }

            val todayNode = dateNodes.firstOrNull { it.localDateIso == todayIso }
            if (todayNode != null) return todayNode

            val futureNode = dateNodes.firstOrNull { node ->
                (calendarDaysFromToday(node.localDateIso!!, nowUtcMillis, timeZone) ?: -1) > 0
            }
            if (futureNode != null) return futureNode

            val directDate = schedule.nextLocalDateIso
            val directEp = schedule.nextEpisodeNumber
            if (!directDate.isNullOrBlank() && directEp != null) {
                val delta = calendarDaysFromToday(directDate, nowUtcMillis, timeZone)
                if (delta != null && delta >= 0) {
                    return ScheduledEpisodeEntry(
                        episodeNumber = directEp,
                        airingAtUtcMillis = null,
                        localDateIso = directDate,
                        precision = SchedulePrecision.DATE_ONLY_NO_TIME
                    )
                }
            }
        }

        return null
    }

    fun classifyBucket(
        schedule: AnimeReleaseSchedule,
        nowUtcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarBucket {
        val displayEp = resolveDisplayEpisode(schedule, nowUtcMillis, timeZone) ?: return CalendarBucket.UNAVAILABLE
        return when (displayEp.precision) {
            SchedulePrecision.EXACT_UTC_INSTANT -> {
                val ts = displayEp.airingAtUtcMillis ?: return CalendarBucket.UNAVAILABLE
                val dateIso = toLocalDateIso(ts, timeZone)
                val deltaDays = calendarDaysFromToday(dateIso, nowUtcMillis, timeZone) ?: return CalendarBucket.UNAVAILABLE
                when {
                    deltaDays == 0 -> CalendarBucket.TODAY
                    deltaDays > 0 -> CalendarBucket.UPCOMING
                    else -> CalendarBucket.UNAVAILABLE
                }
            }
            SchedulePrecision.DATE_ONLY_NO_TIME -> {
                // Date-only entries without exact release time can still be grouped cleanly by known date,
                // OR if no future/today date exists, fall back to Schedule Unavailable.
                // Never generate a countdown for them; keep exact time unavailability explicit.
                val dateIso = displayEp.localDateIso ?: return CalendarBucket.UNAVAILABLE
                val deltaDays = calendarDaysFromToday(dateIso, nowUtcMillis, timeZone) ?: return CalendarBucket.UNAVAILABLE
                when {
                    deltaDays == 0 -> CalendarBucket.TODAY
                    deltaDays > 0 -> CalendarBucket.UPCOMING
                    else -> CalendarBucket.UNAVAILABLE
                }
            }
            SchedulePrecision.UNAVAILABLE -> CalendarBucket.UNAVAILABLE
        }
    }

    fun formatLocalTime(
        utcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.ENGLISH
    ): String {
        val fmt = SimpleDateFormat("HH:mm", locale).apply {
            this.timeZone = timeZone
        }
        return fmt.format(Date(utcMillis))
    }

    fun formatLocalDateAndTime(
        utcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.ENGLISH
    ): String {
        val fmt = SimpleDateFormat("EEE, MMM d • HH:mm", locale).apply {
            this.timeZone = timeZone
        }
        return fmt.format(Date(utcMillis))
    }

    fun formatLocalDateLabel(
        dateIso: String,
        nowUtcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.ENGLISH
    ): String {
        val parts = parseIsoDate(dateIso) ?: return dateIso
        val cal = GregorianCalendar(timeZone, locale).apply {
            clear()
            set(parts.first, parts.second, parts.third, 12, 0, 0)
        }
        val formattedDate = SimpleDateFormat("EEE, MMM d", locale).apply {
            this.timeZone = timeZone
        }.format(cal.time)

        return when (calendarDaysFromToday(dateIso, nowUtcMillis, timeZone)) {
            0 -> "Today • $formattedDate"
            1 -> "Tomorrow • $formattedDate"
            else -> formattedDate
        }
    }

    fun formatTimezoneShortName(
        timeZone: TimeZone = TimeZone.getDefault(),
        nowUtcMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.ENGLISH
    ): String {
        val inDst = timeZone.inDaylightTime(Date(nowUtcMillis))
        val shortName = timeZone.getDisplayName(inDst, TimeZone.SHORT, locale)
        return "$shortName (${timeZone.id})"
    }

    fun formatLastUpdated(
        utcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.ENGLISH
    ): String {
        if (utcMillis <= 0L) return "Never"
        val fmt = SimpleDateFormat("MMM d, HH:mm", locale).apply {
            this.timeZone = timeZone
        }
        return fmt.format(Date(utcMillis))
    }

    /**
     * Builds a 7-day timeline starting from Today in [timeZone], counting how many entries fall on each day.
     */
    fun buildWeeklyTimeline(
        schedules: List<AnimeReleaseSchedule>,
        nowUtcMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.ENGLISH
    ): List<DayTimelineSlot> {
        val countsByDate = mutableMapOf<String, Int>()
        schedules.forEach { schedule ->
            val ep = resolveDisplayEpisode(schedule, nowUtcMillis, timeZone) ?: return@forEach
            val dateIso = when (ep.precision) {
                SchedulePrecision.EXACT_UTC_INSTANT -> ep.airingAtUtcMillis?.let { toLocalDateIso(it, timeZone) }
                SchedulePrecision.DATE_ONLY_NO_TIME -> ep.localDateIso
                SchedulePrecision.UNAVAILABLE -> null
            } ?: return@forEach
            countsByDate[dateIso] = (countsByDate[dateIso] ?: 0) + 1
        }

        val dayNameFmt = SimpleDateFormat("EEE", locale).apply { this.timeZone = timeZone }
        val dayNumFmt = SimpleDateFormat("d", locale).apply { this.timeZone = timeZone }

        val cal = GregorianCalendar(timeZone, locale).apply {
            timeInMillis = nowUtcMillis
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        return (0 until 7).map { offset ->
            val slotMillis = cal.timeInMillis
            val dateIso = toLocalDateIso(slotMillis, timeZone)
            val slot = DayTimelineSlot(
                dateIso = dateIso,
                shortDayName = if (offset == 0) "Today" else dayNameFmt.format(Date(slotMillis)),
                dayOfMonth = dayNumFmt.format(Date(slotMillis)),
                isToday = offset == 0,
                releaseCount = countsByDate[dateIso] ?: 0
            )
            cal.add(Calendar.DAY_OF_MONTH, 1)
            slot
        }
    }

    /**
     * Computes smart ticker interval so the UI updates every second only when an exact countdown
     * is under 1 hour remaining, and aligns to minute boundaries otherwise to avoid battery waste.
     */
    fun computeNextTickerDelayMs(
        schedules: List<AnimeReleaseSchedule>,
        nowUtcMillis: Long
    ): Long {
        val activeCountdowns = schedules.mapNotNull { schedule ->
            if (schedule.precision != SchedulePrecision.EXACT_UTC_INSTANT) return@mapNotNull null
            val target = schedule.nextAiringAtUtcMillis ?: return@mapNotNull null
            val diff = target - nowUtcMillis
            if (diff > 0L) diff else null
        }
        val minRemaining = activeCountdowns.minOrNull()
        return if (minRemaining != null && minRemaining <= ONE_HOUR_MS + 5_000L) {
            ONE_SECOND_MS - (nowUtcMillis % ONE_SECOND_MS)
        } else {
            (ONE_MINUTE_MS - (nowUtcMillis % ONE_MINUTE_MS)).coerceIn(ONE_SECOND_MS, ONE_MINUTE_MS)
        }
    }
}
