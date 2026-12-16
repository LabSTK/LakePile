@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.daysInMonth
import dev.labstk.lakepile.isIdentifierPart
import dev.labstk.lakepile.isIdentifierStart
import dev.labstk.lakepile.isSafeToPrint
import dev.labstk.lakepile.parseTime
import dev.labstk.lakepile.printable
import dev.labstk.lakepile.utf8Length

internal enum class TokenKind {
    Identifier,
    QuotedName,
    Text,
    Whole,
    Fractional,
    Duration,
    Time,
    LocalTime,
    Parameter,
    Pipe,
    Comma,
    LeftParenthesis,
    RightParenthesis,
    LeftBracket,
    RightBracket,
    Dot,
    Assign,
    Equal,
    NotEqual,
    Less,
    LessOrEqual,
    Greater,
    GreaterOrEqual,
    EqualIgnoringCase,
    Plus,
    Minus,
    Star,
    Slash,
    Percent,
    End,
}

/**
 * One token of a query text, from [start] up to [end], counted as a `String` is indexed.
 *
 * [text] is the name of an identifier, of a quoted name or of a parameter, what a text literal
 * holds, or the digits of a whole number. [value] is the number of a fractional one, the
 * `Instant` of a time with a zone, the `Expr.LocalTime` of one without, or the `Expr.Duration`.
 */
internal class Token(
    val kind: TokenKind,
    val start: Int,
    val end: Int,
    val text: String = "",
    val value: Any? = null,
)

/**
 * Why a text is not a query. [what] is the start of a sentence and never repeats what a text
 * literal, a number or a time holds.
 */
internal class SyntaxFault(
    val code: String,
    val what: String,
    val hint: String?,
    val start: Int,
    val end: Int,
)

/** The longest a number is read: what the reader of JSON allows as well. */
private const val LONGEST_NUMBER = 1024

/** Two to the power of 63: one more than the largest whole number, and allowed only behind a minus. */
private const val LARGEST_WHOLE_DIGITS = "9223372036854775808"

private const val HALF_SURROGATE = "Half of a surrogate pair"
private const val HALF_SURROGATE_HINT = "The text is not valid: no character can be half of a surrogate pair."
private const val CARRIAGE_RETURN_HINT =
    "Only a line feed ends a comment. Take the carriage return out, or write a line feed directly after it."
private const val UNITS_HINT = "The units of a duration are s, m, h, d, w, mo and y."
private const val TIME_HINT = "Write a time as @2026-11-22, @2026-11-22T10:00:00 or @2026-11-22T10:00:00Z."
private const val DATE_LENGTH = 10
private const val TIME_OF_DAY_LENGTH = 8
private const val OFFSET_LENGTH = 6
private const val MOST_FRACTION_DIGITS = 9

private val UNITS: Map<String, Expr.Duration.Unit> =
    Expr.Duration.Unit.entries
        .associateBy { it.symbol }

/** What people write for a unit in other places, and the unit they mean. */
private val UNIT_WORDS: Map<String, String> =
    mapOf(
        "sec" to "s",
        "secs" to "s",
        "second" to "s",
        "seconds" to "s",
        "min" to "m",
        "mins" to "m",
        "minute" to "m",
        "minutes" to "m",
        "hr" to "h",
        "hrs" to "h",
        "hour" to "h",
        "hours" to "h",
        "day" to "d",
        "days" to "d",
        "wk" to "w",
        "wks" to "w",
        "week" to "w",
        "weeks" to "w",
        "mon" to "mo",
        "month" to "mo",
        "months" to "mo",
        "yr" to "y",
        "yrs" to "y",
        "year" to "y",
        "years" to "y",
    )

/**
 * Cuts a query text into tokens, one at each call of [next]. It reads the text once, from left
 * to right, and stops for good at the first thing that is no token.
 */
