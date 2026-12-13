package app.metanotes.ui.home

import app.metanotes.ui.home.PreviewLine.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class NotePreviewTest {
    @Test
    fun skipsTitleAndShowsKinds() {
        val p = NotePreview.of("# Groceries\n\nFor **Saturday**.\n## Market\n- [ ] Oat milk\n- [x] Rice\n* Bread\n")
        assertEquals(
            listOf(
                PreviewLine(Kind.TEXT, "For Saturday."),
                PreviewLine(Kind.HEADING, "Market"),
                PreviewLine(Kind.TODO, "Oat milk"),
                PreviewLine(Kind.DONE, "Rice"),
                PreviewLine(Kind.BULLET, "Bread"),
            ),
            p.lines,
        )
        assertEquals(1, p.done)
        assertEquals(2, p.total)
    }

    @Test
    fun tablesAndFences() {
        val p = NotePreview.of("T\n| A | B |\n|---|---|\n| 1 | 2 |\n```\ncode line\n```")
        assertEquals(listOf("A · B", "1 · 2", "code line"), p.lines.map { it.text })
    }

    @Test
    fun limitsLinesButCountsAllTasks() {
        val p = NotePreview.of("T\n" + "- [ ] x\n".repeat(12), maxLines = 3)
        assertEquals(3, p.lines.size)
        assertEquals(12, p.total)
    }

    @Test
    fun titleOnly() = assertEquals(emptyList<PreviewLine>(), NotePreview.of("Just a title").lines)
}
