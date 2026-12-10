package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Diagnostic
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects the words of the messages for the mistakes people make most: each says what was
 * found, where, and what to write. A change to one of these texts is a change to what a person
 * reads when a query is wrong, and has to be made on purpose.
 */
class DamqlMessagesTest {
    private fun first(text: String): Diagnostic = DamQL.parse(text).diagnostics.first()

    private fun check(
        text: String,
        code: String,
        message: String,
        hint: String?,
    ) {
        val diagnostic = first(text)
        assertEquals(code, diagnostic.code, text)
        assertEquals(message, diagnostic.message, text)
        assertEquals(hint, diagnostic.hint, text)
        assertEquals(1, DamQL.parse(text).diagnostics.size, text)
    }

    @Test
    fun oneEqualsSignWhereTwoAreMeant() =
        check(
            "from events | where type = \"run\"",
            "syntax_error",
            "Unexpected '=' in the where stage, at line 1, column 26.",
            "Write '==' to compare two values.",
        )

    @Test
    fun theAndOfAnotherLanguage() =
        check(
            "from events | where a == 1 && b == 2",
            "syntax_error",
            "Unexpected '&&' in the where stage, at line 1, column 28.",
            "Write 'and'.",
        )

    @Test
    fun theOrOfAnotherLanguage() =
        check(
            "from events | where a == 1 || b == 2",
            "syntax_error",
            "Unexpected '||' in the where stage, at line 1, column 28.",
            "Write 'or'.",
        )

    @Test
    fun theNotOfAnotherLanguage() =
        check(
            "from events | where !done",
            "syntax_error",
            "Unexpected '!' in the where stage, at line 1, column 21.",
            "Write 'not', or '!=' for not equal.",
        )

    @Test
    fun aTextInSingleQuotes() =
        check(
            "from events | where type == 'run'",
            "syntax_error",
            "A text in single quotes in the where stage, at line 1, column 29.",
            "Write the text in double quotes: \"…\".",
        )

    @Test
    fun aTextThatIsNotClosedAndTheMessageDoesNotRepeatIt() =
        check(
            "from events | where email == \"anna@example.org",
            "syntax_error",
            "The text that starts here is not closed in the where stage, at line 1, column 30.",
            "Close it with a double quote, on the same line.",
        )

    @Test
    fun aMarkThatTurnsTheTextAroundWrittenAsItselfInAText() =
        check(
            "from accounts | where role == \"user\u202E\" and tenant == :tenant",
            "syntax_error",
            "A mark that changes the direction of text, in a text in the where stage, at line 1, column 36.",
            "Write it as an escape: \\u202e.",
        )

    @Test
    fun aParameterWithADollarSign() =
        check(
            "from events | where type == \$type",
            "syntax_error",
            "Unexpected '\$' in the where stage, at line 1, column 29.",
            "A parameter is written with a colon: :name.",
        )

    @Test
    fun aStageWithoutItsPipe() =
        check(
            "from events where type == \"run\"",
            "syntax_error",
            "Unexpected 'where', at line 1, column 13.",
            "Put '|' in front of each stage: from events | where a == 1.",
        )

    @Test
    fun aStageByItsNameInAnotherLanguage() {
        check(
            "from events | filter type == \"run\"",
            "unknown_stage",
            "Unknown stage 'filter', at line 1, column 15.",
            "Did you mean 'where'?",
        )
        check("from events | order by a", "unknown_stage", "Unknown stage 'order', at line 1, column 15.", "Did you mean 'sort'?")
        check("from events | take 5", "unknown_stage", "Unknown stage 'take', at line 1, column 15.", "Did you mean 'limit'?")
        check("from events | group by a", "unknown_stage", "Unknown stage 'group', at line 1, column 15.", "Did you mean 'summarize'?")
    }

    @Test
    fun aMisspelledStage() {
        check("from events | wher type == \"run\"", "unknown_stage", "Unknown stage 'wher', at line 1, column 15.", "Did you mean 'where'?")
        check(
            "from events | sumarize count()",
            "unknown_stage",
            "Unknown stage 'sumarize', at line 1, column 15.",
            "Did you mean 'summarize'?",
        )
        check(
            "from events | frobnicate",
            "unknown_stage",
            "Unknown stage 'frobnicate', at line 1, column 15.",
            "The stages are where, extend, project, summarize, sort, limit and distinct.",
        )
    }

