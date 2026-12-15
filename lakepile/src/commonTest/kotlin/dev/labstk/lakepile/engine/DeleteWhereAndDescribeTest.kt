package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.queryParamsOf
import dev.labstk.lakepile.testkit.SteppingTimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Protects deleting by a condition (docs/spec/damql.md §8.6): the records it deletes, that
 * nobody empties a collection by a slip, and that nothing is deleted when the search fails. And
 * `describe` (docs/spec/data-model.md §9): the fields a collection holds, found by reading it.
 */
class DeleteWhereAndDescribeTest {
    @Test
    fun deleteWhereDeletesTheRecordsItsConditionIsTrueForAndSaysHowMany(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")

            assertEquals(3, events.deleteWhere("type == :type", "type" to "run"))
            assertEquals(listOf(2, 4), numbers(events.find()))
            assertNull(events.get("id-000001"))
            assertEquals(0, events.deleteWhere { field("n") gt 100 })
            assertEquals(1, events.deleteWhere { field("type") eq "walk" })
            val condition = Expr.Call("==", listOf(Expr.Field(listOf(PathStep.Name("type"))), Expr.Param("type")))
            assertEquals(1, events.deleteWhere(condition, queryParamsOf("type" to "swim")))
            assertEquals(emptyList(), events.find())
            assertEquals(0, under.lake.collection("nothing").deleteWhere("n > 1"))
        }

    @Test
    fun aConditionThatIsTrueWithoutLookingAtARecordIsRefusedAndTheHintNamesClear(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")

            val failure = assertFailsWith<LakePileException.InvalidQuery> { events.deleteWhere("true") }

            assertEquals("The condition is true for every record.", failure.message)
            assertEquals("To delete every record of a collection, call clear(). It says what it does.", failure.hint)
            assertEquals("always_true", failure.diagnostics.single().code)
            for (alwaysTrue in listOf(
                "1 == 1",
                "not false",
                "n > 1 or true",
                "true or n > 1",
                "true and 2 > 1",
                "now() > @2000-01-01T00:00:00Z",
            )) {
                assertFailsWith<LakePileException.InvalidQuery>(alwaysTrue) { events.deleteWhere(alwaysTrue) }
            }
            assertFailsWith<LakePileException.InvalidQuery> { events.deleteWhere(":all", "all" to true) }
            assertFailsWith<LakePileException.InvalidQuery> { events.deleteWhere { literal(true) } }
            assertEquals(5, events.find().size, "nothing was deleted")

            // A condition that is false for every record deletes none, and one that only happens to hold for all is not found out.
            assertEquals(0, events.deleteWhere("false"))
            assertEquals(0, events.deleteWhere("n > 1 and false"))
            assertEquals(5, events.deleteWhere("_id == _id"))
        }

    @Test
    fun whetherAConditionIsAlwaysTrueIsDecidedInItsTimeZone(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")
            // Midnight in Warsaw is 23:00 of the day before in UTC.
            val trueInWarsaw = "@2026-01-01 == @2025-12-31T23:00:00Z"

            val failure = assertFailsWith<LakePileException.InvalidQuery> { events.deleteWhere(trueInWarsaw, timeZone = "Europe/Warsaw") }

            assertEquals("always_true", failure.diagnostics.single().code)
            assertEquals(0, events.deleteWhere(trueInWarsaw))
            assertEquals(5, events.find().size)
        }

    @Test
    fun manyRecordsAreDeletedInSeveralStepsAndNoneWhenTheSearchFails(): TestResult =
        queryTest(limits = PileLimits(batchOperations = 2), queryLimits = QueryLimits(rowsScanned = 5)) { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")

            assertEquals(3, events.deleteWhere("type == \"run\""))
            assertEquals(listOf(2, 4), numbers(events.find()))

            under.store(*FIVE_EVENTS)
            val tooMany = assertFailsWith<LakePileException.LimitExceeded> { events.deleteWhere("type == \"run\"") }
            assertEquals("The query read more than 5 rows.", tooMany.message)
            assertEquals(
                7,
                under.lake
                    .collections()
                    .single()
                    .records,
                "nothing was deleted",
            )
        }

    /** The clock of the test below, which has to reach it from inside the lake's search. */
    private val clockOfTheSearch = SteppingTimeSource()

    @Test
    fun aRecordThatTheSearchFoundIsDeletedByItsIdWhateverBecameOfItSince(): TestResult =
        queryTest(timeSource = clockOfTheSearch) { under ->
            val tasks = under.lake.collection("tasks")
            for (id in listOf("changed", "replaced", "gone", "untouched")) tasks.put(RecordDraft(id, pileObject { "status" to "done" }))
            val open = pileObject { "status" to "open" }
            // The search reads its clock once it has its view of the lake. Another writer steps in right then, with one
            // batch: the lake takes it up when the search is through, which is before the first record is deleted.
            var written = false
            clockOfTheSearch.onRead = {
                if (!written) {
                    written = true
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        under.lake.batch {
                            val changing = collection("tasks")
                            changing.put(RecordDraft("changed", open))
                            changing.delete("replaced")
                            changing.insert(RecordDraft("replaced", open))
                            changing.delete("gone")
                        }
                    }
                }
            }

            val deleted = tasks.deleteWhere("status == \"done\"")

