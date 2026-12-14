package app.metanotes.backend.ical

/**
 * iCalendar text (RFC 5545) as content lines, with where each one is in the text, so a change can replace exactly
 * the lines it touches and leave every other byte alone. Reading only: [ICalEdit] makes changes.
 *
 * A content line is `NAME;PARAM=value;PARAM="quoted":value`, possibly folded over several physical lines (a
 * line break followed by a space or tab). Line ends may be CRLF or plain LF (XML answers turn CRLF into LF).
 */
class ICalText(val text: String) {
    /** One logical line. [start] .. [end] covers its physical lines and its final line break. */
    data class Line(
        val start: Int,
        val end: Int,
        /** Upper case. */
        val name: String,
        /** Parameter names upper case; values without quotes. A parameter given twice keeps the first. */
        val params: Map<String, String>,
        /** The value as written (unfolded, not unescaped). */
        val value: String,
        /** The components this line is inside, outermost first, for example [VCALENDAR, VTODO, VALARM]. */
        val path: List<String>,
    ) {
        val depth: Int get() = path.size
    }

    /** A component (`BEGIN:X` … `END:X`): the index of its BEGIN and END lines in [lines]. */
    data class Component(val name: String, val begin: Int, val end: Int, val path: List<String>)

    val lines: List<Line>
    val components: List<Component>

    /** "\r\n" if the text uses CRLF, else "\n". New lines are written with the same ending. */
    val lineEnd: String = if (text.contains("\r\n") || !text.contains('\n')) "\r\n" else "\n"

    init {
        val out = ArrayList<Line>()
        val comps = ArrayList<Component>()
        val stack = ArrayList<Pair<String, Int>>()
        var i = 0
        val n = text.length
        while (i < n) {
            val start = i
            val sb = StringBuilder()
            // One logical line: physical lines joined while the next one starts with a space or tab.
            while (true) {
                var e = i
                while (e < n && text[e] != '\n' && text[e] != '\r') e++
                sb.append(text, i, e)
                var next = e
                if (next < n && text[next] == '\r') next++
                if (next < n && text[next] == '\n') next++
                i = next
                if (i < n && (text[i] == ' ' || text[i] == '\t') && next > e) {
                    i++ // the folding space is not part of the value
                    continue
                }
                break
            }
            val logical = sb.toString()
            if (logical.isBlank()) continue
            val parsed = parse(logical) ?: continue
            val (name, params, value) = parsed
            val path = stack.map { it.first }
            when (name) {
                "BEGIN" -> {
                    out += Line(start, i, name, params, value, path)
                    stack += value.uppercase() to out.lastIndex
                }
                "END" -> {
                    val endIndex = out.size
                    val open = stack.indexOfLast { it.first == value.uppercase() }
                    val p = if (open >= 0) stack.subList(0, open).map { it.first } else path
                    out += Line(start, i, name, params, value, p)
                    if (open >= 0) {
                        comps += Component(stack[open].first, stack[open].second, endIndex, stack.subList(0, open).map { it.first })
                        while (stack.size > open) stack.removeAt(stack.lastIndex)
                    }
                }
                else -> out += Line(start, i, name, params, value, path)
            }
        }
        lines = out
        components = comps.sortedBy { it.begin }
    }

    /** The first component named [name] (for example the task's VTODO); for VTODO, the one without RECURRENCE-ID. */
    fun component(name: String): Component? {
        val all = components.filter { it.name == name }
        if (name != "VTODO" || all.size <= 1) return all.firstOrNull()
        return all.firstOrNull { c -> ownLines(c).none { it.name == "RECURRENCE-ID" } } ?: all.first()
    }

    /** The lines that belong to [c] itself (not to components inside it), BEGIN and END left out. */
    fun ownLines(c: Component): List<Line> {
        val depth = c.path.size + 1
        return (c.begin + 1 until c.end).map { lines[it] }.filter { it.depth == depth && it.name != "BEGIN" && it.name != "END" }
    }

