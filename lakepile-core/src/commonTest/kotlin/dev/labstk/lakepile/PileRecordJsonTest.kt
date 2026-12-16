package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.checkProperty
import dev.labstk.lakepile.testkit.nextPileObject
import dev.labstk.lakepile.testkit.nextTime
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Protects the JSON form of a record, one line of which is one record in an export. */
class PileRecordJsonTest {
    private val version = HybridTimestamp(0x0193_582a_6b2eL, 1, ReplicaId(2))
    private val record =
        PileRecord(
            id = "one",
            data =
                pileObject {
                    "type" to "run"
                    "at" to Instant.parse("2026-11-22T09:30:00Z")
                },
            createdAt = Instant.parse("2026-11-22T10:00:00Z"),
            ingestedAt = Instant.parse("2026-11-22T10:00:07Z"),
            updatedAt = Instant.parse("2026-11-23T10:00:00.5Z"),
            version = version,
        )

    @Test
    fun aRecordIsWrittenAsOneObjectWithItsTimesAsText() {
        val json = record.toJson()

        assertEquals(
            """{"id":"one","createdAt":"2026-11-22T10:00:00.000Z","ingestedAt":"2026-11-22T10:00:07.000Z",""" +
                """"updatedAt":"2026-11-23T10:00:00.500Z","version":"0193582a6b2e-0001-0000000000000002",""" +
                """"data":{"type":"run","at":{"@time":"2026-11-22T09:30:00.000Z"}}}""",
            json,
        )
        assertEquals(record, PileRecord.fromJson(json))
        assertEquals(
            """{"id":"one","createdAt":"2026-11-22T10:00:00.000Z","ingestedAt":"2026-11-22T10:00:07.000Z",""" +
                """"updatedAt":"2026-11-23T10:00:00.500Z","version":"0193582a6b2e-0001-0000000000000002",""" +
                """"data":{"type":"run","at":"2026-11-22T09:30:00.000Z"}}""",
            record.toJson(plain = true),
        )
    }

    @Test
    fun aDeletedRecordSaysSoAndAnyOtherLeavesTheFieldOut() {
        val deleted = record.copy(data = PileValue.Object(emptyMap()), deleted = true)

        val json = deleted.toJson()

        assertEquals(
            """{"id":"one","createdAt":"2026-11-22T10:00:00.000Z","ingestedAt":"2026-11-22T10:00:07.000Z",""" +
                """"updatedAt":"2026-11-23T10:00:00.500Z","version":"0193582a6b2e-0001-0000000000000002",""" +
                """"deleted":true,"data":{}}""",
            json,
        )
        assertEquals(deleted, PileRecord.fromJson(json))
        assertFalse(PileRecord.fromJson(record.toJson().replace("\"data\"", "\"deleted\":false,\"data\"")).deleted)
    }

    @Test
    fun textThatIsNotARecordIsRefused() {
        val good = record.toJson()
        val refused =
            listOf(
                "",
                "[]",
                "{}",
                "\"one\"",
                good.replace("\"id\":\"one\",", ""),
                good.replace("\"createdAt\":\"2026-11-22T10:00:00.000Z\",", ""),
                good.replace("\"ingestedAt\":\"2026-11-22T10:00:07.000Z\",", ""),
                good.replace(
                    "\"ingestedAt\":\"2026-11-22T10:00:07.000Z\"",
                    "\"ingestedAt\":\"2026-11-22T10:00:07.000Z\",\"ingestedAt\":\"2026-11-22T10:00:07.000Z\"",
                ),
                good.replace("\"ingestedAt\":\"2026-11-22T10:00:07.000Z\"", "\"ingestedAt\":\"soon\""),
                good.replace(",\"data\":{", ",\"other\":{"),
                good.replace("\"id\":\"one\"", "\"id\":\"one\",\"id\":\"one\""),
                good.replace("\"id\":\"one\"", "\"id\":1"),
                good.replace("\"id\":\"one\"", "\"id\":\"one\",\"extra\":true"),
                good.replace("2026-11-22T10:00:00.000Z", "yesterday"),
                good.replace("0193582a6b2e-0001", "0193582a6b2e+0001"),
                good.replace("\"version\":\"0193582a6b2e-0001-0000000000000002\"", "\"version\":5"),
                good.replace("{\"type\"", "[{\"type\"").replace("}}}", "}}]}"),
                good.replace(
                    "\"data\":{\"type\":\"run\",\"at\":{\"@time\":\"2026-11-22T09:30:00.000Z\"}}",
                    "\"data\":{\"@time\":\"2026-11-22T09:30:00.000Z\"}",
                ),
                good.replace("\"data\":", "\"deleted\":1,\"data\":"),
                "$good,",
                "$good$good",
            )
        for (json in refused) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>("the text <$json>") { PileRecord.fromJson(json) }
            assertEquals("invalid_argument", failure.code)
            assertFalse("run" in failure.message, "the message repeats content: ${failure.message}")
        }
    }

    @Test
    fun aVersionOfARecordThatIsNoStampIsRefusedWithItsPlace() {
        for (version in listOf("soon", "0193582A6B2E-0001-0000000000000002", "ffffffffffff-0001-0000000000000002")) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>(version) { PileRecord.fromJson("{\"version\":\"$version\"}") }
            assertEquals(
                "The JSON text is not valid at character 12: 'version' is not a version stamp: 12, 4 and 16 lowercase hex digits " +
                    "with '-' between them, not after the year 9999.",
                failure.message,
            )
        }
    }

    @Test
    fun aRecordWithAFieldTwiceIsRefusedWhicheverFieldItIs() {
        val fields =
            mapOf(
                "id" to "\"one\"",
                "createdAt" to "\"2026-11-22T10:00:00.000Z\"",
                "ingestedAt" to "\"2026-11-22T10:00:07.000Z\"",
                "updatedAt" to "\"2026-11-22T10:00:07.000Z\"",
                "version" to "\"0193582a6b2e-0001-0000000000000002\"",
                "deleted" to "false",
                "data" to "{\"type\":\"run\"}",
            )

        fun text(twice: String?) =
            fields.entries.joinToString(",", "{", "}") { (name, value) ->
                if (name == twice) "\"$name\":$value,\"$name\":$value" else "\"$name\":$value"
            }
        assertEquals("one", PileRecord.fromJson(text(twice = null)).id)
        for (name in fields.keys) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>(name) { PileRecord.fromJson(text(twice = name)) }
            assertTrue(failure.message.endsWith("a record has the same field twice."), "$name: ${failure.message}")
        }
    }

    @Test
    fun anyRecordIsOneLineOfJsonAndIsReadBackAsTheSameRecord(): TestResult =
        runTest {
            checkProperty(seed = 9, generator = PileGenerators.seed(), iterations = 500) { seed ->
                val random = Random(seed)
                val drawn =
                    PileRecord(
                        id = listOf("one", "with \"quotes\"", "line\nbreak", "żółć 😀", "@time")[random.nextInt(5)],
                        data = random.nextPileObject(3),
                        createdAt = random.nextTime(),
                        ingestedAt = random.nextTime(),
                        updatedAt = random.nextTime(),
                        version =
                            HybridTimestamp(
                                random.nextLong(0, MAX_TIME_MILLISECONDS + 1),
                                random.nextInt(0, 65_536),
                                ReplicaId(random.nextLong()),
                            ),
                        deleted = random.nextBoolean(),
                    )

                val json = drawn.toJson()

                assertFalse('\n' in json || '\r' in json, "one record is one line")
                assertEquals(drawn, PileRecord.fromJson(json), json)
            }
        }
}
