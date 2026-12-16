package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Expr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * Protects how a query text is cut into tokens: every form the language has, where each token
 * starts and ends, and that text which is no token is refused with a fault and never read on.
 */
class DamqlLexerTest {
    private fun kinds(text: String): List<TokenKind> {
        val (tokens, fault) = tokens(text)
        assertNull(fault, "a fault in <$text>: ${fault?.what}")
        return tokens.map { it.kind }
    }

    private fun only(text: String): Token {
        val (tokens, fault) = tokens(text)
        assertNull(fault, "a fault in <$text>: ${fault?.what}")
        assertEquals(2, tokens.size, "one token and the end were expected in <$text>")
        return tokens[0]
    }

    private fun fault(text: String): SyntaxFault {
        val (_, fault) = tokens(text)
        return assertNotNull(fault, "no fault in <$text>")
    }

    @Test
    fun wordsNamesAndParametersAreRead() {
        assertEquals("where", only("where").text)
        assertEquals(TokenKind.Identifier, only("_createdAt2").kind)
        assertEquals("_createdAt2", only("_createdAt2").text)
        assertEquals(TokenKind.QuotedName, only("`my field`").kind)
        assertEquals("my field", only("`my field`").text)
        assertEquals("", only("``").text)
        assertEquals("a`b\\c\nd", only("`a\\`b\\\\c\\nd`").text)
        assertEquals("żółć 😀", only("`żółć 😀`").text)
        assertEquals(TokenKind.Parameter, only(":activity").kind)
        assertEquals("activity", only(":activity").text)
        assertEquals("_p1", only(":_p1").text)
    }

    @Test
    fun aTextIsReadWithTheEscapesOfJson() {
        assertEquals(TokenKind.Text, only("\"run\"").kind)
        assertEquals("run", only("\"run\"").text)
        assertEquals("", only("\"\"").text)
        assertEquals("say \"hi\" \\ / \b \u000C \n \r \t", only("\"say \\\"hi\\\" \\\\ \\/ \\b \\f \\n \\r \\t\"").text)
        assertEquals("A\u00e9\u202e", only("\"\\u0041\\u00e9\\u202E\"").text)
        assertEquals("😀", only("\"\\ud83d\\ude00\"").text)
        assertEquals("żółć 日本語 😀 ` // not a comment", only("\"żółć 日本語 😀 ` // not a comment\"").text)
    }

    @Test
    fun numbersAreWholeOrFractional() {
        assertEquals(TokenKind.Whole, only("0").kind)
        assertEquals("48210", only("48210").text)
        assertEquals("9223372036854775808", only("9223372036854775808").text)
        assertEquals(TokenKind.Fractional, only("8.4").kind)
        assertEquals(8.4, only("8.4").value)
        assertEquals(0.5, only("0.5").value)
        assertEquals(1000.0, only("1e3").value)
        assertEquals(2.5E-7, only("2.5E-7").value)
        assertEquals(100.0, only("1E+2").value)
        assertEquals(1.0E300, only("1.0E300").value)
        assertEquals(4.9E-324, only("4.9E-324").value)
        // A dot that no digit follows is not part of the number.
        assertEquals(listOf(TokenKind.Whole, TokenKind.Dot, TokenKind.Identifier, TokenKind.End), kinds("5.a"))
    }

    @Test
    fun aDurationIsAWholeNumberWithItsUnitAndTheLongestUnitIsTaken() {
        fun duration(text: String): Expr.Duration {
            val token = only(text)
            assertEquals(TokenKind.Duration, token.kind)
            return token.value as Expr.Duration
        }

        assertEquals(Expr.Duration(90, Expr.Duration.Unit.Seconds), duration("90s"))
        assertEquals(Expr.Duration(15, Expr.Duration.Unit.Minutes), duration("15m"))
        assertEquals(Expr.Duration(12, Expr.Duration.Unit.Hours), duration("12h"))
        assertEquals(Expr.Duration(7, Expr.Duration.Unit.Days), duration("7d"))
        assertEquals(Expr.Duration(2, Expr.Duration.Unit.Weeks), duration("2w"))
        assertEquals(Expr.Duration(1, Expr.Duration.Unit.Months), duration("1mo"))
        assertEquals(Expr.Duration(1, Expr.Duration.Unit.Years), duration("1y"))
        assertEquals(Expr.Duration(0, Expr.Duration.Unit.Days), duration("0d"))
        assertEquals(Expr.Duration(Long.MAX_VALUE, Expr.Duration.Unit.Seconds), duration("9223372036854775807s"))
        // 1m then o would be two tokens; 1mo is one.
        assertEquals(listOf(TokenKind.Duration, TokenKind.Plus, TokenKind.Duration, TokenKind.End), kinds("1mo+1m"))
    }

