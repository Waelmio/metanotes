package app.metanotes.editor.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.SpanWatcher
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import java.util.Collections
import java.util.IdentityHashMap
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.metanotes.editor.core.Analysis
import app.metanotes.editor.core.CheckboxRange
import app.metanotes.editor.core.StyleKind
import app.metanotes.editor.core.TextEdit

/** One text block: an Android EditText inside AndroidView, styled with spans. */
@Composable
internal fun BlockEditor(c: EditorState, index: Int, settings: EditorSettings, modifier: Modifier = Modifier, edge: Dp = 0.dp) {
    val holder = remember { arrayOfNulls<MarkdownEditText>(1) }
    val edgePx = with(LocalDensity.current) { edge.roundToPx() }
    AndroidView(
        // The side margin is the EditText's own padding, so a tap in it next to a checkbox still reaches it.
        factory = { ctx -> MarkdownEditText(ctx, c, index, settings).also { it.setPadding(edgePx, 0, edgePx, 0); holder[0] = it; c.register(it) } },
        modifier = modifier.fillMaxWidth(),
        onRelease = {
            it.releasePictures()
            c.unregister(it)
        },
    )
    val request = c.focusRequest
    LaunchedEffect(request) {
        val v = holder[0] ?: return@LaunchedEffect
        if (request != null && request.block == index) {
            v.focusAt(request.start, request.end, request.showKeyboard)
            c.consumeFocusRequest(request)
        }
    }
}

// ---- span kinds, so spans can be compared with what the analysis wants ----

private const val KIND_HIDDEN = 100
private const val KIND_REVEALED = 101
private const val KIND_CHECKBOX_OFF = 102
private const val KIND_CHECKBOX_ON = 103
private const val KIND_DONE = 104
private const val KIND_FENCE = 105
private const val KIND_FENCE_LABEL = 106
private const val KIND_TITLE = 107
private const val KIND_BREAK = 108

/** A picture's line away from the cursor (shrunk, the picture drawn under it), and on the cursor line. */
private const val KIND_PICTURE = 140
private const val KIND_PICTURE_SELECTED = 141

private fun isPicture(kind: Int) = kind == KIND_PICTURE || kind == KIND_PICTURE_SELECTED

/** An appearance-only span set and removed at once to make a stretch of text draw again (see redrawFrom). */
private class RedrawMarker : android.text.style.CharacterStyle(), android.text.style.UpdateAppearance {
    override fun updateDrawState(tp: android.text.TextPaint) = Unit
}

/** Title line: text size compared with the body, and the gap below it in multiples of its own line height. */
private const val TITLE_SCALE = 1.75f
private const val TITLE_GAP = 0.45f

/** A sub-item's indentation: KIND_INDENT + its depth (1 to MAX_INDENT_DEPTH). */
private const val KIND_INDENT = 110
private const val MAX_INDENT_DEPTH = 20

/** Drawn checkbox size and the width it takes (box plus gap), in multiples of the text size. */
private const val CHECKBOX_BOX_EM = 1.05f
private const val CHECKBOX_WIDTH_EM = 1.75f

/** [extra]: the picture's link, for picture kinds. */
private data class SpanKey(val kind: Int, val start: Int, val end: Int, val extra: String? = null)

private class Applied(val kind: Int, val spans: Array<Any>, val extra: String? = null)

/** Hides a marker: takes no width and draws nothing, but keeps the line height. */
/** A sub-item's leading spaces, drawn as one checkbox width per level so a sub-task's box sits under its parent's text. */
private class IndentSpan(val depth: Int) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return (paint.textSize * CHECKBOX_WIDTH_EM * depth).toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) = Unit
}

private class HiddenSpan : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return 0
    }

    override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) = Unit
}

/**
 * Draws the code block's language ("kotlin") in small grey letters at the right edge, just below the opening
 * fence line, which is shrunk to almost nothing. The language is read from the fence line itself.
 */