    /** Components directly inside [c]. */
    fun children(c: Component): List<Component> = components.filter { it.begin > c.begin && it.end < c.end && it.path.size == c.path.size + 1 }

    /** The text of [c], BEGIN to END. */
    fun textOf(c: Component): String = text.substring(lines[c.begin].start, lines[c.end].end)

    /** The text of one line, as written (folded, with its line break). */
    fun textOf(line: Line): String = text.substring(line.start, line.end)

    companion object {
        /** Splits a logical line into name, parameters and value; null if it has no `:`. */
        fun parse(line: String): Triple<String, Map<String, String>, String>? {
            var i = 0
            while (i < line.length && line[i] != ';' && line[i] != ':') i++
            if (i >= line.length) return null
            val name = line.substring(0, i).trim().uppercase()
            val params = LinkedHashMap<String, String>()
            while (i < line.length && line[i] == ';') {
                i++
                val eq = line.indexOf('=', i)
                if (eq < 0) return null
                val pName = line.substring(i, eq).trim().uppercase()
                i = eq + 1
                val v = StringBuilder()
                // A value may be a list (a,b) with quoted parts; ; and : inside quotes don't end it.
                var quoted = false
                while (i < line.length) {
                    val c = line[i]
                    if (c == '"') quoted = !quoted
                    else if (!quoted && (c == ';' || c == ':')) break
                    else v.append(c)
                    i++
                }
                params.putIfAbsent(pName, v.toString())
            }
            if (i >= line.length || line[i] != ':') return null
            return Triple(name, params, line.substring(i + 1))
        }

        /** Undoes TEXT escapes: `\n` `\N` → line break, `\,` `\;` `\\` → the character. */
        fun unescape(v: String): String {
            if (!v.contains('\\')) return v
            val sb = StringBuilder(v.length)
            var i = 0
            while (i < v.length) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length) {
                    when (val d = v[i + 1]) {
                        'n', 'N' -> sb.append('\n')
                        else -> sb.append(d)
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        /** TEXT escapes for writing. */
        fun escape(v: String): String = buildString(v.length + 8) {
            for (c in v.replace("\r\n", "\n").replace('\r', '\n')) when (c) {
                '\\' -> append("\\\\")
                ';' -> append("\\;")
                ',' -> append("\\,")
                '\n' -> append("\\n")
                else -> append(c)
            }
        }

        /** Splits a list value (CATEGORIES) at commas that are not escaped, and unescapes each part. */
        fun splitList(v: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var i = 0
            while (i < v.length) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length) {
                    sb.append(c).append(v[i + 1])
                    i += 2
                    continue
                }
                if (c == ',') {
                    out += unescape(sb.toString())
                    sb.clear()
                } else sb.append(c)
                i++
            }
            out += unescape(sb.toString())
            return out.map { it.trim() }.filter { it.isNotEmpty() }
        }

        /** A parameter value, quoted when it holds `;`, `:` or `,`. */
        fun paramValue(v: String): String = if (v.any { it == ';' || it == ':' || it == ',' }) "\"${v.replace("\"", "")}\"" else v

        /**
         * One content line, folded at 75 octets (RFC 5545 3.1), never inside a UTF-16 pair, with [lineEnd] after
         * each physical line.
         */
        fun fold(line: String, lineEnd: String = "\r\n"): String {
            if (line.toByteArray(Charsets.UTF_8).size <= 75) return line + lineEnd
            val out = StringBuilder()
            var count = 0
            var i = 0
            while (i < line.length) {
                val cp = line.codePointAt(i)
                val chars = Character.charCount(cp)
                val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if (count + bytes > 75) {
                    out.append(lineEnd).append(' ')
                    count = 1
                }
                out.append(line, i, i + chars)
                count += bytes
                i += chars
            }
            return out.append(lineEnd).toString()
        }

        /** The text with every line end as CRLF, for sending (RFC 5545). Nothing else changes. */
        fun forSending(text: String): String = text.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\r\n")
    }
}
