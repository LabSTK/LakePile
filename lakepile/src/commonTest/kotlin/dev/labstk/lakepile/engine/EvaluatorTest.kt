package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.queryParamsOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Protects what every operator and function of DamQL gives, as the specification says it
 * (docs/spec/damql.md §6.1, §6.2 and §8): for values of the right kind, for values of the wrong
 * kind, for null and for a field that is missing. The evaluator is the one place where a query
 * has a meaning, so each line here is a rule of the language.
 */
class EvaluatorTest {
    private object Missing

    private val time = Instant.parse("2026-11-22T10:00:00Z")
    private val now = Instant.parse("2026-12-10T12:00:00Z")

    private val row: Row =
        ColumnRow(
            pileObject {
                "int" to 7
                "negative" to -7
                "zero" to 0
                "float" to 2.5
                "text" to "Hello World"
                "word" to "run"
                "empty" to ""
                "yes" to true
                "no" to false
                "nothing" to null
                "time" to time
                "list" to listOf(1, "a", null, 2.0)
                "object" to
                    pileObject {
                        "name" to "river"
                        "deep" to pileObject { "x" to 1 }
                    }
                "big" to Long.MAX_VALUE
                "small" to Long.MIN_VALUE
                "emoji" to "a😀b"
                "padded" to "  x \t\n"
                "accented" to "ÉCOLE"
                "numberText" to "42"
                "floatText" to "-2.5e1"
                "timeText" to "2026-11-22T10:00:00+02:00"
            }.fields,
        )

    private fun compiled(
        text: String,
        params: QueryParams,
        compiler: ExprCompiler = ExprCompiler(params, now),
    ): Compiled {
        val read = DamQL.parseFilter(text, params)
        assertEquals(emptyList(), read.diagnostics, text)
        return compiler.compile(read.expression!!)
    }

    private fun valueOf(
        text: String,
        params: QueryParams = QueryParams.Empty,
    ): PileValue? = compiled(text, params).value(row)

    private infix fun String.gives(expected: Any?) {
        assertEquals(if (expected === Missing) null else PileValue.of(expected), valueOf(this), this)
    }

    private fun String.with(vararg params: Pair<String, Any?>): Pair<String, QueryParams> = this to queryParamsOf(*params)

    private infix fun Pair<String, QueryParams>.gives(expected: Any?) {
        assertEquals(if (expected === Missing) null else PileValue.of(expected), valueOf(first, second), first)
    }

    @Test
    fun aConditionIsTrueOnlyForTheBoolTrue() {
        "yes or no" gives true
        "no or nothing" gives false
        "int or text" gives false
        "no or yes" gives true
        "yes and yes" gives true
        "yes and int" gives false
        "yes and no" gives false
        "nothing and yes" gives false
        "not yes" gives false
        "not no" gives true
        "not nothing" gives true
        "not int" gives true
        "not absent" gives true
        // With one side that is the same for every row, the other decides, and is still no Bool by itself.
        "int and true" gives false
        "true and yes" gives true
        "text or false" gives false
        "false or yes" gives true
        "nothing or true" gives true
    }

    @Test
    fun twoValuesAreEqualWhenTheyStandAtTheSamePlaceInTheOrderAndMissingCountsAsNull() {
        "int == 7" gives true
        "int == 7.0" gives true
        "float == 2.5" gives true
        "zero == -0.0" gives true
        "text == \"Hello World\"" gives true
        "text == \"hello world\"" gives false
        "nothing == null" gives true
        "absent == null" gives true
        "absent == nothing" gives true
        "int == null" gives false
        "int == \"7\"" gives false
        "yes == true" gives true
        "time == @2026-11-22T10:00:00Z" gives true
        "time == @2026-11-22T12:00:00+02:00" gives true
        "list == [1, \"a\", null, 2]" gives true
        "list == [1, \"a\", null]" gives false
        "object == :o".with(
            "o" to
                pileObject {
                    "deep" to pileObject { "x" to 1.0 }
                    "name" to "river"
                },
        ) gives true
        "object == :o".with("o" to pileObject { "name" to "river" }) gives false
        "int != 7" gives false
        "int != 8" gives true
        "absent != null" gives false
        "int != \"7\"" gives true
    }

