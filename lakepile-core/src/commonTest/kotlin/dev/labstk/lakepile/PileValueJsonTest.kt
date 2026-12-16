package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.checkProperty
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Instant

/** Protects the JSON form of values: what is written, what is read, and what is refused. */
class PileValueJsonTest {
    private val time = Instant.parse("2026-11-22T10:00:00Z")

    @Test
    fun everyKindOfValueHasOneWrittenForm() {
        val written =
            mapOf<PileValue, String>(
                PileValue.Null to "null",
                PileValue.Bool(true) to "true",
                PileValue.Int(1) to "1",
                PileValue.Int(Long.MIN_VALUE) to "-9223372036854775808",
                PileValue.Float(1.0) to "1.0",
                PileValue.Float(-0.0) to "-0.0",
                PileValue.Float(8.4) to "8.4",
                PileValue.Text("a \"b\" \\ \n \u0001 ż \uD83D\uDE00") to "\"a \\\"b\\\" \\\\ \\n \\u0001 ż \uD83D\uDE00\"",
                PileValue.Time(time) to """{"@time":"2026-11-22T10:00:00.000Z"}""",
                pileListOf(1, "a", null) to """[1,"a",null]""",
                pileObject {
                    "type" to "run"
                    "tags" to listOf("easy")
                    "route" to pileObject { }
                } to """{"type":"run","tags":["easy"],"route":{}}""",
            )
        for ((value, json) in written) {
            assertEquals(json, value.toJson())
            assertEquals(value, PileValue.fromJson(json), "reading $json")
            assertEquals(json, value.toString(), "toString prints the content")
        }
    }

    @Test
    fun plainOutputWritesATimeAsBareText() {
        val value = pileObject { "at" to time }

        assertEquals("""{"at":"2026-11-22T10:00:00.000Z"}""", value.toJson(plain = true))
        assertEquals(JsonPrimitive("2026-11-22T10:00:00.000Z"), PileValue.Time(time).toJsonElement(plain = true))
    }

    @Test
    fun aNumberWithoutFractionOrExponentIsAnIntAndAnyOtherIsAFloat() {
        assertEquals(PileValue.Int(1), PileValue.fromJson("1"))
        assertEquals(PileValue.Int(0), PileValue.fromJson("-0"))
        assertEquals(PileValue.Int(Long.MAX_VALUE), PileValue.fromJson("9223372036854775807"))
        assertEquals(PileValue.Float(1.0), PileValue.fromJson("1.0"))
        assertEquals(PileValue.Float(100.0), PileValue.fromJson("1e2"))
        assertEquals(PileValue.Float(9.223372036854775807E18), PileValue.fromJson("9223372036854775808.0"))
    }

