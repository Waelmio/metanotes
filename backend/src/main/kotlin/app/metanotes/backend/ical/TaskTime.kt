package app.metanotes.backend.ical

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * A task's due or start: a whole day (`VALUE=DATE`), or a date and time in UTC, in a named zone (`TZID=`), or
 * "floating" (no zone: the same clock time wherever you are).
 */
sealed interface TaskTime {
    /** The day, in the zone the task gives (for a whole day: the day itself). */
    val date: LocalDate

    data class Day(override val date: LocalDate) : TaskTime

    data class At(val local: LocalDateTime, val zone: Zone) : TaskTime {
        override val date: LocalDate get() = local.toLocalDate()
    }

    sealed interface Zone {
        data object Utc : Zone
        data object Floating : Zone
        /** [tzid] as written in the text; [zone] what it was read as. */
        data class Named(val tzid: String, val zone: ZoneId) : Zone
    }

    val allDay: Boolean get() = this is Day

    /**
     * The moment this is, for alarms and sorting. A whole day starts at [dayTime] in [phoneZone]; floating
     * times are taken in [phoneZone].
     */
    fun instant(phoneZone: ZoneId, dayTime: LocalTime = LocalTime.MIDNIGHT): Instant = when (this) {
        is Day -> date.atTime(dayTime).atZone(phoneZone).toInstant()
        is At -> when (val z = zone) {
            Zone.Utc -> local.toInstant(ZoneOffset.UTC)
            Zone.Floating -> local.atZone(phoneZone).toInstant()
            is Zone.Named -> local.atZone(z.zone).toInstant()
        }
    }

    /** The day as seen on this phone (a time in another zone may fall on another day here). */
    fun dayHere(phoneZone: ZoneId): LocalDate = when (this) {
        is Day -> date
        is At -> instant(phoneZone).atZone(phoneZone).toLocalDate()
    }

    /** The clock time on this phone; null for a whole day. */
    fun timeHere(phoneZone: ZoneId): LocalTime? = when (this) {
        is Day -> null
        is At -> instant(phoneZone).atZone(phoneZone).toLocalTime()
    }

    /** Value and parameters for writing, for example (`;VALUE=DATE`, `20261214`) or (`;TZID=Europe/Paris`, `20261214T180000`). */
    fun written(): Pair<String, String> = when (this) {
        is Day -> ";VALUE=DATE" to date.format(DATE)
        is At -> when (val z = zone) {
            Zone.Utc -> "" to local.format(DATE_TIME) + "Z"
            Zone.Floating -> "" to local.format(DATE_TIME)
            is Zone.Named -> ";TZID=${ICalText.paramValue(z.tzid)}" to local.format(DATE_TIME)
        }
    }

    /**
     * Moved by [days] whole days (repeats), keeping the clock time and the zone. A time in UTC (how this app writes
     * them) keeps its clock time in [phoneZone]: 18:00 stays 18:00 when the summer time begins or ends between.
     */
    fun plusDays(days: Long, phoneZone: ZoneId): TaskTime = when (this) {
        is Day -> Day(date.plusDays(days))
        is At -> when (zone) {
            Zone.Utc -> At(
                instant(phoneZone).atZone(phoneZone).toLocalDateTime().plusDays(days).atZone(phoneZone).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime(),
                zone,
            )
            else -> At(local.plusDays(days), zone)
        }
    }