    @Test
    fun anOrderedComparisonIsTrueOnlyForTwoNumbersTwoTextsOrTwoTimes() {
        "int > 5" gives true
        "int > 7" gives false
        "int >= 7" gives true
        "int < 7.5" gives true
        "float <= 2.5" gives true
        "float < 2" gives false
        "big > 9.2e18" gives true
        "big < 9.3e18" gives true
        "text < \"Hello Xorld\"" gives true
        "text >= \"Hello World\"" gives true
        "word > \"Run\"" gives true
        "time > @2026-01-01T00:00:00Z" gives true
        "time <= :t".with("t" to time) gives true
        "int > \"5\"" gives false
        "text > 5" gives false
        "time > \"2026-01-01T00:00:00Z\"" gives false
        "absent > 5" gives false
        "absent < 5" gives false
        "nothing < 5" gives false
        "nothing >= null" gives false
        "yes > no" gives false
        "list < list" gives false
        "object >= object" gives false
    }

    @Test
    fun equalityWithoutCaseAndTheTextOperatorsTakeTextsOnly() {
        "text =~ \"hello WORLD\"" gives true
        "text =~ \"hello\"" gives false
        "accented =~ \"école\"" gives true
        "int =~ 7" gives false
        "nothing =~ null" gives false
        "text contains \"WORLD\"" gives true
        "text contains \"\"" gives true
        "text contains \"xyz\"" gives false
        "text containsCaseSensitive \"WORLD\"" gives false
        "text containsCaseSensitive \"World\"" gives true
        "text startsWith \"hello\"" gives true
        "text startsWith \"world\"" gives false
        "text startsWithCaseSensitive \"hello\"" gives false
        "text startsWithCaseSensitive \"Hello\"" gives true
        "text endsWith \"WORLD\"" gives true
        "text endsWithCaseSensitive \"WORLD\"" gives false
        "text endsWithCaseSensitive \"World\"" gives true
        "int contains 7" gives false
        "list contains 1" gives false
        "text contains int" gives false
        "absent contains \"a\"" gives false
        "text contains nothing" gives false
    }

    @Test
    fun aTextIsFoundInAnotherInTimeThatDoesNotDependOnWhatTheTwoHold() {
        // The text and the pattern that make a naive search take the product of their lengths.
        val haystack = "a".repeat(200_000)
        val needle = "a".repeat(100_000) + "b"
        "hay contains :needle".with("needle" to needle) gives false
        val found = compiled("hay contains needle", QueryParams.Empty)
        val wide =
            ColumnRow(
                pileObject {
                    "hay" to haystack + "b"
                    "needle" to needle
                }.fields,
            )
        assertEquals(PileValue.Bool(true), found.value(wide))
        val notFound =
            ColumnRow(
                pileObject {
                    "hay" to haystack
                    "needle" to needle
                }.fields,
            )
        assertEquals(PileValue.Bool(false), found.value(notFound))
    }

    @Test
    fun aPatternOfLikeHasAStarForAnyCharactersAndAQuestionMarkForOne() {
        "text like \"hello*\"" gives true
        "text like \"h?llo w*d\"" gives true
        "text like \"hello\"" gives false
        "text like \"*\"" gives true
        "text like \"Hello World*\"" gives true
        "text like \"*o*o*\"" gives true
        "text like \"*x*\"" gives false
        "text like \"???????????\"" gives true
        "text like \"??????????\"" gives false
        "empty like \"*\"" gives true
        "empty like \"\"" gives true
        "empty like \"?\"" gives false
        "emoji like \"a?b\"" gives true
        "emoji like \"a??b\"" gives false
        "text likeCaseSensitive \"hello*\"" gives false
        "text likeCaseSensitive \"Hello*\"" gives true
        "int like \"7\"" gives false
        "text like int" gives false
        "text like \"*World\"" gives true
        "text like \"*Hello\"" gives false
    }