    @Test
    fun aTimeIsALocalTimeOrAPointInTime() {
        fun local(text: String): Expr.LocalTime {
            val token = only(text)
            assertEquals(TokenKind.LocalTime, token.kind)
            return token.value as Expr.LocalTime
        }

        fun point(text: String): Instant {
            val token = only(text)
            assertEquals(TokenKind.Time, token.kind)
            return token.value as Instant
        }

        assertEquals(Expr.LocalTime(2026, 11, 22), local("@2026-11-22"))
        assertEquals(Expr.LocalTime(2024, 2, 29), local("@2024-02-29"))
        assertEquals(Expr.LocalTime(2026, 11, 22, 10, 5, 9), local("@2026-11-22T10:05:09"))
        assertEquals(Expr.LocalTime(2026, 11, 22, 10, 5, 9, 250), local("@2026-11-22T10:05:09.25"))
        assertEquals(Expr.LocalTime(2026, 11, 22, 10, 5, 9, 123), local("@2026-11-22T10:05:09.123456789"))
        assertEquals(Instant.parse("2026-11-22T10:00:00Z"), point("@2026-11-22T10:00:00Z"))
        assertEquals(Instant.parse("2026-11-22T10:00:00.123Z"), point("@2026-11-22T10:00:00.1239Z"))
        assertEquals(Instant.parse("2026-11-22T08:00:00Z"), point("@2026-11-22T10:00:00+02:00"))
        assertEquals(Instant.parse("2026-11-22T15:30:00Z"), point("@2026-11-22T10:00:00-05:30"))
        // What follows a time is not swallowed by it.
        assertEquals(listOf(TokenKind.LocalTime, TokenKind.Minus, TokenKind.Duration, TokenKind.End), kinds("@2026-11-22-1d"))
        assertEquals(listOf(TokenKind.LocalTime, TokenKind.Plus, TokenKind.Duration, TokenKind.End), kinds("@2026-11-22T10:00:00+2h"))
        assertEquals(listOf(TokenKind.LocalTime, TokenKind.RightParenthesis, TokenKind.End), kinds("@2026-11-22)"))
    }

    @Test
    fun everyMarkAndOperatorIsAToken() {
        assertEquals(
            listOf(
                TokenKind.Pipe,
                TokenKind.Comma,
                TokenKind.LeftParenthesis,
                TokenKind.RightParenthesis,
                TokenKind.LeftBracket,
                TokenKind.RightBracket,
                TokenKind.Dot,
                TokenKind.Assign,
                TokenKind.Equal,
                TokenKind.NotEqual,
                TokenKind.Less,
                TokenKind.LessOrEqual,
                TokenKind.Greater,
                TokenKind.GreaterOrEqual,
                TokenKind.EqualIgnoringCase,
                TokenKind.Plus,
                TokenKind.Minus,
                TokenKind.Star,
                TokenKind.Slash,
                TokenKind.Percent,
                TokenKind.End,
            ),
            kinds("| , ( ) [ ] . = == != < <= > >= =~ + - * / %"),
        )
        assertEquals(listOf(TokenKind.Identifier, TokenKind.Equal, TokenKind.Minus, TokenKind.Whole, TokenKind.End), kinds("a==-5"))
        assertEquals(listOf(TokenKind.Identifier, TokenKind.Slash, TokenKind.Identifier, TokenKind.End), kinds("a/b"))
    }