    @Test
    fun aQueryWrittenAsSql() =
        check(
            "select * from events where type = 'run'",
            "unknown_stage",
            "Unknown stage 'select', at line 1, column 1.",
            "A query starts with its collection and reads on in stages: from events | where a == 1 | project a.",
        )

    @Test
    fun aCollectionWithoutFromInFrontOfIt() =
        check(
            "events | where type == \"run\"",
            "unknown_stage",
            "Unknown stage 'events', at line 1, column 1.",
            "A query starts with from: from events | where a == 1.",
        )

    @Test
    fun aMisspelledFunction() =
        check(
            "from workouts\n| where activity == \"run\"\n| summarize runs = count() by week = bukcet(_createdAt, 1w)",
            "unknown_function",
            "Unknown function 'bukcet' in the summarize stage, at line 3, column 38.",
            "Did you mean 'bucket'?",
        )

    @Test
    fun anAggregateInAWhere() =
        check(
            "from events | where count() > 1",
            "misplaced_aggregate",
            "Misplaced aggregate function 'count' in the where stage, at line 1, column 21.",
            "An aggregate is written directly after summarize: summarize total = count(). Use its column in the stages that follow.",
        )

    @Test
    fun arithmeticWithAggregatesInsideSummarize() =
        check(
            "from events | summarize share = sum(a) / count()",
            "syntax_error",
            "Unexpected '/' in the summarize stage, at line 1, column 40.",
            "An aggregate stands alone in summarize. Name it and compute with its column in a later stage: " +
                "summarize total = sum(a) | extend half = total / 2.",
        )

    @Test
    fun aParenthesisThatIsNotClosed() =
        check(
            "from events | where (a == 1 or b == 2",
            "syntax_error",
            "Unexpected end of the query in the where stage, at line 1, column 38.",
            "Expected ')'.",
        )

    @Test
    fun aCommaWithNothingAfterIt() =
        check(
            "from events | project a, b,",
            "syntax_error",
            "Unexpected end of the query in the project stage, at line 1, column 28.",
            "Expected another column.",
        )

    @Test
    fun aDurationWithAUnitOfAnotherLanguage() =
        check(
            "from events | where age > 5min",
            "syntax_error",
            "Unknown unit 'min' after a number in the where stage, at line 1, column 27.",
            "Did you mean the unit 'm'? The units of a duration are s, m, h, d, w, mo and y.",
        )

    @Test
    fun aTimeWithoutItsSeconds() =
        check(
            "from events | where happenedAt >= @2026-11-22T10:00",
            "syntax_error",
            "This is not a time in the where stage, at line 1, column 35.",
            "Write a time as @2026-11-22, @2026-11-22T10:00:00 or @2026-11-22T10:00:00Z.",
        )

    @Test
    fun aComparisonWithNullInTheWordsOfSql() =
        check(
            "from events | where note is null",
            "syntax_error",
            "Unexpected 'is' in the where stage, at line 1, column 26.",
            "Compare with '==': a == null.",
        )

    @Test
    fun aRegularExpression() =
        check(
            "from events | where note matches \"kn.*\"",
            "syntax_error",
            "Unexpected 'matches' in the where stage, at line 1, column 26.",
            "DamQL has no regular expressions. Use like with * and ?, or contains, startsWith and endsWith.",
        )

    @Test
    fun aRangeInTheWordsOfSql() =
        check(
            "from events | where age between 1 and 5",
            "syntax_error",
            "Unexpected 'between' in the where stage, at line 1, column 25.",
            "Write both bounds: a >= 1 and a <= 5.",
        )

    @Test
    fun notInTheMiddleOfAComparison() =
        check(
            "from events | where type not in [\"run\"]",
            "syntax_error",
            "Unexpected 'not' in the where stage, at line 1, column 26.",
            "Write not in front of the comparison: not (a in [1, 2]).",
        )

    @Test
    fun aColumnNamedInTheWordsOfSql() =
        check(
            "from events | project a + b as total",
            "syntax_error",
            "Unexpected 'as' in the project stage, at line 1, column 29.",
            "A column is named in front: total = a + b.",
        )