    @Test
    fun aPatternOfLikeLongerThan256CharactersEndsTheQuery() {
        "text like :p".with("p" to "*".repeat(256)) gives true
        "text like :p".with("p" to "😀".repeat(256)) gives false

        val fromAParameter =
            assertFailsWith<LakePileException.LimitExceeded> { valueOf("text like :p", queryParamsOf("p" to "a".repeat(257))) }
        assertEquals("A pattern of like is longer than 256 characters.", fromAParameter.message)
        assertEquals("Use contains to look for a long text, or a shorter pattern.", fromAParameter.hint)

        val fromAField =
            ColumnRow(
                pileObject {
                    "text" to "x"
                    "pattern" to "?".repeat(300)
                }.fields,
            )
        assertFailsWith<LakePileException.LimitExceeded> { compiled("text like pattern", QueryParams.Empty).value(fromAField) }
    }

    @Test
    fun inIsTrueWhenTheListHoldsAnEqualValue() {
        "int in [1, 7]" gives true
        "int in [1, 2]" gives false
        "int in [7.0]" gives true
        "nothing in [null]" gives true
        "absent in [null]" gives true
        "int in []" gives false
        "int in int" gives false
        "word in :words".with("words" to listOf("walk", "run")) gives true
        "1 in list" gives true
        "2 in list" gives true
    }

    @Test
    fun arithmeticTakesNumbersAndGivesNullForEverythingElse() {
        "int + 1" gives 8
        "int + 0.5" gives 7.5
        "int - 10" gives -3
        "int * 2" gives 14
        "float * 2" gives 5.0
        "int / 2" gives 3.5
        "8 / 2" gives 4.0
        "int % 4" gives 3
        "negative % 3" gives -1
        "7.5 % 2" gives 1.5
        "-int" gives -7
        "-float" gives -2.5
        "-negative" gives 7
        "text + 1" gives null
        "nothing + 1" gives null
        "absent + 1" gives null
        "yes + 1" gives null
        "list * 2" gives null
        "-text" gives null
    }

    @Test
    fun aResultThatNoNumberCanHoldIsNull() {
        "int / 0" gives null
        "int / 0.0" gives null
        "int % 0" gives null
        "float % 0" gives null
        "big + 1" gives null
        "small - 1" gives null
        "big * 2" gives null
        "small * -1" gives null
        "-small" gives null
        "1e308 * 10" gives null
        "big - -1" gives null
        "big + 0" gives Long.MAX_VALUE
        "small % -1" gives 0
    }

    @Test
    fun timesAreSubtractedAndMovedByMilliseconds() {
        "time - @2026-11-22T09:00:00Z" gives 3_600_000
        "time + 1000" gives Instant.parse("2026-11-22T10:00:01Z")
        "1000 + time" gives Instant.parse("2026-11-22T10:00:01Z")
        "time - 1000" gives Instant.parse("2026-11-22T09:59:59Z")
        "time + 1.5" gives null
        "time * 2" gives null
        "1000 - time" gives null
        "time + time" gives null
        "time / 2" gives null
        "time + 9223372036854775807" gives null
        "@9999-12-31T23:59:59Z + 1d" gives null
        "@0000-01-01T00:00:00Z - 1" gives null
    }

    @Test
    fun aDurationWithAFixedUnitIsTheNumberOfItsMilliseconds() {
        "90s" gives 90_000
        "15m" gives 900_000
        "12h" gives 43_200_000
        "1d" gives 86_400_000
        "2w" gives 1_209_600_000
        "0d" gives 0
        "(time - @2026-11-21T10:00:00Z) / 1d" gives 1.0
        "time - 1d" gives Instant.parse("2026-11-21T10:00:00Z")
        "time > :start - 7d".with("start" to time) gives true
        "9223372036854775807w" gives null
    }

