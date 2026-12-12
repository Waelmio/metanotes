package app.metanotes.editor.core

import java.security.MessageDigest

/** Compares the current note text with the original, byte for byte (UTF-8). */
object RoundTrip {
    data class Result(val identical: Boolean, val firstDifference: Int, val originalSha256: String, val currentSha256: String)

    fun compare(original: String, current: String): Result {
        val a = original.toByteArray(Charsets.UTF_8)
        val b = current.toByteArray(Charsets.UTF_8)
        var diff = -1
        val max = minOf(a.size, b.size)
        for (i in 0 until max) {
            if (a[i] != b[i]) {
                diff = i
                break
            }
        }
        if (diff == -1 && a.size != b.size) diff = max
        return Result(diff == -1, diff, sha256(a), sha256(b))
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
