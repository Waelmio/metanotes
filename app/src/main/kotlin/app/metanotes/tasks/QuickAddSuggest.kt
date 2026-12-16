package app.metanotes.tasks

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * What quick add can finish for you, after @ (dates), # (tags) and ! (priority) only: ordinary words suggest
 * nothing. How it is drawn is the sheet's business.
 */
object QuickAddSuggest {
    enum class Kind { PICK_DATE, DATE, TAG, PRIORITY }

    /** Choosing it replaces the text from [start] to [end] by [insert]. */
    data class Suggestion(
        val kind: Kind,
        val insert: String,
        val start: Int,
        val end: Int,
        /** For [Kind.DATE]: the day it means (a repeat: the first one); null when more has to follow ("@every"). */
        val date: LocalDate? = null,
        val time: LocalTime? = null,
        /** The words don't say which day [date] is: "Saturday", but not "Today" or "24 December". */
        val dateHelps: Boolean = false,
        /** For [Kind.PRIORITY]: 1, 5 or 9. */
        val priority: Int = 0,
        /** What is missing behind the cursor to finish the word; empty if it isn't simply finished. */
        val rest: String = "",
    )

    /** The line after choosing a suggestion, and where the cursor goes. */
    data class Line(val text: String, val cursor: Int)

    private const val MOST = 8

    /** For "1": 1, 10 to 19, and the 1st of the month. */
    private const val MOST_TIMES = 12
    private val priorityWord = Regex("""(?<!\S)!{1,3}$""")
    private val tagWord = Regex("""(?<!\S)#([^#@!]*)$""")

    /**
     * The suggestions for the word the [cursor] is in. [parsed]: what the reader found in [text]; [tags]: the tags
     * in use, most used first.
     */
    fun suggest(text: String, cursor: Int, parsed: QuickAddParser.Result, tags: List<String>, now: LocalDateTime): List<Suggestion> {
        if (cursor !in 1..text.length) return emptyList()
        val before = text.substring(0, cursor)
        // The rest of the word the cursor is in is replaced too.
        var end = cursor
        while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_' || text[end] == '-')) end++

        priorityWord.find(before)?.let { m ->
            while (end < text.length && text[end] == '!') end++
            return listOf(9 to "!", 5 to "!!", 1 to "!!!").map { (p, s) -> Suggestion(Kind.PRIORITY, s, m.range.first, end, priority = p) }
        }
        tagWord.find(before)?.let { m -> return tagsFor(m.groupValues[1], m.range.first, end, parsed, tags) }
        val at = QuickAddParser.sign.findAll(before).lastOrNull()?.range?.first ?: return emptyList()
        // The first date counts: a second @ gets no suggestions.
        if (parsed.datePart.let { it != null && it.start != at }) return emptyList()
        return datesFor(before.substring(at + 1), at, end, now)
    }

    private fun tagsFor(typed: String, start: Int, end: Int, parsed: QuickAddParser.Result, tags: List<String>): List<Suggestion> {
        if (typed.startsWith(' ')) return emptyList()
        // The tags on the line already, except the one being typed.
        val here = parsed.parts.firstOrNull { it.kind == QuickAddParser.Kind.TAG && it.start == start }
        val used = parsed.tags.filterNot { here != null && it.equals(typed, ignoreCase = true) }
        val left = tags.filter { t -> used.none { it.equals(t, true) } && !t.equals(typed, true) }
        val first = left.filter { it.startsWith(typed, ignoreCase = true) }
        // "#off" also finds "home office".
        val inside = if (typed.isEmpty() || ' ' in typed) emptyList() else left.filter { it !in first && it.contains(" $typed", ignoreCase = true) }
        return (first + inside).take(MOST).map { t ->
            Suggestion(Kind.TAG, "#$t", start, end, rest = if (typed.isNotEmpty() && t in first) t.drop(typed.length) else "")
        }
    }

    // ---- Dates ----

    /** A day or a repeat in full words, and how many of the typed words it stands for. [open]: more has to follow. */
    private class Head(val words: String, val used: Int, val open: Boolean = false, val dateHelps: Boolean = false, val evening: Boolean = false)