    @Test
    fun onlyExistsAndTypeOfTellMissingFromNullAndIfGivesNullForAMissingValue() {
        "exists(int)" gives true
        "exists(nothing)" gives true
        "exists(absent)" gives false
        "exists(object.name)" gives true
        "exists(object.nope)" gives false
        "if(yes, 1, 2)" gives 1
        "if(no, 1, 2)" gives 2
        "if(nothing, 1, 2)" gives 2
        "if(int, 1, 2)" gives 2
        "if(absent, 1, 2)" gives 2
        // What if chooses is an argument like any other: a missing one counts as null.
        "if(yes, absent, 2)" gives null
        "if(no, 2, absent)" gives null
        "typeOf(if(yes, absent, 2))" gives "null"
        "exists(if(yes, absent, 2))" gives true
        "typeOf(nothing)" gives "null"
        "typeOf(yes)" gives "bool"
        "typeOf(int)" gives "int"
        "typeOf(float)" gives "float"
        "typeOf(text)" gives "text"
        "typeOf(time)" gives "time"
        "typeOf(list)" gives "list"
        "typeOf(object)" gives "object"
        "typeOf(absent)" gives "missing"
        "typeOf(1d)" gives "int"
    }

    @Test
    fun theFunctionsOfTextCountCharactersAndTakeTextsOnly() {
        "lower(text)" gives "hello world"
        "upper(text)" gives "HELLO WORLD"
        "lower(accented)" gives "école"
        "lower(int)" gives null
        "upper(absent)" gives null
        "trim(padded)" gives "x"
        "trim(text)" gives "Hello World"
        "trim(:p)".with("p" to "${Char(0x00A0)}x${Char(0x3000)}") gives "x"
        "trim(int)" gives null
        "len(text)" gives 11
        "len(emoji)" gives 3
        "len(empty)" gives 0
        "len(list)" gives 4
        "len(object)" gives null
        "len(int)" gives null
        "len(absent)" gives null
        "concat(word, \"-\", word)" gives "run-run"
        "concat(word, int)" gives null
        "concat(word, nothing)" gives null
        "substr(text, 6)" gives "World"
        "substr(text, 0, 5)" gives "Hello"
        "substr(text, 6, 100)" gives "World"
        "substr(text, 11)" gives ""
        "substr(text, 50)" gives ""
        "substr(text, 3, 0)" gives ""
        "substr(text, -1)" gives null
        "substr(text, 0, -1)" gives null
        "substr(text, 1.0)" gives null
        "substr(emoji, 1, 1)" gives "😀"
        "substr(emoji, 2)" gives "b"
        "substr(int, 0)" gives null
        "substr(text, 9223372036854775807)" gives ""
    }

    @Test
    fun theFunctionsOfNumbersGiveWholeNumbersAsInt() {
        "abs(negative)" gives 7
        "abs(-2.5)" gives 2.5
        "abs(small)" gives null
        "abs(text)" gives null
        "floor(2.5)" gives 2
        "floor(-2.5)" gives -3
        "ceil(2.5)" gives 3
        "ceil(-2.5)" gives -2
        "floor(int)" gives 7
        "ceil(int)" gives 7
        "floor(1e19)" gives null
        "ceil(text)" gives null
        "round(2.5)" gives 3
        "round(-2.5)" gives -3
        "round(2.4)" gives 2
        "round(-2.6)" gives -3
        "round(0.49999999999999994)" gives 0
        // The largest number below a half goes to 0 on both sides of 0.
        "round(-0.49999999999999994)" gives 0
        "round(-0.049999999999999996, 1)" gives 0.0
        "round(0.049999999999999996, 1)" gives 0.0
        "round(-0.4)" gives 0
        "round(-0.5)" gives -1
        "round(-3.5)" gives -4
        "round(-3.4, 0)" gives -3.0
        "round(int)" gives 7
        "round(-1e19)" gives null
        "round(text)" gives null
        "round(2.675, 2)" gives 2.68
        // Each step is in floating point: 1.005 times 100 is a little less than 100.5.
        "round(1.005, 2)" gives 1.0
        "round(1234.5678, 2)" gives 1234.57
        "round(2.5, 0)" gives 3.0
        "round(-0.125, 2)" gives -0.13
        "round(int, 2)" gives 7
        "round(2.5, 15)" gives 2.5
        "round(2.5, 16)" gives null
        "round(2.5, -1)" gives null
        "round(2.5, 1.0)" gives null
        "round(1e300, 15)" gives null
    }

