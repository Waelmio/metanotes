package app.metanotes.fakeserver

/** Reads a `multipart/form-data` body just enough for the fake server: the part named `file`. */
object Multipart {
    /** The uploaded file's name and bytes, or null if there is none. */
    fun filePart(contentType: String?, body: ByteArray?): Pair<String, ByteArray>? {
        if (contentType == null || body == null) return null
        val boundary = contentType.split(';').map { it.trim() }
            .firstOrNull { it.startsWith("boundary=") }?.removePrefix("boundary=")?.trim('"') ?: return null
        val delimiter = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        var start = indexOf(body, delimiter, 0)
        while (start >= 0) {
            val partStart = start + delimiter.size
            if (partStart + 2 <= body.size && body[partStart] == '-'.code.toByte() && body[partStart + 1] == '-'.code.toByte()) return null
            val next = indexOf(body, delimiter, partStart)
            if (next < 0) return null
            val headerEnd = indexOf(body, "\r\n\r\n".toByteArray(), partStart)
            if (headerEnd in 0 until next) {
                val headers = String(body, partStart, headerEnd - partStart, Charsets.UTF_8)
                val disposition = headers.lines().firstOrNull { it.startsWith("Content-Disposition", ignoreCase = true) }.orEmpty()
                if (Regex("""\bname="file"""").containsMatchIn(disposition)) {
                    val name = Regex("""filename="([^"]*)"""").find(disposition)?.groupValues?.get(1) ?: return null
                    val dataEnd = next - 2 // the line break before the next delimiter
                    return name to body.copyOfRange(headerEnd + 4, dataEnd)
                }
            }
            start = next
        }
        return null
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        outer@ for (i in from..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