    private val words = QuickAddParser.words
    private val space = Regex("""\s+""")

    /**
     * What "@[typed]" can become, in full: "sat" → Saturday, "sat 08" → Saturday 08h00, "24 d" → 24 December. The
     * reader is asked what each one means, so a suggestion never promises something else than it sets.
     */
    private fun datesFor(typed: String, start: Int, end: Int, now: LocalDateTime): List<Suggestion> {
        if (typed.isBlank() && typed.isNotEmpty()) return emptyList()
        fun read(line: String) = QuickAddParser.parse("@$line", now).takeIf { it.date != null && it.title.isEmpty() }
        // A date and a space: the title goes on.
        if (typed.endsWith(' ') && read(typed.trim()) != null) return emptyList()

        val tokens = typed.trimStart().split(space).let { t -> if (t.size > 1 && words.beforeDay.any { it.counts(t[0]) }) t.drop(1) else t }
        val found = LinkedHashMap<String, Suggestion>()
        fun add(h: Head, time: String?) {
            val full = if (time == null) h.words else if (h.words.isEmpty()) time else "${h.words} $time"
            if (full.equals(typed, ignoreCase = true) || full in found) return
            val r = if (h.open) null else read(full) ?: return
            found[full] = Suggestion(Kind.DATE, "@$full", start, end, r?.date, r?.time, h.dateHelps && r != null, rest = restOf(tokens, full))
        }

        // A time alone: today, or tomorrow when it has passed.
        for (t in times(tokens, false)) add(Head("", 0, dateHelps = true), t)
        for (h in heads(tokens, now)) {
            if (h.used == tokens.size) add(h, null)
            else if (!h.open) for (t in times(tokens.drop(h.used), h.evening)) add(h, t)
        }
        // A time first, with the day behind it: "8h sat" → Saturday 08h00.
        for (n in 1 until tokens.size) {
            val time = times(tokens.take(n), false).firstOrNull() ?: continue
            for (h in heads(tokens.drop(n), now)) if (!h.open && h.used == tokens.size - n) add(h, time)
        }
        val all = found.values.toList()
        if (typed.isEmpty()) return listOf(Suggestion(Kind.PICK_DATE, "", start, end)) + all
        return all.take(if (all.any { it.time != null }) MOST_TIMES else MOST)
    }

    /** What is missing behind the last typed word, when the words before it are in full already. */
    private fun restOf(tokens: List<String>, full: String): String {
        val typed = tokens.joinToString(" ")
        return if (typed.isNotEmpty() && full.startsWith(typed, ignoreCase = true)) full.substring(typed.length) else ""
    }

    /** The days and repeats the [tokens] can stand for, each word started at least; likely ones first. */
    private fun heads(tokens: List<String>, now: LocalDateTime): List<Head> = buildList {
        val first = tokens[0]
        val today = now.toLocalDate()

        /** [phrase] if each of the typed words starts its word (numbers: are the same). */
        fun phrase(phrase: String, open: Boolean = false, dateHelps: Boolean = true, evening: Boolean = false, writes: String = phrase) {
            val p = phrase.split(' ')
            val fits = p.zip(tokens).withIndex().all { (i, x) ->
                val (word, typed) = x
                if (word[0].isDigit()) word == typed else word.startsWith(typed, ignoreCase = true) && (typed.isNotEmpty() || i > 0 || tokens.size == 1)
            }
            // An unfinished phrase has to be the last thing typed.
            if (fits && (!open || tokens.size <= p.size)) add(Head(writes, minOf(p.size, tokens.size), open, dateHelps, evening))
        }

        phrase(words.today.full, dateHelps = false)
        if (first.isNotEmpty() || now.hour < 18) phrase(words.tonight.full, dateHelps = false, evening = true)
        phrase(words.tomorrow.full)
        val coming = (1L..7L).map { words.weekdays[today.plusDays(it).dayOfWeek.value - 1].full }
        for (d in coming.drop(1)) phrase(d)
        // Tomorrow's weekday by name too, for who types it.
        if (first.isNotEmpty()) phrase(coming[0])
        phrase(words.nextWeek)
        if (tokens.size > 1) for (d in coming) {
            phrase("${words.next.full} $d")
            phrase("${words.thisOne.full} $d")
        }
        numbers(tokens, today, ::phrase)
        if (first.isEmpty()) phrase(words.every.full, open = true) // it goes on with its own suggestions
        else {
            repeats(tokens, coming, ::phrase)
            addAll(severalDays(tokens))
            for (a in words.adverbs) phrase(a.full)
        }
    }