private class FenceLabelSpan(private val colors: EditorColors) : LineBackgroundSpan {
    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, lineNumber: Int,
    ) {
        val language = text.subSequence(start, end).toString().trim().trimStart('`', '~').trim().substringBefore(' ')
        if (language.isEmpty()) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.textSize = paint.textSize * 0.7f
        p.color = colors.muted
        val width = p.measureText(language)
        canvas.drawText(language, right - width - p.textSize * 0.4f, bottom - p.ascent() + p.textSize * 0.15f, p)
    }
}

/**
 * A divider (`---` away from the cursor): its characters take no width, and a thin line is drawn across the whole
 * text box, halfway down the line.
 */
private class DividerSpan(private val colors: EditorColors) : LineBackgroundSpan {
    override fun drawBackground(
        canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, lineNumber: Int,
    ) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = colors.tableLines
        p.strokeWidth = maxOf(1f, paint.textSize * 0.06f)
        val y = (top + bottom) / 2f
        canvas.drawLine(left.toFloat(), y, right.toFloat(), y, p)
    }
}

/** Adds a gap below the last line of the range it covers (the title line, however many lines it wraps to). */
private class TitleGapSpan : LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        val spanEnd = (text as? Spanned)?.getSpanEnd(this) ?: return
        if (spanEnd < 0 || end < spanEnd) return
        val extra = ((fm.descent - fm.ascent) * TITLE_GAP).toInt()
        fm.descent += extra
        fm.bottom += extra
    }
}

/** Draws a checkbox in place of "- [ ] ", with the same width as that text. */
private class CheckboxSpan(val checked: Boolean, private val colors: EditorColors) : ReplacementSpan() {
    // The box is 1.05 times the text size, followed by a gap: wide enough to read and to hit with a finger.
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return (paint.textSize * CHECKBOX_WIDTH_EM).toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val lineHeight = (bottom - top).toFloat()
        val side = minOf(paint.textSize * CHECKBOX_BOX_EM, lineHeight * 0.95f)
        val left = x + paint.textSize * 0.05f
        val boxTop = y - paint.textSize * 0.36f - side / 2f
        val rect = RectF(left, boxTop, left + side, boxTop + side)
        val radius = side * 0.18f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (checked) {
            p.color = colors.checkFill
            canvas.drawRoundRect(rect, radius, radius, p)
            p.color = colors.checkMark
            p.style = Paint.Style.STROKE
            p.strokeWidth = side * 0.13f
            val path = Path().apply {
                moveTo(left + side * 0.22f, boxTop + side * 0.52f)
                lineTo(left + side * 0.42f, boxTop + side * 0.72f)
                lineTo(left + side * 0.78f, boxTop + side * 0.30f)
            }
            canvas.drawPath(path, p)
        } else {
            p.color = colors.muted
            p.style = Paint.Style.STROKE
            p.strokeWidth = side * 0.1f
            canvas.drawRoundRect(rect, radius, radius, p)
        }
    }
}