            clockOfTheSearch.onRead = {}
            assertTrue(written)
            // The one that was deleted in between is not counted. The one that was written again is deleted with its new
            // content, and so is the one that was deleted and written again under its id: the mark is the id.
            assertEquals(3, deleted)
            assertEquals(emptyList(), tasks.find())
        }

    @Test
    fun deleteWhereMakesTheChecksOfAQueryBeforeItReadsARecord(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")

            assertEquals(
                "unknown_parameter",
                assertFailsWith<LakePileException.InvalidQuery> {
                    events.deleteWhere("type == :type")
                }.diagnostics.single().code,
            )
            assertEquals(
                "invalid_unit",
                assertFailsWith<LakePileException.InvalidQuery> {
                    events.deleteWhere("bucket(_createdAt, 2w) == _createdAt")
                }.diagnostics.single().code,
            )
            assertEquals(
                "syntax_error",
                assertFailsWith<LakePileException.InvalidQuery> { events.deleteWhere("type ==") }.diagnostics.single().code,
            )
            assertEquals(
                "syntax_error",
                assertFailsWith<LakePileException.InvalidQuery> { events.deleteWhere("") }.diagnostics.single().code,
            )
            assertEquals(5, events.find().size)
        }

    @Test
    fun describeGivesEveryFieldAtTheTopAndOneLevelBelowWithItsKinds(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)
            val events = under.lake.collection("events")
            events.delete("id-000002")
            events.put(RecordDraft("id-000002", FIVE_EVENTS[1]))

            val schema = events.describe()

            assertEquals("events", schema.collection)
            assertEquals(5, schema.records)
            assertTrue(schema.complete)
            assertEquals(listOf("n", "note", "route", "route.name", "tags", "type"), schema.fields.map { it.path })
            assertEquals(listOf(5L, 2L, 1L, 1L, 1L, 5L), schema.fields.map { it.records })
            assertEquals(mapOf("int" to 2L, "float" to 2L, "text" to 1L), schema.fields[0].kinds)
            assertEquals(
                listOf("int", "float", "text"),
                schema.fields[0]
                    .kinds.keys
                    .toList(),
            )
            assertEquals(mapOf("text" to 1L, "null" to 1L), schema.fields[1].kinds)
            assertEquals(mapOf("object" to 1L), schema.fields[2].kinds)
            assertEquals(mapOf("list" to 1L), schema.fields[4].kinds)
            assertEquals("CollectionSchema(5 records, 6 fields)", schema.toString())
            assertFalse(schema.fields.joinToString().contains("route"), "printing a field gives no name")
        }

    @Test
    fun describeWritesAPathAsAQueryWouldAndLooksNoDeeperThanOneLevel(): TestResult =
        queryTest { under ->
            under.store(
                pileObject {
                    "my field" to 1
                    "outer" to
                        pileObject {
                            "inner name" to "x"
                            "deeper" to pileObject { "hidden" to 1 }
                        }
                    "items" to listOf(pileObject { "inList" to 1 })
                },
            )

            val schema = under.lake.collection("events").describe()

            assertEquals(listOf("`my field`", "items", "outer", "outer.deeper", "outer[\"inner name\"]"), schema.fields.map { it.path })
            assertEquals(
                1,
                under.lake
                    .query("from events | where `my field` == 1 and outer[\"inner name\"] == \"x\"")
                    .rows.size,
            )
        }

    @Test
    fun describeSaysWhenItDidNotSeeEverything(): TestResult =
        queryTest(queryLimits = QueryLimits(rowsScanned = 3)) { under ->
            under.store(*FIVE_EVENTS)
            val lake = under.lake

            val part = lake.collection("events").describe()
            assertEquals(3, part.records)
            assertFalse(part.complete)
            assertEquals(listOf("n", "note", "route", "route.name", "tags", "type"), part.fields.map { it.path })

            val none = lake.collection("nothing").describe()
            assertEquals(0, none.records)
            assertTrue(none.complete)
            assertEquals(emptyList(), none.fields)

            lake
                .collection(
                    "wide",
                ).add(PileValue.Object((0 until 1001).associate { "f" + it.toString().padStart(4, '0') to PileValue.Int(1) }))
            val wide = lake.collection("wide").describe()
            assertEquals(1000, wide.fields.size)
            assertEquals("f0999", wide.fields.last().path)
            assertFalse(wide.complete)
        }

    @Test
    fun describeLooksAtItsClockByTheFieldsItCountsAndNotOnlyByTheRecordsItReads(): TestResult =
        queryTest(queryLimits = QueryLimits(runTime = 500.milliseconds), timeSource = SteppingTimeSource(step = 1.seconds)) { under ->
            // Seventy records are fewer than are read between two looks at the clock. Each has a thousand fields to count.
            val wide =
                PileValue.Object(
                    (0 until 10).associate { outer ->
                        "f$outer" to PileValue.Object((0 until 99).associate { inner -> "g$inner" to PileValue.Int(1) })
                    },
                )
            under.lake.collection("wide").putAll(List(70) { RecordDraft("r$it", wide) })

            val part = under.lake.collection("wide").describe()

            assertFalse(part.complete)
            assertTrue(part.records in 1..69, "it stopped after ${part.records} records")
            assertEquals(1000, part.fields.size)
        }
}
