package app.metanotes.editor.core

import kotlin.test.assertTrue
import kotlin.test.fail

internal fun corpusBytes(): ByteArray =
    object {}.javaClass.getResourceAsStream("/testdata/unsupported.md")?.readBytes() ?: fail("corpus missing")

internal fun corpusText(): String = String(corpusBytes(), Charsets.UTF_8)

internal fun Analysis.markerTexts(): List<String> = markers.map { text.substring(it.start, it.end) }

internal fun Analysis.styleTexts(kind: StyleKind): List<String> =
    styles.filter { it.kind == kind }.map { text.substring(it.start, it.end) }

/** Ranges must be inside the text, never split a surrogate pair, and markers never contain a line break. */
internal fun assertWellFormed(a: Analysis) {
    val t = a.text
    fun boundaryOk(i: Int) = i <= 0 || i >= t.length || !(t[i - 1].isHighSurrogate() && t[i].isLowSurrogate())
    fun check(start: Int, end: Int, what: String) {
        assertTrue(start in 0..end && end <= t.length, "$what out of bounds: $start..$end")
        assertTrue(boundaryOk(start) && boundaryOk(end), "$what splits a surrogate pair: $start..$end")
    }
    a.styles.forEach { check(it.start, it.end, "style ${it.kind}") }
    a.markers.forEach {
        check(it.start, it.end, "marker")
        val s = t.substring(it.start, it.end)
        assertTrue('\n' !in s && '\r' !in s, "marker contains a line break: '$s'")
        assertTrue(a.lineIndex.lineOf(it.start) == it.line, "marker line wrong")
    }
    a.fences.forEach {
        check(it.start, it.end, "fence")
        assertTrue(it.start == a.lineIndex.lineStart(it.line) && it.end == a.lineIndex.lineEndWithBreak(it.line), "fence not a whole line: $it")
    }
    a.indents.forEach {
        check(it.start, it.end, "indent")
        assertTrue(it.end > it.start && t.substring(it.start, it.end).all { c -> c == ' ' || c == '\t' }, "indent not only blanks: $it")
        assertTrue(a.lineIndex.lineOf(it.start) == it.line && it.depth >= 1, "indent line or depth wrong: $it")
    }
    a.breaks.forEach {
        check(it.start, it.end, "divider")
        val s = t.substring(it.start, it.end)
        assertTrue(s.isNotBlank() && '\n' !in s && '\r' !in s, "divider wrong: '$s'")
        assertTrue(a.lineIndex.lineOf(it.start) == it.line && it.end == a.lineIndex.lineEnd(it.line), "divider line wrong: $it")
    }
    a.images.forEach {
        check(it.start, it.end, "picture")
        val s = t.substring(it.start, it.end)
        assertTrue(s.startsWith("![") && s.endsWith(")") && '\n' !in s && '\r' !in s, "picture wrong: '$s'")
        assertTrue(a.lineIndex.lineOf(it.start) == it.line, "picture line wrong: $it")
        assertTrue(t.substring(a.lineIndex.lineStart(it.line), a.lineIndex.lineEnd(it.line)).trim() == s, "picture not alone: $it")
    }
    a.checkboxes.forEach {
        check(it.start, it.end, "checkbox")
        assertTrue(it.toggleOffset in it.start until it.end)
    }
}
