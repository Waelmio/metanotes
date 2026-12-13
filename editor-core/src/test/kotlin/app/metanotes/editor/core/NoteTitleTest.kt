package app.metanotes.editor.core

import kotlin.test.Test
import kotlin.test.assertEquals

class NoteTitleTest {
    @Test
    fun plainFirstLine() = assertEquals("Weekly groceries", NoteTitle.of("Weekly groceries\nFor Saturday."))

    @Test
    fun headingSymbolsRemoved() {
        assertEquals("Weekly groceries", NoteTitle.of("# Weekly groceries\n\nText"))
        assertEquals("Closed heading", NoteTitle.of("## Closed heading ##\n"))
    }

    @Test
    fun blankLinesAndFencesSkipped() {
        assertEquals("Real title", NoteTitle.of("\n\n   \n---\nReal title\n"))
        assertEquals("let x = 1", NoteTitle.of("```kotlin\nlet x = 1\n```"))
    }

    @Test
    fun inlineSymbolsRemoved() {
        assertEquals("Buy bread and milk", NoteTitle.of("Buy **bread** and _milk_"))
        assertEquals("See the docs today", NoteTitle.of("See [the docs](https://x.org) `today`"))
    }

    @Test
    fun listAndTaskPrefixesRemoved() {
        assertEquals("Oat milk", NoteTitle.of("- [ ] Oat milk\n- [x] Rice"))
        assertEquals("Done", NoteTitle.of("1. [x] Done"))
        assertEquals("Quote", NoteTitle.of("> Quote"))
        assertEquals("Item", NoteTitle.of("* Item"))
    }

    @Test
    fun lineEndingsOfEveryKind() {
        assertEquals("Title", NoteTitle.of("Title\r\nBody"))
        assertEquals("Title", NoteTitle.of("\r\rTitle\rBody"))
    }

    @Test
    fun emptyNote() {
        assertEquals("", NoteTitle.of(""))
        assertEquals("", NoteTitle.of("\n \n"))
    }

    @Test
    fun byteOrderMarkIgnored() = assertEquals("Title", NoteTitle.of("\uFEFF# Title\n"))

    @Test
    fun emojiAndAccentsKept() = assertEquals("Café ☕ notes", NoteTitle.of("# Café ☕ notes"))

    @Test
    fun longLineCutAtWord() {
        val long = "word ".repeat(40)
        val t = NoteTitle.of(long)
        assertEquals(true, t.length <= NoteTitle.MAX_LENGTH)
        assertEquals(true, t.endsWith("word"))
    }
}
