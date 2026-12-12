package app.metanotes.editor.core

/**
 * Maps offsets to line numbers. Line breaks are `\n`, `\r\n` and a lone `\r`, as in CommonMark.
 */
class LineIndex(private val text: CharSequence) {
    private val starts: IntArray

    init {
        val list = ArrayList<Int>()
        list.add(0)
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (c == '\n') {
                list.add(i + 1)
            } else if (c == '\r') {
                if (i + 1 < n && text[i + 1] == '\n') i++
                list.add(i + 1)
            }
            i++
        }
        starts = list.toIntArray()
    }

    val lineCount: Int get() = starts.size

    /** Line of [offset]. An offset on a line break belongs to the line the break ends. */
    fun lineOf(offset: Int): Int {
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun lineStart(line: Int): Int = starts[line]

    /** End of [line], not counting its line break. */
    fun lineEnd(line: Int): Int {
        if (line + 1 >= starts.size) return text.length
        var end = starts[line + 1]
        if (end > 0 && text[end - 1] == '\n') end--
        if (end > 0 && text[end - 1] == '\r') end--
        return end
    }

    /** Start of the next line, or the text length on the last line. */
    fun lineEndWithBreak(line: Int): Int = if (line + 1 < starts.size) starts[line + 1] else text.length
}