    @Test
    fun aWholeNumberOutsideSixtyFourBitsIsRefusedAndNotRounded() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileValue.fromJson("""{"n":9223372036854775808}""") }

        assertEquals("A whole number in the JSON text does not fit in 64 bits, at character 6.", failure.message)
        assertEquals(
            "Write it with a fraction or an exponent to store it as a fractional number, or store it as text.",
            failure.hint,
        )
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.fromJson("-9223372036854775809") }
    }

    @Test
    fun anObjectWithOnlyTheKeyTimeIsATime() {
        assertEquals(PileValue.Time(time), PileValue.fromJson("""{"@time":"2026-11-22T10:00:00Z"}"""))
        assertEquals(PileValue.Time(time), PileValue.fromJson("""{ "@time" : "2026-11-22T12:00:00.000+02:00" }"""))
        assertEquals(
            PileValue.Time(Instant.parse("2026-11-22T10:00:00.123Z")),
            PileValue.fromJson("""{"@time":"2026-11-22T10:00:00.123999999Z"}"""),
            "anything finer than a millisecond is cut off",
        )
        assertEquals(PileValue.Text("2026-11-22T10:00:00Z"), PileValue.fromJson("\"2026-11-22T10:00:00Z\""), "bare text stays text")
        assertEquals(PileValue.Time(Instant.parse("2024-02-29T00:00:00Z")), PileValue.fromJson("""{"@time":"2024-02-29T00:00:00Z"}"""))
        assertEquals(PileValue.Time(Instant.parse("2000-02-29T00:00:00Z")), PileValue.fromJson("""{"@time":"2000-02-29T00:00:00Z"}"""))
    }

    @Test
    fun aMalformedTimeObjectIsRefusedWithAHintThatNamesTheEscape() {
        val malformed =
            listOf(
                """{"@time":"2026-11-22T10:00:00Z","other":1}""",
                """{"other":1,"@time":"2026-11-22T10:00:00Z"}""",
                """{"@time":5}""",
                """{"@time":"yesterday"}""",
                """{"@time":"2026-02-30T10:00:00Z"}""",
                """{"@time":"2025-02-29T10:00:00Z"}""",
                """{"@time":"1900-02-29T10:00:00Z"}""",
                """{"@time":"2026-04-31T10:00:00Z"}""",
                """{"@time":"2026-13-01T10:00:00Z"}""",
                """{"@time":"2026-00-10T10:00:00Z"}""",
                """{"@time":"2026-01-00T10:00:00Z"}""",
                """{"@time":"2026-11-22T10:60:00Z"}""",
                """{"@time":"2026-11-22T10:00:60Z"}""",
                """{"@time":"2026-11-22T10:00:00+24:00"}""",
                """{"@time":"2026-11-22T10:00:00+02:60"}""",
                """{"@time":"2026-11-22T10:00:00z"}""",
                """{"@time":"2026-11-22t10:00:00Z"}""",
                """{"@time":"2026-11-22 10:00:00Z"}""",
                """{"@time":"2026-11-22T10:00:00"}""",
                """{"@time":"2026-11-22T24:00:00Z"}""",
                """{"@time":"2026-11-22T10:00:00.Z"}""",
                """{"@time":"2026-11-22T10:00:00.1234567890Z"}""",
                """{"@time":"10000-01-01T00:00:00Z"}""",
                """{"@time":"9999-12-31T23:59:59-01:00"}""",
                """{"@time":"0000-01-01T00:00:00+01:00"}""",
                """{"@time":{"@time":"2026-11-22T10:00:00Z"}}""",
            )
        for (json in malformed) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>(json) { PileValue.fromJson(json) }
            assertEquals(
                "An object with the key '@time' must have that key only, and its value must be an RFC 3339 time " +
                    "such as \"2026-11-22T10:00:00.000Z\". This one starts at character 1.",
                failure.message,
                json,
            )
            assertEquals("To store a field that is really named '@time', write the key as '@@time'.", failure.hint)
        }
    }

    @Test
    fun aKeyNamedLikeTheTwoSpecialOnesIsEscapedAndEveryOtherKeyIsOrdinary() {
        val value =
            PileValue.Object(
                mapOf(
                    "@time" to PileValue.Text("mine"),
                    "@end" to PileValue.Int(1),
                    "@@time" to PileValue.Int(2),
                    "@@" to PileValue.Int(3),
                    "@type" to PileValue.Int(4),
                    "@" to PileValue.Int(5),
                ),
            )

        val json = value.toJson()

        assertEquals("""{"@@time":"mine","@@end":1,"@@@time":2,"@@@":3,"@type":4,"@":5}""", json)
        assertEquals<PileValue>(value, PileValue.fromJson(json))
        assertEquals<PileValue>(value, value.toJsonElement().toPileValue())
        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileValue.fromJson("""{"@end":1}""") }
        assertEquals("To store a field that is really named '@end', write the key as '@@end'.", failure.hint)
    }

    @Test
    fun textThatIsNotStrictJsonIsRefusedWithInvalidArgument() {
        val refused =
            listOf(
                "",
                " ",
                "nul",
                "True",
                "NaN",
                "Infinity",
                "-Infinity",
                "1e999",
                "+1",
                "01",
                "1.",
                ".5",
                "1e",
                "0x10",
                "- 1",
                "[1,]",
                "[,1]",
                "[1 2]",
                "[",
                "]",
                "{\"a\":1,}",
                "{\"a\" 1}",
                "{a:1}",
                "{\"a\":1",
                "{\"a\":1}}",
                "1 2",
                "'a'",
                "\"unclosed",
                "\"bad \\x escape\"",
                "\"short \\u12\"",
                "\"not hex \\u12G4\"",
                "\"raw \u0001 control\"",
                "\"raw tab \t\"",
                "\"half pair \\ud83d\"",
                "\"half pair \\ude00 alone\"",
                "\"raw half pair \uD83D\"",
                "{\"half \\ud83d key\":1}",
                "{\"a\":1,\"a\":1}",
                "{\"a\":1,\"b\":2,\"a\":3}",
                "{\"@@a\":1,\"@@a\":2}",
                "{\"@time\":\"2026-11-22T10:00:00Z\",\"@time\":\"2026-11-22T10:00:00Z\"}",
                "// comment\n1",
                "\uFEFF1",
            )
        for (json in refused) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>("the text <$json>") { PileValue.fromJson(json) }
            assertEquals("invalid_argument", failure.code)
        }
    }

    @Test
    fun everyControlCharacterOfAsciiIsReadInAStringOnlyAsItsEscape() {
        for (code in 0x00..0x1F) {
            val character = Char(code)
            assertFailsWith<LakePileException.InvalidArgument>("U+$code") { PileValue.fromJson("\"a${character}b\"") }
            val value = PileValue.Text("a${character}b")
            assertEquals<PileValue>(value, PileValue.fromJson(value.toJson()))
        }
    }

    @Test
    fun aNumberHasAtMost1024Characters() {
        assertEquals<PileValue>(PileValue.Float(1.0), PileValue.fromJson("1." + "0".repeat(1022)))
        val failure = assertFailsWith<LakePileException.LimitExceeded> { PileValue.fromJson("1." + "0".repeat(1023)) }
        assertEquals("limit_exceeded", failure.code)
    }

    @Test
    fun halfOfASurrogatePairIsWrittenAsAnEscapeSoThatTheTextIsValid() {
        // A lake refuses such a text. A value that never enters a lake can still be printed.
        val escape = "\\" + "ud83d"
        assertEquals("\"a${escape}b\"", PileValue.Text("a" + Char(0xD83D) + "b").toJson())
        assertEquals("\"a${escape}\"", PileValue.Text("a" + Char(0xD83D)).toJson())
        assertEquals("\"" + "\\" + "ude00a\"", PileValue.Text(Char(0xDE00) + "a").toJson())
    }

    @Test
    fun bytesThatAreNotValidUtf8AreRefusedAndNeverReplaced() {
        fun bytes(vararg values: Int): ByteArray = "\"a".encodeToByteArray() + values.map { it.toByte() } + "\"".encodeToByteArray()

        assertEquals(PileValue.Text("a\u00FC"), PileValue.fromJson(bytes(0xC3, 0xBC)))
        assertEquals(PileValue.Text("a\uD83D\uDE00"), PileValue.fromJson(bytes(0xF0, 0x9F, 0x98, 0x80)))
        val refused =
            listOf(
                bytes(0xFF),
                bytes(0x80),
                bytes(0xC3), // cut off after the first of two bytes
                bytes(0xC0, 0x80), // NUL written in two bytes
                bytes(0xE0, 0x80, 0xAF), // '/' written in three bytes
                bytes(0xED, 0xA0, 0x80), // half of a surrogate pair
                bytes(0xF4, 0x90, 0x80, 0x80), // above the last code point
            )
        for (input in refused) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>(input.toList().toString()) { PileValue.fromJson(input) }
            assertEquals("The JSON text is not valid UTF-8.", failure.message)
        }
        assertFailsWith<LakePileException.InvalidArgument> { PileRecord.fromJson(bytes(0xFF)) }
    }

    @Test
    fun textNestedDeeperThanAnyLakeAllowsIsRefusedBeforeItCanExhaustTheStack() {
        fun nested(depth: Int): String = "[".repeat(depth) + "]".repeat(depth)

        assertIs<PileValue.List>(PileValue.fromJson(nested(128)))
        val failure = assertFailsWith<LakePileException.LimitExceeded> { PileValue.fromJson(nested(129)) }
        assertEquals("limit_exceeded", failure.code)
        assertFailsWith<LakePileException.LimitExceeded> { PileValue.fromJson("[".repeat(200_000)) }
        assertFailsWith<LakePileException.LimitExceeded> { PileValue.fromJson("{\"a\":".repeat(200_000)) }
        assertFailsWith<LakePileException.LimitExceeded> { PileValue.fromJson("1".repeat(1025) + ".0") }
    }

    @Test
    fun aJsonElementNestedDeeperThanAnyLakeAllowsIsRefusedBeforeItCanExhaustTheStack() {
        fun nested(
            depth: Int,
            inObjects: Boolean = false,
        ): JsonElement {
            var element: JsonElement = JsonPrimitive(1)
            repeat(depth) { element = if (inObjects) JsonObject(mapOf("a" to element)) else JsonArray(listOf(element)) }
            return element
        }

        assertIs<PileValue.List>(nested(128).toPileValue())
        assertIs<PileValue.Object>(nested(128, inObjects = true).toPileValue())
        for (tooDeep in listOf(nested(129), nested(129, inObjects = true), nested(100_000), nested(100_000, inObjects = true))) {
            val failure = assertFailsWith<LakePileException.LimitExceeded> { tooDeep.toPileValue() }
            assertEquals("A value is nested more than 128 levels deep.", failure.message)
        }
    }

    @Test
    fun everyRefusalOfATextSaysAtWhichCharacterTheFaultStarts() {
        val faults =
            mapOf(
                "{\"a\":1,}" to 8,
                "[1 2]" to 4,
                // A key that is there already, where it stands the second time, and not behind its value.
                "{\"a\":1,\"b\":2,\"a\":[1,2,3]}" to 14,
                "{\"@time\":\"2026-11-22T10:00:00Z\",\"@time\":1}" to 33,
                "[0, 9223372036854775808]" to 5,
                "[0, 1e999]" to 5,
                "[0, 1.${"0".repeat(1023)}]" to 5,
                "[0, {\"@time\":\"soon\"}]" to 5,
                "[0, {\"@end\":1}]" to 6,
                "[0, \"half \\ud83d\"]" to 5,
                "[".repeat(129) to 129,
            )
        for ((json, character) in faults) {
            val failure = assertFailsWith<LakePileException>(json.take(60)) { PileValue.fromJson(json) }
            val said = Regex("""at character (\d+)""").find(failure.message)?.groupValues?.get(1)
            assertEquals("$character", said, "${json.take(60)}: ${failure.message}")
        }
    }

    @Test
    fun aFailureToReadNeverRepeatsTheText() {
        val failure =
            assertFailsWith<LakePileException.InvalidArgument> { PileValue.fromJson("""{"password":"the-secret", "broken": tru}""") }

        assertFalse("secret" in failure.toString())
        assertFalse("password" in failure.toString())
        assertEquals("The JSON text is not valid at character 37: a value cannot start here.", failure.message)
    }

    @Test
    fun anyValueWrittenAsJsonIsReadBackAsTheSameValue(): TestResult =
        runTest {
            checkProperty(seed = 1, generator = PileGenerators.value(depth = 4), iterations = 1000) { value ->
                val json = value.toJson()

                assertEquals(value, PileValue.fromJson(json), json)
                assertEquals(json, PileValue.fromJson(json).toJson())
                assertEquals(value, value.toJsonElement().toPileValue(), json)
                assertFalse('\n' in json, "the text is one line")
            }
        }

    @Test
    fun anyTimeIsWrittenWithThreeFractionDigitsAndReadBackExactly(): TestResult =
        runTest {
            assertEquals("0000-01-01T00:00:00.000Z", formatTime(Instant.fromEpochMilliseconds(MIN_TIME_MILLISECONDS)))
            assertEquals("9999-12-31T23:59:59.999Z", formatTime(Instant.fromEpochMilliseconds(MAX_TIME_MILLISECONDS)))
            assertEquals("1969-12-31T23:59:59.999Z", formatTime(Instant.fromEpochMilliseconds(-1)))
            assertEquals("2024-02-29T12:30:45.007Z", formatTime(Instant.parse("2024-02-29T12:30:45.007891Z")))
            checkProperty(seed = 2, generator = PileGenerators.time(), iterations = 2000) { time ->
                val text = formatTime(time)

                assertEquals(24, text.length)
                assertEquals(time, parseTime(text), text)
                assertEquals(time, Instant.parse(text), "the standard library reads the same time from $text")
            }
        }
}
