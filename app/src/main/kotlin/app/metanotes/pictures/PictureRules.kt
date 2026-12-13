package app.metanotes.pictures

import java.io.ByteArrayOutputStream
import java.time.LocalDateTime

/**
 * Picture links in a note's text, as Nextcloud Notes writes them: `![](.attachments.123/IMG_1.jpg)`, a path
 * relative to the note's folder, with spaces and other special letters written as `%20`…
 */
object PictureLinks {
    /** The folder a note that has no server id yet links its pictures to, until the server gives the real one. */
    const val NEW_FOLDER = ".attachments.new"

    // `![alt](target …)`: the alt may hold escaped brackets; the target is `<…>` or runs to a blank or `)`.
    private val PICTURE = Regex("""!\[(?:[^\]\\]|\\.)*]\(\s*(<[^>\n]*>|[^\s)]+)""")

    /** The link for a picture called [name] of the note with the server id [remoteId] (null: not on the server yet). */
    fun linkFor(remoteId: String?, name: String): String =
        (if (remoteId == null) NEW_FOLDER else ".attachments.$remoteId") + "/" + encodePath(name)

    /** The targets of every picture in [text], in order (`<…>` taken off). */
    fun targets(text: String): List<String> = PICTURE.findAll(text).map { strip(it.groupValues[1]) }.toList()

    /** True if [text] shows the picture [link] somewhere. */
    fun links(text: String, link: String): Boolean = PICTURE.findAll(text).any { strip(it.groupValues[1]) == link }

    /**
     * [text] with every picture whose target is a key of [changes] pointing to the new target instead. Only the
     * targets change, nothing else: the text around them stays byte for byte.
     */
    fun correct(text: String, changes: Map<String, String>): String {
        if (changes.isEmpty()) return text
        val out = StringBuilder(text.length)
        var last = 0
        for (m in PICTURE.findAll(text)) {
            val group = m.groups[1] ?: continue
            val raw = group.value
            val angle = raw.startsWith("<")
            val new = changes[strip(raw)] ?: continue
            out.append(text, last, group.range.first)
            out.append(if (angle) "<$new>" else new)
            last = group.range.last + 1
        }
        if (last == 0) return text
        out.append(text, last, text.length)
        return out.toString()
    }

    /**
     * True for a link to a file next to the note on the server (what the Notes app's attachment call serves),
     * false for web addresses, `data:` pictures and anything else.
     */
    fun isServerFile(link: String): Boolean {
        if (link.isEmpty() || link.startsWith("/") || link.startsWith("#")) return false
        val colon = link.indexOf(':')
        val slash = link.indexOf('/')
        return colon < 0 || (slash in 0 until colon)
    }

    /** The file name at the end of a link, as the server knows it (`%20` turned back into a space). */
    fun fileName(link: String): String = serverPath(link).substringAfterLast('/')

    /** The link's path as the server knows it: `%xx` turned back into letters. */
    fun serverPath(link: String): String {
        if ('%' !in link) return link
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < link.length) {
            val c = link[i]
            if (c == '%' && i + 2 < link.length && hex(link[i + 1]) >= 0 && hex(link[i + 2]) >= 0) {
                bytes.write(hex(link[i + 1]) * 16 + hex(link[i + 2]))
                i += 3
            } else {
                bytes.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    /** A server path written for a link: letters other than `A–Z a–z 0–9 - _ . ~ /` as `%xx` (UTF-8). */
    fun encodePath(path: String): String {
        val sb = StringBuilder()
        for (b in path.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-_.~/")) sb.append(ch)
            else sb.append('%').append(HEX[c shr 4]).append(HEX[c and 15])
        }
        return sb.toString()
    }

    private const val HEX = "0123456789ABCDEF"

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun strip(raw: String) = if (raw.startsWith("<") && raw.endsWith(">")) raw.substring(1, raw.length - 1) else raw
}

/** Names for pictures added on the phone: `IMG_20261213_110812.jpg`, then `_2`, `_3`… in the same note. */
object PictureNames {
    fun next(time: LocalDateTime, extension: String, taken: (String) -> Boolean): String {
        val base = "IMG_%04d%02d%02d_%02d%02d%02d".format(time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute, time.second)
        var name = "$base.$extension"
        var n = 2
        while (taken(name)) name = "${base}_${n++}.$extension"
        return name
    }

    /** The file ending for a picture type; null for a type the app doesn't take as a picture. */
    fun extensionFor(mimeType: String?): String? = when (mimeType?.lowercase()) {
        "image/jpeg", "image/jpg", "image/pjpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/heic", "image/heif" -> "heic"
        "image/avif" -> "avif"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        else -> null
    }

    /** The picture type for a file ending (for pictures found on the server). */
    fun mimeTypeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "avif" -> "image/avif"
        "bmp" -> "image/bmp"
        "svg" -> "image/svg+xml"
        else -> "application/octet-stream"
    }
}

/** "Make smaller before upload": the sizes. */
object PictureSizes {
    /** Longest side of a picture made smaller, in pixels. */
    const val MAX_SIDE = 2000
    const val JPEG_QUALITY = 85
    /** Bigger files are refused (the Notes app has no limit, but the phone and the upload need one). */
    const val MAX_BYTES = 50L * 1024 * 1024

    /**
     * The step for reading a big picture in at a lower size (a power of 2), so it is never read smaller than
     * [max] on its longest side: reading a 12 000 px photo whole would need hundreds of MB.
     */
    fun sampleSize(width: Int, height: Int, max: Int = MAX_SIDE): Int {
        var s = 1
        val longest = maxOf(width, height)
        while (longest / (s * 2) >= max) s *= 2
        return s
    }

    /** The size to make a picture of [width] × [height]: unchanged if it fits in [max], else scaled to fit. */
    fun scaled(width: Int, height: Int, max: Int = MAX_SIDE): Pair<Int, Int> {
        val longest = maxOf(width, height)
        if (longest <= max || longest <= 0) return width to height
        val f = max.toDouble() / longest
        return Math.round(width * f).toInt().coerceAtLeast(1) to Math.round(height * f).toInt().coerceAtLeast(1)
    }
}
