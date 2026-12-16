package app.metanotes.tasks

import java.util.Locale

/**
 * One word quick add knows, written "Sat|urday". The whole word is what a suggestion writes into the line. The
 * part before the | is the shortest form that counts as the word when the line is read: "sat", "satu", "satur"…
 * up to "saturday" are all Saturday. Without a | only the whole word counts. It is suggested from its first letter.
 */
class Word(spec: String) {
    val full: String = spec.replace("|", "")
    private val short: String = spec.substringBefore('|')

    /** Every form that counts, as a pattern: "sat(?:u(?:r(?:d(?:a(?:y)?)?)?)?)?". */
    val pattern: String = Regex.escape(short) + spec.substringAfter('|', "").let { rest -> rest.map { "(?:$it" }.joinToString("") + ")?".repeat(rest.length) }

    /** Only the forms longer than the shortest. */
    val longerPattern: String get() = "$pattern(?<!\\b${Regex.escape(short)})"

    fun counts(typed: String) = typed.length >= short.length && starts(typed)

    /** [typed] may become this word. */
    fun starts(typed: String) = full.startsWith(typed, ignoreCase = true)
}

/**
 * The words quick add reads and suggests, for one language. To add a language: write a list like [English], and add
 * it to [forLanguage]. Nothing else holds words; the order in which they can stand is in [QuickAddParser].
 *
 * Within one line of the list, no word's short form may be the start of another word.
 */
class QuickAddWords(
    /** Monday first. */
    weekdays: String,
    /** January first. */
    months: String,
    today: String,
    /** 18:00, or with an hour from 1 to 11 the evening: "tonight at 7". */
    tonight: String,
    tomorrow: String,
    /** The Monday of next week. */
    nextWeek: String,
    /** "next friday", "this friday": the coming one. */
    next: String,
    thisOne: String,
    /** "in 3 days". */
    inTime: String,
    /** "in a week": one. */
    one: String,
    /** Day, week, month, year: the short form is one, the whole word several. */
    units: String,
    every: String,
    /** "every other week". */
    other: String,
    /** "every monday and friday". */
    and: String,
    /** Monday to Friday; Saturday and Sunday. */
    weekday: String,
    weekend: String,
    /** Every day, week, month, year. */
    adverbs: String,
    /** May stand before a day, and mean nothing more: "by friday". */
    beforeDay: String,
    /** May stand before a time; makes a lone number a time: "at 7". */
    at: String,
    /** Between hours and minutes: "18h30". */
    val hourSign: String,
    val am: String,
    val pm: String,
    /** May stand behind the number of a day: "1st". */
    ordinals: String,
    /** Short forms that are ordinary words too ("I sat", "the sun"): not offered as a date after one of [notBefore]. */
    ordinary: String,
    notBefore: String,
) {
    val weekdays = list(weekdays)
    val months = list(months)
    val today = Word(today)
    val tonight = Word(tonight)
    val tomorrow = Word(tomorrow)
    val nextWeek = nextWeek
    val next = Word(next)
    val thisOne = Word(thisOne)
    val inTime = Word(inTime)
    val one = list(one)
    val units = list(units)
    val every = Word(every)
    val other = Word(other)
    val and = list(and)
    val weekday = Word(weekday)
    val weekend = Word(weekend)
    val adverbs = list(adverbs)
    val beforeDay = list(beforeDay)
    val at = Word(at)
    val ordinals = list(ordinals)
    val ordinary = ordinary.split(' ')
    val notBefore = list(notBefore)

    init {
        require(this.weekdays.size == 7 && this.months.size == 12 && this.units.size == 4 && this.adverbs.size == 4)
    }

    /** One of several: "day" for 1, "days" for more. */
    fun unit(i: Int, n: Int): String = if (n == 1) unitOne[i] else units[i].full

    private val unitOne = units.split(' ').map { it.substringBefore('|') }

    private fun list(words: String) = words.split(' ').map(::Word)

    companion object {
        val English = QuickAddWords(
            weekdays = "Mon|day Tue|sday Wed|nesday Thu|rsday Fri|day Sat|urday Sun|day",
            months = "Jan|uary Feb|ruary Mar|ch Apr|il May Jun|e Jul|y Aug|ust Sep|tember Oct|ober Nov|ember Dec|ember",
            today = "tod|ay",
            tonight = "tonig|ht", // not "toni", a name
            tomorrow = "tomo|rrow", // not "tom", a name
            nextWeek = "next week",
            next = "next",
            thisOne = "this",
            inTime = "in",
            one = "a an",
            units = "day|s week|s month|s year|s",
            every = "every",
            other = "other",
            and = "and &",
            weekday = "weekday",
            weekend = "weekend",
            adverbs = "daily weekly monthly yearly",
            beforeDay = "on by due",
            at = "at",
            hourSign = "h",
            am = "am",
            pm = "pm",
            ordinals = "st nd rd th",
            ordinary = "sat sun",
            notBefore = "i he she we they you it the in",
        )

        /** The list for the phone's language; English for every language without one. */
        fun forLanguage(locale: Locale = Locale.getDefault()): QuickAddWords = when (locale.language) {
            else -> English
        }
    }
}