    @Test
    fun spaceAndCommentsStandBetweenTokens() {
        assertEquals(listOf(TokenKind.End), kinds(""))
        assertEquals(listOf(TokenKind.End), kinds(" \t\r\n "))
        assertEquals(listOf(TokenKind.End), kinds("// only a comment, with żółć and 😀"))
        assertEquals(
            listOf(TokenKind.Identifier, TokenKind.Identifier, TokenKind.Pipe, TokenKind.Identifier, TokenKind.End),
            kinds("from events // the source\r\n  | // and then\n\tlimit"),
        )
    }

    @Test
    fun everyTokenSaysWhereItStartsAndEnds() {
        val text = "from `my events` | where note == \"😀\" and age >= 7d // done"
        val (tokens, fault) = tokens(text)

        assertNull(fault)
        assertEquals(
            listOf("from", "`my events`", "|", "where", "note", "==", "\"😀\"", "and", "age", ">=", "7d", ""),
            tokens.map { text.substring(it.start, it.end) },
        )
        assertEquals(text.length, tokens.last().start)
    }

    @Test
    fun halfOfASurrogatePairIsRefusedWhereverItStands() {
        val half = "\uD83D"

        assertEquals("Half of a surrogate pair", fault("where a == \"x$half\"").what)
        assertEquals("Half of a surrogate pair", fault("where a == \"\\ud83d\"").what)
        assertEquals("Half of a surrogate pair", fault("where a == \"\\ude00\\ud83d\"").what)
        assertEquals("Half of a surrogate pair", fault("where `x$half` == 1").what)
        assertEquals("Half of a surrogate pair", fault("where a // $half").what)
        assertEquals("Half of a surrogate pair", fault("where $half").what)
        assertEquals("The text is not valid: no character can be half of a surrogate pair.", fault("where $half").hint)
    }

    @Test
    fun outsideTextsNamesAndCommentsAQueryIsAscii() {
        val letter = fault("where żółć == 1")
        assertEquals("syntax_error", letter.code)
        assertEquals("Unexpected character 'ż'", letter.what)
        assertEquals("A name with other characters than letters, digits and '_' is written in backticks: `my name`.", letter.hint)
        assertEquals(6, letter.start)
        assertEquals(7, letter.end)

        assertEquals("Write the text in straight double quotes: \"…\".", fault("where a == “run”").hint)
        assertEquals("Write the text in straight double quotes: \"…\".", fault("where a == ‘run’").hint)
        assertEquals("The space here is not an ordinary one. Write a plain space.", fault("where\u00A0a").hint)
        assertEquals("Unexpected character '?'", fault("where a \u202E== 1").what)
        val emoji = fault("where 😀")
        assertEquals(6, emoji.start)
        assertEquals(8, emoji.end)
    }

    @Test
    fun aCommentCannotHideWhatAQueryIs() {
        val turned = fault("from events // \u202E hidden")
        assertEquals("A mark that changes the direction of text, in a comment", turned.what)
        assertEquals("Take the mark out: it can make a query look different from what it is.", turned.hint)
        assertEquals("A mark that changes the direction of text, in a comment", fault("// \u2066").what)
        assertEquals("A control character in a comment", fault("// \u0007").what)
        assertEquals("A control character in a comment", fault("// \u0000 x").what)
        assertEquals(listOf(TokenKind.End), kinds("// a tab\tis fine"))
    }