/** The spans for one style kind (a StyleKind ordinal or one of the KIND_ constants). Also used by table cells. */
internal fun spansFor(kind: Int, colors: EditorColors): Array<Any> {
    if (kind < StyleKind.entries.size) {
        val k = StyleKind.entries[kind]
        return when {
            k.isHeading() -> arrayOf(RelativeSizeSpan(headingScale(k)), StyleSpan(Typeface.BOLD))
            k == StyleKind.BOLD -> arrayOf(StyleSpan(Typeface.BOLD))
            k == StyleKind.ITALIC -> arrayOf(StyleSpan(Typeface.ITALIC))
            k == StyleKind.STRIKETHROUGH -> arrayOf(StrikethroughSpan())
            k == StyleKind.INLINE_CODE || k == StyleKind.CODE_BLOCK ->
                arrayOf(TypefaceSpan("monospace"), BackgroundColorSpan(colors.codeBackground))
            k == StyleKind.LINK -> arrayOf(ForegroundColorSpan(colors.link), UnderlineSpan())
            k == StyleKind.QUOTE -> arrayOf(ForegroundColorSpan(colors.quote))
            k == StyleKind.LIST_MARKER -> arrayOf(ForegroundColorSpan(colors.accent), StyleSpan(Typeface.BOLD))
            k == StyleKind.SYNTAX -> arrayOf(ForegroundColorSpan(colors.muted))
            else -> emptyArray()
        }
    }
    return when (kind) {
        KIND_HIDDEN -> arrayOf(HiddenSpan())
        KIND_REVEALED -> arrayOf(ForegroundColorSpan(colors.muted))
        KIND_CHECKBOX_OFF -> arrayOf(CheckboxSpan(false, colors))
        KIND_CHECKBOX_ON -> arrayOf(CheckboxSpan(true, colors))
        KIND_DONE -> arrayOf(ForegroundColorSpan(colors.muted), StrikethroughSpan())
        // A fence line away from the cursor: every character, line break included, 1 px high, so the line
        // shrinks to almost nothing (its ``` are also hidden as a marker).
        KIND_FENCE -> arrayOf(AbsoluteSizeSpan(1))
        KIND_FENCE_LABEL -> arrayOf(AbsoluteSizeSpan(1), FenceLabelSpan(colors))
        KIND_TITLE -> arrayOf(RelativeSizeSpan(TITLE_SCALE), StyleSpan(Typeface.BOLD), TitleGapSpan())
        KIND_BREAK -> arrayOf(HiddenSpan(), DividerSpan(colors))
        in KIND_INDENT + 1..KIND_INDENT + MAX_INDENT_DEPTH -> arrayOf(IndentSpan(kind - KIND_INDENT))
        else -> emptyArray()
    }
}

/**
 * The spans the analysis wants inside the local window [wa, wb) of block [bs, be), in the order they are applied.
 * Only ranges that overlap the window are listed, so a keystroke looks at a few lines, not the whole note.
 */
private fun wantedKeys(
    a: Analysis, bs: Int, be: Int, wa: Int, wb: Int, revealLine: Int, revealCheckbox: Int, title: Boolean,
    pictures: Boolean = false,
): LinkedHashSet<SpanKey> {
    val keys = LinkedHashSet<SpanKey>()
    val ga = bs + wa
    val gb = bs + wb
    // A "# Heading" on the note's first line is its title (only in the block holding the note's start).
    val titleEnd = if (title && bs == 0 && a.startsWithHeading1()) minOf(a.lineIndex.lineEnd(0), be) else -1
    if (titleEnd > 0 && ga < titleEnd) keys.add(SpanKey(KIND_TITLE, 0, titleEnd))
    for (s in a.styles) {
        if (s.end <= ga || s.start >= gb || s.kind == StyleKind.LIST_ITEM) continue
        if (s.end <= bs || s.start >= be) continue
        if (titleEnd > 0 && s.start < titleEnd && s.kind.isHeading()) continue // the title style replaces it
        keys.add(SpanKey(s.kind.ordinal, maxOf(s.start, bs) - bs, minOf(s.end, be) - bs))
    }
    for (c in a.checkboxes) {
        if (c.start < bs || c.end > be) continue
        if (c.checked) {
            val lineEnd = minOf(a.lineIndex.lineEnd(c.line), be)
            if (lineEnd > c.end && c.end < gb && lineEnd > ga) keys.add(SpanKey(KIND_DONE, c.end - bs, lineEnd - bs))
        }
        if (c.end <= ga || c.start >= gb) continue
        val kind = when {
            c.start == revealCheckbox -> KIND_REVEALED // the cursor is inside: show "- [ ] " itself
            c.checked -> KIND_CHECKBOX_ON
            else -> KIND_CHECKBOX_OFF
        }
        keys.add(SpanKey(kind, c.start - bs, c.end - bs))
    }
    for (f in a.fences) {
        val end = minOf(f.end, be) // a table right after owns the line break
        if (f.start < bs || f.start >= be || end <= ga || f.start >= gb || f.line == revealLine) continue
        keys.add(SpanKey(if (f.language.isNotEmpty()) KIND_FENCE_LABEL else KIND_FENCE, f.start - bs, end - bs))
    }
    for (r in a.indents) {
        if (r.start < bs || r.end > be || r.end <= ga || r.start >= gb) continue
        keys.add(SpanKey(KIND_INDENT + r.depth.coerceAtMost(MAX_INDENT_DEPTH), r.start - bs, r.end - bs))
    }
    for (d in a.breaks) {
        if (d.start < bs || d.end > be || d.end <= ga || d.start >= gb) continue
        // On the cursor line the `---` itself is shown, muted (and tracked like a revealed marker, so it is
        // turned back into a line when the cursor leaves).
        keys.add(SpanKey(if (d.line == revealLine) KIND_REVEALED else KIND_BREAK, d.start - bs, d.end - bs))
    }
    for (m in a.markers) {
        if (m.start < bs || m.end > be || m.end <= ga || m.start >= gb) continue
        keys.add(SpanKey(if (m.line == revealLine) KIND_REVEALED else KIND_HIDDEN, m.start - bs, m.end - bs))
    }
    if (pictures) {
        for (p in a.images) {
            if (p.start < bs || p.end > be) continue
            val ls = a.lineIndex.lineStart(p.line)
            // Away from the cursor the whole line, its line break included, shrinks to almost nothing (like a
            // code fence) and the picture takes its place; on the cursor line the Markdown shows above the picture.
            val selected = p.line == revealLine
            val le = if (selected) a.lineIndex.lineEnd(p.line) else minOf(a.lineIndex.lineEndWithBreak(p.line), be)
            if (le <= ga || ls >= gb || ls < bs) continue
            keys.add(SpanKey(if (selected) KIND_PICTURE_SELECTED else KIND_PICTURE, ls - bs, le - bs, p.target))
        }
    }
    return keys
}

