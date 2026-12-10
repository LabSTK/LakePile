package dev.labstk.lakepile.buildlogic.directionmarks

/** One character that stands in a file as itself: where it is, with line and column counted from 1, and its code. */
data class RawMark(
    val line: Int,
    val column: Int,
    val code: Int,
) {
    /** The character as Unicode names it: `U+202E`. */
    val name: String get() = "U+" + code.toString(16).uppercase().padStart(4, '0')
}

/**
 * Finds the characters that make a file look different from what it is to whoever reads it: the
 * marks that change the direction of text (U+202A to U+202E and U+2066 to U+2069), and the line
 * and the paragraph separator (U+2028, U+2029).
 *
 * LakePile refuses these characters in a query for that reason. Its own sources and documents
 * are read by reviewers in the same way, so none of them holds one as the character itself: it
 * is written as an escape, or named.
 */
object DirectionMarks {
    private const val BACKSLASH = '\\'

    /** Whether the character with this [code] is one of them. */
    fun isMark(code: Int): Boolean = code in 0x2028..0x202E || code in 0x2066..0x2069

    /** Where [text] holds such a character as itself, in the order of the text. A line ends with a line feed. */
    fun find(text: String): List<RawMark> {
        val found = ArrayList<RawMark>()
        var line = 1
        var column = 1
        for (character in text) {
            if (isMark(character.code)) found += RawMark(line, column, character.code)
            if (character == '\n') {
                line++
                column = 1
            } else {
                column++
            }
        }
        return found
    }

    /** What the check says about [found], the marks of each file by its path, or `null` when there are none. */
    fun message(found: Map<String, List<RawMark>>): String? {
        if (found.values.all { it.isEmpty() }) return null
        val message = StringBuilder()
        message.append("These files hold a mark that changes the direction of text, or a line separator, as the character itself:\n")
        for (path in found.keys.sorted()) {
            for (mark in found.getValue(path)) message.append("  ").append(place(path, mark)).append('\n')
        }
        // The escape is put together here, so that this file does not hold the character through a tool that decodes it.
        message.append("Such a character makes a file look different from what it is. Write it as an escape (")
        message.append(BACKSLASH).append("u202E in Kotlin and in JSON), or name it (U+202E) where a document talks about it.")
        return message.toString()
    }

    /** One found character as a line of the report: the path, the line, the column and the name of the character. */
    fun place(
        path: String,
        mark: RawMark,
    ): String = "$path:${mark.line}:${mark.column} ${mark.name}"
}
