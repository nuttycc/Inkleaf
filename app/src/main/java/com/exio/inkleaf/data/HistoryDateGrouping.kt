package com.exio.inkleaf.data

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Date grouping for the history timeline.
 *
 * Each session belongs to the local calendar day of its start time in the zone captured at session
 * start. Crossing midnight does not split a session. Relative labels ("今天" / "昨天") use the device's
 * current date and refresh without rewriting stored rows.
 *
 * Spec: #13 timeline IA, #18 stable date keys.
 */
object HistoryDateGrouping {
    /** A restored zone can be newer than this device's time zone database. */
    internal fun sessionZone(id: String): ZoneId =
        try {
            ZoneId.of(id)
        } catch (_: DateTimeException) {
            ZoneId.systemDefault()
        }

    /**
     * Local calendar date for a session start, using the session's own zone. Device travel later
     * must not move the grouping day.
     */
    fun sessionLocalDate(startedAtMillis: Long, sessionZoneId: String): LocalDate {
        val zone = sessionZone(sessionZoneId)
        return Instant.ofEpochMilli(startedAtMillis).atZone(zone).toLocalDate()
    }

    /** ISO-8601 calendar date used as the stable separator key (`date:<value>`). */
    fun dateKey(localDate: LocalDate): String = localDate.toString()

    /**
     * Human label for a date header. "今天"/"昨天" relative to [today]; older dates use a localized
     * medium date.
     */
    fun labelFor(
        sessionDate: LocalDate,
        today: LocalDate,
        locale: Locale = Locale.getDefault(),
    ): String {
        return when (sessionDate) {
            today -> "今天"
            today.minusDays(1) -> "昨天"
            else ->
                DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                    .withLocale(locale)
                    .format(sessionDate)
        }
    }
}
