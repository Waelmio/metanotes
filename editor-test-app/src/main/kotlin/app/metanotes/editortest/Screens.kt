package app.metanotes.editortest

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.metanotes.editor.core.RoundTrip
import app.metanotes.editor.ui.EditorColors
import app.metanotes.editor.ui.EditorSettings
import app.metanotes.editor.ui.EditorTableBar
import app.metanotes.editor.ui.MarkdownEditor

private val muted = Color(EditorColors.Light.muted)

@Composable
fun HomeScreen(onOpen: (TestNote) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.White)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Editor test app", style = MaterialTheme.typography.headlineSmall)
        Text(
            "The editor from editor-ui (EditText in AndroidView), on editor-core.",
            style = MaterialTheme.typography.bodyMedium,
            color = muted,
        )
        Spacer(Modifier.height(16.dp))
        for (note in testNotes) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(note.title, style = MaterialTheme.typography.titleMedium)
                    Text(note.description, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                OutlinedButton(onClick = { onOpen(note) }) { Text("Open") }
            }
            HorizontalDivider()
        }
    }
}

@Composable
fun EditorScreen(session: TestSession, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val state = session.state
    val settings = remember { EditorSettings() }
    var menuOpen by remember { mutableStateOf(false) }
    var roundTrip by remember { mutableStateOf<RoundTrip.Result?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.White)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text(session.note.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { state.undo() }, enabled = state.canUndo) { Text("Undo") }
            TextButton(onClick = { state.redo() }, enabled = state.canRedo) { Text("Redo") }
            Box {
                TextButton(onClick = { menuOpen = true }) { Text("⋮", fontSize = 20.sp) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (state.fullText) "Leave Full text mode" else "Full text mode") },
                        onClick = {
                            menuOpen = false
                            state.toggleFullText()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Round-trip check") },
                        onClick = {
                            menuOpen = false
                            roundTrip = session.roundTrip()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Insert sample picture") },
                        onClick = {
                            menuOpen = false
                            if (!state.insertImage("pictures/shelf.png")) {
                                Toast.makeText(context, "No picture here (inside a table?)", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Save to file") },
                        onClick = {
                            menuOpen = false
                            val file = session.saveToFile(context)
                            Toast.makeText(context, "Saved: ${file.absolutePath}", Toast.LENGTH_LONG).show()
                        },
                    )
                }
            }
        }
        val text = state.text
        Text(
            "analysis %.1f ms · last edit %.1f ms · %d chars · %d blocks%s".format(
                state.analysisMs,
                state.lastEditMs,
                text.length,
                state.blockCount,
                if (state.fullText) " · FULL TEXT" else "",
            ),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = muted,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFF6F6F8))
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
        ) {
            val images = remember(context) { TestImages(context.applicationContext) }
            MarkdownEditor(state, Modifier.fillMaxWidth(), settings, images = images)
        }
        EditorTableBar(state, settings = settings)
    }

    roundTrip?.let { r ->
        RoundTripDialog(r) { roundTrip = null }
    }
}

@Composable
private fun RoundTripDialog(r: RoundTrip.Result, onDismiss: () -> Unit) {
    run {
        AlertDialog(
            onDismissRequest = onDismiss,
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
            title = { Text(if (r.identical) "Identical" else "Different") },
            text = {
                Text(
                    (if (r.identical) "The text is byte-for-byte identical to the original.\n\n" else "First differing byte: ${r.firstDifference}\n\n") +
                        "Original SHA-256:\n${r.originalSha256}\n\nCurrent SHA-256:\n${r.currentSha256}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            },
        )
    }
}