    @Test
    fun aCarriageReturnInACommentCannotHideTheRestOfItsLine() {
        // Shown to a person, the text below has two lines. Only a line feed ends a comment, so its second line would be comment.
        val text = "from events // all rows\r| where tenant == :tenant"
        val hidden = fault(text)
        assertEquals("syntax_error", hidden.code)
        assertEquals("A carriage return in a comment", hidden.what)
        assertEquals("Only a line feed ends a comment. Take the carriage return out, or write a line feed directly after it.", hidden.hint)
        assertEquals(text.indexOf('\r'), hidden.start)
        assertEquals(text.indexOf('\r') + 1, hidden.end)
        assertEquals("A carriage return in a comment", fault("// a\r\r\n").what)
        assertEquals("A carriage return in a comment", fault("// a\r ").what)

        // In front of the line feed that ends the comment it is the line end of Windows, and at the end of the text it hides nothing.
        val pipeAndLimit =
            listOf(TokenKind.Identifier, TokenKind.Identifier, TokenKind.Pipe, TokenKind.Identifier, TokenKind.Whole, TokenKind.End)
        assertEquals(pipeAndLimit, kinds("from events // all rows\r\n| limit 5"))
        assertEquals(listOf(TokenKind.Identifier, TokenKind.Identifier, TokenKind.End), kinds("from events // all rows\r"))
        // Outside a comment it stays space.
        assertEquals(pipeAndLimit, kinds("from events\r| limit 5"))
    }

    @Test
    fun aTextOrANameThatIsNotClosedIsRefusedWhereItStarts() {
        val atTheEnd = fault("where note == \"knee")
        assertEquals("The text that starts here is not closed", atTheEnd.what)
        assertEquals("Close it with a double quote, on the same line.", atTheEnd.hint)
        assertEquals(14, atTheEnd.start)
        assertEquals(15, atTheEnd.end)

        val atTheLineBreak = fault("where note == \"knee\n| limit 5")
        assertEquals("The text that starts here is not closed", atTheLineBreak.what)
        assertEquals(14, atTheLineBreak.start)

        val name = fault("where `my field == 1")
        assertEquals("The name that starts here is not closed", name.what)
        assertEquals("Close it with a backtick, on the same line.", name.hint)
        assertEquals(6, name.start)
        assertEquals("The text that starts here is not closed", fault("where a == \"x\\").what)
    }

    @Test
    fun whatCannotStandInATextIsRefused() {
        val control = fault("where a == \"a\u0007b\"")
        assertEquals("A control character in a text", control.what)
        assertEquals("Write it as an escape, such as \\t or \\u0007.", control.hint)
        assertEquals(13, control.start)

        val escape = fault("where a == \"a\\qb\"")
        assertEquals("Unknown escape in a text", escape.what)
        assertEquals("The escapes are \\\" \\\\ \\/ \\b \\f \\n \\r \\t and \\u with four hex digits.", escape.hint)
        assertEquals(13, escape.start)
        assertEquals(15, escape.end)
        val emoji = fault("\"x\\\uD83D\uDE00\"")
        assertEquals("Unknown escape in a text", emoji.what)
        assertEquals(2, emoji.start)
        assertEquals(5, emoji.end, "the whole character is marked, and not half of it")
        assertEquals("Unknown escape in a text", fault("\"\\u12\"").what)
        assertEquals("Unknown escape in a text", fault("\"\\u12g4\"").what)
        assertEquals("Unknown escape in a text", fault("\"\\`\"").what)
        assertEquals("Unknown escape in a name", fault("`\\q`").what)
        assertEquals("A control character in a name", fault("`a\tb`").what)
    }

    @Test
    fun aCharacterThatCouldChangeHowATextIsShownIsReadOnlyAsItsEscape() {
        // What the printer writes as an escape, the reader takes only as an escape, in a text and in a name alike.
        val marks = listOf('\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\u2066', '\u2067', '\u2068', '\u2069')
        val separators = listOf('\u2028', '\u2029')
        val controls = listOf('\u007F', '\u0080', '\u0085', '\u009F')

        for (character in marks + separators + controls) {
            val escape = "\\u" + character.code.toString(16).padStart(4, '0')
            val what =
                when (character) {
                    in marks -> "A mark that changes the direction of text, in a"
                    in separators -> "A line separator in a"
                    else -> "A control character in a"
                }
            val inText = fault("where a == \"x${character}y\"")
            assertEquals("syntax_error", inText.code, escape)
            assertEquals("$what text", inText.what, escape)
            assertEquals("Write it as an escape: $escape.", inText.hint)
            assertEquals(13, inText.start, escape)
            assertEquals(14, inText.end, escape)
            val inName = fault("where `x${character}y` == 1")
            assertEquals("$what name", inName.what, escape)
            assertEquals("Write it as an escape: $escape.", inName.hint)
            assertEquals(8, inName.start, escape)
        }

        // Written as an escape, each is read.
        assertEquals("\u202E\u2066\u2028\u0085\u007F", only("\"\\u202e\\u2066\\u2028\\u0085\\u007f\"").text)
        assertEquals("\u202E", only("`\\u202E`").text)
        // The characters next to them stand as themselves.
        for (character in listOf('~', '\u00A0', '\u2027', '\u202F', '\u2065', '\u206A')) {
            assertEquals("x${character}y", only("\"x${character}y\"").text)
        }
    }

