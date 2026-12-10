package dev.labstk.lakepile.fuzz

/**
 * The text a fuzz target of DamQL is given, made from the bytes the fuzzer chose.
 *
 * Each byte is one character, so that the fuzzer's changes to a seed stay changes to single
 * characters of a query. A few byte values stand for the characters the readers treat
 * specially and that no single byte could give: the two halves of a pair of surrogates, a mark
 * that turns the direction of text around, a line separator, and a letter outside ASCII.
 */
internal fun textOf(data: ByteArray): String {
    val text = StringBuilder(data.size)
    for (byte in data) {
        text.append(
            when (val code = byte.toInt() and 0xFF) {
                0xFF -> '\uD83D'
                0xFE -> '\uDE00'
                0xFD -> '\u202E'
                0xFC -> '\u2028'
                0xFB -> 'ż'
                else -> code.toChar()
            },
        )
    }
    return text.toString()
}
