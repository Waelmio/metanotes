package app.metanotes.ui.editor

import android.content.Context
import android.graphics.BitmapFactory
import app.metanotes.R
import app.metanotes.editor.ui.EditorImage
import app.metanotes.editor.ui.EditorImages
import app.metanotes.pictures.MissingReason
import app.metanotes.pictures.PictureResult
import app.metanotes.pictures.PictureStore
import app.metanotes.pictures.UploadProgress
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.toBitmap
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/**
 * The editor's pictures for one note: the phone's copy (downloaded from the server the first time, through
 * [PictureStore]), read at the size the editor needs by Coil, with "Waiting to upload" / "Uploading 60%" over
 * pictures this phone has not sent yet ([uploads]: only for server accounts that take pictures).
 */
class NotePictures(
    private val noteId: Long,
    private val store: PictureStore,
    private val progress: UploadProgress,
    private val loader: ImageLoader,
    private val context: Context,
    private val scope: CoroutineScope,
    private val uploads: StateFlow<Boolean>,
    private val onOpen: (String) -> Unit,
) : EditorImages {
    private val waiting = store.waiting(noteId).stateIn(scope, SharingStarted.Eagerly, emptyMap())

    override fun show(target: String, maxWidthPx: Int, update: (EditorImage) -> Unit): AutoCloseable {
        val job = scope.launch(Dispatchers.Main.immediate) {
            update(EditorImage(message = context.getString(R.string.picture_loading)))
            var found = if (target.startsWith("data:")) null else store.get(noteId, target, asked = target in asked.value)
            while (found is PictureResult.Missing && found.reason == MissingReason.WAITS_FOR_WIFI) {
                update(EditorImage(message = context.getString(R.string.picture_waits_for_wifi), loadOnTap = true))
                // Until it is tapped, or the phone is on Wi-Fi again.
                coroutineScope {
                    val wifi = launch { store.awaitNetwork() }
                    val tap = launch { asked.first { target in it } }
                    select { wifi.onJoin {}; tap.onJoin {} }
                    wifi.cancel()
                    tap.cancel()
                }
                update(EditorImage(message = context.getString(R.string.picture_loading)))
                found = store.get(noteId, target, asked = target in asked.value)
            }
            val data: Any = EditorImages.dataUriBytes(target) ?: when (val r = found ?: PictureResult.Missing(MissingReason.FAILED)) {
                is PictureResult.Ready -> r.file
                is PictureResult.Missing -> {
                    update(EditorImage(message = context.getString(messageFor(r.reason))))
                    return@launch
                }
            }
            val request = ImageRequest.Builder(context)
                .data(data)
                .size(maxWidthPx, maxWidthPx * 3)
                .precision(Precision.INEXACT)
                .allowHardware(false) // drawn by the text box on its own canvas
                .build()
            val result = loader.execute(request) as? SuccessResult
            val bitmap = result?.image?.toBitmap()
            if (bitmap == null) {
                update(EditorImage(message = context.getString(R.string.picture_failed)))
                return@launch
            }
            val (w, h) = withContext(Dispatchers.IO) { naturalSize(data, bitmap.width, bitmap.height) }
            combine(waiting, progress.now, uploads) { rows, now, on ->
                val id = rows[target]
                if (!on || id == null) null else (now[id] ?: -1f)
            }.distinctUntilChanged().collect { fraction ->
                update(
                    EditorImage(
                        bitmap, w, h,
                        badge = when {
                            fraction == null -> null
                            fraction < 0f -> context.getString(R.string.picture_waiting)
                            else -> context.getString(R.string.picture_uploading, (fraction * 100).toInt())
                        },
                        progress = fraction?.takeIf { it >= 0f },
                    ),
                )
            }
        }
        return AutoCloseable { job.cancel() }
    }

    override fun open(target: String) = onOpen(target)

    /** Pictures tapped for while there is no Wi-Fi ("Only on Wi-Fi"). */
    private val asked = MutableStateFlow(emptySet<String>())

    override fun load(target: String) = asked.update { it + target }

    /**
     * The picture's own size in pixels (Coil read it smaller): a small picture is shown at its size, not
     * stretched. Turned the way the bitmap is (a photo's orientation mark may have turned it).
     */
    private fun naturalSize(data: Any, bw: Int, bh: Int): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        when (data) {
            is File -> BitmapFactory.decodeFile(data.path, o)
            is ByteArray -> BitmapFactory.decodeByteArray(data, 0, data.size, o)
        }
        if (o.outWidth <= 0 || o.outHeight <= 0 || bw <= 0) return bw to bh
        val turned = (o.outWidth >= o.outHeight) != (bw >= bh)
        val w = if (turned) o.outHeight else o.outWidth
        return w to (w.toLong() * bh / bw).toInt()
    }

    companion object {
        fun messageFor(reason: MissingReason): Int = when (reason) {
            MissingReason.NOT_ON_SERVER -> R.string.picture_not_on_server
            MissingReason.OFFLINE -> R.string.picture_offline
            MissingReason.WAITS_FOR_WIFI -> R.string.picture_waits_for_wifi
            MissingReason.NO_SERVER -> R.string.picture_no_server
            MissingReason.NOT_SUPPORTED -> R.string.picture_too_old
            MissingReason.NOT_A_FILE -> R.string.picture_from_web
            MissingReason.FAILED -> R.string.picture_failed
        }
    }
}