/**
 * The EditText's text buffer. When text is inserted or deleted, Android's SpannableStringBuilder tells every
 * listener about each styled range after the edit, because each one moved. The text layout (DynamicLayout)
 * treats each of those notices as a change and re-measures that range's paragraph, so one keystroke near the
 * top of a long block re-measures the whole rest of the block. A range that only moved needs no new
 * measuring: the edited paragraph is re-measured anyway by the text-change notice, and the paragraphs after it
 * are unchanged. So, while the builder sends those "moved" notices, this buffer leaves the layout out of the
 * listeners it returns. Every other notice (styles added, removed, or changed in size) still reaches it.
 */
private class ShiftQuietEditable(source: CharSequence) : SpannableStringBuilder(source) {
    /** While >= 0, notices about ranges that start after this offset don't reach the layout. */
    var quietAfter = -1

    override fun replace(start: Int, end: Int, tb: CharSequence?, tbstart: Int, tbend: Int): SpannableStringBuilder {
        try {
            return super.replace(start, end, tb, tbstart, tbend)
        } finally {
            quietAfter = -1
        }
    }

    override fun <T : Any?> getSpans(queryStart: Int, queryEnd: Int, kind: Class<T>?): Array<T> {
        val spans = super.getSpans(queryStart, queryEnd, kind)
        if (quietAfter < 0 || queryStart <= quietAfter || kind != SpanWatcher::class.java) return spans
        val kept = spans.filterNot { it != null && it.javaClass.name == LAYOUT_WATCHER }
        if (kept.size == spans.size) return spans
        @Suppress("UNCHECKED_CAST")
        val out = java.lang.reflect.Array.newInstance(kind, kept.size) as Array<T>
        kept.forEachIndexed { i, sp -> out[i] = sp }
        return out
    }

    companion object {
        const val LAYOUT_WATCHER = "android.text.DynamicLayout\$ChangeWatcher"
    }
}

