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

/** [text] cut to [length] characters for an error message, with a mark when something was cut. */
internal fun shortened(
    text: String,
    length: Int = 40,
): String {
    val printable = StringBuilder()
    for (character in text) {
        if (printable.length == length) return "$printable…"
        printable.append(if (character.code < 0x20 || character.isSurrogate() || character.code == 0x7F) '?' else character)
    }
    return printable.toString()
}

/** The text that [bytes] are as UTF-8. Bytes that are not valid UTF-8 are refused, never replaced. */
internal fun decodeUtf8(bytes: ByteArray): String =
    try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        throw LakePileException.InvalidArgument("The JSON text is not valid UTF-8.")
    }
