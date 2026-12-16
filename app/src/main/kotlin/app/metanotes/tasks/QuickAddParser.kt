package app.metanotes.tasks

import app.metanotes.backend.ical.Repeats
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * Reads the quick add line, with the words of [QuickAddWords]: a due day and time after an @ ("@sat 6pm"), or a repeat ("@every
 * monday 9:00"), #tags and ! priorities.
 * What is recognised is left out of the title and reported as [Part]s so the sheet can mark it.
 *
 * A date without an @ stays in the title; it is only reported as an [Offer]. Hours are 24-hour: 7 is 07:00, and
 * only "pm" or "tonight" make it 19:00.
 */
object QuickAddParser {
    enum class Kind { DATE, TAG, PRIORITY }

    /** A recognised piece of the typed text: [start] inclusive, [end] exclusive. */
    data class Part(val start: Int, val end: Int, val kind: Kind)

    /** A date typed without an @: what it would set, and the [line] that sets it. */
    data class Offer(val date: LocalDate, val time: LocalTime?, val line: String, val repeat: Repeats.Rule? = null)

    data class Result(
        /** Empty while the line has only dates, tags or a priority. */
        val title: String,
        val date: LocalDate?,
        val time: LocalTime?,
        val tags: List<String>,
        /** 0 none, 1 high, 5 medium, 9 low (what the app writes, choice 13). */
        val priority: Int,
        val parts: List<Part>,
        val offer: Offer? = null,
        /** How the task repeats; [date] is then the first time. */
        val repeat: Repeats.Rule? = null,
        /** The words of [repeat], as typed. */
        val repeatWords: String? = null,
    ) {
        val datePart: Part? get() = parts.firstOrNull { it.kind == Kind.DATE }
    }

    /** An @ that can start a date: not one inside a word or an address. */
    internal val sign = Regex("""(?<![\p{L}\p{N}_.@/-])@""")

    private const val B = """(?<![\p{L}\p{N}#@/:.!])"""
    private const val E = """(?![\p{L}\p{N}]|[:/]\d|[.'’]\p{L})"""

    /** The words it reads, all from this one list. */
    internal val words = QuickAddWords.forLanguage()

    private fun any(list: List<Word>) = list.joinToString("|") { it.pattern }
    private val PRE = """(?:(?:${any(words.beforeDay)})\s+)?"""
    private val COMING = """(?:(?:${any(words.beforeDay + words.next + words.thisOne)})\s+)?"""
    private val MONTHS = any(words.months)
    private val TH = "(?:${any(words.ordinals)})?"
    private val UNITS = any(words.units)

    // "sat" and "sun" are ordinary words too; "satu" isn't.
    private val WEEKDAYS = words.weekdays.joinToString("|") { if (words.ordinary.any(it::counts)) it.longerPattern else it.pattern }
    private val ORDINARY = words.ordinary.joinToString("|") { Regex.escape(it) }
    private val ANY_DAY = "(?:${any(words.weekdays)})"
    private val AND = any(words.and)
    private val AT = words.at.pattern

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    /** One way to write a day or a time: found anywhere on its own ([free]), or read at a place after an @ ([here]). */
    private class Form<T>(body: String, before: String = "", val read: (g: List<String>, today: LocalDate) -> T?) {
        val free = rx(B + before + body + E)
        val here = rx(body + E)
    }

    private val tonight = Form("$PRE(${words.tonight.pattern})") { _, today -> today }

    private val days: List<Form<LocalDate>> = listOf(
        tonight,
        Form("$PRE(${words.today.pattern})") { _, today -> today },
        Form("$PRE(${words.tomorrow.pattern})") { _, today -> today.plusDays(1) },
        Form(PRE + words.nextWeek.replace(" ", "\\s+")) { _, today -> today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)) },
        Form("""${words.inTime.pattern}\s+(\d{1,3}|${any(words.one)})\s+($UNITS)""") { g, today -> later(today, g[1].toIntOrNull() ?: 1, g[2]) },
        Form("""$PRE(\d{1,2})$TH\s+($MONTHS)(?:\s+(\d{4}))?""") { g, today -> dateOf(today, g[1].toInt(), monthOf(g[2]), g[3]) },
        Form("""$PRE($MONTHS)\s+(\d{1,2})$TH(?:,?\s+(\d{4}))?""") { g, today -> dateOf(today, g[2].toInt(), monthOf(g[1]), g[3]) },
        Form("""$PRE(\d{1,2})/(\d{1,2})(?:/(\d{4}|\d{2}))?""") { g, today -> dateOf(today, g[1].toInt(), g[2].toInt(), g[3]) },
        Form("$COMING($WEEKDAYS)") { g, today -> next(today, g[1]) },
        // Ordinary words too: "I sat", "the sun" are not offered as a date.
        Form("$COMING($ORDINARY)", before = """(?<!\b(?:${any(words.notBefore)})\s)""") { g, today -> next(today, g[1]) },
    )

    /** Only after an @: "@3 days". */
    private val shortDays: List<Form<LocalDate>> = listOf(
        Form("""(\d{1,3})\s+($UNITS)""") { g, today -> later(today, g[1].toInt(), g[2]) },
    )

    private val repeats: List<Form<Repeats.Rule>> = listOf(
        Form("""${words.every.pattern}\s+(?:(\d{1,2}|${words.other.pattern})\s+)?($UNITS)""") { g, _ -> every(g[1])?.let { Repeats.Rule(FREQ[unitOf(g[2])], it) } },
        Form("""${words.every.pattern}\s+(?:(${words.weekday.pattern})|${words.weekend.pattern})s?""") { g, _ ->
            val ends = listOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
            Repeats.Rule("WEEKLY", days = if (g[1].isEmpty()) ends else DayOfWeek.entries - ends.toSet())
        },
        Form("""${words.every.pattern}\s+(?:(${words.other.pattern})\s+)?($ANY_DAY(?:(?:\s*,\s*|\s*&\s*|\s+)(?:(?:$AND)\s+)?$ANY_DAY)*)""") { g, _ ->
            val days = Regex("""\p{L}+""").findAll(g[2]).mapNotNull { weekdayOf(it.value) }.distinct().sorted().toList()
            every(g[1])?.let { Repeats.Rule("WEEKLY", it, days = days) }
        },
    )

    /** Only after an @: "Weekly report" is a title. */
    private val shortRepeats: List<Form<Repeats.Rule>> = listOf(
        Form("(${any(words.adverbs)})") { g, _ -> Repeats.Rule(FREQ[words.adverbs.indexOfFirst { it.counts(g[1]) }]) },
    )

    private val FREQ get() = listOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")

    /** 0 day, 1 week, 2 month, 3 year. */
    private fun unitOf(s: String): Int = words.units.indexOfFirst { it.counts(s) }

    private fun every(n: String): Int? = when {
        n.isEmpty() -> 1
        else -> (n.toIntOrNull() ?: 2).takeIf { it > 0 } // "other"
    }

    private val amPm = Form("""(?:$AT\s+)?(\d{1,2})(?::(\d{2}))?\s?(?:(${words.am})|${words.pm})""") { g, _ ->
        g[1].toInt().takeIf { it in 1..12 }?.let { h -> clockTime(h % 12 + if (g[3].isEmpty()) 12 else 0, g[2]) }
    }
    private val clock = Form("""(?:$AT\s+)?(\d{1,2}):(\d{2})""") { g, _ -> clockTime(g[1].toInt(), g[2]) }

    /** Only after an @, where it is certainly a time: "18:3" is on its way to 18:30, and "18:" to 18:00. */
    private val clockTyped = Form("""(?:$AT\s+)?(\d{1,2}):(\d|$)""") { g, _ -> clockTime(g[1].toInt(), g[2]) }
    private val atHour = Form("""$AT\s+(\d{1,2})""") { g, _ -> clockTime(g[1].toInt(), "") }

    /** Only after an @: "7h", "18h3", "18h30"; "Drive 7h" is a duration. */
    private val hours = Form("""(?:$AT\s+)?(\d{1,2})${words.hourSign}(\d{0,2})""") { g, _ -> clockTime(g[1].toInt(), g[2]) }

    // Only after an @, and not a price or a range: "@3€", "@2.50", "@10-12".
    private const val NOT_AMOUNT = """(?![.,-]\d|\s?[%€$£°])"""
    private val hour = Form("""(\d{1,2})$NOT_AMOUNT""") { g, _ -> clockTime(g[1].toInt(), "") }

    /** After a day: "@sat 7", but "@sat 3 friends" is no time. */
    private val hourLast = Form("""(\d{1,2})$NOT_AMOUNT(?!\s+\p{L})""") { g, _ -> clockTime(g[1].toInt(), "") }

    private val gap = Regex("""\s*,?\s+""")
    private val lead = rx("""^(?:${any(words.beforeDay + words.at)})\s+""")
    private val tag = Regex("""(?<!\S)#([\p{L}\p{N}_-]+)""")
    private val tagSign = Regex("""(?<!\S)#""")
    private val bangs = Regex("""(?<!\S)(!{1,3})(?!\S)""")

    /** [knownTags]: the tags already in use. They can have spaces ("#waiting for"), and give the spelling. */
    fun parse(text: String, now: LocalDateTime, knownTags: List<String> = emptyList()): Result {
        val parts = mutableListOf<Part>()
        fun free(r: IntRange) = parts.none { r.first < it.end && it.start <= r.last }

        val due = sign.findAll(text).firstNotNullOfOrNull { readAfterSign(text, it.range.first, now) }
        if (due != null) parts += Part(due.start, due.end, Kind.DATE)

        val tags = mutableListOf<String>()
        for (m in tagSign.findAll(text)) {
            val (name, end) = tagAt(text, m.range.first, knownTags) ?: continue
            if (!free(m.range.first until end)) continue
            if (tags.none { it.equals(name, ignoreCase = true) }) tags += name
            parts += Part(m.range.first, end, Kind.TAG)
        }
        var priority = 0
        bangs.findAll(text).firstOrNull { free(it.range) }?.let {
            priority = when (it.value.length) { 1 -> 9; 2 -> 5; else -> 1 }
            parts += Part(it.range.first, it.range.last + 1, Kind.PRIORITY)
        }
        parts.sortBy { it.start }

        return Result(
            titleOf(text, parts), due?.date, due?.time, tags, priority, parts,
            offer = if (due == null) offer(text, now, knownTags, ::free) else null,
            repeat = due?.repeat, repeatWords = due?.repeatWords,
        )
    }

    /** The text without the [parts]. */
    private fun titleOf(text: String, parts: List<Part>): String {
        val out = StringBuilder()
        var at = 0
        for (p in parts) {
            out.append(text, at, p.start)
            at = p.end
            // "Dinner @sat, then home" → "Dinner, then home"
            if (at < text.length && text[at] in ",.;:?!)") while (out.lastOrNull()?.isWhitespace() == true) out.setLength(out.length - 1)
            else out.append(' ')
        }
        return out.append(text, at, text.length).replace(Regex("""\s+"""), " ").trim()
    }

    private class Due(val date: LocalDate, val time: LocalTime?, val start: Int, val end: Int, val repeat: Repeats.Rule?, val repeatWords: String?)

    /** The repeat, the day and the time (what there is of them, in any order) right after the @ at [at]; null if it isn't a date. */
    private fun readAfterSign(text: String, at: Int, now: LocalDateTime): Due? {
        val today = now.toLocalDate()
        var date: LocalDate? = null
        var time: LocalTime? = null
        var repeat: Repeats.Rule? = null
        var repeatWords: String? = null
        var evening = false
        var plainHour = false
        var end = -1
        while (true) {
            val from = when {
                end >= 0 -> gap.matchAt(text, end)?.let { it.range.last + 1 } ?: break
                text.getOrNull(at + 1) == ' ' -> at + 2
                else -> at + 1
            }
            fun <T> first(forms: List<Form<T>>): Triple<Form<T>, T, Int>? = forms.firstNotNullOfOrNull { f ->
                f.here.matchAt(text, from)?.let { m -> f.read(m.groupValues, today)?.let { Triple(f, it, m.range.last + 1) } }
            }
            val e = if (repeat == null) first(repeats + shortRepeats) else null
            val d = if (date == null && e == null) first(days + shortDays) else null
            val t = if (time == null && e == null && d == null) first(listOf(amPm, clock, clockTyped, hours, atHour, if (date == null && repeat == null) hour else hourLast)) else null
            when {
                e != null -> { repeat = e.second; repeatWords = text.substring(from, e.third); end = e.third }
                d != null -> { date = d.second; evening = d.first === tonight; end = d.third }
                t != null -> { time = t.second; plainHour = t.first !== amPm && t.first !== clock && t.first !== clockTyped; end = t.third }
                else -> break
            }
        }
        if (end < 0) return null
        if (evening) time = evening(time, plainHour)
        val from = date ?: if (time != null && !evening) dayFor(time, now) else today
        // "every monday": the first Monday from then on.
        return Due(repeat?.let { Repeats.firstDay(it, from, today) } ?: from, time, at, end, repeat, repeatWords)
    }

    /** "tonight" is 18:00, and "tonight at 7" 19:00. */
    private fun evening(time: LocalTime?, plainHour: Boolean): LocalTime = when {
        time == null -> LocalTime.of(18, 0)
        plainHour && time.hour in 1..11 -> time.plusHours(12)
        else -> time
    }

    /** A time alone: today, or tomorrow if it has passed. */
    private fun dayFor(time: LocalTime, now: LocalDateTime): LocalDate =
        if (time.isAfter(now.toLocalTime())) now.toLocalDate() else now.toLocalDate().plusDays(1)

    /** What looks like a date without an @. Accepting it writes the @ in front; pieces standing apart are joined. */
    private fun offer(text: String, now: LocalDateTime, knownTags: List<String>, free: (IntRange) -> Boolean): Offer? {
        val today = now.toLocalDate()
        fun <T> find(forms: List<Form<T>>, ok: (IntRange) -> Boolean): Pair<Form<T>, IntRange>? = forms.firstNotNullOfOrNull { f ->
            f.free.findAll(text).firstOrNull { ok(it.range) && f.read(it.groupValues, today) != null }?.let { f to it.range }
        }
        fun apart(a: IntRange, b: IntRange?) = b == null || a.last < b.first || a.first > b.last
        val every = find(repeats, free)?.second
        val day = find(days) { free(it) && apart(it, every) }?.second
        val time = find(listOf(amPm, clock, atHour)) { free(it) && apart(it, every) && apart(it, day) }
        val pieces = listOfNotNull(every, day, time?.second)
        val placed = pieces.sortedBy { it.first }
        val first = placed.firstOrNull() ?: return null
        fun words(r: IntRange) = text.substring(r).replace(lead, "")

        val line = if (placed.zipWithNext().all { (a, b) -> gap.matches(text.substring(a.last + 1, b.first)) }) {
            text.replaceRange(first.first..placed.last().last, "@" + words(first.first..placed.last().last))
        } else {
            // "at 7" keeps its "at" behind a day, so that it stays a time whatever follows.
            val joined = pieces.joinToString(" ") { if (time?.first === atHour && it == time.second) text.substring(it) else words(it) }
            placed.drop(1).reversed().fold(text) { t, r -> cut(t, r.first, r.last + 1) }.replaceRange(first, "@$joined")
        }
        // What the accepted line says is what is offered.
        val r = parse(line, now, knownTags)
        if (r.date == null || r.title.isBlank()) return null
        return Offer(r.date, r.time, line, r.repeat)
    }

    /** The tag behind the # at [at], and where it ends: the longest known one that fits, or one word. */
    private fun tagAt(text: String, at: Int, known: List<String>): Pair<String, Int>? {
        val word = tag.matchAt(text, at)?.groupValues?.get(1)
        val fits = known.filter { t ->
            t.isNotBlank() && text.startsWith(t, at + 1, ignoreCase = true) &&
                text.getOrNull(at + 1 + t.length).let { it == null || !(it.isLetterOrDigit() || it == '_' || it == '-') }
        }.maxByOrNull { it.length }
        return when {
            fits != null && fits.length >= (word?.length ?: 0) -> fits to at + 1 + fits.length
            word != null -> word to at + 1 + word.length
            else -> null
        }
    }

    // Changing the line from the buttons: the line always says what the buttons show.

    /** The line with its date set to [date] and [time]: instead of [part], or at the end. [repeat]: the repeat's words, kept in front. */
    fun withDate(text: String, part: Part?, date: LocalDate, time: LocalTime?, today: LocalDate, use24h: Boolean, repeat: String? = null): String {
        val words = "@" + (if (repeat == null) "" else "$repeat ") + dateWords(date, time, today, use24h)
        if (part != null) return text.replaceRange(part.start, part.end, if (part.end == text.length) "$words " else words)
        return text.trimEnd().let { if (it.isEmpty()) words else "$it $words" } + " "
    }

    /** The line without its date. */
    fun withoutDate(text: String, part: Part?): String = if (part == null) text else cut(text, part.start, part.end)

    /** Without [start] to [end] and one of the spaces around it. */
    private fun cut(text: String, start: Int, end: Int): String = when {
        end < text.length && text[end].isWhitespace() -> text.removeRange(start, end + 1)
        start > 0 && text[start - 1].isWhitespace() -> text.removeRange(start - 1, end)
        else -> text.removeRange(start, end)
    }

    /** "24 December 18h00", with the year only when needed. */
    internal fun dateWords(date: LocalDate, time: LocalTime?, today: LocalDate, use24h: Boolean): String = buildString {
        append(date.dayOfMonth).append(' ').append(words.months[date.monthValue - 1].full)
        if (dateOf(today, date.dayOfMonth, date.monthValue, "") != date) append(' ').append(date.year)
        if (time != null) append(' ').append(timeWords(time, if (use24h) words.hourSign else null))
    }

    /** "08h00" or "08:00" with the [sign] between, "8am" without one. */
    internal fun timeWords(time: LocalTime, sign: String?): String {
        val minutes = "%02d".format(java.util.Locale.ROOT, time.minute)
        if (sign != null) return "%02d".format(java.util.Locale.ROOT, time.hour) + sign + minutes
        return "${(time.hour + 11) % 12 + 1}" + (if (time.minute == 0) "" else ":$minutes") + if (time.hour < 12) words.am else words.pm
    }

    private fun later(today: LocalDate, n: Int, unit: String): LocalDate = when (unitOf(unit)) {
        0 -> today.plusDays(n.toLong())
        1 -> today.plusWeeks(n.toLong())
        2 -> today.plusMonths(n.toLong())
        else -> today.plusYears(n.toLong())
    }

    private fun next(today: LocalDate, weekday: String): LocalDate? =
        weekdayOf(weekday)?.let { today.with(TemporalAdjusters.next(it)) }

    /** Day and month, and a year if typed; without a year, the next time that day comes (today included). */
    private fun dateOf(today: LocalDate, day: Int, month: Int, year: String): LocalDate? {
        val y = when {
            year.isEmpty() -> null
            year.length == 2 -> 2000 + year.toInt()
            else -> year.toInt()
        }
        fun at(yy: Int) = runCatching { LocalDate.of(yy, month, day) }.getOrNull()
        if (y != null) return at(y)
        val d = at(today.year) ?: at(today.year + 1) ?: return null
        return if (d.isBefore(today)) at(today.year + 1) ?: at(today.year + 4) else d
    }

    /** One digit of minutes is their first: "8h4" is 8:40. */
    private fun clockTime(h: Int, minutes: String): LocalTime? {
        val min = minutes.padEnd(2, '0').toInt()
        return if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
    }

    private fun weekdayOf(s: String): DayOfWeek? = words.weekdays.indexOfFirst { it.counts(s) }.takeIf { it >= 0 }?.let { DayOfWeek.of(it + 1) }

    private fun monthOf(s: String): Int = words.months.indexOfFirst { it.counts(s) } + 1
}