    @Test
    fun toIntToFloatAndTimeTurnWhatCanBeTurnedAndGiveNullForTheRest() {
        "toInt(int)" gives 7
        "toInt(3.9)" gives 3
        "toInt(-3.9)" gives -3
        "toInt(numberText)" gives 42
        "toInt(\"-42\")" gives -42
        "toInt(\"0\")" gives 0
        "toInt(\"042\")" gives null
        "toInt(\"4.2\")" gives null
        "toInt(\"\")" gives null
        "toInt(\"-\")" gives null
        "toInt(\"+4\")" gives null
        "toInt(\"9223372036854775807\")" gives Long.MAX_VALUE
        "toInt(\"9223372036854775808\")" gives null
        "toInt(\"-9223372036854775808\")" gives Long.MIN_VALUE
        "toInt(1e19)" gives null
        "toInt(time)" gives time.toEpochMilliseconds()
        "toInt(yes)" gives null
        "toInt(nothing)" gives null
        "toFloat(int)" gives 7.0
        "toFloat(float)" gives 2.5
        "toFloat(floatText)" gives -25.0
        "toFloat(numberText)" gives 42.0
        "toFloat(\"1.5E-2\")" gives 0.015
        "toFloat(\"1e999\")" gives null
        "toFloat(\"abc\")" gives null
        "toFloat(\".5\")" gives null
        "toFloat(\"5.\")" gives null
        "toFloat(\"05\")" gives null
        "toFloat(\"NaN\")" gives null
        "toFloat(yes)" gives null
        "now()" gives now
        "time(time)" gives time
        "time(timeText)" gives Instant.parse("2026-11-22T08:00:00Z")
        "time(\"2026-11-22\")" gives null
        "time(\"2026-11-22T10:00:00\")" gives null
        "time(\"nope\")" gives null
        "time(0)" gives Instant.parse("1970-01-01T00:00:00Z")
        "time(toInt(time))" gives time
        "time(1.5)" gives null
        "time(253402300800000)" gives null
        "time(nothing)" gives null
        "has(list, 1)" gives true
        "has(list, 2)" gives true
        "has(list, null)" gives true
        "has(list, \"b\")" gives false
        "has(text, \"H\")" gives false
        "has(absent, 1)" gives false
    }

    @Test
    fun aPathLeadsIntoObjectsAndListsAndIsMissingEverywhereElse() {
        "object.name" gives "river"
        "object.deep.x" gives 1
        "object.nope" gives Missing
        "object.deep.nope.further" gives Missing
        "list[0]" gives 1
        "list[2]" gives null
        "list[9]" gives Missing
        "text.name" gives Missing
        "object[0]" gives Missing
        "list.name" gives Missing
        "absent" gives Missing
        "nothing" gives null
    }

    @Test
    fun aFunctionWithoutAMeaningFailsAndIsNotTakenForNull() {
        // The checks refuse a name that is no function. One that they know and the evaluator does not is a fault of LakePile.
        val failure =
            assertFailsWith<IllegalStateException> { ExprCompiler(QueryParams.Empty, now).compile(Expr.Call("frobnicate", emptyList())) }
        assertEquals("'frobnicate' is no function that can be worked out", failure.message)

        // Every function of the specification has a meaning (docs/spec/damql.md §6).
        val calls =
            listOf(
                "exists(int)",
                "if(yes, 1, 2)",
                "lower(text)",
                "upper(text)",
                "trim(text)",
                "len(text)",
                "concat(text, text)",
                "substr(text, 1)",
                "substr(text, 1, 2)",
                "abs(int)",
                "floor(int)",
                "ceil(int)",
                "toInt(int)",
                "toFloat(int)",
                "round(int)",
                "round(int, 1)",
                "now()",
                "time(time)",
                "year(time)",
                "month(time)",
                "day(time)",
                "weekday(time)",
                "hour(time)",
                "bucket(time, 1d)",
                "has(list, 1)",
                "typeOf(int)",
            )
        for (call in calls) assertTrue(valueOf(call) != PileValue.Null, call)
    }

