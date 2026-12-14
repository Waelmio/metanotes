package app.metanotes.backend.ical

/**
 * The three-way merge of a task changed on the phone and on the server (choice 9 in phase3-choices.md).
 *
 * The base is the version both started from (the one last downloaded). Field by field: changed on one side only →
 * that side's value; changed on both sides to the same value → that value; changed on both sides differently →
 * the server's value stays, and the field is reported as a conflict (the caller keeps the phone's whole version).
 * The result is built on the server's text, so everything the app doesn't know comes from the server.
 */
object TaskMerge {
    /** The fields the app shows and changes. Everything else always comes from the server's version. */
    enum class Field(val names: Set<String>) {
        TITLE(setOf("SUMMARY")),
        NOTES(setOf("DESCRIPTION")),
        DONE(setOf("STATUS", "COMPLETED", "PERCENT-COMPLETE")),
        DUE(setOf("DUE")),
        START(setOf("DTSTART")),
        PRIORITY(setOf("PRIORITY")),
        TAGS(setOf("CATEGORIES")),
        PARENT(setOf("RELATED-TO")),
        COLLAPSED(setOf("X-OC-HIDESUBTASKS")),
        ORDER(setOf("X-APPLE-SORT-ORDER")),
        REPEAT(setOf("RRULE")),
        /** The task's alarms, as a whole. */
        REMINDERS(emptySet()),
    }

    data class Result(
        /** The server's text with the phone's one-sided changes carried over. */
        val text: String,
        /** Fields taken from the phone. */
        val fromPhone: List<Field>,
        /** Fields changed on both sides differently: the server's value is in [text]. */
        val conflicts: List<Field>,
    ) {
        /** Nothing of the phone's needs sending: the server's version already says it all. */
        val sameAsServer: Boolean get() = fromPhone.isEmpty()
    }

    fun merge(base: String, phone: String, server: String): Result {
        val b = ICalText(base)
        val p = ICalText(phone)
        val s = ICalText(server)
        var text = server
        val fromPhone = ArrayList<Field>()
        val conflicts = ArrayList<Field>()
        for (f in Field.entries) {
            val bv = value(b, f)
            val pv = value(p, f)
            val sv = value(s, f)
            when {
                pv == bv || pv == sv -> Unit // the phone didn't change it, or both made the same change
                sv == bv -> {
                    text = copy(text, phone, f)
                    fromPhone += f
                }
                else -> conflicts += f
            }
        }
        return Result(text, fromPhone, conflicts)
    }

    /** The fields in which [a] and [b] differ. */
    fun differences(a: String, b: String): List<Field> {
        val x = ICalText(a)
        val y = ICalText(b)
        return Field.entries.filter { value(x, it) != value(y, it) }
    }

    /** [onto] with [fields] taken from [from] ("Use mine" after a conflict). */
    fun take(onto: String, from: String, fields: Collection<Field>): String = fields.fold(onto) { t, f -> copy(t, from, f) }

    private fun copy(onto: String, from: String, f: Field): String =
        if (f == Field.REMINDERS) ICalEdit.copyAlarms(onto, from) else ICalEdit.copyLines(onto, from, f.names)

    /** A field's lines, unfolded, with their parameters in a fixed order, so equal meaning compares equal. */
    private fun value(t: ICalText, f: Field): String {
        val c = t.component("VTODO") ?: return ""
        if (f == Field.DONE) {
            // Done on both sides at different moments is the same change: compare what the status means.
            val own = t.ownLines(c)
            val status = own.firstOrNull { it.name == "STATUS" }?.value?.trim()?.uppercase()
            val completed = own.any { it.name == "COMPLETED" }
            return when {
                status == "COMPLETED" || (status == null && completed) -> "COMPLETED"
                else -> status ?: "NEEDS-ACTION"
            }
        }
        if (f == Field.REMINDERS) {
            return t.children(c).filter { it.name == "VALARM" }.joinToString("|") { a ->
                t.ownLines(a).joinToString(";") { canonical(it) }
            }
        }
        return t.ownLines(c).filter { it.name in f.names }.map { canonical(it) }.sorted().joinToString("|")
    }

    private fun canonical(l: ICalText.Line): String =
        l.name + l.params.entries.sortedBy { it.key }.joinToString("") { ";${it.key}=${it.value}" } + ":" + l.value.trim()
}
