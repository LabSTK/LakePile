package dev.labstk.lakepile

import kotlin.time.Instant

private const val LONGEST_NUMBER = 1024

/**
 * Reads JSON text into values. It is written by hand because the input can be hostile: it
 * refuses what JSON libraries let through (the same key twice, a whole number that does not fit
 * in 64 bits, half a surrogate pair), it never goes deeper than [PileValue.MAX_NESTING_DEPTH],
 * and the only exception it throws is a [LakePileException]. No message contains input text.
 */
internal class JsonReader(
    private val text: String,
) {
    private var position = 0
    private var depth = 0

    /** Reads the whole text as one value. */
    fun readSingleValue(): PileValue {
        skipWhitespace()
        val value = readValue()
        expectEnd()
        return value
    }

    /** Reads the whole text as one record in its envelope form. */
    fun readSingleRecord(): PileRecord {
        skipWhitespace()
        val record = readRecord()
        expectEnd()
        return record
    }

    private fun expectEnd() {
        skipWhitespace()
        if (position != text.length) fail("there is more text after the end of the value")
    }

    private fun readValue(): PileValue {
        if (position >= text.length) fail("the text ends where a value should be")
        return when (text[position]) {
            '{' -> {
                readObject()
            }

            '[' -> {
                readList()
            }

            '"' -> {
                PileValue.Text(readString())
            }

            't' -> {
                expectWord("true")
                PileValue.Bool(true)
            }

            'f' -> {
                expectWord("false")
                PileValue.Bool(false)
            }

            'n' -> {
                expectWord("null")
                PileValue.Null
            }

            '-', in '0'..'9' -> {
                readNumber()
            }

            else -> {
                fail("a value cannot start here")
            }
        }
    }

    private fun readObject(): PileValue {
        val start = position
        enter()
        position++ // {
        val fields = LinkedHashMap<String, PileValue>()
        var hasTimeKey = false
        var timeValue: PileValue? = null
        skipWhitespace()
        if (peek() == '}') {
            position++
        } else {
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("an object key should start here")
                val keyStart = position
                val writtenKey = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                val value = readValue()
                when {
                    writtenKey == "@time" -> {
                        if (hasTimeKey) fail("an object has the same key twice", keyStart)
                        hasTimeKey = true
                        timeValue = value
                    }

                    writtenKey == "@end" -> {
                        throw LakePileException.InvalidArgument(
                            "The key '@end', at character ${keyStart + 1}, has a meaning of its own in LakePile's JSON " +
                                "and cannot be a field as it is written.",
                            "To store a field that is really named '@end', write the key as '@@end'.",
                        )
                    }

                    else -> {
                        val key = if (writtenKey.startsWith("@@")) writtenKey.substring(1) else writtenKey
                        if (key in fields) fail("an object has the same key twice", keyStart)
                        fields[key] = value
                    }
                }
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        position++
                    }

                    '}' -> {
                        position++
                        break
                    }

                    else -> {
                        fail("',' or '}' should be here")
                    }
                }
            }
        }
        leave()
        if (!hasTimeKey) return PileValue.Object(fields)
        val time = if (fields.isEmpty() && timeValue is PileValue.Text) parseTime(timeValue.value) else null
        return PileValue.Time(time ?: throw malformedTime(start))
    }

    private fun readList(): PileValue {
        enter()
        position++ // [
        val items = ArrayList<PileValue>()
        skipWhitespace()
        if (peek() == ']') {
            position++
        } else {
            while (true) {
                skipWhitespace()
                items.add(readValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        position++
                    }

                    ']' -> {
                        position++
                        break
                    }

                    else -> {
                        fail("',' or ']' should be here")
                    }
                }
            }
        }
        leave()
        return PileValue.List(items)
    }

    private fun readRecord(): PileRecord {
        if (peek() != '{') fail("a record is an object")
        position++
        var id: String? = null
        var createdAt: Instant? = null
        var ingestedAt: Instant? = null
        var updatedAt: Instant? = null
        var version: HybridTimestamp? = null
        var deleted: Boolean? = null
        var data: PileValue.Object? = null
        skipWhitespace()
        if (peek() == '}') {
            position++
        } else {
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("a field name should start here")
                val name = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                when (name) {
                    "id" -> {
                        if (id != null) fail("a record has the same field twice")
                        id = readTextField()
                    }

                    "createdAt" -> {
                        if (createdAt != null) fail("a record has the same field twice")
                        createdAt = parseTime(readTextField()) ?: fail("'createdAt' is not an RFC 3339 time")
                    }

                    "ingestedAt" -> {
                        if (ingestedAt != null) fail("a record has the same field twice")
                        ingestedAt = parseTime(readTextField()) ?: fail("'ingestedAt' is not an RFC 3339 time")
                    }

                    "updatedAt" -> {
                        if (updatedAt != null) fail("a record has the same field twice")
                        updatedAt = parseTime(readTextField()) ?: fail("'updatedAt' is not an RFC 3339 time")
                    }

                    "version" -> {
                        if (version != null) fail("a record has the same field twice")
                        val start = position
                        version = HybridTimestamp.parseOrNull(readTextField()) ?: fail(
                            "'version' is not a version stamp: 12, 4 and 16 lowercase hex digits with '-' between them, " +
                                "not after the year 9999",
                            start,
                        )
                    }

                    "deleted" -> {
                        if (deleted != null) fail("a record has the same field twice")
                        deleted =
                            when (peek()) {
                                't' -> {
                                    expectWord("true")
                                    true
                                }

                                'f' -> {
                                    expectWord("false")
                                    false
                                }

                                else -> {
                                    fail("'deleted' is true or false")
                                }
                            }
                    }

                    "data" -> {
                        if (data != null) fail("a record has the same field twice")
                        data = readValue() as? PileValue.Object ?: fail("'data' is an object")
                    }

                    else -> {
                        fail("a record has no field of this name")
                    }
                }
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        position++
                    }

                    '}' -> {
                        position++
                        break
                    }

                    else -> {
                        fail("',' or '}' should be here")
                    }
                }
            }
        }
        return PileRecord(
            id = id ?: fail("a record needs the field 'id'"),
            data = data ?: fail("a record needs the field 'data'"),
            createdAt = createdAt ?: fail("a record needs the field 'createdAt'"),
            ingestedAt = ingestedAt ?: fail("a record needs the field 'ingestedAt'"),
            updatedAt = updatedAt ?: fail("a record needs the field 'updatedAt'"),
            version = version ?: fail("a record needs the field 'version'"),
            deleted = deleted ?: false,
        )
    }

    private fun readTextField(): String {
        if (peek() != '"') fail("this field is text")
        return readString()
    }

    /** Reads a string that starts at the current position, which holds its opening quote. */
    private fun readString(): String {
        val opening = position
        position++ // "
        val start = position
        var built: StringBuilder? = null
        while (true) {
            if (position >= text.length) fail("a string is not closed")
            val character = text[position]
            when {
                character == '"' -> {
                    val result = built?.toString() ?: text.substring(start, position)
                    position++
                    if (utf8Length(result) < 0) fail("a string holds half of a surrogate pair", opening)
                    return result
                }

                character == '\\' -> {
                    val target = built ?: StringBuilder(text.substring(start, position)).also { built = it }
                    position++
                    if (position >= text.length) fail("a string is not closed")
                    when (text[position]) {
                        '"' -> target.append('"')
                        '\\' -> target.append('\\')
                        '/' -> target.append('/')
                        'b' -> target.append('\b')
                        'f' -> target.append('\u000C')
                        'n' -> target.append('\n')
                        'r' -> target.append('\r')
                        't' -> target.append('\t')
                        'u' -> target.append(readUnicodeEscape())
                        else -> fail("this escape does not exist in JSON")
                    }
                    position++
                }

                character.code < 0x20 -> {
                    fail("a control character must be escaped inside a string")
                }

                else -> {
                    built?.append(character)
                    position++
                }
            }
        }
    }

    /** Reads the four hex digits after `\u`, and leaves the position on the last of them. */
    private fun readUnicodeEscape(): Char {
        if (position + 4 >= text.length) fail("a \\u escape needs four hex digits")
        var code = 0
        repeat(4) {
            position++
            val digit =
                when (val character = text[position]) {
                    in '0'..'9' -> character - '0'
                    in 'a'..'f' -> character - 'a' + 10
                    in 'A'..'F' -> character - 'A' + 10
                    else -> fail("a \\u escape needs four hex digits")
                }
            code = code * 16 + digit
        }
        return code.toChar()
    }

    private fun readNumber(): PileValue {
        val start = position
        if (peek() == '-') position++
        when (peek()) {
            '0' -> position++
            in '1'..'9' -> skipDigits()
            else -> fail("a digit should be here")
        }
        var whole = true
        if (peek() == '.') {
            whole = false
            position++
            if (peek() !in '0'..'9') fail("a digit should follow the decimal point")
            skipDigits()
        }
        if (peek() == 'e' || peek() == 'E') {
            whole = false
            position++
            if (peek() == '+' || peek() == '-') position++
            if (peek() !in '0'..'9') fail("a digit should follow the exponent")
            skipDigits()
        }
        if (position - start > LONGEST_NUMBER) {
            throw LakePileException.LimitExceeded(
                "A number in the JSON text is written with more than $LONGEST_NUMBER characters, at character ${start + 1}.",
            )
        }
        val number = text.substring(start, position)
        if (whole) {
            val value =
                number.toLongOrNull() ?: throw LakePileException.InvalidArgument(
                    "A whole number in the JSON text does not fit in 64 bits, at character ${start + 1}.",
                    "Write it with a fraction or an exponent to store it as a fractional number, or store it as text.",
                )
            return PileValue.Int(value)
        }
        val value = number.toDouble()
        if (value.isInfinite() || value.isNaN()) {
            throw LakePileException.InvalidArgument(
                "A number in the JSON text is too large for a 64-bit fractional number, at character ${start + 1}.",
            )
        }
        return PileValue.Float(value)
    }

    private fun skipDigits() {
        while (position < text.length && text[position] in '0'..'9') position++
    }

    private fun expectWord(word: String) {
        if (!text.startsWith(word, position)) fail("a value cannot start here")
        position += word.length
    }

    private fun expect(character: Char) {
        if (peek() != character) fail("'$character' should be here")
        position++
    }

    /** The character at the current position, or NUL at the end of the text. */
    private fun peek(): Char = if (position < text.length) text[position] else '\u0000'

    private fun skipWhitespace() {
        while (position < text.length) {
            val character = text[position]
            if (character != ' ' && character != '\n' && character != '\r' && character != '\t') return
            position++
        }
    }

    private fun enter() {
        depth++
        if (depth > PileValue.MAX_NESTING_DEPTH) throw nestingTooDeep(position + 1)
    }

    private fun leave() {
        depth--
    }

    /** [at] is where the fault starts. Default: where the reader is. */
    private fun fail(
        reason: String,
        at: Int = position,
    ): Nothing = throw LakePileException.InvalidArgument("The JSON text is not valid at character ${at + 1}: $reason.")

    private fun malformedTime(start: Int): LakePileException =
        LakePileException.InvalidArgument(
            "An object with the key '@time' must have that key only, and its value must be an RFC 3339 time " +
                "such as \"2026-11-22T10:00:00.000Z\". This one starts at character ${start + 1}.",
            "To store a field that is really named '@time', write the key as '@@time'.",
        )
}
