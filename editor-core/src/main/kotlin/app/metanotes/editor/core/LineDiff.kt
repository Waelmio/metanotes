package app.metanotes.editor.core

/**
 * Compares two texts line by line, for the conflict screen: which lines both versions share and which only one
 * has. Our own code, after Myers' "An O(ND) Difference Algorithm" (1986): it finds the fewest lines to remove
 * and add to turn one text into the other.
 *
 * Lines are split at `\n` only, so a `\r` stays part of its line and joining the lines with `\n` gives the
 * exact text back.
 */
object LineDiff {
    /** A run of lines in the comparison. */
    sealed interface Part

    /** Lines both versions have, in the same place. */
    data class Same(val lines: List<String>) : Part

    /** Lines that differ here: [first] only in the first text, [second] only in the second (either may be empty). */
    data class Changed(val first: List<String>, val second: List<String>) : Part

    /**
     * Beyond this many differing lines, the middle of the two texts is shown as one changed block instead of
     * searching further (keeps memory and time small on huge, very different notes; nothing is lost).
     */
    const val MAX_EDITS = 2000

    fun lines(text: String): List<String> = text.split('\n')

    fun compare(first: String, second: String): List<Part> = compare(lines(first), lines(second))

    fun compare(a: List<String>, b: List<String>): List<Part> {
        // The same start and end are common in notes: take them off first.
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) {
            endA--
            endB--
        }
        val ops = middle(a.subList(start, endA), b.subList(start, endB))
        val parts = ArrayList<Part>()
        if (start > 0) parts += Same(a.subList(0, start).toList())
        var i = start
        var j = start
        var k = 0
        while (k < ops.size) {
            if (ops[k] == Op.SAME) {
                var n = 0
                while (k < ops.size && ops[k] == Op.SAME) { n++; k++ }
                parts += Same(a.subList(i, i + n).toList())
                i += n
                j += n
            } else {
                var del = 0
                var ins = 0
                while (k < ops.size && ops[k] != Op.SAME) {
                    if (ops[k] == Op.FIRST) del++ else ins++
                    k++
                }
                parts += Changed(a.subList(i, i + del).toList(), b.subList(j, j + ins).toList())
                i += del
                j += ins
            }
        }
        if (endA < a.size) parts += Same(a.subList(endA, a.size).toList())
        return parts
    }

    /**
     * Both versions in one text, for merging by hand: shared lines once, and where they differ, the second
     * text's lines followed by the first's. Every line of both is in the result, so nothing is lost; the
     * person then deletes what they don't want.
     */
    fun combine(first: String, second: String): String {
        val out = ArrayList<String>()
        for (p in compare(first, second)) when (p) {
            is Same -> out += p.lines
            is Changed -> {
                out += p.second
                out += p.first
            }
        }
        return out.joinToString("\n")
    }

    /** One step of the edit path: a shared line, a line only in the first text, a line only in the second. */
    private enum class Op { SAME, FIRST, SECOND }

    /** The edit path for two texts with no shared first or last line. */
    private fun middle(a: List<String>, b: List<String>): List<Op> {
        val n = a.size
        val m = b.size
        if (n == 0) return List(m) { Op.SECOND }
        if (m == 0) return List(n) { Op.FIRST }
        val max = n + m
        val offset = max + 1
        // v[offset + k] = the furthest x reached on diagonal k (x - y = k).
        val v = IntArray(2 * max + 3)
        // For walking back: v as it was at the start of each step d, kept for diagonals -d..d only.
        val trace = ArrayList<IntArray>()
        val limit = minOf(max, MAX_EDITS)
        for (d in 0..limit) {
            trace += v.copyOfRange(offset - d, offset + d + 1)
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) v[offset + k + 1] else v[offset + k - 1] + 1
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) {
                    x++
                    y++
                }
                v[offset + k] = x
                if (x >= n && y >= m) return walkBack(trace, n, m)
                k += 2
            }
        }
        // Too different: one changed block.
        return List(n) { Op.FIRST } + List(m) { Op.SECOND }
    }

    private fun walkBack(trace: List<IntArray>, n: Int, m: Int): List<Op> {
        val ops = ArrayList<Op>()
        var x = n
        var y = m
        for (d in trace.size - 1 downTo 1) {
            val v = trace[d] // index k + d
            val k = x - y
            val prevK = if (k == -d || (k != d && v[k - 1 + d] < v[k + 1 + d])) k + 1 else k - 1
            val prevX = v[prevK + d]
            val prevY = prevX - prevK
            while (x > prevX && y > prevY) {
                ops += Op.SAME
                x--
                y--
            }
            ops += if (x == prevX) Op.SECOND else Op.FIRST
            x = prevX
            y = prevY
        }
        while (x > 0 && y > 0) {
            ops += Op.SAME
            x--
            y--
        }
        ops.reverse()
        return ops
    }
}
