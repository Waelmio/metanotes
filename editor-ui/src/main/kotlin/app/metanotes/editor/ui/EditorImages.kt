package app.metanotes.editor.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Spanned
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan
import android.text.style.UpdateLayout
import android.util.Base64

/**
 * Where the editor gets its pictures. The host app knows where a note's pictures live (on the phone, on a server);
 * the editor only knows the link written in the note (`.attachments.12/IMG_1.jpg`, `data:image/png;base64,…`).
 * Without one ([MarkdownEditor]'s `images` null), pictures stay as their Markdown text.
 */
interface EditorImages {
    /**
     * Starts showing the picture linked as [target] (exactly as written in the note), at most [maxWidthPx] wide.
     * [update] is called on the main thread each time there is something new to show (it may be called at once).
     * The editor closes the returned handle when it no longer shows the picture.
     */
    fun show(target: String, maxWidthPx: Int, update: (EditorImage) -> Unit): AutoCloseable

    /** The user tapped a picture that was already selected (or any picture of a read-only note): show it big. */
    fun open(target: String)

    /** The user tapped a box shown with [EditorImage.loadOnTap]: load that picture now. */
    fun load(target: String) {}

    companion object {
        /** The bytes of a `data:image/…;base64,…` link, or null if [target] is not one (or is broken). */
        fun dataUriBytes(target: String): ByteArray? {
            if (!target.startsWith("data:image/", ignoreCase = true)) return null
            val comma = target.indexOf(',')
            if (comma < 0 || !target.substring(0, comma).endsWith(";base64", ignoreCase = true)) return null
            return try {
                Base64.decode(target.substring(comma + 1), Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * What to draw for a picture. With a [bitmap], the picture (as wide as the text box at most, by its natural
 * [width] and [height] in pixels when given, else the bitmap's). Without one, a grey box with [message]
 * ("Loading…", "Picture not found…"). [badge] is a small label over the picture's lower left corner
 * ("Waiting to upload", "Uploading 60%"), with a bar when [progress] (0 to 1) is set. [loadOnTap]: the picture waits
 * for something (Wi-Fi), and a tap on the box loads it now ([EditorImages.load]) instead of moving the cursor there.
 */
data class EditorImage(
    val bitmap: Bitmap? = null,
    val width: Int = 0,
    val height: Int = 0,
    val message: String? = null,
    val badge: String? = null,
    val progress: Float? = null,
    val loadOnTap: Boolean = false,
)

/** A text box's link to its pictures: their state, the width they may take, redrawing. */
internal interface PictureHost {
    /** The width a picture may take, in pixels. */
    fun pictureWidth(): Int

    /** [holder]'s picture changed; [sizeChanged] if it now needs another height. */
    fun pictureChanged(holder: PictureHolder, sizeChanged: Boolean)
}

/** One picture of a text box: loaded once, drawn by the span on its line (which changes with the cursor). */
internal class PictureHolder(val target: String) {
    var image: EditorImage = EditorImage()
    var handle: AutoCloseable? = null
    /** Spans currently drawing this picture. */
    val spans = ArrayList<PictureSpan>(2)

    fun close() {
        handle?.close()
        handle = null
    }
}

/**
 * Draws a picture under its line: adds the picture's height to the line holding the end of the span, and draws
 * the picture (or a grey box) there, with round corners. [selected] when the cursor is on the picture's line: its
 * Markdown is shown above it, and a tap on the picture opens it.
 */
internal class PictureSpan(
    val holder: PictureHolder,
    val selected: Boolean,
    private val host: PictureHost,
    private val colors: EditorColors,
    private val density: Float,
) : LineHeightSpan, LineBackgroundSpan, UpdateLayout {
    /** Where the picture was last drawn, in the text layout's coordinates (for taps). */
    val drawn = RectF()

    /** The picture's size on screen for the current width, in pixels. */
    fun size(): Pair<Int, Int> {
        val avail = host.pictureWidth().coerceAtLeast(1)
        val img = holder.image
        val bmp = img.bitmap
        val nw = if (img.width > 0) img.width else bmp?.width ?: 0
        val nh = if (img.height > 0) img.height else bmp?.height ?: 0
        if (bmp == null || nw <= 0 || nh <= 0) return avail to (PLACEHOLDER_DP * density).toInt()
        var w = minOf(avail, nw).toFloat()
        var h = w * nh / nw
        val maxH = avail * MAX_HEIGHT_RATIO
        if (h > maxH) {
            h = maxH
            w = h * nw / nh
        }
        return w.toInt().coerceAtLeast(1) to h.toInt().coerceAtLeast(1)
    }

    private fun gap() = (GAP_DP * density).toInt()

    private fun isLastLine(text: CharSequence, start: Int, end: Int): Boolean {
        val sp = text as? Spanned ?: return false
        val spanEnd = sp.getSpanEnd(this)
        return spanEnd >= 0 && start < spanEnd && end >= spanEnd
    }

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        if (!isLastLine(text, start, end)) return
        val extra = size().second + 2 * gap()
        fm.descent += extra
        fm.bottom += extra
    }

    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, lineNumber: Int,
    ) {
        if (!isLastLine(text, start, end)) return
        val (w, h) = size()
        val y = (bottom - gap() - h).toFloat()
        drawn.set(left.toFloat(), y, left.toFloat() + w, y + h)
        val radius = CORNER_DP * density
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val img = holder.image
        val bmp = img.bitmap
        if (bmp != null && !bmp.isRecycled) {
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(drawn, radius, radius, Path.Direction.CW) })
            canvas.drawBitmap(bmp, null, drawn, p)
            canvas.restore()
        } else {
            p.color = colors.codeBackground
            canvas.drawRoundRect(drawn, radius, radius, p)
            img.message?.let { msg ->
                p.color = colors.muted
                p.textSize = paint.textSize * 0.85f
                val shown = ellipsize(msg, p, drawn.width() - 2 * gap())
                canvas.drawText(shown, drawn.centerX() - p.measureText(shown) / 2, drawn.centerY() - (p.ascent() + p.descent()) / 2, p)
            }
        }
        if (selected) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2 * density
            p.color = colors.accent
            canvas.drawRoundRect(drawn, radius, radius, p)
            p.style = Paint.Style.FILL
        }
        img.badge?.let { drawBadge(canvas, it, img.progress, paint.textSize, right.toFloat()) }
    }

    /**
     * The mockup's dark pill in the lower left corner: an optional bar, then the label. On a narrow picture the bar
     * is left out, and if the label still does not fit it runs past the picture (the line is free there, up to
     * [lineRight]): the upload state matters more than neatness.
     */
    private fun drawBadge(canvas: Canvas, label: String, progressIn: Float?, textSize: Float, lineRight: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.textSize = textSize * 0.8f
        p.isFakeBoldText = true
        val pad = 10 * density
        val side = 12 * density
        val textW = p.measureText(label)
        val withBar = 2 * side + 78 * density + textW
        val progress = if (progressIn != null && pad + withBar <= drawn.width() - pad) progressIn else null
        val barW = if (progress != null) 70 * density else 0f
        val gapW = if (progress != null) 8 * density else 0f
        val h = p.textSize * 2.1f
        val left = drawn.left + pad
        val width = 2 * side + barW + gapW + textW
        val r = RectF(left, drawn.bottom - pad - h, minOf(left + width, lineRight), drawn.bottom - pad)
        p.color = 0xB814141C.toInt()
        canvas.drawRoundRect(r, h / 2, h / 2, p)
        var x = r.left + side
        if (progress != null) {
            val bar = RectF(x, r.centerY() - 2 * density, x + barW, r.centerY() + 2 * density)
            p.color = 0x4DFFFFFF
            canvas.drawRoundRect(bar, 2 * density, 2 * density, p)
            p.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(RectF(bar.left, bar.top, bar.left + barW * progress.coerceIn(0f, 1f), bar.bottom), 2 * density, 2 * density, p)
            x += barW + gapW
        }
        p.color = 0xFFFFFFFF.toInt()
        canvas.drawText(label, x, r.centerY() - (p.ascent() + p.descent()) / 2, p)
    }

    private fun ellipsize(s: String, p: Paint, max: Float): String {
        if (p.measureText(s) <= max) return s
        var n = s.length
        while (n > 1 && p.measureText(s, 0, n) + p.measureText("…") > max) n--
        return s.substring(0, n) + "…"
    }

    companion object {
        /** Grey box height while there is no picture, space above and below a picture, its corners (dp). */
        const val PLACEHOLDER_DP = 110f
        const val GAP_DP = 6f
        const val CORNER_DP = 14f

        /** A very tall picture (a long screenshot) is shown at most this many times as high as the box is wide. */
        const val MAX_HEIGHT_RATIO = 1.5f
    }
}