    @Test
    fun aLimitFromAParameter() =
        check(
            "from events | limit :pageSize",
            "syntax_error",
            "Unexpected parameter ':pageSize' in the limit stage, at line 1, column 21.",
            "The count and the offset of limit are written as numbers. Neither can be a parameter.",
        )

    @Test
    fun aListMadeOfFields() =
        check(
            "from events | where type in [a, b]",
            "syntax_error",
            "Unexpected 'a' in the where stage, at line 1, column 30.",
            "A list holds values that are written out. Pass a list that is made when the query runs as one parameter: type in :types.",
        )

    @Test
    fun aListWrittenInParentheses() =
        check(
            "from events | where type in (1, 2, 3)",
            "syntax_error",
            "Unexpected ',' in the where stage, at line 1, column 31.",
            "A list is written in brackets: type in [1, 2, 3].",
        )

    @Test
    fun sortWithTheByOfAnotherLanguage() =
        check(
            "from events | sort by happenedAt desc",
            "syntax_error",
            "Unexpected 'by' in the sort stage, at line 1, column 20.",
            "sort takes its keys directly, without by: sort happenedAt desc.",
        )

    @Test
    fun countWithAStar() =
        check(
            "from events | summarize count(*)",
            "syntax_error",
            "Unexpected '*' in the summarize stage, at line 1, column 31.",
            "count() counts the rows. There is no '*' that stands for every column.",
        )

    @Test
    fun aWordOperatorWrittenAsAFunction() =
        check(
            "from events | where contains(note, \"knee\")",
            "syntax_error",
            "Unexpected '(' in the where stage, at line 1, column 29.",
            "'contains' is written between its operands: a contains b.",
        )

    @Test
    fun aVersionOfTheLanguage() =
        check(
            "set damql = 2\nfrom events",
            "unknown_option",
            "The option 'damql' cannot be set yet, at line 1, column 5.",
            "It is kept for a later version of the language. Leave the line out.",
        )

    @Test
    fun aColumnThatNeedsAName() =
        check(
            "from events | project a, minutes / kilometers",
            "unnamed_column",
            "Unnamed column in the project stage, at line 1, column 26.",
            "Its name cannot be made from its expression. Write a name in front of it: total = a + b.",
        )

    @Test
    fun twoAggregatesThatGetTheSameName() =
        check(
            "from events | summarize sum(a + 1), sum(b + 1)",
            "duplicate_column",
            "Two columns are named 'sum' in the summarize stage, at line 1, column 37.",
            "Give one of them another name: total = sum(a).",
        )

    @Test
    fun noDiagnosticRepeatsWhatATextANumberOrATimeOfTheQueryHolds() {
        val texts =
            listOf(
                "from events | where email == \"SECRET@example.org",
                "from events | where email == \"SECRET\" name == 1",
                "from events | where email = \"SECRET\"",
                "from events | where pin == 4242424242 4242424242",
                "from events | where pin == 4242424242min",
                "from events | where pin == 042424242",
                "from events | where pin == 4242424242424242424242",
                "from events | where at == @4242-42-42",
                "from events | where at == @4242-11-22T10:00",
                "from events | where a in [\"SECRET\", b]",
                "from events | where lower(\"SECRET\", 4242424242) == 1",
                "from events | where bukcet(\"SECRET\", 4242424242) == 1",
                "from events | where count(\"SECRET\") > 4242424242",
                "from events | project \"SECRET\", 4242424242",
                "from events | project a = \"SECRET\", a = 4242424242",
                "from events | limit 4242424242 offset \"SECRET\"",
                "from \"SECRET\"",
                "set timeZone = \"SECRET\" from",
                "from events | where a == 'SECRET'",
            )

        for (text in texts) {
            val diagnostics = DamQL.parse(text, dev.labstk.lakepile.queryParamsOf("p" to "SECRET")).diagnostics
            assertEquals(true, diagnostics.isNotEmpty(), text)
            for (diagnostic in diagnostics) {
                val words = diagnostic.message + " " + diagnostic.hint
                assertEquals(false, "SECRET" in words || "4242" in words, "$text gave <$words>")
            }
        }
    }
}