internal class Lexer(
    private val text: String,
) {
    var fault: SyntaxFault? = null
        private set

    private var position = 0

    /** The next token, the `End` token once the text is used up, or `null` at a fault, which [fault] then holds. */
    fun next(): Token? {
        if (fault != null || !skipSpaceAndComments()) return null
        val start = position
        if (start >= text.length) return Token(TokenKind.End, start, start)
        val character = text[start]
        return when {
            isIdentifierStart(character) -> identifier(start)
            character in '0'..'9' -> number(start)
            character == '"' || character == '`' -> quoted(start, character)
            character == '@' -> time(start)
            character == ':' -> parameter(start)
            else -> mark(start, character)
        }
    }

    private fun fail(
        what: String,
        hint: String?,
        start: Int,
        end: Int,
    ): Token? {
        fault = SyntaxFault("syntax_error", what, hint, start, end)
        return null
    }

    private fun peek(offset: Int): Char? = text.getOrNull(position + offset)

    private fun isDigit(index: Int): Boolean = index < text.length && text[index] in '0'..'9'

    /** Moves past space and comments. Returns `false` at a fault. */
    private fun skipSpaceAndComments(): Boolean {
        while (position < text.length) {
            val character = text[position]
            when {
                character == ' ' || character == '\t' || character == '\n' || character == '\r' -> position++
                character == '/' && peek(1) == '/' -> if (!comment()) return false
                else -> return true
            }
        }
        return true
    }

    /**
     * Moves past a comment, up to the line feed that ends it. A comment may hold any character
     * that cannot make the query look different from what it is.
     *
     * A carriage return is one that can: where a text is shown, it starts a new line, and the
     * comment goes on. It is allowed where nothing follows it that it could hide: directly in
     * front of the line feed that ends the comment, and as the last character of the text.
     */
    private fun comment(): Boolean {
        var index = position + 2
        while (index < text.length && text[index] != '\n') {
            val character = text[index]
            val code = character.code
            when {
                character == '\t' -> {}

                character == '\r' -> {
                    if (index + 1 < text.length && text[index + 1] != '\n') {
                        fail("A carriage return in a comment", CARRIAGE_RETURN_HINT, index, index + 1)
                        return false
                    }
                }

                code < 0x20 || code in 0x7F..0x9F || code == 0x2028 || code == 0x2029 -> {
                    fail("A control character in a comment", "Take it out: only a line feed ends a comment.", index, index + 1)
                    return false
                }

                code in 0x202A..0x202E || code in 0x2066..0x2069 -> {
                    fail(
                        "A mark that changes the direction of text, in a comment",
                        "Take the mark out: it can make a query look different from what it is.",
                        index,
                        index + 1,
                    )
                    return false
                }

                character.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                    index++
                }

                character.isSurrogate() -> {
                    fail(HALF_SURROGATE, HALF_SURROGATE_HINT, index, index + 1)
                    return false
                }
            }
            index++
        }
        position = index
        return true
    }

    private fun identifier(start: Int): Token {
        var index = start + 1
        while (index < text.length && isIdentifierPart(text[index])) index++
        position = index
        return Token(TokenKind.Identifier, start, index, text = text.substring(start, index))
    }

    private fun number(start: Int): Token? {
        var index = start
        while (isDigit(index)) index++
        val wholeEnd = index
        var isFractional = false
        if (index < text.length && text[index] == '.' && isDigit(index + 1)) {
            index++
            while (isDigit(index)) index++
            isFractional = true
        }
        if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
            var exponent = index + 1
            if (exponent < text.length && (text[exponent] == '+' || text[exponent] == '-')) exponent++
            if (isDigit(exponent)) {
                while (isDigit(exponent)) exponent++
                index = exponent
                isFractional = true
            }
        }
        val numberEnd = index
        // Letters directly after the digits are a unit, or a fault. They are never a new token.
        while (index < text.length && isIdentifierPart(text[index])) index++
        position = index
        if (numberEnd - start > LONGEST_NUMBER) {
            return fail("A number of more than $LONGEST_NUMBER characters", null, start, index)
        }
        if (wholeEnd - start > 1 && text[start] == '0') {
            return fail("A number that starts with 0", "Write the number without the zeros in front.", start, index)
        }
        if (index > numberEnd) return duration(start, numberEnd, index, isFractional)
        val digits = text.substring(start, numberEnd)
        if (!isFractional) {
            val fits =
                digits.length < LARGEST_WHOLE_DIGITS.length ||
                    (digits.length == LARGEST_WHOLE_DIGITS.length && digits <= LARGEST_WHOLE_DIGITS)
            if (!fits) {
                return fail(
                    "A whole number that does not fit in 64 bits",
                    "Write it as a fractional number, such as 1.0e19, when it need not be exact.",
                    start,
                    numberEnd,
                )
            }
            return Token(TokenKind.Whole, start, numberEnd, text = digits)
        }
        val value = digits.toDouble()
        if (value.isInfinite() || value.isNaN()) return fail("A fractional number that is too large", null, start, numberEnd)
        return Token(TokenKind.Fractional, start, numberEnd, value = value)
    }

    private fun duration(
        start: Int,
        numberEnd: Int,
        end: Int,
        isFractional: Boolean,
    ): Token? {
        val suffix = text.substring(numberEnd, end)
        val unit = UNITS[suffix]
        if (unit == null) return fail("Unknown unit '${printable(suffix)}' after a number", unitHint(suffix), start, end)
        if (isFractional) {
            return fail(
                "A duration with a fraction",
                "A duration is a whole number and a unit. Use a smaller unit, such as 90m in place of 1.5h.",
                start,
                end,
            )
        }
        val amount =
            text.substring(start, numberEnd).toLongOrNull()
                ?: return fail("A duration that does not fit in 64 bits", null, start, end)
        return Token(TokenKind.Duration, start, end, value = Expr.Duration(amount, unit))
    }

    private fun unitHint(suffix: String): String {
        val lowerCase = suffix.lowercase()
        val meant = UNIT_WORDS[lowerCase]
        return when {
            suffix.startsWith('_') -> "A number is written without separators."
            lowerCase in UNITS -> "Units are written in lower case: '$lowerCase'."
            meant != null -> "Did you mean the unit '$meant'? $UNITS_HINT"
            else -> UNITS_HINT
        }
    }

    /** A text literal between double quotes, or a name between backticks. */
    private fun quoted(
        start: Int,
        quote: Char,
    ): Token? {
        val isName = quote == '`'
        val noun = if (isName) "name" else "text"
        val content = StringBuilder()
        var index = start + 1
        while (true) {
            val character = text.getOrNull(index)
            when {
                character == null || character == '\n' || character == '\r' -> {
                    return unclosed(start, isName)
                }

                character == quote -> {
                    index++
                    break
                }

                character == '\\' -> {
                    val escaped = text.getOrNull(index + 1) ?: return unclosed(start, isName)
                    val decoded =
                        when (escaped) {
                            '"', '\\', '/' -> escaped
                            'b' -> '\b'
                            'f' -> '\u000C'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            '`' -> if (isName) '`' else null
                            'u' -> hexCharacter(index + 2)
                            else -> null
                        }
                    if (decoded == null) {
                        val escapes = if (isName) "\\` \\\" \\\\" else "\\\" \\\\"
                        // A character of two units is marked as a whole, so that nobody cuts the text in the middle of it.
                        val isAPair = escaped.isHighSurrogate() && text.getOrNull(index + 2)?.isLowSurrogate() == true
                        return fail(
                            "Unknown escape in a $noun",
                            "The escapes are $escapes \\/ \\b \\f \\n \\r \\t and \\u with four hex digits.",
                            index,
                            index + if (isAPair) 3 else 2,
                        )
                    }
                    content.append(decoded)
                    index += if (escaped == 'u') 6 else 2
                }

                character.code < 0x20 -> {
                    return fail("A control character in a $noun", "Write it as an escape, such as \\t or \\u0007.", index, index + 1)
                }

                // What the printer writes as an escape is read only as an escape. As itself it could start a new
                // line or turn the text around it, and a mark of direction works on past the closing quote.
                !character.isSurrogate() && !isSafeToPrint(character) -> {
                    return fail(
                        whatCannotStandAsItself(character.code, noun),
                        "Write it as an escape: ${escapeOf(character)}.",
                        index,
                        index + 1,
                    )
                }

                else -> {
                    content.append(character)
                    index++
                }
            }
        }
        position = index
        val value = content.toString()
        if (utf8Length(value) < 0) return fail(HALF_SURROGATE, HALF_SURROGATE_HINT, start, index)
        return Token(if (isName) TokenKind.QuotedName else TokenKind.Text, start, index, text = value)
    }

    private fun whatCannotStandAsItself(
        code: Int,
        noun: String,
    ): String =
        when {
            code == 0x2028 || code == 0x2029 -> "A line separator in a $noun"
            code in 0x202A..0x202E || code in 0x2066..0x2069 -> "A mark that changes the direction of text, in a $noun"
            else -> "A control character in a $noun"
        }

    /** [character] as the escape of a backslash, `u` and four hex digits, as the printer writes it. */
    private fun escapeOf(character: Char): String = "\\u" + character.code.toString(16).padStart(4, '0')

    private fun unclosed(
        start: Int,
        isName: Boolean,
    ): Token? =
        if (isName) {
            fail("The name that starts here is not closed", "Close it with a backtick, on the same line.", start, start + 1)
        } else {
            fail("The text that starts here is not closed", "Close it with a double quote, on the same line.", start, start + 1)
        }

    /** The character that the four hex digits from [index] are the code of, or `null` when they are not four hex digits. */
    private fun hexCharacter(index: Int): Char? {
        if (index + 4 > text.length) return null
        var code = 0
        for (offset in 0 until 4) {
            val digit =
                when (val character = text[index + offset]) {
                    in '0'..'9' -> character - '0'
                    in 'a'..'f' -> character - 'a' + 10
                    in 'A'..'F' -> character - 'A' + 10
                    else -> return null
                }
            code = code * 16 + digit
        }
        return code.toChar()
    }

    /** `@` and a date, with or without a time of day, with or without a zone. */
    private fun time(start: Int): Token? {
        // How far the fault of a malformed time reaches: over everything a time could be made of.
        var reach = start + 1
        while (reach < text.length && (isIdentifierPart(text[reach]) || text[reach] in "-:.+")) reach++

        fun notATime(hint: String = TIME_HINT): Token? = fail("This is not a time", hint, start, reach)

        val date = start + 1
        val year = digits(date, 4)
        val month = digits(date + 5, 2)
        val day = digits(date + 8, 2)
        if (year < 0 || month < 0 || day < 0 || text[date + 4] != '-' || text[date + 7] != '-') return notATime()
        var index = date + DATE_LENGTH
        var hour = 0
        var minute = 0
        var second = 0
        var millisecond = 0
        var hasZone = false
        if (index < text.length && text[index] == 'T') {
            val clock = index + 1
            hour = digits(clock, 2)
            minute = digits(clock + 3, 2)
            second = digits(clock + 6, 2)
            if (hour < 0 || minute < 0 || second < 0 || text[clock + 2] != ':' || text[clock + 5] != ':') return notATime()
            index = clock + TIME_OF_DAY_LENGTH
            if (index < text.length && text[index] == '.') {
                var fractionEnd = index + 1
                while (isDigit(fractionEnd)) fractionEnd++
                val fractionDigits = fractionEnd - index - 1
                if (fractionDigits !in 1..MOST_FRACTION_DIGITS) return notATime()
                // Digits beyond the third are cut off.
                for (place in 0 until 3) {
                    millisecond = millisecond * 10 + if (place < fractionDigits) text[index + 1 + place] - '0' else 0
                }
                index = fractionEnd
            }
            if (index < text.length && text[index] == 'Z') {
                hasZone = true
                index++
            } else if (index < text.length && (text[index] == '+' || text[index] == '-')) {
                val offsetHour = digits(index + 1, 2)
                val offsetMinute = digits(index + 4, 2)
                if (offsetHour >= 0 && offsetMinute >= 0 && text[index + 3] == ':') {
                    if (offsetHour > 23 || offsetMinute > 59) return noSuchTime(start, reach)
                    hasZone = true
                    index += OFFSET_LENGTH
                } else if (isAnOffsetWithoutItsColon(index + 1)) {
                    return fail(
                        "The offset of a time is written with hours, a colon and minutes",
                        "Write it as +02:00. To add a number to a time, put spaces around the sign.",
                        start,
                        endOfDigits(index + 1),
                    )
                }
            }
        }
        if (index < text.length && isIdentifierPart(text[index])) {
            val next = text[index]
            return notATime(if (next == 't' || next == 'z') "T and Z are written in upper case." else TIME_HINT)
        }
        position = index
        if (month !in 1..12 || day !in 1..daysInMonth(year, month) || hour > 23 || minute > 59 || second > 59) {
            return noSuchTime(start, index)
        }
        if (!hasZone) {
            return Token(TokenKind.LocalTime, start, index, value = Expr.LocalTime(year, month, day, hour, minute, second, millisecond))
        }
        val instant =
            parseTime(text.substring(date, index))
                ?: return fail("A time outside the years 0000 to 9999", null, start, index)
        return Token(TokenKind.Time, start, index, value = instant)
    }

    /**
     * Whether what starts at [index], directly after a time of day and a sign, was meant as an offset:
     * two or four digits and no unit. Read as the grammar has it, it would be a number of milliseconds.
     */
    private fun isAnOffsetWithoutItsColon(index: Int): Boolean {
        val end = endOfDigits(index)
        if (end - index != 2 && end - index != 4) return false
        return end >= text.length || !(isIdentifierPart(text[end]) || text[end] == '.')
    }

    private fun endOfDigits(index: Int): Int {
        var end = index
        while (isDigit(end)) end++
        return end
    }

    private fun noSuchTime(
        start: Int,
        end: Int,
    ): Token? =
        fail(
            "There is no such date or time of day",
            "The month is 01 to 12, and the day must exist in it. The hour is at most 23, minute and second at most 59.",
            start,
            end,
        )

    /** The number that [count] digits from [index] write, or -1 when one of them is no digit or the text ends first. */
    private fun digits(
        index: Int,
        count: Int,
    ): Int {
        if (index + count > text.length) return -1
        var number = 0
        for (offset in 0 until count) {
            val character = text[index + offset]
            if (character !in '0'..'9') return -1
            number = number * 10 + (character - '0')
        }
        return number
    }

    private fun parameter(start: Int): Token? {
        var index = start + 1
        if (index >= text.length || !isIdentifierStart(text[index])) {
            position = index
            return fail("Unexpected ':'", "A parameter is a colon directly followed by its name: :name.", start, start + 1)
        }
        while (index < text.length && isIdentifierPart(text[index])) index++
        position = index
        return Token(TokenKind.Parameter, start, index, text = text.substring(start + 1, index))
    }

    private fun mark(
        start: Int,
        character: Char,
    ): Token? {
        val next = peek(1)
        val kind =
            when (character) {
                '|' -> {
                    if (next == '|') return unexpected(start, 2, "Write 'or'.") else TokenKind.Pipe
                }

                ',' -> {
                    TokenKind.Comma
                }

                '(' -> {
                    TokenKind.LeftParenthesis
                }

                ')' -> {
                    TokenKind.RightParenthesis
                }

                '[' -> {
                    TokenKind.LeftBracket
                }

                ']' -> {
                    TokenKind.RightBracket
                }

                '.' -> {
                    TokenKind.Dot
                }

                '+' -> {
                    TokenKind.Plus
                }

                '-' -> {
                    TokenKind.Minus
                }

                '*' -> {
                    TokenKind.Star
                }

                '/' -> {
                    TokenKind.Slash
                }

                '%' -> {
                    TokenKind.Percent
                }

                '=' -> {
                    return two(start, next, '=', TokenKind.Equal, '~', TokenKind.EqualIgnoringCase, TokenKind.Assign)
                }

                '>' -> {
                    return two(start, next, '=', TokenKind.GreaterOrEqual, null, null, TokenKind.Greater)
                }

                '<' -> {
                    if (next == '>') return unexpected(start, 2, "Write '!=' for not equal.")
                    return two(start, next, '=', TokenKind.LessOrEqual, null, null, TokenKind.Less)
                }

                '!' -> {
                    if (next == '=') return token(TokenKind.NotEqual, start, 2)
                    return unexpected(start, 1, "Write 'not', or '!=' for not equal.")
                }

                '&' -> {
                    return unexpected(start, if (next == '&') 2 else 1, "Write 'and'.")
                }

                '\'' -> {
                    return fail("A text in single quotes", "Write the text in double quotes: \"…\".", start, start + 1)
                }

                '$' -> {
                    return unexpected(start, 1, "A parameter is written with a colon: :name.")
                }

                '?' -> {
                    return unexpected(start, 1, "A parameter is written with a colon and a name: :name.")
                }

                ';' -> {
                    return unexpected(start, 1, "Stages are separated by '|', and nothing marks the end of a query.")
                }

                '{', '}' -> {
                    return unexpected(start, 1, "An object cannot be written in a query. Pass it as a parameter.")
                }

                '#' -> {
                    return unexpected(start, 1, "A comment starts with //.")
                }

                else -> {
                    return unknownCharacter(start, character)
                }
            }
        return token(kind, start, 1)
    }

    private fun token(
        kind: TokenKind,
        start: Int,
        length: Int,
    ): Token {
        position = start + length
        return Token(kind, start, start + length)
    }

    /** A mark of one character, or of two when [next] is [second] or [third]. */
    private fun two(
        start: Int,
        next: Char?,
        second: Char,
        withSecond: TokenKind,
        third: Char?,
        withThird: TokenKind?,
        alone: TokenKind,
    ): Token =
        when {
            next == second -> token(withSecond, start, 2)
            third != null && withThird != null && next == third -> token(withThird, start, 2)
            else -> token(alone, start, 1)
        }

    private fun unexpected(
        start: Int,
        length: Int,
        hint: String,
    ): Token? = fail("Unexpected '${text.substring(start, start + length)}'", hint, start, start + length)

    private fun unknownCharacter(
        start: Int,
        character: Char,
    ): Token? {
        val isPair = character.isHighSurrogate() && start + 1 < text.length && text[start + 1].isLowSurrogate()
        if (character.isSurrogate() && !isPair) return fail(HALF_SURROGATE, HALF_SURROGATE_HINT, start, start + 1)
        val end = if (isPair) start + 2 else start + 1
        val code = character.code
        val hint =
            when {
                code < 0x80 -> {
                    null
                }

                code in 0x2018..0x201F || code == 0xAB || code == 0xBB -> {
                    "Write the text in straight double quotes: \"…\"."
                }

                code == 0xA0 || code in 0x2000..0x200B || code == 0x202F || code == 0x3000 || code == 0xFEFF -> {
                    "The space here is not an ordinary one. Write a plain space."
                }

                else -> {
                    "A name with other characters than letters, digits and '_' is written in backticks: `my name`."
                }
            }
        return fail("Unexpected character '${printable(text.substring(start, end))}'", hint, start, end)
    }
}

/** All tokens of [text] up to and with its `End`, or up to the first fault. */
internal fun tokens(text: String): Pair<List<Token>, SyntaxFault?> {
    val lexer = Lexer(text)
    val tokens = ArrayList<Token>()
    while (true) {
        val token = lexer.next() ?: return tokens to lexer.fault
        tokens.add(token)
        if (token.kind == TokenKind.End) return tokens to null
    }
}