    @Test
    fun aNumberThatIsNotOneIsRefused() {
        assertEquals("A number that starts with 0", fault("007").what)
        assertEquals("Write the number without the zeros in front.", fault("007").hint)
        assertEquals("A number that starts with 0", fault("00.5").what)
        assertEquals("A whole number that does not fit in 64 bits", fault("9223372036854775809").what)
        assertEquals("A whole number that does not fit in 64 bits", fault("99999999999999999999").what)
        assertEquals("A fractional number that is too large", fault("1e999").what)
        assertEquals("A number of more than 1024 characters", fault("1".repeat(1025)).what)
        assertEquals("A number of more than 1024 characters", fault("1." + "0".repeat(1024)).what)
        assertEquals(0, fault("1e999").start)
        assertEquals(5, fault("1e999").end)
    }

    @Test
    fun aNumberWithLettersAfterItIsADurationOrAFault() {
        val minutes = fault("5min")
        assertEquals("Unknown unit 'min' after a number", minutes.what)
        assertEquals("Did you mean the unit 'm'? The units of a duration are s, m, h, d, w, mo and y.", minutes.hint)
        assertEquals(0, minutes.start)
        assertEquals(4, minutes.end)

        assertEquals("Did you mean the unit 'd'? The units of a duration are s, m, h, d, w, mo and y.", fault("7days").hint)
        assertEquals("Did you mean the unit 'w'? The units of a duration are s, m, h, d, w, mo and y.", fault("2weeks").hint)
        assertEquals("Did you mean the unit 'mo'? The units of a duration are s, m, h, d, w, mo and y.", fault("1month").hint)
        assertEquals("Did you mean the unit 'y'? The units of a duration are s, m, h, d, w, mo and y.", fault("1yr").hint)
        assertEquals("Did you mean the unit 'h'? The units of a duration are s, m, h, d, w, mo and y.", fault("3hours").hint)
        assertEquals("Did you mean the unit 's'? The units of a duration are s, m, h, d, w, mo and y.", fault("30sec").hint)
        assertEquals("Units are written in lower case: 'd'.", fault("7D").hint)
        assertEquals("Units are written in lower case: 'mo'.", fault("1MO").hint)
        assertEquals("The units of a duration are s, m, h, d, w, mo and y.", fault("5x").hint)
        assertEquals("The units of a duration are s, m, h, d, w, mo and y.", fault("1mox").hint)
        assertEquals("Unknown unit 'e' after a number", fault("1e").what)
        assertEquals("Unknown unit '_210' after a number", fault("48_210").what)
        assertEquals("A number is written without separators.", fault("48_210").hint)

        val fractional = fault("1.5h")
        assertEquals("A duration with a fraction", fractional.what)
        assertEquals("A duration is a whole number and a unit. Use a smaller unit, such as 90m in place of 1.5h.", fractional.hint)
        assertEquals("A duration that does not fit in 64 bits", fault("9223372036854775808s").what)
    }

