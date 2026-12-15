package app.metanotes.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import app.metanotes.R
import app.metanotes.editor.ui.EditorImages
import app.metanotes.pictures.PictureLinks
import app.metanotes.pictures.PictureResult
import app.metanotes.pictures.PictureStore
import coil3.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class PictureViewerViewModel @Inject constructor(private val store: PictureStore) : ViewModel() {
    /** The user opened this picture, so it loads on any network. */
    suspend fun load(noteId: Long, link: String): PictureResult = store.get(noteId, link, asked = true)
}

/** What the viewer shows: the picture (a file or a `data:` picture's bytes), or a message. */
private sealed interface Shown {
    data object Loading : Shown
    data class Picture(val data: Any) : Shown
    data class Message(val text: Int) : Shown
}

/**
 * A picture full screen, on black: pinch to zoom, drag to move, double tap to zoom in or back. The file name
 * (or "Picture") at the top, Back to the note.
 */
@Composable
fun PictureViewerScreen(noteId: Long, link: String, onBack: () -> Unit, vm: PictureViewerViewModel = hiltViewModel()) {
    BackHandler(onBack = onBack)
    val shown by produceState<Shown>(Shown.Loading, noteId, link) {
        value = EditorImages.dataUriBytes(link)?.let { Shown.Picture(it) } ?: when (val r = vm.load(noteId, link)) {
            is PictureResult.Ready -> Shown.Picture(r.file)
            is PictureResult.Missing -> Shown.Message(NotePictures.messageFor(r.reason))
        }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val s = shown) {
            Shown.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            is Shown.Message -> Text(stringResource(s.text), color = Color.White, modifier = Modifier.align(Alignment.Center).padding(32.dp))
            is Shown.Picture -> AsyncImage(
                model = s.data,
                contentDescription = stringResource(R.string.picture),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { at ->
                            if (scale > 1.01f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                // Zoom in around the tapped point.
                                val centre = Offset(size.width / 2f, size.height / 2f)
                                scale = 2.5f
                                offset = (centre - at) * 1.5f
                            }
                        })
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 8f)
                            val centre = Offset(size.width / 2f, size.height / 2f)
                            // Keep the point under the fingers where it is while zooming, then follow the drag.
                            offset = if (newScale <= 1f) Offset.Zero
                            else (offset + (centroid - centre - offset) * (1 - newScale / scale)) + pan
                            scale = newScale
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }
        Row(
            Modifier.fillMaxWidth().background(Color(0x66000000)).statusBarsPadding().padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), tint = Color.White) }
            Text(
                if (link.startsWith("data:")) stringResource(R.string.picture) else PictureLinks.fileName(link),
                color = Color.White,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Box(Modifier.navigationBarsPadding())
    }
}
