package dev.labstk.lakepile

/**
 * How many bytes [text] takes as UTF-8, or -1 when it cannot be written as UTF-8 because it has
 * half of a surrogate pair without the other half.
 */
internal fun utf8Length(text: String): Int {
    var bytes = 0
    var index = 0
    while (index < text.length) {
        val character = text[index]
        when {
            character.code < 0x80 -> {
                bytes += 1
            }

            character.code < 0x800 -> {
                bytes += 2
            }

            character.isHighSurrogate() -> {
                if (index + 1 >= text.length || !text[index + 1].isLowSurrogate()) return -1
                bytes += 4
                index++
            }

            character.isLowSurrogate() -> {
                return -1
            }

            else -> {
                bytes += 3
            }
        }
        index++
    }
    return bytes
}

/**
 * [text] as it can be printed in a message or a log without harm: cut to [length] characters,
 * with a mark when something was cut, and with `?` in place of every character that could start
 * a new line or change the direction of the text around it.
 */
@InternalLakePileApi
public fun printable(
    text: String,
    length: Int = 40,
): String {
    val result = StringBuilder()
    for (character in text) {
        if (result.length == length) return "$result…"
        result.append(if (isSafeToPrint(character)) character else '?')
    }
    return result.toString()
}

/** Whether [character] can stand in a message or a printed query without starting a line or turning the text around it. */
internal fun isSafeToPrint(character: Char): Boolean {
    val code = character.code
    return when {
        code < 0x20 -> false

        // DEL and the second block of control characters, with NEL (next line) among them.
        code in 0x7F..0x9F -> false

        // Line separator, paragraph separator, and the marks that embed or override text direction.
        code in 0x2028..0x202E -> false

        // The marks that isolate text direction.
        code in 0x2066..0x2069 -> false

        else -> !character.isSurrogate()
    }
}

/** The text that [bytes] are as UTF-8. Bytes that are not valid UTF-8 are refused, never replaced. */
internal fun decodeUtf8(bytes: ByteArray): String =
    try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        throw LakePileException.InvalidArgument("The JSON text is not valid UTF-8.")
    }