    @Test
    fun aTimeThatIsNotOneIsRefused() {
        val form = "Write a time as @2026-11-22, @2026-11-22T10:00:00 or @2026-11-22T10:00:00Z."

        for (text in listOf("@", "@2026", "@2026-1-1", "@2026/11/22", "@tomorrow", "@2026-11-22T", "@2026-11-22T10:00", "@2026-11-22T10")) {
            val fault = fault(text)
            assertEquals("This is not a time", fault.what, text)
            assertEquals(form, fault.hint, text)
            assertEquals(0, fault.start, text)
        }
        assertEquals("There is no such date or time of day", fault("@2026-02-30").what)
        assertEquals("There is no such date or time of day", fault("@2026-13-01").what)
        assertEquals("There is no such date or time of day", fault("@2025-02-29").what)
        assertEquals("There is no such date or time of day", fault("@2026-11-22T24:00:00").what)
        assertEquals("There is no such date or time of day", fault("@2026-11-22T10:60:00Z").what)
        assertEquals("There is no such date or time of day", fault("@2026-11-22T10:00:60").what)
        assertEquals("There is no such date or time of day", fault("@2026-11-22T10:00:00+24:00").what)
        assertEquals("There is no such date or time of day", fault("@2026-11-22T10:00:00-02:60").what)
        // An offset without its colon would be a number of milliseconds that is added: 10:00 and one second.
        for (text in listOf(
            "@2026-11-22T10:00:00+1000",
            "@2026-11-22T10:00:00.5-0500",
            "@2026-11-22T10:00:00+10",
            "@2026-11-22T10:00:00+02:",
        )) {
            val fault = fault(text)
            assertEquals("The offset of a time is written with hours, a colon and minutes", fault.what, text)
            assertEquals("Write it as +02:00. To add a number to a time, put spaces around the sign.", fault.hint, text)
            assertEquals(0, fault.start, text)
        }
        assertEquals("T and Z are written in upper case.", fault("@2026-11-22t10:00:00").hint)
        assertEquals("T and Z are written in upper case.", fault("@2026-11-22T10:00:00z").hint)
        assertEquals("This is not a time", fault("@2026-11-22T10:00:00.1234567890").what)
        assertEquals("This is not a time", fault("@2026-11-22x").what)
        assertEquals("A time outside the years 0000 to 9999", fault("@0000-01-01T00:00:00+01:00").what)
        assertEquals("A time outside the years 0000 to 9999", fault("@9999-12-31T23:59:59-01:00").what)
    }

    @Test
    fun aMarkOfAnotherLanguageIsRefusedWithTheOneOfThisLanguage() {
        fun hint(text: String): String? = fault(text).hint

        assertEquals("Unexpected '||'", fault("a || b").what)
        assertEquals("Write 'or'.", hint("a || b"))
        assertEquals("Unexpected '&&'", fault("a && b").what)
        assertEquals("Write 'and'.", hint("a && b"))
        assertEquals("Write 'not', or '!=' for not equal.", hint("!a"))
        assertEquals("Unexpected '<>'", fault("a <> b").what)
        assertEquals("Write '!=' for not equal.", hint("a <> b"))
        assertEquals("A text in single quotes", fault("a == 'run'").what)
        assertEquals("Write the text in double quotes: \"…\".", hint("a == 'run'"))
        assertEquals("A parameter is written with a colon: :name.", hint("a == \$type"))
        assertEquals("A parameter is written with a colon and a name: :name.", hint("a == ?"))
        assertEquals("Stages are separated by '|', and nothing marks the end of a query.", hint("from events;"))
        assertEquals("An object cannot be written in a query. Pass it as a parameter.", hint("a == {"))
        assertEquals("A comment starts with //.", hint("# a comment"))
        assertEquals("A parameter is a colon directly followed by its name: :name.", hint("a == : name"))
        assertEquals("Unexpected ':'", fault("a == :").what)
        assertEquals("Unexpected character '~'", fault("a ~ b").what)
        assertNull(hint("a ~ b"))
        assertEquals("Unexpected character '?'", fault("a \u0007 b").what)
    }

    @Test
    fun nothingIsReadAfterAFault() {
        val lexer = Lexer("a ~ b")

        assertEquals(TokenKind.Identifier, lexer.next()?.kind)
        assertNull(lexer.next())
        assertNull(lexer.next())
        assertEquals(2, lexer.fault?.start)
    }
}