    companion object {
        val DATE: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE
        val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

        /** Reads DUE / DTSTART: [value] and its parameters. Null if it can't be read. */
        fun parse(value: String, params: Map<String, String>, phoneZone: ZoneId): TaskTime? = runCatching {
            val v = value.trim()
            if (params["VALUE"].equals("DATE", ignoreCase = true) || v.length == 8) return Day(LocalDate.parse(v.take(8), DATE))
            val utc = v.endsWith("Z") || v.endsWith("z")
            val local = LocalDateTime.parse(v.trimEnd('Z', 'z').take(15), DATE_TIME)
            val tzid = params["TZID"]
            when {
                utc -> At(local, Zone.Utc)
                tzid != null -> At(local, Zone.Named(tzid, zoneOf(tzid) ?: phoneZone))
                else -> At(local, Zone.Floating)
            }
        }.getOrNull()

        /** A UTC date-time value (`20261214T170000Z`), as for COMPLETED, LAST-MODIFIED, DTSTAMP. */
        fun utc(i: Instant): String = LocalDateTime.ofInstant(i, ZoneOffset.UTC).withNano(0).format(DATE_TIME) + "Z"

        fun parseUtc(v: String): Instant? = runCatching { LocalDateTime.parse(v.trim().trimEnd('Z', 'z').take(15), DATE_TIME).toInstant(ZoneOffset.UTC) }.getOrNull()

        /**
         * A zone name as other apps write it: an IANA name (`Europe/Paris`), with a prefix some apps add
         * (`/mozilla.org/20050126_1/Europe/Paris`, `/freeassociation.sourceforge.net/Tzfile/Europe/Paris`), or a
         * common Windows name (`W. Europe Standard Time`). Null when unknown (the caller then uses the phone's zone).
         */
        fun zoneOf(tzid: String): ZoneId? {
            val t = tzid.trim().trim('"')
            runCatching { return ZoneId.of(t) }
            WINDOWS[t]?.let { return ZoneId.of(it) }
            // Prefixed names: try the last two, then three, parts.
            val parts = t.split('/').filter { it.isNotEmpty() }
            for (k in 2..3) if (parts.size >= k) runCatching { return ZoneId.of(parts.takeLast(k).joinToString("/")) }
            return null
        }

        /** Windows zone names Outlook and Exchange write, for the most used zones. */
        private val WINDOWS = mapOf(
            "W. Europe Standard Time" to "Europe/Berlin",
            "Romance Standard Time" to "Europe/Paris",
            "Central Europe Standard Time" to "Europe/Budapest",
            "Central European Standard Time" to "Europe/Warsaw",
            "GMT Standard Time" to "Europe/London",
            "GTB Standard Time" to "Europe/Bucharest",
            "FLE Standard Time" to "Europe/Kiev",
            "E. Europe Standard Time" to "Europe/Chisinau",
            "Russian Standard Time" to "Europe/Moscow",
            "Eastern Standard Time" to "America/New_York",
            "Central Standard Time" to "America/Chicago",
            "Mountain Standard Time" to "America/Denver",
            "Pacific Standard Time" to "America/Los_Angeles",
            "AUS Eastern Standard Time" to "Australia/Sydney",
            "Tokyo Standard Time" to "Asia/Tokyo",
            "China Standard Time" to "Asia/Shanghai",
            "India Standard Time" to "Asia/Kolkata",
            "UTC" to "UTC",
        )

        /** RFC 5545 duration (`-PT15M`, `P1D`, `-P1DT2H`, `PT0S`, `P2W`); null if not one. */
        fun parseDuration(v: String): Duration? {
            val m = DURATION.matchEntire(v.trim()) ?: return null
            val (sign, weeks, days, hours, minutes, seconds) = m.destructured
            var d = Duration.ofDays((weeks.toLongOrNull() ?: 0) * 7 + (days.toLongOrNull() ?: 0))
                .plusHours(hours.toLongOrNull() ?: 0).plusMinutes(minutes.toLongOrNull() ?: 0).plusSeconds(seconds.toLongOrNull() ?: 0)
            if (sign == "-") d = d.negated()
            return d
        }

        private val DURATION = Regex("([+-]?)P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?", RegexOption.IGNORE_CASE)

        /** Writes a duration the RFC 5545 way: `-PT15M`, `-P1D`, `-P1DT9H`, `PT0S`. */
        fun writeDuration(d: Duration): String {
            if (d.isZero) return "PT0S"
            val neg = d.isNegative
            var s = d.abs().seconds
            val days = s / 86_400; s %= 86_400
            val h = s / 3600; s %= 3600
            val m = s / 60; s %= 60
            return buildString {
                if (neg) append('-')
                append('P')
                if (days > 0) append(days).append('D')
                if (h > 0 || m > 0 || s > 0) {
                    append('T')
                    if (h > 0) append(h).append('H')
                    if (m > 0) append(m).append('M')
                    if (s > 0) append(s).append('S')
                }
            }
        }
    }
}
