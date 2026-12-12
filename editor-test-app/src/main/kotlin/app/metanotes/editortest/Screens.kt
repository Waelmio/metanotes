package app.metanotes.editortest

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import app.metanotes.editor.core.TableBlock

@Composable
fun HomeScreen(onOpen: (TestNote, Approach) -> Unit) {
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
            "A: Compose BasicTextField · B: EditText in AndroidView. Both share editor-core.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(EditorColors.MUTED),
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
                    Text(note.description, style = MaterialTheme.typography.bodySmall, color = Color(EditorColors.MUTED))
                }
                Button(onClick = { onOpen(note, Approach.A) }) { Text("A") }
                Spacer(Modifier.padding(4.dp))
                OutlinedButton(onClick = { onOpen(note, Approach.B) }) { Text("B") }
            }
            HorizontalDivider()
        }
    }
}

@Composable
fun EditorScreen(c: EditorController, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val rev = c.revision
    @Suppress("UNUSED_VARIABLE") val bump = c.revisionBump
    val blocks = c.blocks()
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
            Text(c.approach.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { c.undo() }, enabled = c.doc.canUndo) { Text("Undo") }
            TextButton(onClick = { c.redo() }, enabled = c.doc.canRedo) { Text("Redo") }
            Box {
                TextButton(onClick = { menuOpen = true }) { Text("⋮", fontSize = 20.sp) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (c.fullText) "Leave Full text mode" else "Full text mode") },
                        onClick = {
                            menuOpen = false
                            c.toggleFullText()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Round-trip check") },
                        onClick = {
                            menuOpen = false
                            roundTrip = c.roundTrip()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Save to file") },
                        onClick = {
                            menuOpen = false
                            val file = c.saveToFile(context)
                            Toast.makeText(context, "Saved: ${file.absolutePath}", Toast.LENGTH_LONG).show()
                        },
                    )
                }
            }
        }
        Text(
            "${c.approach.label} · ${c.note.title}\n" +
                "analysis %.1f ms · last edit %.1f ms · %d chars · %d blocks%s".format(
                    c.doc.analysis.durationNanos / 1e6,
                    c.lastEditMs,
                    c.doc.text.length,
                    blocks.size,
                    if (c.fullText) " · FULL TEXT" else "",
                ),
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = Color(EditorColors.MUTED),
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
            verticalArrangement = Arrangement.Top,
        ) {
            blocks.forEachIndexed { i, block ->
                val isTable = block is TableBlock
                key(i, isTable, c.fullText) {
                    if (isTable && c.approach == Approach.B && !c.fullText) {
                        // Step 6: a real grid (B only; A keeps showing the raw table text).
                        val t = c.tableAt(i)
                        val tableText = t?.let { c.doc.text.substring(it.start, it.end) }
                        TableGridB(c, i, tableText, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp))
                    } else {
                        RawBlock(c, i, isTable)
                    }
                }
            }
            // Tapping below the note puts the cursor at its end.
            Spacer(
                Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .clickable(interactionSource = null, indication = null) { c.requestFocusAt(c.doc.text.length) },
            )
        }
        val tf = c.tableFocus
        if (c.approach == Approach.B && !c.fullText && tf != null && c.tableAt(tf.block) != null) TableBar(c)
    }

    roundTrip?.let { r ->
        RoundTripDialog(r) { roundTrip = null }
    }
}

/** A text block (A or B), or a table shown as raw text (A). */
@Composable
private fun RawBlock(c: EditorController, i: Int, isTable: Boolean) {
    // Text blocks carry the side margin inside themselves (see BlockEditorA/B); a table sits inside it.
    val edge = if (isTable) 0.dp else 16.dp
    val blockModifier = if (isTable) {
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .background(Color(0xFFF3F0FA), RoundedCornerShape(6.dp))
            .padding(6.dp)
    } else {
        Modifier.fillMaxWidth()
    }
    Column(blockModifier) {
        if (isTable) {
            Text("Table · raw text (tables are grids in B only)", fontSize = 10.sp, color = Color(EditorColors.ACCENT))
        }
        when (c.approach) {
            Approach.A -> BlockEditorA(c, i, Modifier.fillMaxWidth(), edge)
            Approach.B -> BlockEditorB(c, i, Modifier.fillMaxWidth(), edge)
        }
    }
}

/** The Row / Column bar, shown while the cursor is in a table cell (B). It sits just above the keyboard. */
@Composable
private fun TableBar(c: EditorController) {
    val context = LocalContext.current
    val actions = listOf(
        "Row +" to TableAction.ADD_ROW,
        "Row −" to TableAction.DELETE_ROW,
        "Column +" to TableAction.ADD_COLUMN,
        "Column −" to TableAction.DELETE_COLUMN,
        "Copy" to TableAction.COPY,
        "Delete table" to TableAction.DELETE_TABLE,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFF3F0FA))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((label, action) in actions) {
            TextButton(onClick = { c.tableAction(action, context) }, enabled = c.canTableAction(action)) { Text(label) }
        }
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