@SuppressLint("ViewConstructor")
internal class MarkdownEditText(
    context: Context,
    private val c: EditorState,
    override val index: Int,
    private val settings: EditorSettings,
) : EditText(context), BlockView, PictureHost {
    private val colors = settings.colors
    /** The pictures this box shows, by link (empty when the host gave no [EditorImages]). */
    private val holders = HashMap<String, PictureHolder>()
    private val images: EditorImages? get() = c.images
    private var pressedPicture: PictureSpan? = null

    // Fields are set after EditText's own constructor, which already calls onSelectionChanged.
    private var ready = false
    private var applying = false
    /** Every span this view added, mapped to the group it belongs to (a style can need several spans). */
    private val registry = IdentityHashMap<Any, Applied>()
    /** The groups that currently show markers on the cursor line; they are re-checked on every restyle. */
    private val revealed = Collections.newSetFromMap(IdentityHashMap<Applied, Boolean>())
    private var pressed: CheckboxRange? = null

    private var pendingStart = 0
    private var pendingRemoved = ""
    private var pendingInserted = ""

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
            pendingStart = start
            pendingRemoved = s.subSequence(start, start + count).toString()
        }

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            pendingInserted = s.subSequence(start, start + count).toString()
        }

        override fun afterTextChanged(s: Editable) {
            try {
                if (!applying) forward(s)
            } finally {
                // The builder sends the "moved" notices right after this; see ShiftQuietEditable.
                (s as? ShiftQuietEditable)?.quietAfter = pendingStart + minOf(pendingRemoved.length, pendingInserted.length)
            }
        }

        private fun forward(s: Editable) {
            val edit = TextEdit(pendingStart, pendingRemoved, pendingInserted)
            if (edit.isEmpty) return
            // Reconstruct the text before the edit to let the controller check it is in step.
            val after = s.toString()
            val before = after.substring(0, pendingStart) + pendingRemoved + after.substring(pendingStart + pendingInserted.length)
            c.onUserEdit(index, before, edit, selectionEnd.coerceAtLeast(0))
        }
    }

    init {
        background = null
        setPadding(0, 0, 0, 0)
        gravity = Gravity.TOP or Gravity.START
        setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.textSizeSp)
        applyEditorColors(colors)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        // Since Android 15 a line is never shorter than the language's usual line height, which would keep a
        // shrunk code-fence line at full height. Lines here get their height from their own text instead.
        if (Build.VERSION.SDK_INT >= 35) isLocalePreferredLineHeightForMinimumUsed = false
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        if (c.isPlain(index)) typeface = Typeface.MONOSPACE
        setEditableFactory(object : Editable.Factory() {
            override fun newEditable(source: CharSequence): Editable = ShiftQuietEditable(source)
        })
        setInitialText()
        addTextChangedListener(watcher)
        setOnKeyListener { _, keyCode, event -> onKey(keyCode, event) }
        if (c.readOnly) makeReadOnly()
        ready = true
    }

    /** Builds all spans before handing the text to the EditText, so the first layout is done once. */
    private fun setInitialText() {
        val ssb = SpannableStringBuilder(c.blockText(index))
        val block = c.blockOrNull(index)
        if (!c.isPlain(index) && block != null) {
            for (key in wantedKeys(c.doc.analysis, block.start, block.end, 0, ssb.length, c.revealLine, c.revealCheckbox, settings.titleFirstLine, images != null)) {
                val spans = spansOf(key)
                if (spans.isEmpty()) continue
                for (sp in spans) ssb.setSpan(sp, key.start, key.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                track(Applied(key.kind, spans, key.extra))
            }
        }
        applying = true
        setText(ssb, BufferType.EDITABLE)
        applying = false
    }

    override fun currentText(): String = text.toString()

    override fun applyExternal(edit: TextEdit) {
        val e = text ?: return
        applying = true
        try {
            e.replace(edit.offset, edit.offset + edit.removed.length, edit.inserted)
        } finally {
            applying = false
        }
    }

    private fun track(a: Applied) {
        for (sp in a.spans) {
            registry[sp] = a
            if (sp is PictureSpan) sp.holder.spans.add(sp)
        }
        if (a.kind == KIND_REVEALED) revealed.add(a)
    }

    private fun untrack(e: Spannable, a: Applied) {
        for (sp in a.spans) {
            e.removeSpan(sp)
            registry.remove(sp)
            if (sp is PictureSpan) sp.holder.spans.remove(sp)
        }
        revealed.remove(a)
    }

    /** The spans for [key]: a picture's are made here (they need this box), the rest by [spansFor]. */
    private fun spansOf(key: SpanKey): Array<Any> {
        if (key.kind != KIND_PICTURE && key.kind != KIND_PICTURE_SELECTED) return spansFor(key.kind, colors)
        val target = key.extra ?: return emptyArray()
        val holder = holders.getOrPut(target) { PictureHolder(target) }
        val span = PictureSpan(holder, key.kind == KIND_PICTURE_SELECTED, this, colors, resources.displayMetrics.density)
        if (holder.handle == null) loadPicture(holder)
        return if (key.kind == KIND_PICTURE) arrayOf(AbsoluteSizeSpan(1), span) else arrayOf(span)
    }

    private fun loadPicture(holder: PictureHolder) {
        val source = images ?: return
        holder.handle = source.show(holder.target, pictureWidth()) { img ->
            if (holders[holder.target] !== holder) return@show // no longer shown
            val before = holder.spans.firstOrNull()?.size()
            holder.image = img
            pictureChanged(holder, holder.spans.firstOrNull()?.size() != before)
        }
    }

    /** Closes the pictures no span shows any more (after a restyle: a line's look may just have changed). */
    private fun dropUnusedPictures() {
        val it = holders.values.iterator()
        while (it.hasNext()) {
            val h = it.next()
            if (h.spans.isEmpty()) {
                h.close()
                it.remove()
            }
        }
    }

    /** Stops loading every picture; called when the box leaves the screen. */
    fun releasePictures() {
        for (h in holders.values) h.close()
        holders.clear()
    }

    override fun pictureWidth(): Int {
        val w = width - totalPaddingLeft - totalPaddingRight
        if (w > 0) return w
        // Not measured yet: the screen width less the side margins (corrected in onSizeChanged if different).
        val margin = settings.sideMargin.value * resources.displayMetrics.density
        return (resources.displayMetrics.widthPixels - 2 * margin).toInt().coerceAtLeast(1)
    }

    override fun pictureChanged(holder: PictureHolder, sizeChanged: Boolean) {
        val e = text ?: return
        if (sizeChanged) {
            var from = Int.MAX_VALUE
            // Setting a span again makes the layout measure its line again (the span is an UpdateLayout). The layout
            // must hear about it: this is no "moved" notice (see ShiftQuietEditable).
            (e as? ShiftQuietEditable)?.quietAfter = -1
            applying = true
            try {
                for (sp in holder.spans.toList()) {
                    val s = e.getSpanStart(sp)
                    val en = e.getSpanEnd(sp)
                    if (s >= 0 && en >= s) {
                        from = minOf(from, s)
                        val flags = e.getSpanFlags(sp)
                        e.removeSpan(sp)
                        e.setSpan(sp, s, en, flags)
                    }
                }
            } finally {
                applying = false
            }
            redrawFrom(from)
        }
        invalidate()
    }

    /**
     * Makes the text from [start] on draw again. The box keeps its drawn text in blocks of lines and redraws only
     * the lines whose spans changed; when a picture's line grows or shrinks, the lines below move, but their old
     * drawing would stay where it was (pictures are drawn each time and would then overlap the text). Adding and
     * removing an appearance-only span over the rest of the note marks those blocks for redrawing; it changes no
     * measurement, so it costs no new layout.
     */
    private fun redrawFrom(start: Int) {
        val e = text ?: return
        if (start < 0 || start >= e.length) return
        val marker = RedrawMarker()
        applying = true
        try {
            e.setSpan(marker, start, e.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            e.removeSpan(marker)
        } finally {
            applying = false
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && holders.isNotEmpty()) post { for (holder in holders.values.toList()) pictureChanged(holder, true) }
    }

    /**
     * Brings the spans in line with the analysis inside a window: the given range (global offsets), the cursor
     * line, and wherever markers were revealed before. Spans outside it moved with the text and are still right.
     * Spans already in place stay; only the differences are removed or added.
     */
    override fun restyle(globalStart: Int, globalEnd: Int) {
        val e: Spannable = text ?: return
        val block = c.blockOrNull(index) ?: return
        if (e.length != block.end - block.start) return
        val plain = c.isPlain(index)
        var wa = Int.MAX_VALUE
        var wb = Int.MIN_VALUE
        if (globalEnd >= block.start && globalStart <= block.end) {
            wa = (globalStart - block.start).coerceIn(0, e.length)
            wb = (globalEnd - block.start).coerceIn(0, e.length)
        }
        for (a in revealed) {
            val s = e.getSpanStart(a.spans[0])
            if (s >= 0) {
                wa = minOf(wa, s)
                wb = maxOf(wb, e.getSpanEnd(a.spans[0]))
            }
        }
        val lines = c.doc.analysis.lineIndex
        val rl = c.revealLine
        // (A line number from before a big change, such as sync swapping in a shorter version, may be gone.)
        if (rl >= 0 && rl < lines.lineCount) {
            val ls = lines.lineStart(rl) - block.start
            val le = lines.lineEnd(rl) - block.start
            if (le >= 0 && ls <= e.length) {
                wa = minOf(wa, ls.coerceAtLeast(0))
                wb = maxOf(wb, le.coerceAtMost(e.length))
            }
        }
        if (wa > wb) return
        val wanted = if (plain) LinkedHashSet() else wantedKeys(c.doc.analysis, block.start, block.end, wa, wb, rl, c.revealCheckbox, settings.titleFirstLine, images != null)
        val kept = HashMap<SpanKey, Applied>()
        var moved = Int.MAX_VALUE // where a picture came, went or changed look: the lines below it move
        val seen = Collections.newSetFromMap(IdentityHashMap<Applied, Boolean>())
        for (sp in e.getSpans(wa, wb, Any::class.java)) {
            val a = registry[sp] ?: continue
            if (!seen.add(a)) continue
            val s = e.getSpanStart(a.spans[0])
            val en = e.getSpanEnd(a.spans[0])
            if (s < 0 || en <= s) {
                untrack(e, a) // collapsed by a deletion
                continue
            }
            if (s >= wb || en <= wa) continue // only touches the window: outside it
            val key = SpanKey(a.kind, s, en, a.extra)
            if (key in wanted && key !in kept) {
                kept[key] = a
            } else {
                if (isPicture(a.kind)) moved = minOf(moved, s)
                untrack(e, a)
            }
        }
        for (key in wanted) {
            if (key in kept) continue
            val spans = spansOf(key)
            if (spans.isEmpty()) continue
            if (isPicture(key.kind)) moved = minOf(moved, key.start)
            for (sp in spans) e.setSpan(sp, key.start, key.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            track(Applied(key.kind, spans, key.extra))
        }
        if (moved != Int.MAX_VALUE) redrawFrom(moved)
        if (holders.isNotEmpty()) dropUnusedPictures()
    }

    fun focusAt(start: Int, end: Int, showKeyboard: Boolean = true) {
        val len = text?.length ?: 0
        requestFocus()
        val s = start.coerceIn(0, len)
        setSelection(s, end.coerceIn(s, len))
        if (showKeyboard) context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
    }

    override fun selectedRange(): Pair<Int, Int> = minOf(selectionStart, selectionEnd).coerceAtLeast(0) to maxOf(selectionStart, selectionEnd).coerceAtLeast(0)

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!ready || applying) return
        if (hasFocus()) c.onCursor(index, selStart, selEnd, true)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (!ready) return
        c.onCursor(index, selectionStart, selectionEnd, focused)
    }

    private fun onKey(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val l = layout ?: return false
        return when {
            event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Z -> {
                if (event.isShiftPressed) c.redo() else c.undo()
                true
            }
            event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Y -> {
                c.redo()
                true
            }
            // Backspace at the very start of the text after a table: select the table, then delete it.
            keyCode == KeyEvent.KEYCODE_DEL && selectionStart == 0 && selectionEnd == 0 -> c.backspaceAtStart(index)
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN && l.getLineForOffset(selectionEnd) == l.lineCount - 1 ->
                c.moveFocus(index, down = true)
            keyCode == KeyEvent.KEYCODE_DPAD_UP && l.getLineForOffset(selectionEnd) == 0 ->
                c.moveFocus(index, down = false)
            else -> false
        }
    }

    /** A tap on a drawn checkbox toggles it and does not move the cursor. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pictureTouch(event)) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val cb = checkboxAt(event.x, event.y)
                if (cb != null) {
                    pressed = cb
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                val cb = pressed
                if (cb != null) {
                    pressed = null
                    if (checkboxAt(event.x, event.y) == cb) c.toggleCheckbox(index, cb)
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> if (pressed != null) {
                pressed = null
                return true
            }
            MotionEvent.ACTION_MOVE -> if (pressed != null) return true
        }
        return super.onTouchEvent(event)
    }

    /**
     * A tap on a selected picture (the cursor is on its line), or on any picture of a read-only note, opens it.
     * A tap on a box that waits to be loaded loads it. A tap on another picture is left to the text box: it puts the cursor on the picture's line.
     */
    private fun pictureTouch(event: MotionEvent): Boolean {
        val source = images ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val p = pictureAt(event.x, event.y) ?: return false
                if (!p.selected && !c.readOnly && !p.holder.image.loadOnTap) return false
                pressedPicture = p
                return true
            }
            MotionEvent.ACTION_MOVE -> return pressedPicture != null
            MotionEvent.ACTION_UP -> {
                val p = pressedPicture ?: return false
                pressedPicture = null
                if (pictureAt(event.x, event.y) === p) {
                    if (p.holder.image.loadOnTap) source.load(p.holder.target) else source.open(p.holder.target)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val had = pressedPicture != null
                pressedPicture = null
                return had
            }
        }
        return false
    }

    private fun pictureAt(x: Float, y: Float): PictureSpan? {
        val px = x - totalPaddingLeft + scrollX
        val py = y - totalPaddingTop + scrollY
        for (h in holders.values) for (sp in h.spans) if (sp.drawn.contains(px, py)) return sp
        return null
    }

    private fun checkboxAt(x: Float, y: Float): CheckboxRange? {
        val l = layout ?: return null
        if (c.isPlain(index) || c.readOnly) return null
        val line = l.getLineForVertical((y - totalPaddingTop + scrollY).toInt())
        val px = x - totalPaddingLeft + scrollX
        val block = c.blockOrNull(index) ?: return null
        for (g in c.doc.analysis.checkboxes) {
            if (g.start < block.start || g.end > block.end || g.start == c.revealCheckbox) continue
            val cb = CheckboxRange(g.start - block.start, g.end - block.start, g.checked, g.toggleOffset - block.start, g.line)
            if (cb.end > (text?.length ?: 0)) continue
            if (l.getLineForOffset(cb.start) != line) continue
            // The whole line height, from the left edge of the view (margin and indentation included: a line holds
            // one checkbox and nothing else sits left of it) up to where the item's text starts.
            if (x >= 0f && px < l.getPrimaryHorizontal(cb.end)) return cb
        }
        return null
    }
}

/** Text, selection, cursor and selection-handle colours for a text box of the editor. */
internal fun EditText.applyEditorColors(colors: EditorColors) {
    setTextColor(colors.text)
    highlightColor = colors.selection
    if (Build.VERSION.SDK_INT >= 29) {
        val d = resources.displayMetrics.density
        textCursorDrawable = GradientDrawable().apply {
            setColor(colors.accent)
            setSize((2 * d).toInt(), 0)
        }
        textSelectHandle?.let { setTextSelectHandle(it.mutate().apply { setTint(colors.accent) }) }
        textSelectHandleLeft?.let { setTextSelectHandleLeft(it.mutate().apply { setTint(colors.accent) }) }
        textSelectHandleRight?.let { setTextSelectHandleRight(it.mutate().apply { setTint(colors.accent) }) }
    }
}

/** No typing, no keyboard; the text can still be selected and copied. */
internal fun EditText.makeReadOnly() {
    keyListener = null
    showSoftInputOnFocus = false
    setTextIsSelectable(true)
}