    private fun interface Phrase {
        fun add(phrase: String, open: Boolean, dateHelps: Boolean, evening: Boolean, writes: String)
    }

    /** "24 December", "24/12", "December 24", "3 days", "in 3 days". */
    private fun numbers(tokens: List<String>, today: LocalDate, phrase: Phrase) {
        fun one(p: String, writes: String = p, open: Boolean = false, dateHelps: Boolean = false) = phrase.add(p, open, dateHelps, false, writes)
        val first = tokens[0]
        val ordinal = words.ordinals.firstOrNull { o -> first.length > o.full.length && first.endsWith(o.full, ignoreCase = true) }?.full.orEmpty()
        val number = first.dropLast(ordinal.length).toIntOrNull()
        // The months in the order the day comes round.
        fun months(day: Int) = (0L..11L).map { today.withDayOfMonth(1).plusMonths(it + if (day < today.dayOfMonth) 1 else 0) }
            .filter { day in 1..it.lengthOfMonth() || (day == 29 && it.monthValue == 2) }.map { it.monthValue }
        if (number != null) {
            if (tokens.size == 1) months(number).take(1).forEach { one(first, "$number ${words.months[it - 1].full}") }
            else {
                for (u in 0..3) words.unit(u, number).let { one("$first $it", "${words.inTime.full} $number $it", dateHelps = true) }
                for (m in months(number)) words.months[m - 1].full.let { one("$first $it", "$number $it") }
            }
        }
        Regex("""(\d{1,2})/(\d{0,2})""").matchEntire(first)?.let { m ->
            val day = m.groupValues[1].toInt()
            val typed = m.groupValues[2].removePrefix("0")
            // "1" is January before October.
            for (i in months(day).sortedBy { it.toString() != typed }) if (i.toString().startsWith(typed)) one(first, "$day ${words.months[i - 1].full}")
        }
        if (number == null && first.isNotEmpty()) {
            for (i in 0L..11L) words.months[today.plusMonths(i).monthValue - 1].full.let { month ->
                val day = tokens.getOrNull(1)?.takeIf { it.toIntOrNull() in 1..31 }
                if (day == null) one(month, open = true) else one("$month $day")
            }
            val n = tokens.getOrNull(1)?.toIntOrNull()
            if (n != null) for (u in 0..3) one("${words.inTime.full} $n ${words.unit(u, n)}", dateHelps = true)
            else {
                for ((k, u) in listOf(2 to 0, 3 to 0)) one("${words.inTime.full} $k ${words.unit(u, k)}", dateHelps = true)
                for (u in 1..2) one("${words.inTime.full} ${words.one[0].full} ${words.unit(u, 1)}", dateHelps = true)
            }
        }
    }

    private fun repeats(tokens: List<String>, coming: List<String>, phrase: Phrase) {
        fun one(p: String, open: Boolean = false) = phrase.add(p, open, false, false, p)
        val every = words.every.full
        val n = tokens.getOrNull(1)?.toIntOrNull()
        if (n != null) {
            for (u in 0..3) one("$every $n ${words.unit(u, n)}")
            return
        }
        val units = (0..3).map { words.unit(it, 1) }
        for (w in listOf(units[0], units[1], words.weekday.full, units[2]) + coming.drop(6) + coming.dropLast(1) + words.weekend.full + units[3]) one("$every $w")
        if (tokens.size == 2) one("$every ${words.other.full}", open = true)
        if (tokens.size > 2) for (w in units + coming) one("$every ${words.other.full} $w")
    }

