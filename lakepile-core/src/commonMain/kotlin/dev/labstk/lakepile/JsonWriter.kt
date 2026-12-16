package dev.labstk.lakepile

/** Where JSON text goes: into a string, or only into a count of its bytes. */
internal abstract class JsonSink {
    abstract fun append(text: String)

    abstract fun append(character: Char)

    /** Whether nothing more is wanted. The writer then stops at the next item of a list or an object. */
    open val isFull: Boolean get() = false
}

internal class StringJsonSink : JsonSink() {
    private val text = StringBuilder()

    override fun append(text: String) {
        this.text.append(text)
    }

    override fun append(character: Char) {
        text.append(character)
    }

    override fun toString(): String = text.toString()
}

/**
 * Counts the UTF-8 bytes of the JSON written into it. The writer escapes half surrogate pairs,
 * so every character that arrives here can be counted on its own. It wants no more once it has
 * counted more than [most].
 */
internal class CountingJsonSink(
    private val most: Long = Long.MAX_VALUE,
) : JsonSink() {
    var bytes: Long = 0
        private set

    override val isFull: Boolean get() = bytes > most

    override fun append(text: String) {
        for (character in text) append(character)
    }

    override fun append(character: Char) {
        bytes +=
            when {
                character.code < 0x80 -> 1

                character.code < 0x800 -> 2

                // A pair of surrogates is one character of four bytes: two for each half.
                character.isSurrogate() -> 2

                else -> 3
            }
    }
}

private const val HEX = "0123456789abcdef"

/** Writes [value] as compact JSON. [plain] writes a time as bare text instead of the `@time` wrapper. */
internal fun writeJson(
    value: PileValue,
    sink: JsonSink,
    plain: Boolean,
) {
    when (value) {
        PileValue.Null -> {
            sink.append("null")
        }

        is PileValue.Bool -> {
            sink.append(if (value.value) "true" else "false")
        }

        is PileValue.Int -> {
            sink.append(value.value.toString())
        }

        is PileValue.Float -> {
            sink.append(floatText(value.value))
        }

        is PileValue.Text -> {
            writeJsonString(value.value, sink)
        }

        is PileValue.Time -> {
            if (plain) {
                writeJsonString(formatTime(value.value), sink)
            } else {
                sink.append("{\"@time\":\"")
                sink.append(formatTime(value.value))
                sink.append("\"}")
            }
        }

        is PileValue.List -> {
            sink.append('[')
            var first = true
            for (item in value.items) {
                if (sink.isFull) return
                if (!first) sink.append(',')
                first = false
                writeJson(item, sink, plain)
            }
            sink.append(']')
        }

        is PileValue.Object -> {
            sink.append('{')
            var first = true
            for ((key, item) in value.fields) {
                if (sink.isFull) return
                if (!first) sink.append(',')
                first = false
                writeJsonString(escapedKey(key), sink)
                sink.append(':')
                writeJson(item, sink, plain)
            }
            sink.append('}')
        }
    }
}

/** A key as it is written in JSON: `@time`, `@end` and every key that starts with `@@` get one more `@`. */
internal fun escapedKey(key: String): String = if (key == "@time" || key == "@end" || key.startsWith("@@")) "@$key" else key

/** A fractional number as JSON. The text always has a `.` or an exponent, so it is read back as a Float. */
internal fun floatText(value: Double): String {
    val text = value.toString()
    return if ('.' in text || 'E' in text || 'e' in text) text else "$text.0"
}

internal fun writeJsonString(
    text: String,
    sink: JsonSink,
) {
    sink.append('"')
    var index = 0
    while (index < text.length) {
        val character = text[index]
        when {
            character == '"' -> {
                sink.append("\\\"")
            }

            character == '\\' -> {
                sink.append("\\\\")
            }

            character == '\n' -> {
                sink.append("\\n")
            }

            character == '\r' -> {
                sink.append("\\r")
            }

            character == '\t' -> {
                sink.append("\\t")
            }

            character.code < 0x20 -> {
                writeUnicodeEscape(character, sink)
            }

            character.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                sink.append(character)
                sink.append(text[index + 1])
                index++
            }

            // Half of a surrogate pair is not valid UTF-8. Escaped, the text is still valid JSON.
            character.isSurrogate() -> {
                writeUnicodeEscape(character, sink)
            }

            else -> {
                sink.append(character)
            }
        }
        index++
    }
    sink.append('"')
}

private fun writeUnicodeEscape(
    character: Char,
    sink: JsonSink,
) {
    val code = character.code
    sink.append("\\u")
    sink.append(HEX[code shr 12 and 0xF])
    sink.append(HEX[code shr 8 and 0xF])
    sink.append(HEX[code shr 4 and 0xF])
    sink.append(HEX[code and 0xF])
}
