package app.metanotes.editortest

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) { EditorTestApp() }
        }
    }
}

@Composable
private fun EditorTestApp() {
    val context = LocalContext.current
    var open by remember { mutableStateOf<EditorController?>(null) }
    val controller = open
    if (controller == null) {
        HomeScreen(onOpen = { note, approach -> open = EditorController(note, approach, note.load(context)) })
    } else {
        EditorScreen(controller, onBack = { open = null })
    }
}
