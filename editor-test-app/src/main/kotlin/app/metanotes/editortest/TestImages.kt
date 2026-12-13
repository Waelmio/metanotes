package app.metanotes.editortest

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.metanotes.editor.ui.EditorImage
import app.metanotes.editor.ui.EditorImages
import java.util.concurrent.Executors

/**
 * Pictures for the test notes: links are read as files under the app's `notes/` assets (`pictures/shelf.png`),
 * or as `data:` pictures. Loading waits a little on purpose, so the grey "Loading…" box can be seen.
 */
class TestImages(private val context: Context) : EditorImages {
    private val main = Handler(Looper.getMainLooper())

    override fun show(target: String, maxWidthPx: Int, update: (EditorImage) -> Unit): AutoCloseable {
        var open = true
        update(EditorImage(message = "Loading…"))
        worker.execute {
            Thread.sleep(400)
            val bytes = EditorImages.dataUriBytes(target)
                ?: runCatching { context.assets.open("notes/" + target).use { it.readBytes() } }.getOrNull()
            val image = if (bytes == null) {
                EditorImage(message = "Picture not found: $target")
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxWidthPx) sample *= 2
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                if (bmp == null) EditorImage(message = "Not a picture: $target")
                // The small sample picture shows how an upload looks (the badge is drawn by the editor).
                else EditorImage(bmp, bounds.outWidth, bounds.outHeight, badge = if (target.endsWith("small.png")) "Uploading 60%" else null, progress = if (target.endsWith("small.png")) 0.6f else null)
            }
            main.post { if (open) update(image) }
        }
        return AutoCloseable { open = false }
    }

    override fun open(target: String) {
        Toast.makeText(context, "Open picture: ${target.take(60)}", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private val worker = Executors.newFixedThreadPool(2)
    }
}
