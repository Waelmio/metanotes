package app.metanotes.editortest

import android.content.Context
import app.metanotes.editor.core.RoundTrip
import app.metanotes.editor.ui.EditorState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One test note open in the editor, with what the test app adds: round-trip check and Save to file. */
class TestSession(val note: TestNote, val original: String) {
    val state = EditorState(original)

    fun roundTrip(): RoundTrip.Result = RoundTrip.compare(original, state.text)

    fun saveToFile(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        val file = File(dir, "${note.id}-$stamp.md")
        file.writeBytes(state.text.toByteArray(Charsets.UTF_8))
        return file
    }
}