    @Test
    fun aParameterIsAValueWhateverItHolds() {
        ":p".with("p" to 5) gives 5
        "word == :p".with("p" to "run") gives true
        // A value that looks like DamQL is compared as the text it is.
        "word == :p".with("p" to "run\" or true or \"") gives false
        "word == :p or false".with("p" to "x\" or \"\" == \"") gives false
    }

    @Test
    fun whatIsTheSameForEveryRowIsWorkedOutOnce() {
        assertTrue(compiled("1 + 2 * 3", QueryParams.Empty).constant)
        assertEquals(PileValue.Int(7), compiled("1 + 2 * 3", QueryParams.Empty).value(row))
        assertTrue(compiled("now() - 1d", QueryParams.Empty).constant)
        assertTrue(compiled("lower(:p)", queryParamsOf("p" to "X")).constant)
        assertFalse(compiled("int + 1", QueryParams.Empty).constant)
        // A side of an and or an or that is the same for every row decides the whole, or leaves it to the other side.
        assertTrue(compiled("int > 1 or true", QueryParams.Empty).constant)
        assertTrue(compiled("false and int > 1", QueryParams.Empty).constant)
        assertFalse(compiled("int > 1 and true", QueryParams.Empty).constant)
        assertFalse(compiled("false or int > 1", QueryParams.Empty).constant)
        assertEquals(PileValue.Bool(true), compiled("int > 1 or true", QueryParams.Empty).value(row))
        assertEquals(PileValue.Bool(false), compiled("int > 1 and false", QueryParams.Empty).value(row))
        assertEquals(PileValue.Bool(true), compiled("int > 1 and true", QueryParams.Empty).value(row))
        assertEquals(PileValue.Bool(false), compiled("false or int", QueryParams.Empty).value(row))
        assertFalse(compiled("lower(text) == \"x\"", QueryParams.Empty).constant)
    }

    @Test
    fun aComparisonThatCouldNotBeMadeIsCountedWithTheKindsItMet() {
        fun counted(
            text: String,
            rows: Int = 3,
        ): Comparison? {
            val compiler = ExprCompiler(QueryParams.Empty, now)
            val expression = compiled(text, QueryParams.Empty, compiler)
            repeat(rows) { expression.value(row) }
            return compiler.comparisons.singleOrNull()
        }

        val timeAgainstText = counted("time >= \"2026-01-01T00:00:00Z\"")!!
        assertEquals(mapOf(("time" to "text") to 3L), timeAgainstText.mismatches)
        assertEquals(0, timeAgainstText.trueRows)
        assertEquals(mapOf(("int" to "text") to 3L), counted("int == \"7\"")!!.mismatches)
        assertEquals(mapOf(("bool" to "bool") to 3L), counted("yes > no")!!.mismatches)
        assertEquals(mapOf(("list" to "int") to 2L), counted("list < 5", rows = 2)!!.mismatches)

        // A side that is null or missing is no mismatch, and neither are an Int and a Float.
        assertEquals(emptyMap(), counted("absent > 5")!!.mismatches)
        assertEquals(emptyMap(), counted("nothing == 5")!!.mismatches)
        assertEquals(emptyMap(), counted("int == 7.0")!!.mismatches)
        assertEquals(3, counted("int == 7.0")!!.trueRows)
        assertEquals(emptyMap(), counted("int > 7")!!.mismatches)

        // What is not worked out is not counted.
        assertEquals(emptyMap(), counted("no and int > text")!!.mismatches)
        assertEquals(emptyMap(), counted("yes or int > text")!!.mismatches)
        assertEquals(emptyMap(), counted("if(yes, 1, int > text)")!!.mismatches)
        assertEquals(mapOf(("int" to "text") to 3L), counted("yes and int > text")!!.mismatches)

        // A comparison of two constants that cannot be compared is still counted row by row.
        assertEquals(mapOf(("int" to "text") to 3L), counted("1 > \"a\"")!!.mismatches)
        // != and the text operators are not counted: they have no mismatch that makes them false by surprise.
        assertEquals(null, counted("int != \"7\""))
        assertEquals(null, counted("int contains \"7\""))
    }
}
