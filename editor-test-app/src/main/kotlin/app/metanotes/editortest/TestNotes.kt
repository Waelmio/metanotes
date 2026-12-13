package app.metanotes.editortest

import android.content.Context
import app.metanotes.editor.core.SampleNotes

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
    TestNote("pictures", "Pictures", "Pictures alone on a line, small, tall, missing, inline, inside the note", TestNote.Asset("notes/pictures.md")),
    TestNote("tables", "Tables", "Grids, cell styling, Row / Column bar", TestNote.Asset("notes/tables.md")),
    TestNote("unsupported", "Unsupported syntax", "HTML, footnotes, CRLF, tabs, emoji, RTL, no final newline", TestNote.Asset("testdata/unsupported.md")),
    TestNote("large", "5 000 lines", "Generated note for speed", TestNote.Generated { SampleNotes.large(5000) }),
)
