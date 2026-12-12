package app.metanotes.editortest

import android.content.Context
import app.metanotes.editor.core.SampleNotes

enum class Approach(val label: String) {
    A("A · Compose BasicTextField"),
    B("B · EditText in AndroidView"),
}

/** A note bundled with the editor test app. */
data class TestNote(val id: String, val title: String, val description: String, private val source: Source) {
    sealed interface Source
    data class Asset(val path: String) : Source
    data class Generated(val make: () -> String) : Source

    fun load(context: Context): String = when (source) {
        is Asset -> context.assets.open(source.path).use { String(it.readBytes(), Charsets.UTF_8) }
        is Generated -> source.make()
    }
}

val testNotes = listOf(
    TestNote("typical", "Typical note", "Headings, emphasis, links, lists, a quote, a code block", TestNote.Asset("notes/typical.md")),
    TestNote("checklist", "Checklist", "Tappable checkboxes, nested and ordered tasks", TestNote.Asset("notes/checklist.md")),
    TestNote("tables", "Tables", "Grids in B (raw text in A)", TestNote.Asset("notes/tables.md")),
    TestNote("unsupported", "Unsupported syntax", "HTML, footnotes, CRLF, tabs, emoji, RTL, no final newline", TestNote.Asset("testdata/unsupported.md")),
    TestNote("large", "5 000 lines", "Generated note for speed", TestNote.Generated { SampleNotes.large(5000) }),
)