    /** "every mon and t" → every Monday and Tuesday, every Monday and Thursday; "every mon, fri 8" with its time. */
    private fun severalDays(tokens: List<String>): List<Head> {
        if (tokens.size < 3 || !words.every.counts(tokens[0])) return emptyList()
        fun day(t: String) = words.weekdays.indexOfFirst { it.counts(t) }
        fun isAnd(t: String) = words.and.any { it.counts(t) }
        fun line(days: List<Int>): String {
            val names = days.map { words.weekdays[it].full }
            return "${words.every.full} " + names.dropLast(1).joinToString(", ") + " ${words.and[0].full} " + names.last()
        }
        val days = mutableListOf<Int>()
        var at = 1
        var joined = false // an "and" or a comma is waiting for its day
        while (at < tokens.size) {
            val t = tokens[at].removeSuffix(",")
            val d = day(t)
            if (isAnd(t) && days.isNotEmpty()) joined = true
            else if (d >= 0) { days += d; joined = tokens[at].endsWith(',') }
            else break
            at++
        }
        val last = tokens.size - 1
        return when {
            at == tokens.size && days.size > 1 && !joined -> listOf(Head(line(days), at))
            at == last && days.isNotEmpty() && joined ->
                words.weekdays.indices.filter { it !in days && words.weekdays[it].starts(tokens[last]) }.map { Head(line(days + it), tokens.size) }
            days.size > 1 && !joined -> listOf(Head(line(days), at))
            else -> emptyList()
        }
    }

    private val timeTyped = Regex("""(\d{1,2})(?:(:|${Regex.escape(words.hourSign)})(\d{0,2}))?\s?(\p{L}*)""", RegexOption.IGNORE_CASE)

    /**
     * The times the [tokens] can stand for, written out the way they were begun: "8" and "08h" → 08h00, 08h15…,
     * "08:4" → 08:40, 08:45, "7p" → 7pm, "1" → 01h00, 10h00, 11h00… [evening]: 7 is 19h00.
     */
    private fun times(tokens: List<String>, evening: Boolean): List<String> {
        val behind = tokens.size > 1 && words.at.counts(tokens[0])
        val m = timeTyped.matchEntire(tokens.drop(if (behind) 1 else 0).joinToString(" ")) ?: return emptyList()
        val (h, sign, typedMinutes, half) = m.destructured
        val hour = h.toInt()
        if (half.isNotEmpty()) {
            if (hour !in 1..12 || (sign.isNotEmpty() && (sign != ":" || typedMinutes.length != 2 || typedMinutes.toInt() > 59))) return emptyList()
            val minute = if (sign.isEmpty()) 0 else typedMinutes.toInt()
            return listOf(words.am to 0, words.pm to 12).filter { it.first.startsWith(half, ignoreCase = true) }
                .map { (_, plus) -> QuickAddParser.timeWords(LocalTime.of(hour % 12 + plus, minute), null) }
        }
        fun late(x: Int) = if (evening && x in 1..11) x + 12 else x
        val minutes = when (typedMinutes.length) {
            0 -> listOf(0, 15, 30, 45)
            1 -> listOf(typedMinutes.toInt() * 10, typedMinutes.toInt() * 10 + 5)
            else -> listOf(typedMinutes.toInt())
        }.filter { it < 60 }
        // One digit alone may be the first of two; then whole hours only. "0": the morning first.
        val hours = when {
            sign.isNotEmpty() || h.length == 2 || hour > 2 -> listOf(late(hour))
            hour == 0 -> listOf(6, 7, 8, 9, 0, 1, 2, 3, 4, 5)
            else -> listOf(late(hour)) + (hour * 10..hour * 10 + 9)
        }.filter { it < 24 }.distinct()
        val between = sign.ifEmpty { words.hourSign }
        return hours.flatMap { x -> (if (hours.size > 1) listOf(0) else minutes).map { QuickAddParser.timeWords(LocalTime.of(x, it), between.lowercase()) } }
    }

    /** [s] put into the line, with a space behind it. */
    fun accept(text: String, s: Suggestion): Line {
        val after = text.substring(s.end)
        val line = text.substring(0, s.start) + s.insert + (if (after.startsWith(' ')) "" else " ") + after
        return Line(line, s.start + s.insert.length + 1)
    }
}
