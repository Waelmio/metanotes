package app.metanotes.data.db

/**
 * How note text is kept in the database so it comes back with exactly the same bytes.
 *
 * SQLite drops a byte-order mark (U+FEFF) at the very start of a text that Android hands it, and files saved by
 * some editors start with one. Text starting with U+FEFF, or with this guard character itself, is stored with a
 * guard (U+E000, from the private-use area) in front, which [decode] takes away again. All other text is stored
 * as it is.
 */
object StoredText {
    private const val GUARD = '\uE000'

    fun encode(text: String): String =
        if (text.isNotEmpty() && (text[0] == '\uFEFF' || text[0] == GUARD)) GUARD + text else text

    fun decode(stored: String): String = if (stored.isNotEmpty() && stored[0] == GUARD) stored.substring(1) else stored
}
