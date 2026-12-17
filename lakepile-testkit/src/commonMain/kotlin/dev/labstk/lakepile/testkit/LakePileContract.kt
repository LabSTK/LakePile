package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.BatchCollection
import dev.labstk.lakepile.BatchScope
import dev.labstk.lakepile.CollectionInfo
import dev.labstk.lakepile.CommitInfo
import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.ExplainStep
import dev.labstk.lakepile.KindMismatch
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.QueryResult
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.pileListOf
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.query
import dev.labstk.lakepile.queryParamsOf
import dev.labstk.lakepile.serialization.Typed
import dev.labstk.lakepile.serialization.collection
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What every lake does, whatever it is made of. Each implementation of [LakePile] runs this
 * suite, so a lake in memory, a lake on disk and a lake on a server cannot drift apart.
 *
 * A subclass says how to open the lake under test from a [LakeSetup].
 */
public abstract class LakePileContract {
    /** Opens an empty lake built from [setup]. */
    protected abstract fun openLake(setup: LakeSetup): LakePile

    private fun withLake(
        limits: PileLimits = PileLimits.Default,
        queryLimits: QueryLimits = QueryLimits.Default,
        test: suspend TestScope.(LakeUnderTest) -> Unit,
    ): TestResult = lakeTest(::openLake, limits, queryLimits, test = test)

    private val run =
        pileObject {
            "type" to "run"
            "kilometers" to 8.4
        }
    private val walk = pileObject { "type" to "walk" }

    // --- add ---------------------------------------------------------------------------------------

    @Test
    public fun addStoresARecordUnderAnIdFromTheLake(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val saved = events.add(run)

            assertEquals("id-000001", saved.id)
            assertEquals(run, saved.data)
            assertEquals(under.clock.time, saved.createdAt)
            assertEquals(under.clock.time, saved.ingestedAt)
            assertEquals(under.clock.time, saved.updatedAt)
            assertFalse(saved.deleted)
            assertEquals(saved, events.get(saved.id))
        }

    @Test
    public fun addGivesEveryRecordAnIdOfItsOwn(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val first = events.add(run)
            val second = events.add(run)

            assertNotEquals(first.id, second.id)
            assertTrue(second.version > first.version, "a later write has a larger version")
        }

    @Test
    public fun getReturnsNullForAnIdThatDoesNotExist(): TestResult =
        withLake { under ->
            assertNull(under.lake.collection("events").get("nobody"))
        }

    @Test
    public fun aRecordIsFoundOnlyInItsOwnCollection(): TestResult =
        withLake { under ->
            under.lake.collection("events").put(RecordDraft("one", run))

            assertNull(under.lake.collection("other").get("one"))
        }

    // --- insert ------------------------------------------------------------------------------------

    @Test
    public fun insertCreatesARecordUnderTheGivenId(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val saved = events.insert(RecordDraft("one", run))

            assertEquals("one", saved.id)
            assertEquals(saved, events.get("one"))
        }

    @Test
    public fun insertOfTheSameContentAgainChangesNothingAndReturnsTheRecord(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.insert(RecordDraft("one", run))
            under.clock.advance(5.seconds)

            val again = events.insert(RecordDraft("one", run))

            assertEquals(first, again)
            assertEquals(first, events.get("one"))
        }

    @Test
    public fun insertOfOtherContentUnderAnExistingIdFailsAndSaysWhatToUse(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.insert(RecordDraft("one", run))

            val failure = assertFailsWith<LakePileException.AlreadyExists> { events.insert(RecordDraft("one", walk)) }

            assertEquals("already_exists", failure.code)
            assertEquals("Record 'one' already exists in collection 'events', with other content.", failure.message)
            assertEquals("Use put to replace the record, or patch to change some of its fields.", failure.hint)
            assertEquals(first, events.get("one"))
        }

    // --- put ---------------------------------------------------------------------------------------

    @Test
    public fun putCreatesARecordThatDoesNotExist(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val saved = events.put(RecordDraft("one", run))

            assertEquals(saved, events.get("one"))
            assertEquals(under.clock.time, saved.createdAt)
        }

    @Test
    public fun putReplacesARecordKeepsItsCreatedAtAndMovesItsUpdatedAt(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.put(RecordDraft("one", run))
            under.clock.advance(1.hours)

            val second = events.put(RecordDraft("one", walk))

            assertEquals(walk, second.data)
            assertEquals(first.createdAt, second.createdAt)
            assertEquals(under.clock.time, second.updatedAt)
            assertTrue(second.version > first.version)
            assertEquals(second, events.get("one"))
        }

    @Test
    public fun updatedAtAndVersionNeverGoBackWhenTheClockDoes(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.put(RecordDraft("one", run))
            under.clock.advance((-2).hours)

            val second = events.put(RecordDraft("one", walk))

            assertTrue(second.version > first.version)
            assertTrue(second.updatedAt >= first.updatedAt)
            assertEquals(first.createdAt, second.createdAt)
        }

    @Test
    public fun putAllStoresEveryDraft(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val commit = events.putAll(listOf(RecordDraft("one", run), RecordDraft("two", walk)))

            assertEquals(2, commit.changes)
            assertEquals(run, events.get("one")?.data)
            assertEquals(walk, events.get("two")?.data)
        }

    @Test
    public fun putAllStoresNothingWhenOneDraftIsRefused(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            assertFailsWith<LakePileException.InvalidArgument> {
                events.putAll(listOf(RecordDraft("one", run), RecordDraft("", walk)))
            }

            assertNull(events.get("one"))
        }

    // --- patch -------------------------------------------------------------------------------------

    @Test
    public fun patchChangesTheNamedFieldsMergesObjectsAndRemovesFieldsSetToNull(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first =
                events.put(
                    RecordDraft(
                        "one",
                        pileObject {
                            "type" to "run"
                            "note" to "draft"
                            "route" to
                                pileObject {
                                    "name" to "river loop"
                                    "laps" to 2
                                }
                        },
                    ),
                )
            under.clock.advance(1.seconds)

            val patched =
                events.patch(
                    "one",
                    pileObject {
                        "note" to null
                        "kilometers" to 8.4
                        "route" to pileObject { "laps" to 3 }
                    },
                )

            val expected =
                pileObject {
                    "type" to "run"
                    "route" to
                        pileObject {
                            "name" to "river loop"
                            "laps" to 3
                        }
                    "kilometers" to 8.4
                }
            assertEquals(expected, patched.data)
            assertEquals(first.createdAt, patched.createdAt)
            assertTrue(patched.version > first.version)
            assertEquals(patched, events.get("one"))
        }

    @Test
    public fun patchOfARecordThatDoesNotExistFailsAndSaysWhatToUse(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val failure = assertFailsWith<LakePileException.NotFound> { events.patch("nobody", walk) }

            assertEquals("not_found", failure.code)
            assertEquals("Record 'nobody' does not exist in collection 'events', so it cannot be patched.", failure.message)
            assertEquals("Use put to create a record or to replace one.", failure.hint)
            assertNull(events.get("nobody"))
        }

    // --- delete ------------------------------------------------------------------------------------

    @Test
    public fun updateReplacesTheContentByWhatTheBlockMakesOfIt(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val before =
                events.put(
                    RecordDraft(
                        "one",
                        pileObject {
                            "count" to 5
                            "note" to "kept"
                        },
                    ),
                )
            under.clock.advance(5.seconds)

            val after =
                events.update("one") { data ->
                    pileObject {
                        "count" to (data["count"] as PileValue.Int).value + 1
                        "was" to data["count"]
                    }
                }

            assertEquals(
                pileObject {
                    "count" to 6
                    "was" to 5
                },
                after.data,
                "the whole content is the new one",
            )
            assertEquals(after, events.get("one"))
            assertEquals(before.createdAt, after.createdAt)
            assertEquals(before.ingestedAt, after.ingestedAt)
            assertEquals(under.clock.time, after.updatedAt)
            assertTrue(after.version > before.version)
        }

    @Test
    public fun updateOfARecordThatDoesNotExistFailsAndDoesNotRunTheBlock(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            events.put(RecordDraft("gone", run))
            events.delete("gone")

            for (id in listOf("nobody", "gone")) {
                val failure = assertFailsWith<LakePileException.NotFound> { events.update(id) { error("the block ran") } }
                assertEquals("not_found", failure.code)
                assertEquals("Record '$id' does not exist in collection 'events', so it cannot be updated.", failure.message)
                assertEquals("Use put to create a record or to replace one.", failure.hint)
            }
            assertFailsWith<LakePileException.InvalidArgument> { events.update("") { it } }
        }

    @Test
    public fun anUpdateWhoseBlockThrowsOrGivesWhatALakeRefusesChangesNothing(): TestResult =
        withLake(PileLimits(recordBytes = 200)) { under ->
            val events = under.lake.collection("events")
            val before = events.put(RecordDraft("one", run))

            val failure = assertFailsWith<IllegalStateException> { events.update("one") { error("a failure of the application") } }
            assertEquals("a failure of the application", failure.message)
            assertFailsWith<LakePileException.LimitExceeded> { events.update("one") { pileObject { "pad" to "x".repeat(200) } } }
            assertFailsWith<LakePileException.InvalidArgument> { events.update("one") { pileObject { "half" to "a" + Char(0xD83D) } } }

            assertEquals(before, events.get("one"))
            // The lake is still writable.
            assertEquals(walk, events.update("one") { walk }.data)
        }

    @Test
    public fun updatesOfSeveralCallersAtTheSameTimeLoseNothing(): TestResult =
        withLakeOnThreads { under ->
            val counters = under.lake.collection("counters")
            counters.put(RecordDraft("one", pileObject { "count" to 0 }))

            withContext(Dispatchers.Default) {
                repeat(8) {
                    launch {
                        repeat(500) {
                            counters.update("one") { data -> pileObject { "count" to (data["count"] as PileValue.Int).value + 1 } }
                        }
                    }
                }
            }

            assertEquals(PileValue.Int(4000), counters.get("one")!!.data["count"])
        }

    @Test
    public fun deleteRemovesARecordAndSaysWhetherThereWasOne(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            events.put(RecordDraft("one", run))

            assertTrue(events.delete("one"))
            assertNull(events.get("one"))
            assertFalse(events.delete("one"), "the record is gone already")
            assertFalse(events.delete("nobody"))
        }

    @Test
    public fun aRecordStoredAgainAfterItsDeletionIsANewRecord(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.insert(RecordDraft("one", run))
            events.delete("one")
            under.clock.advance(1.hours)

            val second = events.insert(RecordDraft("one", walk))

            assertEquals(walk, second.data)
            assertEquals(under.clock.time, second.createdAt)
            assertNotEquals(first.createdAt, second.createdAt)
            assertTrue(second.version > first.version)
        }

    @Test
    public fun clearDeletesEveryRecordAndKeepsTheCollection(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            events.putAll(listOf(RecordDraft("one", run), RecordDraft("two", walk), RecordDraft("three", walk)))
            events.delete("three")

            assertEquals(2, events.clear())

            assertNull(events.get("one"))
            assertNull(events.get("two"))
            assertEquals(listOf(CollectionInfo("events", 0)), under.lake.collections())
            assertEquals(0, events.clear())
        }

    // --- the three times ---------------------------------------------------------------------------

    @Test
    public fun clearDeletesMoreRecordsThanOneBatchHolds(): TestResult =
        withLake(PileLimits(batchOperations = 2)) { under ->
            val events = under.lake.collection("events")
            repeat(5) { events.add(run) }

            assertEquals(5, events.clear())

            assertEquals(emptyList(), events.find())
        }

    @Test
    public fun aNewRecordWrittenWithoutACreatedAtHasTheTimeOfTheClockInAllThreeTimes(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            under.clock.advance(123.milliseconds)
            val now = under.clock.time
            var addedInBatch = ""

            val written =
                listOf(events.add(run), events.insert(RecordDraft("inserted", run)), events.put(RecordDraft("put", run)))
            events.putAll(listOf(RecordDraft("put-all", run)))
            under.lake.batch {
                addedInBatch = collection("events").add(run)
                collection("events").insert(RecordDraft("batch-inserted", run))
                collection("events").put(RecordDraft("batch-put", run))
            }

            val read = listOf("put-all", addedInBatch, "batch-inserted", "batch-put").map { assertNotNull(events.get(it), it) }
            for (record in written + read) {
                assertEquals(listOf(now, now, now), listOf(record.createdAt, record.ingestedAt, record.updatedAt), record.id)
            }
        }

    @Test
    public fun aCreatedAtThatAWriteGivesIsKeptInWholeMillisecondsThroughEveryWayIn(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val now = under.clock.time
            val given = Instant.parse("1999-12-31T23:59:59.123456789Z")
            val kept = Instant.parse("1999-12-31T23:59:59.123Z")
            var addedInBatch = ""

            val written =
                listOf(
                    events.add(run, createdAt = given),
                    events.insert(RecordDraft("inserted", run, createdAt = given)),
                    events.put(RecordDraft("put", run, createdAt = given)),
                )
            events.putAll(listOf(RecordDraft("put-all", run, createdAt = given)))
            under.lake.batch {
                addedInBatch = collection("events").add(run, createdAt = given)
                collection("events").insert(RecordDraft("batch-inserted", run, createdAt = given))
                collection("events").put(RecordDraft("batch-put", run, createdAt = given))
            }

            val read = listOf("put-all", addedInBatch, "batch-inserted", "batch-put").map { assertNotNull(events.get(it), it) }
            for (record in written + read) {
                assertEquals(kept, record.createdAt, record.id)
                assertEquals(now, record.ingestedAt, "the lake says when it stored the record ${record.id}")
                assertEquals(now, record.updatedAt, record.id)
                assertEquals(record, events.get(record.id))
            }
            val beforeTheYearOne = Instant.parse("0000-01-01T00:00:00Z")
            assertEquals(beforeTheYearOne, events.add(run, createdAt = beforeTheYearOne).createdAt, "data may be as old as a time can be")
        }

    @Test
    public fun aCreatedAtFurtherAheadOfTheClockThanTheLimitIsRefusedThroughEveryWayIn(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val atTheLimit = under.clock.time + 5.minutes
            val tooFar = atTheLimit + 1.milliseconds
            events.put(RecordDraft("existing", run))

            val failure = assertFailsWith<LakePileException.InvalidArgument> { events.put(RecordDraft("one", run, createdAt = tooFar)) }
            assertEquals("invalid_argument", failure.code)
            assertEquals(
                "The createdAt of record 'one' in collection 'events' is more than 5m ahead of this lake's clock.",
                failure.message,
            )
            assertEquals(
                "Data cannot have been made in the future. Check the clock of the device, or leave createdAt out to let the lake set it.",
                failure.hint,
            )
            val added = assertFailsWith<LakePileException.InvalidArgument> { events.add(run, createdAt = tooFar) }
            assertEquals("The createdAt of a new record for collection 'events' is more than 5m ahead of this lake's clock.", added.message)
            assertFailsWith<LakePileException.InvalidArgument> { events.insert(RecordDraft("one", run, createdAt = tooFar)) }
            assertFailsWith<LakePileException.InvalidArgument> { events.insert(RecordDraft("existing", run, createdAt = tooFar)) }
            assertFailsWith<LakePileException.InvalidArgument> { events.put(RecordDraft("existing", walk, createdAt = tooFar)) }
            assertFailsWith<LakePileException.InvalidArgument> {
                events.putAll(listOf(RecordDraft("one", run), RecordDraft("two", run, createdAt = tooFar)))
            }
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.batch { collection("events").add(run, createdAt = tooFar) } }
            assertFailsWith<LakePileException.InvalidArgument> {
                under.lake.batch { collection("events").insert(RecordDraft("one", run, createdAt = tooFar)) }
            }
            assertFailsWith<LakePileException.InvalidArgument> {
                under.lake.batch { collection("events").put(RecordDraft("one", run, createdAt = tooFar)) }
            }
            assertFailsWith<LakePileException.InvalidArgument> { events.add(run, createdAt = under.clock.time + 365.days) }
            assertFailsWith<LakePileException.InvalidArgument> { events.add(run, createdAt = Instant.fromEpochSeconds(300_000_000_000)) }

            assertEquals(listOf(CollectionInfo("events", 1)), under.lake.collections(), "nothing of what was refused is stored")
            assertEquals(run, events.get("existing")?.data)
            assertEquals(atTheLimit, events.add(run, createdAt = atTheLimit).createdAt, "exactly the limit ahead is accepted")
            assertEquals(atTheLimit, events.put(RecordDraft("one", run, createdAt = atTheLimit)).createdAt)
        }

    @Test
    public fun theLimitOnACreatedAtAheadOfTheClockIsTheOneTheLakeWasOpenedWith(): TestResult =
        withLake(PileLimits(aheadOfClock = 1.hours)) { under ->
            val events = under.lake.collection("events")

            val saved = events.add(run, createdAt = under.clock.time + 1.hours)

            assertEquals(under.clock.time + 1.hours, saved.createdAt)
            val failure =
                assertFailsWith<LakePileException.InvalidArgument> {
                    events.add(
                        run,
                        createdAt =
                            under.clock.time + 1.hours + 1.milliseconds,
                    )
                }
            assertEquals(
                "The createdAt of a new record for collection 'events' is more than 1h ahead of this lake's clock.",
                failure.message,
            )
        }

    @Test
    public fun putWithACreatedAtReplacesTheOneOfTheRecordAndWithoutOneKeepsItAndSoDoesPatch(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = Instant.parse("2025-06-01T08:00:00Z")
            val corrected = Instant.parse("2025-06-01T09:30:00Z")
            events.put(RecordDraft("one", run, createdAt = first))
            under.clock.advance(1.hours)

            val keptByPut = events.put(RecordDraft("one", walk))
            val keptByPatch = events.patch("one", pileObject { "note" to "easy" })
            val replaced = events.put(RecordDraft("one", walk, createdAt = corrected))
            val keptAfterwards = events.patch("one", pileObject { "note" to "hard" })

            assertEquals(first, keptByPut.createdAt)
            assertEquals(first, keptByPatch.createdAt)
            assertEquals(corrected, replaced.createdAt)
            assertEquals(corrected, keptAfterwards.createdAt)
            assertEquals(keptAfterwards, events.get("one"))
        }

    @Test
    public fun insertAgainChangesNothingOnlyWhenItGivesNoCreatedAtOrTheOneTheRecordHas(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val made = Instant.parse("2025-06-01T08:00:00.123Z")
            val first = events.insert(RecordDraft("one", run, createdAt = made))
            under.clock.advance(1.hours)

            assertEquals(first, events.insert(RecordDraft("one", run)), "a repeat that gives no time")
            assertEquals(first, events.insert(RecordDraft("one", run, createdAt = made)), "a repeat that gives the same time")
            assertEquals(first, events.insert(RecordDraft("one", run, createdAt = made + 999.microseconds)), "the same time once it is cut")
            val failure =
                assertFailsWith<LakePileException.AlreadyExists> {
                    events.insert(
                        RecordDraft("one", run, createdAt = made + 1.milliseconds),
                    )
                }

            assertEquals("already_exists", failure.code)
            assertEquals("Record 'one' already exists in collection 'events', with another createdAt.", failure.message)
            assertEquals(
                "Use put to replace the record, or leave createdAt out to insert the record only when it is missing.",
                failure.hint,
            )
            assertEquals(first, events.get("one"))
        }

    @Test
    public fun ingestedAtStaysThroughEveryLaterVersionAndIsNewForARecordWrittenAgainAfterItsDeletion(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.insert(RecordDraft("one", run))
            val stored = first.ingestedAt
            under.clock.advance(1.hours)

            val put = events.put(RecordDraft("one", walk, createdAt = Instant.parse("2025-06-01T08:00:00Z")))
            under.clock.advance(1.hours)
            val patched = events.patch("one", pileObject { "note" to "easy" })
            under.clock.advance(1.hours)
            under.lake.batch { collection("events").put(RecordDraft("one", run)) }

            assertEquals(listOf(stored, stored, stored), listOf(put.ingestedAt, patched.ingestedAt, events.get("one")?.ingestedAt))
            assertEquals(under.clock.time, events.get("one")?.updatedAt)

            events.delete("one")
            under.clock.advance(1.hours)
            val again = events.insert(RecordDraft("one", run))

            assertEquals(under.clock.time, again.ingestedAt)
            assertEquals(again, events.get("one"))
        }

    @Test
    public fun aRecordDeletedAndWrittenAgainInOneBatchIsANewRecord(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val first = events.put(RecordDraft("one", run, createdAt = Instant.parse("2025-06-01T08:00:00Z")))
            under.clock.advance(1.hours)

            under.lake.batch {
                collection("events").delete("one")
                collection("events").put(RecordDraft("one", walk))
            }

            val again = assertNotNull(events.get("one"))
            assertNotEquals(first.ingestedAt, again.ingestedAt)
            assertEquals(listOf(under.clock.time, under.clock.time), listOf(again.createdAt, again.ingestedAt))
        }

    @Test
    public fun whenTheClockOfTheDeviceGoesBackCreatedAtGoesBackWithItAndTheOtherTwoTimesDoNot(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val before = events.add(run)
            under.clock.advance((-2).hours)

            val after = events.add(run)

            assertEquals(under.clock.time, after.createdAt, "createdAt is what the device's clock says")
            assertEquals(before.ingestedAt, after.ingestedAt, "the lake's own clock stands still until the device's clock has caught up")
            assertEquals(before.updatedAt, after.updatedAt)
            assertTrue(after.version > before.version)
            assertEquals(after, events.get(after.id))
        }

    // --- collections -------------------------------------------------------------------------------

    @Test
    public fun collectionsListsEveryCollectionByNameWithItsNumberOfRecords(): TestResult =
        withLake { under ->
            assertEquals(emptyList(), under.lake.collections())
            under.lake.collection("workouts").putAll(listOf(RecordDraft("one", run), RecordDraft("two", walk)))
            under.lake.collection("events").add(walk)
            under.lake.collection("workouts").delete("two")
            under.lake.collection("asked-for-and-never-written")

            assertEquals(listOf(CollectionInfo("events", 1), CollectionInfo("workouts", 1)), under.lake.collections())
        }

    @Test
    public fun dropCollectionRemovesTheCollectionAndItsRecords(): TestResult =
        withLake { under ->
            under.lake.collection("events").put(RecordDraft("one", run))
            under.lake.collection("workouts").put(RecordDraft("one", walk))

            under.lake.dropCollection("events")
            under.lake.dropCollection("never-there")

            assertEquals(listOf(CollectionInfo("workouts", 1)), under.lake.collections())
            assertNull(under.lake.collection("events").get("one"))
            val again = under.lake.collection("events").insert(RecordDraft("one", walk))
            assertEquals(walk, again.data)
        }

    // --- batch -------------------------------------------------------------------------------------

    @Test
    public fun batchWritesToSeveralCollectionsAsOne(): TestResult =
        withLake { under ->
            under.lake.collection("events").put(RecordDraft("old", run))
            var addedId = ""

            val commit =
                under.lake.batch {
                    addedId = collection("events").add(walk)
                    collection("events").delete("old")
                    collection("workouts").put(RecordDraft("one", run))
                    collection("workouts").patch("one", pileObject { "kilometers" to 10 })
                }

            assertEquals(4, commit.changes)
            assertEquals(
                walk,
                under.lake
                    .collection("events")
                    .get(addedId)
                    ?.data,
            )
            assertNull(under.lake.collection("events").get("old"))
            assertEquals(
                PileValue.Int(10),
                under.lake
                    .collection("workouts")
                    .get("one")
                    ?.data
                    ?.get("kilometers"),
            )
        }

    @Test
    public fun batchChangesNothingWhenOneOfItsChangesFails(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val existing = events.put(RecordDraft("taken", run))

            assertFailsWith<LakePileException.AlreadyExists> {
                under.lake.batch {
                    collection("events").put(RecordDraft("new", walk))
                    collection("workouts").put(RecordDraft("one", walk))
                    collection("events").insert(RecordDraft("taken", walk))
                }
            }

            assertNull(events.get("new"))
            assertEquals(existing, events.get("taken"))
            assertEquals(listOf(CollectionInfo("events", 1)), under.lake.collections())
        }

    @Test
    public fun batchWithMoreChangesThanTheLimitIsRefusedAndChangesNothing(): TestResult =
        withLake(PileLimits(batchOperations = 3)) { under ->
            val events = under.lake.collection("events")

            val failure =
                assertFailsWith<LakePileException.LimitExceeded> {
                    events.putAll(List(4) { RecordDraft("record$it", walk) })
                }

            assertEquals("limit_exceeded", failure.code)
            assertNull(events.get("record0"))
            assertEquals(3, events.putAll(List(3) { RecordDraft("record$it", walk) }).changes)
        }

    @Test
    public fun aCollectionOfABatchCannotBeUsedAfterTheBatchHasEnded(): TestResult =
        withLake { under ->
            var keptCollection: BatchCollection? = null
            var keptScope: BatchScope? = null
            under.lake.batch {
                keptScope = this
                keptCollection = collection("events")
            }

            val failure = assertFailsWith<LakePileException.Conflict> { keptCollection!!.put(RecordDraft("late", walk)) }

            assertEquals("conflict", failure.code)
            assertEquals("This batch has ended, and nothing can be added to it any more.", failure.message)
            assertEquals("Make every change of a batch inside the block of batch { }.", failure.hint)
            assertFailsWith<LakePileException.Conflict> { keptCollection!!.add(walk) }
            assertFailsWith<LakePileException.Conflict> { keptCollection!!.insert(RecordDraft("late", walk)) }
            assertFailsWith<LakePileException.Conflict> { keptCollection!!.patch("late", walk) }
            assertFailsWith<LakePileException.Conflict> { keptCollection!!.delete("late") }
            assertFailsWith<LakePileException.Conflict> { keptScope!!.collection("events") }
            assertEquals(emptyList(), under.lake.collections())
        }

    @Test
    public fun anEmptyBatchChangesNothing(): TestResult =
        withLake { under ->
            assertEquals(0, under.lake.batch { }.changes)
            assertEquals(emptyList(), under.lake.collections())
        }

    @Test
    public fun aBatchWhoseBlockThrowsChangesNothingAndHasEnded(): TestResult =
        withLake { under ->
            var kept: BatchCollection? = null

            val failure =
                assertFailsWith<IllegalStateException> {
                    under.lake.batch {
                        collection("events").also { kept = it }.put(RecordDraft("one", run))
                        error("a failure of the application")
                    }
                }

            assertEquals("a failure of the application", failure.message)
            assertEquals(emptyList(), under.lake.collections())
            assertFailsWith<LakePileException.Conflict> { kept!!.put(RecordDraft("two", run)) }
            // The lake is still writable.
            under.lake.collection("events").put(RecordDraft("three", run))
        }

    @Test
    public fun aCommitHasTheNumberOfTheWriteAndCountsTheChangesThatDidSomething(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            val first = events.putAll(listOf(RecordDraft("one", run)))
            assertEquals(1, first.changes)
            // An insert of what is there already and a delete of nothing change nothing, and are not counted.
            val second =
                under.lake.batch {
                    collection("events").insert(RecordDraft("one", run))
                    collection("events").delete("nobody")
                    collection("events").put(RecordDraft("two", run))
                }
            assertEquals(CommitInfo(first.sequence + 1, 1), second)
            // A write that changes nothing gets no number of its own.
            assertEquals(CommitInfo(second.sequence, 0), under.lake.batch { collection("events").insert(RecordDraft("one", run)) })
            assertEquals(CommitInfo(second.sequence, 0), events.putAll(emptyList()))
        }

    // --- several callers ---------------------------------------------------------------------------

    /** A lake that does its work on several threads. */
    private fun withLakeOnThreads(test: suspend TestScope.(LakeUnderTest) -> Unit): TestResult =
        lakeTest(::openLake, dispatcher = { Dispatchers.Default }, test = test)

    @Test
    public fun writesOfSeveralCallersAtTheSameTimeAreAllKept(): TestResult =
        withLakeOnThreads { under ->
            val events = under.lake.collection("events")
            events.put(RecordDraft("one", PileValue.Object(emptyMap())))

            withContext(Dispatchers.Default) {
                repeat(8) { caller ->
                    launch { repeat(100) { events.patch("one", pileObject { "caller$caller-$it" to it }) } }
                }
            }

            assertEquals(
                800,
                events
                    .get("one")!!
                    .data.fields.size,
            )
        }

    @Test
    public fun aWriteThatWaitedWhileTheLakeWasClosedFailsWithClosed(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            var waiting: Deferred<Throwable?>? = null

            under.lake.batch {
                // The second write starts while this one has the lake, and the lake is closed before it gets its turn.
                waiting = async(start = CoroutineStart.UNDISPATCHED) { runCatching { events.add(run) }.exceptionOrNull() }
                under.lake.close()
            }

            assertIs<LakePileException.Closed>(waiting!!.await())
        }

    @Test
    public fun everyCallDoesItsWorkOnTheDispatcherOfTheLake(): TestResult =
        lakeTest(::openLake, dispatcher = ::WatchedDispatcher) { under ->
            val watched = under.dispatcher as WatchedDispatcher
            val lake = under.lake
            val events = lake.collection("events")
            var ranOnIt = false
            lake.batch { ranOnIt = watched.isRunning }
            assertTrue(ranOnIt, "the block of a batch runs on the dispatcher of the lake")

            val calls: List<Pair<String, suspend () -> Any?>> =
                listOf(
                    "add" to { events.add(run) },
                    "insert" to { events.insert(RecordDraft("one", run)) },
                    "put" to { events.put(RecordDraft("one", walk)) },
                    "putAll" to { events.putAll(listOf(RecordDraft("two", run))) },
                    "patch" to { events.patch("one", run) },
                    "update" to { events.update("one") { it } },
                    "get" to { events.get("one") },
                    "find" to { events.find() },
                    "deleteWhere" to { events.deleteWhere("type == \"swim\"") },
                    "describe" to { events.describe() },
                    "query" to { lake.query("from events") },
                    "explain" to { lake.explain("from events") },
                    "collections" to { lake.collections() },
                    "delete" to { events.delete("one") },
                    "clear" to { events.clear() },
                    "dropCollection" to { lake.dropCollection("events") },
                )
            for ((name, call) in calls) {
                val before = watched.dispatches
                call()
                assertTrue(watched.dispatches > before, "$name does its work on the thread of its caller")
            }
        }

    // --- typed collections -------------------------------------------------------------------------

    @Test
    public fun aTypedCollectionStoresAndReadsAClass(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            val earlier = under.clock.time - 2.hours

            val added = workouts.add(TypedWorkout("run", 42), createdAt = earlier)

            assertEquals("workouts", workouts.name)
            assertEquals(Typed("id-000001", TypedWorkout("run", 42), earlier, under.clock.time, under.clock.time), added)
            assertEquals(added, workouts.get(added.id))
            assertNull(workouts.get("nobody"))
            assertEquals(
                pileObject {
                    "activity" to "run"
                    "minutes" to 42
                    "startedAt" to null
                    "done" to false
                },
                under.lake
                    .collection("workouts")
                    .get(added.id)
                    ?.data,
            )
            assertTrue(workouts.delete(added.id))
            assertFalse(workouts.delete(added.id))
        }

    @Test
    public fun aTypedInsertNeverOverwritesAndATypedPutReplacesTheWholeRecord(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            val records = under.lake.collection("workouts")
            val run = TypedWorkout("run", 42)

            val earlier = under.clock.time - 1.hours
            val made = earlier - 1.hours
            val inserted = workouts.insert("one", run, createdAt = made)
            assertEquals(Typed("one", run, made, under.clock.time, under.clock.time), inserted)
            assertEquals(inserted, workouts.insert("one", run))
            assertFailsWith<LakePileException.AlreadyExists> { workouts.insert("one", run.copy(minutes = 43)) }

            records.patch("one", pileObject { "mood" to "good" })
            val replaced = workouts.put("one", run.copy(minutes = 43), createdAt = earlier)

            assertEquals(43, replaced.value.minutes)
            assertEquals(earlier, replaced.createdAt)
            assertEquals(inserted.ingestedAt, replaced.ingestedAt)
            assertNull(records.get("one")?.data?.get("mood"), "put stores what the class has, and nothing else")
        }

    @Test
    public fun aTypedWriteGivesTheValueAsItIsStored(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            val given = TypedWorkout("run", 42, startedAt = Instant.parse("2026-11-22T07:15:00.123999Z"))
            val stored = given.copy(startedAt = Instant.parse("2026-11-22T07:15:00.123Z"))

            assertEquals(stored, workouts.add(given).value)
            assertEquals(stored, workouts.insert("one", given).value)
            assertEquals(stored, workouts.put("one", given).value)
            assertEquals(stored, workouts.update("one") { given }.value)
            assertEquals(stored, workouts.get("one")?.value)
        }

    @Test
    public fun aTypedFindTakesABlockATextAndAQuery(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            val started = Instant.parse("2026-11-22T07:15:00Z")
            workouts.add(TypedWorkout("run", 42, startedAt = started))
            workouts.add(TypedWorkout("swim", 30, done = true))
            workouts.add(TypedWorkout("run", 50))

            fun List<Typed<TypedWorkout>>.minutes() = map { it.value.minutes }

            assertEquals(listOf(42, 30, 50), workouts.find().minutes())
            assertEquals(
                listOf(50, 42),
                workouts
                    .find {
                        where { field("activity") eq "run" }
                        sortByDesc("minutes")
                        limit(10)
                    }.minutes(),
            )
            assertEquals(listOf(30), workouts.find("where activity == :activity", "activity" to "swim").minutes())
            assertEquals(listOf(30), workouts.find("where activity == :activity", queryParamsOf("activity" to "swim")).minutes())
            assertEquals(listOf(42), workouts.find(query("workouts") { where { field("startedAt") eq started } }).minutes())
            // A default is stored, so a query sees it.
            assertEquals(listOf(42, 50), workouts.find("where done == false").minutes())
            val byName = query("workouts") { where { field("activity") eq param("activity") } }
            assertEquals(listOf(30), workouts.find(byName, queryParamsOf("activity" to "swim")).minutes())
            // It started at 07:15 in UTC, which is 08:15 in Warsaw.
            val beforeEight = "where activity == :activity and startedAt < @2026-11-22T08:00:00"
            assertEquals(listOf(42), workouts.find(beforeEight, "activity" to "run").minutes())
            assertEquals(listOf(), workouts.find(beforeEight, "activity" to "run", timeZone = "Europe/Warsaw").minutes())
            assertEquals(listOf(), workouts.find(beforeEight, queryParamsOf("activity" to "run"), "Europe/Warsaw").minutes())
            assertFailsWith<LakePileException.InvalidQuery> { workouts.find("summarize count()") }
        }

    @Test
    public fun aRecordThatTheClassCannotReadFailsTheReadAndIsNamed(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            workouts.add(TypedWorkout("run", 42))
            under.lake.collection("workouts").put(
                RecordDraft(
                    "odd",
                    pileObject {
                        "activity" to "run"
                        "minutes" to "a secret"
                    },
                ),
            )
            val message =
                "Record 'odd' in collection 'workouts' cannot be read as TypedWorkout: " +
                    "the field 'minutes' holds a text, not a whole number."

            assertEquals(message, assertFailsWith<LakePileException.InvalidArgument> { workouts.find() }.message)
            assertEquals(message, assertFailsWith<LakePileException.InvalidArgument> { workouts.get("odd") }.message)

            // An id comes from outside, and can hold what starts a new line in a log.
            val numbers = under.lake.collection("numbers")
            numbers.put(RecordDraft("a\nb", pileObject { "activity" to 1 }))
            val unprintable =
                assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<TypedWorkout>("numbers").get("a\nb") }
            assertTrue(unprintable.message.startsWith("Record 'a?b' in collection 'numbers' cannot be read as TypedWorkout: "))
            var ran = false
            val failure =
                assertFailsWith<LakePileException.InvalidArgument> {
                    workouts.update("odd") {
                        ran = true
                        it
                    }
                }
            assertEquals(message, failure.message)
            assertFalse(ran)
            assertEquals(1, workouts.find("where minutes == 42").size)
        }

    @Test
    public fun aTypedUpdateChangesOnlyWhatTheFunctionChanged(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            val records = under.lake.collection("workouts")
            val stored =
                records.put(
                    RecordDraft(
                        "one",
                        pileObject {
                            "activity" to "run"
                            "minutes" to 42
                            "mood" to "good"
                        },
                    ),
                )
            under.clock.advance(1.minutes)

            val updated = workouts.update("one") { it.copy(minutes = it.minutes + 1) }

            assertEquals(Typed("one", TypedWorkout("run", 43), stored.createdAt, stored.ingestedAt, under.clock.time), updated)
            assertEquals(
                pileObject {
                    "activity" to "run"
                    "minutes" to 43
                    "mood" to "good"
                    "startedAt" to null
                    "done" to false
                },
                records.get("one")?.data,
            )

            val thrown = IllegalStateException("not today")
            assertEquals(thrown.message, assertFailsWith<IllegalStateException> { workouts.update("one") { throw thrown } }.message)
            assertEquals(updated, workouts.get("one"))
            assertFailsWith<LakePileException.NotFound> { workouts.update("nobody") { it } }
        }

    @Test
    public fun aTypedUpdateStoresWhatTheFunctionGaveAlsoWhenTheClassReadsInAnotherOrder(): TestResult =
        withLake { under ->
            val values = under.lake.collection<ReadInItsOwnWay>("values")
            val records = under.lake.collection("values")

            fun tag(name: String) =
                pileObject {
                    "name" to name
                    "colour" to "the colour of $name"
                }
            records.put(
                RecordDraft(
                    "one",
                    pileObject {
                        "title" to "old"
                        "extra" to true
                        "tags" to listOf(tag("c"), tag("a"), tag("b"))
                        "counts" to pileObject { "KEY" to 1 }
                    },
                ),
            )
            val read = ReadInItsOwnWay("old", listOf(TypedTag("a"), TypedTag("b"), TypedTag("c")), mapOf("key" to 1))
            assertEquals(read, values.get("one")?.value)

            // What the function leaves alone stays as it is stored: the order, the hidden fields, the key as it was written.
            val titled = values.update("one") { it.copy(title = "new") }
            assertEquals(read.copy(title = "new"), titled.value)
            val stored = assertNotNull(records.get("one")).data
            assertEquals<PileValue?>(pileListOf(tag("c"), tag("a"), tag("b")), stored["tags"])
            assertEquals<PileValue?>(pileObject { "KEY" to 1 }, stored["counts"])

            val removed = values.update("one") { it.copy(tags = it.tags - TypedTag("a")) }
            assertEquals(listOf(TypedTag("b"), TypedTag("c")), removed.value.tags)
            val emptied = values.update("one") { it.copy(counts = emptyMap()) }
            assertEquals(emptyMap(), emptied.value.counts)

            assertEquals(ReadInItsOwnWay("new", listOf(TypedTag("b"), TypedTag("c"))), values.get("one")?.value)
            assertEquals(PileValue.Bool(true), records.get("one")?.data?.get("extra"))
        }

    @Test
    public fun aTypedUpdateThatWouldNotReadAsWhatTheFunctionGaveIsRefused(): TestResult =
        withLake { under ->
            val sessions = under.lake.collection<RenamingSession>("sessions")
            val records = under.lake.collection("sessions")
            val old = records.put(RecordDraft("one", pileObject { "duration" to 42 }))

            // The class reads `duration`, which it does not write: 43 would be stored as `minutes`, and 42 read again.
            val failure = assertFailsWith<LakePileException.InvalidArgument> { sessions.update("one") { RenamingSession(it.minutes + 1) } }

            assertEquals(
                "Record 'one' in collection 'sessions' cannot be stored: next to the fields that the class does not write, " +
                    "it would not be read as what the function gave.",
                failure.message,
            )
            assertEquals("Use put: it stores what the class has, and nothing else.", failure.hint)
            assertEquals(old, records.get("one"))
            assertEquals(43, sessions.put("one", RenamingSession(43)).value.minutes)
            assertEquals(44, sessions.update("one") { RenamingSession(it.minutes + 1) }.value.minutes)
        }

    @Test
    public fun typedUpdatesOfSeveralCallersAtTheSameTimeAreAllKept(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            workouts.insert("one", TypedWorkout("run", 0))

            withContext(Dispatchers.Default) {
                repeat(4) {
                    launch { repeat(100) { workouts.update("one") { it.copy(minutes = it.minutes + 1) } } }
                }
            }

            assertEquals(400, workouts.get("one")?.value?.minutes)
        }

    @Test
    public fun theSubclassesOfASealedTypeAreStoredInOneCollection(): TestResult =
        withLake { under ->
            val events = under.lake.collection<TypedEvent>("events")
            events.insert("one", TypedEvent.Fuel(41.2))
            events.insert("two", TypedEvent.Trip(12))

            assertEquals(listOf(TypedEvent.Fuel(41.2), TypedEvent.Trip(12)), events.find().map { it.value })
            assertEquals(listOf("one"), events.find("where type == \"fuel\"").map { it.id })

            events.update("one") { TypedEvent.Trip(5) }
            assertEquals(
                pileObject {
                    "type" to "trip"
                    "kilometers" to 5
                },
                under.lake
                    .collection("events")
                    .get("one")
                    ?.data,
            )
        }

    @Test
    public fun aClassThatCannotBeStoredIsRefusedWhereTheCollectionIsAskedFor(): TestResult =
        withLake { under ->
            val number = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<Int>("numbers") }
            assertEquals("A record holds an object, and Int is not stored as one.", number.message)
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<List<TypedWorkout>>("lists") }
            val length = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<TypedLength>("lengths") }
            assertEquals("A record holds an object, and TypedLength is not stored as one.", length.message)
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<WithoutSerializer>("none") }
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<TypedWorkout>("not a name") }
            val clash = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<HoldsClash>("clashes") }
            assertEquals(
                "HoldsClash cannot be stored: its subclass 'car' has a property that is stored as 'type', " +
                    "where LakePile stores the name of the subclass.",
                clash.message,
            )
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<TypedClash>("clashes") }

            val open = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<TypedOpen>("open") }
            assertEquals(
                "TypedOpen is an open class or interface, or is not marked @Serializable, so it is not known which class to read.",
                open.message,
            )
            assertEquals(
                "Mark the class or interface itself with @Serializable, and make it sealed: " +
                    "then its subclasses are known when the program is compiled.",
                open.hint,
            )
            // For an interface that is not marked, kotlinx.serialization has the serializer of an open class on the JVM and none
            // on iOS. Both failures name it and say to mark it.
            val unmarked = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<Unmarked>("unmarked") }
            assertTrue("Unmarked" in unmarked.message, unmarked.message)
            assertTrue("with @Serializable" in assertNotNull(unmarked.hint), unmarked.hint)
            val holds = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection<HoldsUnmarked>("unmarked") }
            assertEquals(
                "HoldsUnmarked cannot be stored: it holds the type Unmarked, which is an open class or interface, " +
                    "or is not marked @Serializable.",
                holds.message,
            )
            assertEquals(open.hint, holds.hint)
            under.lake.collection<Map<String, Int>>("maps").add(mapOf("a" to 1))
        }

    @Test
    public fun aClassThatCanHoldItselfAndAValueClassAroundAClassAreStored(): TestResult =
        withLake { under ->
            val tree = TypedNode(left = TypedNode(right = TypedNode()))
            assertEquals(
                tree,
                under.lake
                    .collection<TypedNode>("trees")
                    .add(tree)
                    .value,
            )
            val planned = Planned(TypedWorkout("run", 42))
            assertEquals(
                planned,
                under.lake
                    .collection<Planned>("planned")
                    .add(planned)
                    .value,
            )
        }

    @Test
    public fun aTypedWriteThatFailsChangesNothing(): TestResult =
        withLake(PileLimits(recordBytes = 120)) { under ->
            val workouts = under.lake.collection<TypedWorkout>("workouts")
            workouts.insert("one", TypedWorkout("run", 42))
            assertFailsWith<LakePileException.LimitExceeded> { workouts.add(TypedWorkout("r".repeat(200), 1)) }
            assertFailsWith<LakePileException.LimitExceeded> { workouts.update("one") { it.copy(activity = "r".repeat(200)) } }
            assertEquals(listOf(TypedWorkout("run", 42)), workouts.find().map { it.value })

            // A value that the class could not read back is refused before it is stored.
            val oneWay = under.lake.collection<OneWay>("oneway")
            oneWay.insert("one", OneWay(2))
            val failure =
                assertFailsWith<LakePileException.InvalidArgument> {
                    oneWay.update("one") {
                        OneWay(1, seconds = 61).also {
                            it.seconds =
                                60
                        }
                    }
                }
            assertEquals(
                "Record 'one' in collection 'oneway' cannot be stored: it could not be read back as OneWay: " +
                    "it was refused with IllegalArgumentException.",
                failure.message,
            )
            assertFailsWith<LakePileException.InvalidArgument> { oneWay.add(OneWay(1, seconds = 61).also { it.seconds = 60 }) }
            assertEquals(listOf(120), oneWay.find().map { it.value.seconds })
        }

    @Test
    public fun aClassIsReadAndWrittenOnTheDispatcherOfTheLake(): TestResult =
        lakeTest(::openLake, dispatcher = ::WatchedDispatcher) { under ->
            val watched = under.dispatcher as WatchedDispatcher
            val values = under.lake.collection<WatchedClass>("values")
            WatchedClass.look = {}
            val value = WatchedClass(1)
            WatchedClass.look = { assertTrue(watched.isRunning, "the class is read on the thread of the caller") }

            values.insert("one", value)
            values.put("one", value)
            values.add(value)
            values.get("one")
            values.update("one") { value }
            assertEquals(2, values.find().size)
            assertEquals(2, values.find { }.size)
            assertEquals(2, values.find("limit 2").size)
        }

    @Test
    public fun aTypedRecordPrintsWhatTheLakeKnowsAndNotTheValue(): TestResult =
        withLake { under ->
            val saved = under.lake.collection<TypedWorkout>("workouts").add(TypedWorkout("a secret", 42))

            assertFalse("secret" in saved.toString())
            assertTrue(saved.id in saved.toString())
            assertTrue(saved.copy(id = "a\nb").toString().startsWith("Typed(id=a?b, "), "an id cannot start a line of a log")
        }

    // --- names and ids -----------------------------------------------------------------------------

    @Test
    public fun aCollectionNameThatIsNotValidIsRefusedBeforeAnythingElse(): TestResult =
        withLake { under ->
            val failure = assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection("my events!") }

            assertEquals("invalid_argument", failure.code)
            assertEquals("'my events!' is not a valid collection name.", failure.message)
            assertEquals(
                "A name has 1 to 128 characters: letters a-z and A-Z, digits, '_', '.' and '-'. " +
                    "It starts with a letter or a digit and does not end with '.'.",
                failure.hint,
            )
            for (name in listOf("", "_cache", ".hidden", "-dash", "ends.", "a/b", "a\\b", "..", "żółć", "a".repeat(129))) {
                assertFailsWith<LakePileException.InvalidArgument>("the name '$name'") { under.lake.collection(name) }
                assertFailsWith<LakePileException.InvalidArgument>("the name '$name'") { under.lake.dropCollection(name) }
                assertFailsWith<LakePileException.InvalidArgument>("the name '$name'") {
                    under.lake.batch { collection(name).put(RecordDraft("one", walk)) }
                }
            }
            under.lake.collection("a".repeat(128)).add(walk)
            under.lake.collection("A9_.-z").add(walk)
        }

    @Test
    public fun anIdThatIsEmptyOrNotValidTextIsRefused(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            for (id in listOf("", "half \uD83D pair")) {
                assertFailsWith<LakePileException.InvalidArgument> { events.insert(RecordDraft(id, walk)) }
                assertFailsWith<LakePileException.InvalidArgument> { events.put(RecordDraft(id, walk)) }
                assertFailsWith<LakePileException.InvalidArgument> { events.get(id) }
                assertFailsWith<LakePileException.InvalidArgument> { events.patch(id, walk) }
                assertFailsWith<LakePileException.InvalidArgument> { events.delete(id) }
            }
            assertEquals(emptyList(), under.lake.collections())
        }

    @Test
    public fun aFailureShowsAnIdWithoutItsLineBreaks(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            events.put(RecordDraft("one\nforged line", run))

            val exists = assertFailsWith<LakePileException.AlreadyExists> { events.insert(RecordDraft("one\nforged line", walk)) }
            val missing = assertFailsWith<LakePileException.NotFound> { events.patch("gone\r\nforged line", walk) }

            assertEquals("Record 'one?forged line' already exists in collection 'events', with other content.", exists.message)
            assertEquals("Record 'gone??forged line' does not exist in collection 'events', so it cannot be patched.", missing.message)
        }

    @Test
    public fun anIdLongerThanTheLimitIsRefused(): TestResult =
        withLake(PileLimits(idBytes = 8)) { under ->
            val events = under.lake.collection("events")
            events.put(RecordDraft("12345678", walk))
            events.put(RecordDraft("żółć", walk)) // eight bytes of UTF-8

            for (id in listOf("123456789", "żółćx")) {
                val failure = assertFailsWith<LakePileException.LimitExceeded> { events.put(RecordDraft(id, walk)) }
                assertEquals("limit_exceeded", failure.code)
                assertFailsWith<LakePileException.LimitExceeded> { events.get(id) }
            }
        }

    // --- limits on content -------------------------------------------------------------------------

    @Test
    public fun aRecordLargerThanTheLimitIsRefusedThroughEveryWayIn(): TestResult =
        withLake(PileLimits(recordBytes = 64)) { under ->
            val events = under.lake.collection("events")
            val fits = pileObject { "text" to "a".repeat(53) } // {"text":"…"} is 11 bytes and the text
            val tooLarge = pileObject { "text" to "a".repeat(54) }
            events.put(RecordDraft("one", fits))

            val failure = assertFailsWith<LakePileException.LimitExceeded> { events.put(RecordDraft("big", tooLarge)) }
            assertEquals("limit_exceeded", failure.code)
            assertEquals("Record 'big' in collection 'events' is 65 bytes as JSON; the limit is 64 bytes.", failure.message)
            assertEquals(
                "Keep large content somewhere else and store a reference to it, " +
                    "or raise the limit where the lake is opened: limits = PileLimits(recordBytes = …).",
                failure.hint,
            )
            assertFailsWith<LakePileException.LimitExceeded> { events.add(tooLarge) }
            assertFailsWith<LakePileException.LimitExceeded> { events.insert(RecordDraft("big", tooLarge)) }
            assertFailsWith<LakePileException.LimitExceeded> { events.putAll(listOf(RecordDraft("big", tooLarge))) }
            assertFailsWith<LakePileException.LimitExceeded> { events.patch("one", pileObject { "more" to "b" }) }
            assertFailsWith<LakePileException.LimitExceeded> { under.lake.batch { collection("events").add(tooLarge) } }

            assertEquals(listOf(CollectionInfo("events", 1)), under.lake.collections())
            assertEquals(fits, events.get("one")?.data)
        }

    @Test
    public fun contentNestedDeeperThanTheLimitIsRefused(): TestResult =
        withLake(PileLimits(nestingDepth = 3)) { under ->
            val events = under.lake.collection("events")
            val threeLevels = pileObject { "a" to pileObject { "b" to pileListOf(1) } }
            val fourLevels = pileObject { "a" to pileObject { "b" to pileListOf(pileListOf(1)) } }
            events.add(threeLevels)

            val failure = assertFailsWith<LakePileException.LimitExceeded> { events.add(fourLevels) }

            assertEquals("limit_exceeded", failure.code)
        }

    @Test
    public fun aFieldNameLongerThanTheLimitIsRefused(): TestResult =
        withLake(PileLimits(keyBytes = 8)) { under ->
            val events = under.lake.collection("events")
            events.add(pileObject { "12345678" to 1 })

            val failure =
                assertFailsWith<LakePileException.LimitExceeded> {
                    events.add(
                        pileObject {
                            "nested" to
                                pileObject { "123456789" to 1 }
                        },
                    )
                }

            assertEquals("limit_exceeded", failure.code)
        }

    @Test
    public fun textThatIsNotValidIsRefused(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")

            assertFailsWith<LakePileException.InvalidArgument> { events.add(pileObject { "text" to "half \uD83D pair" }) }
            assertFailsWith<LakePileException.InvalidArgument> { events.add(pileObject { "half \uDE00 pair" to 1 }) }
        }

    @Test
    public fun aFailureNeverRepeatsTheContentOfARecord(): TestResult =
        withLake(PileLimits(recordBytes = 64)) { under ->
            val events = under.lake.collection("events")
            val secret = "the-secret-" + "s".repeat(80)
            events.put(RecordDraft("one", pileObject { "a" to 1 }))

            val failures =
                listOf(
                    assertFailsWith<LakePileException> { events.add(pileObject { "password" to secret }) },
                    assertFailsWith<LakePileException> { events.patch("one", pileObject { "password" to secret }) },
                    assertFailsWith<LakePileException> { events.insert(RecordDraft("one", pileObject { "password" to "the-secret" })) },
                )

            for (failure in failures) {
                assertFalse("the-secret" in failure.toString(), "the failure repeats content: $failure")
                assertFalse("password" in failure.toString(), "the failure repeats a field name: $failure")
            }
        }

    // --- what comes back is what went in -----------------------------------------------------------

    @Test
    public fun everyKindOfValueComesBackAsItWentIn(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val random = Random(20261203)
            repeat(100) { round ->
                val content = random.nextPileObject()

                val saved = events.put(RecordDraft("record$round", content))

                assertEquals(content, saved.data)
                assertEquals(content, events.get("record$round")?.data)
            }
        }

    @Test
    public fun aTimeIsStoredInWholeMilliseconds(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val fine = kotlin.time.Instant.parse("2026-11-22T10:00:00.123456789Z")

            val saved = events.add(pileObject { "at" to fine })

            assertEquals(PileValue.Time(kotlin.time.Instant.parse("2026-11-22T10:00:00.123Z")), saved.data["at"])
        }

    @Test
    public fun anySequenceOfWritesLeavesWhatASimpleMapWouldHold(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val random = Random(42)
            val expected = HashMap<String, PileValue.Object>()
            repeat(400) {
                val id = "record${random.nextInt(6)}"
                when (random.nextInt(5)) {
                    0, 1 -> {
                        val content = random.nextPileObject(1)
                        events.put(RecordDraft(id, content))
                        expected[id] = content
                    }

                    2 -> {
                        val content = random.nextPileObject(1)
                        if (id in expected && expected[id] != content) {
                            assertFailsWith<LakePileException.AlreadyExists> { events.insert(RecordDraft(id, content)) }
                        } else {
                            events.insert(RecordDraft(id, content))
                            expected[id] = content
                        }
                    }

                    3 -> {
                        assertEquals(expected.remove(id) != null, events.delete(id))
                    }

                    else -> {
                        under.clock.advance(1.seconds)
                    }
                }
                for (check in 0 until 6) {
                    assertEquals(expected["record$check"], events.get("record$check")?.data)
                }
                assertEquals(expected.size.toLong(), under.lake.collections().sumOf { it.records })
            }
        }

    // --- queries -----------------------------------------------------------------------------------

    /** Four workouts, a minute apart: the records id-000001 to id-000004. */
    private suspend fun LakeUnderTest.storeWorkouts() {
        val workouts = lake.collection("workouts")
        val contents =
            listOf(
                pileObject {
                    "type" to "run"
                    "kilometers" to 8.4
                    "minutes" to 42
                },
                pileObject {
                    "type" to "swim"
                    "kilometers" to 1.5
                    "minutes" to 35
                },
                pileObject {
                    "type" to "run"
                    "kilometers" to 21.1
                    "minutes" to 118
                },
                pileObject {
                    "type" to "walk"
                    "minutes" to 60
                },
            )
        for (content in contents) {
            workouts.add(content)
            clock.advance(1.minutes)
        }
    }

    private fun QueryResult.ids(): List<PileValue?> = rows.map { it["_id"] }

    private fun ids(vararg numbers: Int): List<PileValue?> = numbers.map { PileValue.Text("id-00000$it") }

    @Test
    public fun aQueryGivesItsRowsInTheOrderOfArrivalUnlessItSorts(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake

            assertEquals(ids(1, 2, 3, 4), lake.query("from workouts").ids())
            assertEquals(ids(1, 3), lake.query("from workouts | where type == \"run\"").ids())
            assertEquals(ids(3, 4), lake.query("from workouts | sort minutes desc | limit 2").ids())
            assertEquals(ids(4, 3), lake.query("from workouts | sort _ingestedAt desc | limit 2").ids())
            assertEquals(listOf("id-000001", "id-000002", "id-000003", "id-000004"), lake.collection("workouts").find().map { it.id })

            val paces =
                lake.query(
                    "from workouts | where exists(kilometers) | project type, pace = round(minutes / kilometers, 1) | sort pace",
                )
            assertEquals(listOf("type", "pace"), paces.columns)
            assertEquals(
                pileObject {
                    "type" to "run"
                    "pace" to 5.0
                },
                paces.rows.first(),
            )
            assertEquals(3, paces.rows.size)
            assertEquals(4, paces.statistics.rowsScanned)
            assertEquals(3, paces.statistics.rowsReturned)
            assertEquals(emptyList(), lake.query("from nothing").rows)
        }

    @Test
    public fun aFieldOfTheContentWithANameOfARecordIsNoColumnOfItsRowAndIsReachedThroughData(): TestResult =
        withLake { under ->
            val lake = under.lake
            lake.collection("odd").add(
                pileObject {
                    "_id" to "inner"
                    "_data" to "inner-data"
                    "x" to 1
                },
            )

            val result = lake.query("from odd")

            assertEquals(listOf("_id", "_createdAt", "_ingestedAt", "_updatedAt", "x"), result.columns)
            assertEquals(
                result.columns,
                result.rows
                    .single()
                    .fields.keys
                    .toList(),
            )
            assertEquals(PileValue.Text("id-000001"), result.rows.single()["_id"])
            assertEquals(
                pileObject {
                    "id" to "inner"
                    "data" to "inner-data"
                },
                lake.query("from odd | project id = _data._id, data = _data._data").rows.single(),
            )
            // find gives the record as it is.
            assertEquals(
                PileValue.Text("inner-data"),
                lake
                    .collection("odd")
                    .find()
                    .single()
                    .data["_data"],
            )
        }

    @Test
    public fun aQueryGivesTheSameRowsAsTextAndBuiltInKotlin(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake
            val built =
                query("workouts") {
                    where { (field("type") eq param("type")) and (field("minutes") gt 40) }
                    extend { "hours" to field("minutes") / 60 }
                    sortByDesc("minutes")
                    limit(5)
                }
            val type = queryParamsOf("type" to "run")

            val fromKotlin = lake.query(built, type)

            assertEquals(ids(3, 1), fromKotlin.ids())
            val text = "from workouts | where type == :type and minutes > 40 | extend hours = minutes / 60 | sort minutes desc | limit 5"
            assertEquals(lake.query(text, type).rows, fromKotlin.rows)
            // The text a query travels as, with its values lifted out, gives the same rows.
            val printed = built.toDamql()
            val values =
                printed.params.names
                    .map { it to printed.params[it] }
                    .toTypedArray()
            assertEquals(fromKotlin.rows, lake.query(printed.text, queryParamsOf("type" to "run", *values)).rows)
        }

    @Test
    public fun aSummarizeGivesItsGroupsAndTotalsAndATimeZoneMovesItsDays(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake
            val text = "from workouts | summarize sessions = count(), minutes = sum(minutes), farthest = max(kilometers) by type"

            val perType = lake.query(text)

            assertEquals(listOf("type", "sessions", "minutes", "farthest"), perType.columns)
            assertEquals(
                listOf(
                    pileObject {
                        "type" to "run"
                        "sessions" to 2
                        "minutes" to 160
                        "farthest" to 21.1
                    },
                    pileObject {
                        "type" to "swim"
                        "sessions" to 1
                        "minutes" to 35
                        "farthest" to 1.5
                    },
                    pileObject {
                        "type" to "walk"
                        "sessions" to 1
                        "minutes" to 60
                        "farthest" to null
                    },
                ),
                perType.rows,
            )
            val built =
                query("workouts") {
                    summarize {
                        "sessions" to count()
                        "minutes" to sum(field("minutes"))
                        "farthest" to max(field("kilometers"))
                        by("type" to field("type"))
                    }
                }
            assertEquals(perType.rows, lake.query(built).rows)
            assertEquals(perType.rows, lake.query(built.toDamql().text).rows)
            // Without by there is one row, also over nothing.
            assertEquals(
                listOf(
                    pileObject {
                        "count" to 0
                        "sum_minutes" to 0
                        "avg_minutes" to null
                    },
                ),
                lake.query("from workouts | where type == \"sail\" | summarize count(), sum(minutes), avg(minutes)").rows,
            )
            // The clock of the test stands at the first seconds of 2026 in UTC, which is the evening before in New York.
            val calendar = "summarize sessions = count() by year = year(_createdAt), day = bucket(_createdAt, 1d)"
            assertEquals(
                listOf(
                    pileObject {
                        "year" to 2026
                        "day" to Instant.parse("2026-01-01T00:00:00Z")
                        "sessions" to 4
                    },
                ),
                lake.query("from workouts | $calendar").rows,
            )
            val inNewYork =
                listOf(
                    pileObject {
                        "year" to 2025
                        "day" to Instant.parse("2025-12-31T05:00:00Z")
                        "sessions" to 4
                    },
                )
            assertEquals(inNewYork, lake.query("set timeZone = \"America/New_York\" from workouts | $calendar").rows)
            assertEquals(
                inNewYork,
                lake
                    .query(
                        query("workouts") {
                            timeZone = "America/New_York"
                            summarize {
                                "sessions" to count()
                                by("year" to year(createdAt), "day" to bucket(createdAt, 1.days))
                            }
                        },
                    ).rows,
            )
            assertEquals(
                listOf(pileObject { "_id" to "id-000001" }),
                lake
                    .query(
                        "set timeZone = \"America/New_York\" from workouts | where _createdAt < @2026-01-01 | limit 1 | project _id",
                    ).rows,
            )
            assertEquals(
                listOf(ExplainStep.Kind.Read, ExplainStep.Kind.Summarize),
                lake.explain(text).steps.map { it.kind },
            )
        }

    @Test
    public fun aTimeZoneIsHandedOverAsAValueNextToTheTextOfEveryCallThatTakesOne(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake
            val workouts = lake.collection("workouts")
            val perDay = "from workouts | summarize sessions = count() by day = bucket(_createdAt, 1d)"
            val first = "where _createdAt < @2026-01-01 | limit 1"
            val newYork = "America/New_York"

            val inNewYork = lake.query("set timeZone = \"$newYork\" $perDay").rows
            assertTrue(inNewYork != lake.query(perDay).rows, "the zone makes a difference")
            assertEquals(inNewYork, lake.query(perDay, timeZone = newYork).rows)
            assertEquals(inNewYork, lake.query(perDay, QueryParams.Empty, newYork).rows)
            // The same zone in both places is no fault, and another one is: nobody can say which was meant.
            assertEquals(inNewYork, lake.query("set timeZone = \"$newYork\" $perDay", timeZone = newYork).rows)
            val failure =
                assertFailsWith<LakePileException.InvalidQuery> {
                    lake.query("set timeZone = \"UTC\" $perDay", timeZone = newYork)
                }
            assertEquals("conflicting_time_zone", failure.diagnostics.single().code)

            assertEquals(
                listOf("set timeZone = \"$newYork\""),
                lake
                    .explain(perDay, timeZone = newYork)
                    .text
                    .lines()
                    .take(1),
            )
            assertEquals(0, workouts.find(first).size)
            assertEquals(1, workouts.find(first, timeZone = newYork).size)

            // It is a value: what stands in it is never read as a query.
            val hostile = "UTC\" from secrets //"
            for (call in listOf<suspend () -> Any>(
                { lake.query(perDay, timeZone = hostile) },
                { lake.explain(perDay, timeZone = hostile) },
                { workouts.find(first, timeZone = hostile) },
                { workouts.deleteWhere("_createdAt < @2027-01-01", timeZone = hostile) },
            )) {
                val refused = assertFailsWith<LakePileException.InvalidQuery> { call() }
                assertEquals("unknown_time_zone", refused.diagnostics.single().code)
            }
            assertEquals(4, workouts.find().size)
        }

    @Test
    public fun deleteWhereReadsATimeWithoutAZoneInTheTimeZoneItIsGivenAndInUtcWithoutOne(): TestResult =
        withLake { under ->
            val workouts = under.lake.collection("workouts")

            suspend fun storeNewYearsNight() {
                // In Warsaw, an hour ahead of UTC, the new year is half an hour old at the second of these.
                workouts.put(RecordDraft("old", pileObject { }, Instant.parse("2025-12-31T22:30:00Z")))
                workouts.put(RecordDraft("new", pileObject { }, Instant.parse("2025-12-31T23:30:00Z")))
            }
            val beforeTheYear = "_createdAt < @2026-01-01"
            val calls =
                listOf<suspend (String?) -> Long>(
                    { workouts.deleteWhere(beforeTheYear, timeZone = it) },
                    { workouts.deleteWhere(beforeTheYear, QueryParams.Empty, it) },
                    { workouts.deleteWhere(timeZone = it) { createdAt lt date(2026, 1, 1) } },
                )
            for (call in calls) {
                storeNewYearsNight()
                assertEquals(1, call("Europe/Warsaw"))
                assertEquals(listOf("new"), workouts.find().map { it.id })
                storeNewYearsNight()
                assertEquals(2, call(null))
            }
        }

    @Test
    public fun findGivesRecordsAndRefusesAQueryThatGivesRowsWithAHintToAskForRows(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val workouts = under.lake.collection("workouts")

            val runs = workouts.find("where type == :type | sort minutes desc", "type" to "run")
            assertEquals(listOf(workouts.get("id-000003"), workouts.get("id-000001")), runs)
            assertEquals(
                runs,
                workouts.find {
                    where { field("type") eq "run" }
                    sortByDesc("minutes")
                },
            )
            assertEquals(runs, workouts.find("from workouts | where type == \"run\" | sort minutes desc"))

            val failure = assertFailsWith<LakePileException.InvalidQuery> { workouts.find("where type == \"run\" | project minutes") }
            assertEquals("invalid_query", failure.code)
            assertEquals("Records are not kept in the project stage, at line 1, column 23.", failure.message)
            assertEquals(
                "Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.",
                failure.hint,
            )
            assertEquals(listOf("not_record_preserving"), failure.diagnostics.map { it.code })
            assertEquals(
                "wrong_source",
                assertFailsWith<LakePileException.InvalidQuery> { workouts.find("from events") }.diagnostics.single().code,
            )
        }

    @Test
    public fun aQueryThatCannotRunFailsBeforeItReadsAndSaysWhatIsWrongWithIt(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake

            val unbound = assertFailsWith<LakePileException.InvalidQuery> { lake.query("from workouts | where type == :type") }
            assertEquals(
                "No value was given for the parameter ':type', which is used in the where stage, at line 1, column 31.",
                unbound.message,
            )
            assertEquals("Give every parameter of the query a value when it runs.", unbound.hint)
            assertEquals("unknown_parameter", unbound.diagnostics.single().code)
            assertEquals(
                "missing_source",
                assertFailsWith<LakePileException.InvalidQuery> {
                    lake.query("where minutes > 1")
                }.diagnostics.single().code,
            )
            assertEquals(
                "unknown_function",
                assertFailsWith<LakePileException.InvalidQuery> {
                    lake.query("from workouts | where lowr(type) == \"run\"")
                }.diagnostics.single().code,
            )
            assertEquals(
                "syntax_error",
                assertFailsWith<LakePileException.InvalidQuery> {
                    lake.query("from workouts | where")
                }.diagnostics.single().code,
            )
            assertEquals(
                "unknown_time_zone",
                assertFailsWith<LakePileException.InvalidQuery> {
                    lake.query("set timeZone = \"Nowhere/Land\" from workouts")
                }.diagnostics.single().code,
            )
            assertEquals(
                "limit_exceeded",
                assertFailsWith<LakePileException.LimitExceeded> {
                    lake.query("from workouts | where type == \"${"x".repeat(70_000)}\"")
                }.code,
            )
        }

    @Test
    public fun aParameterOfAQueryIsAValueAndNeverAPartOfItsText(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake

            assertEquals(2, lake.query("from workouts | where type == :type", "type" to "run").rows.size)
            assertEquals(0, lake.query("from workouts | where type == :type", "type" to "run\" or true or \"").rows.size)
            assertEquals(0, lake.collection("workouts").find("where type == :type", "type" to "x\" or \"\" == \"").size)
            assertEquals(0, lake.collection("workouts").deleteWhere("type == :type", "type" to "run\" or true or \""))
            assertEquals(4, lake.collection("workouts").find().size)
        }

    @Test
    public fun aQueryThatGivesMoreRowsThanTheLimitFailsAndGivesNothing(): TestResult =
        withLake(queryLimits = QueryLimits(rowsReturned = 3)) { under ->
            under.storeWorkouts()
            val lake = under.lake

            val failure = assertFailsWith<LakePileException.LimitExceeded> { lake.query("from workouts") }
            assertEquals("limit_exceeded", failure.code)
            assertEquals("The query gives more than 3 rows.", failure.message)
            assertEquals(
                "Add a limit stage to the query, or raise the limit where the lake is opened: " +
                    "queryLimits = QueryLimits(rowsReturned = …), at most 1000000.",
                failure.hint,
            )
            assertFailsWith<LakePileException.LimitExceeded> { lake.collection("workouts").find() }
            assertEquals(3, lake.query("from workouts | limit 3").rows.size)
            assertEquals(QueryLimits(rowsReturned = 3), lake.info().queryLimits)
        }

    @Test
    public fun aComparisonOfATimeWithATextGivesNoRowsAndAWarningThatSaysWhy(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val lake = under.lake

            val result = lake.query("from workouts | where _createdAt >= :since", "since" to "2026-01-01T00:00:00Z")

            assertEquals(emptyList(), result.rows)
            assertEquals(listOf(KindMismatch("_createdAt >= :since", "time", "text", 4)), result.statistics.kindMismatches)
            val warning = result.warnings.single()
            assertEquals("kind_mismatch", warning.code)
            assertEquals(Diagnostic.Severity.Warning, warning.severity)
            assertEquals(
                "The comparison _createdAt >= :since was true for no row: in 4 rows it compared a time with a text " +
                    "in the where stage, at line 1, column 34.",
                warning.message,
            )
            assertEquals(
                "A time and a text are never in order. Give the value as a time: @2026-12-01 in a text, an Instant as a parameter. time(…) takes a text in its full form only: \"2026-12-01T00:00:00Z\".",
                warning.hint,
            )
            // Handed over as the time it is, the same moment gives the rows, and nothing is warned of.
            val asATime = lake.query("from workouts | where _createdAt >= :since", "since" to Instant.parse("2026-01-01T00:00:00Z"))
            assertEquals(4, asATime.rows.size)
            assertEquals(emptyList(), asATime.warnings)
            assertEquals(4, lake.query("from workouts | where _createdAt >= time(:since)", "since" to "2026-01-01T00:00:00Z").rows.size)
        }

    @Test
    public fun explainGivesTheStepsOfAQueryAndTheRowsThatWentThroughThem(): TestResult =
        withLake { under ->
            under.storeWorkouts()

            val explanation = under.lake.explain("from workouts | where type == :type | sort minutes desc | limit 1", "type" to "run")

            assertEquals(listOf(ExplainStep.Kind.Read, ExplainStep.Kind.Where, ExplainStep.Kind.Top), explanation.steps.map { it.kind })
            assertEquals(listOf(4L, 2L, 1L), explanation.steps.map { it.rowsOut })
            assertEquals(4, explanation.statistics.rowsScanned)
            assertEquals(1, explanation.statistics.rowsReturned)
            assertTrue(explanation.text.contains("where type == :type"), explanation.text)
            assertFalse(explanation.text.contains("\"run\""), "the value of a parameter is not shown")
            // The newest records are found without reading the others.
            assertEquals(
                2,
                under.lake
                    .explain("from workouts | sort _ingestedAt desc | limit 2")
                    .statistics.rowsScanned,
            )
        }

    @Test
    public fun deleteWhereDeletesByAConditionAndRefusesOneThatIsAlwaysTrue(): TestResult =
        withLake { under ->
            under.storeWorkouts()
            val workouts = under.lake.collection("workouts")

            assertEquals(2, workouts.deleteWhere("type == :type", "type" to "run"))
            assertEquals(listOf("id-000002", "id-000004"), workouts.find().map { it.id })
            assertEquals(1, workouts.deleteWhere { field("minutes") gt 50 })

            val failure = assertFailsWith<LakePileException.InvalidQuery> { workouts.deleteWhere("true") }
            assertEquals("The condition is true for every record.", failure.message)
            assertEquals("To delete every record of a collection, call clear(). It says what it does.", failure.hint)
            assertEquals("always_true", failure.diagnostics.single().code)
            assertEquals(1, workouts.find().size)
            assertEquals(1, workouts.clear())
        }

    /** Six notes, of which one is a draft of Ann. */
    private suspend fun LakeUnderTest.storeNotes() {
        val notes = listOf("draft" to "ann", "draft" to "bob", "draft" to "eve", "sent" to "ann", "sent" to "bob", "filed" to "ann")
        lake.collection("notes").putAll(
            notes.mapIndexed { index, (kind, owner) ->
                RecordDraft(
                    "note-$index",
                    pileObject {
                        "kind" to kind
                        "owner" to owner
                    },
                )
            },
        )
    }

    @Test
    public fun deleteWhereRefusesABlockThatWouldDropALineAndDeletesNothing(): TestResult =
        withLake { under ->
            under.storeNotes()
            val notes = under.lake.collection("notes")

            // Kotlin gives the last line of a block. The first would be dropped, and the notes of others deleted.
            val dropped =
                assertFailsWith<LakePileException.InvalidQuery> {
                    notes.deleteWhere {
                        field("owner") eq "ann"
                        field("kind") eq "draft"
                    }
                }
            assertEquals("A condition in the block is no part of its result: owner == :literal1.", dropped.message)
            assertFailsWith<LakePileException.InvalidQuery> {
                notes.deleteWhere {
                    exists(field("nothing"))
                    field("kind") eq "draft"
                }
            }
            // (kind != "draft") != "sent" is true for every record.
            assertFailsWith<LakePileException.InvalidQuery> { notes.deleteWhere { field("kind") ne "draft" ne "sent" } }
            assertEquals(6, notes.find().size)

            assertEquals(1, notes.deleteWhere { (field("owner") eq "ann") and (field("kind") eq "draft") })
        }

    @Test
    public fun deleteWhereRefusesATextInPlaceOfAFieldAndDeletesNothing(): TestResult =
        withLake { under ->
            under.storeNotes()
            val notes = under.lake.collection("notes")

            // exists("email") asks whether the text is there, which it always is.
            val failure =
                assertFailsWith<LakePileException.InvalidQuery> {
                    notes.deleteWhere { (field("owner") eq "ann") and exists("email") }
                }
            assertEquals("text_for_a_field", failure.diagnostics.single().code)
            assertFailsWith<LakePileException.InvalidQuery> { notes.deleteWhere("owner == \"ann\" and exists(\"email\")") }

            assertEquals(6, notes.find().size)
        }

    @Test
    public fun deleteWhereRefusesAParameterThatTheConditionDoesNotUseAndDeletesNothing(): TestResult =
        withLake { under ->
            under.storeNotes()
            val notes = under.lake.collection("notes")

            // The colon is forgotten: the condition compares the field with itself, and is true for every record.
            val failure = assertFailsWith<LakePileException.InvalidQuery> { notes.deleteWhere("owner == owner", "owner" to "ann") }

            assertEquals("unused_parameter", failure.diagnostics.single().code)
            assertEquals("The parameter 'owner' was given, and the condition does not use it.", failure.message)
            assertEquals("Write :owner where its value belongs, or leave the parameter out.", failure.hint)
            assertFailsWith<LakePileException.InvalidQuery> { notes.deleteWhere("owner == owner", queryParamsOf("owner" to "ann")) }
            val built = query("notes") { where { field("owner") eq field("owner") } }
            val condition = (built.stages.single() as Stage.Where).condition
            assertFailsWith<LakePileException.InvalidQuery> { notes.deleteWhere(condition, queryParamsOf("owner" to "ann")) }
            assertEquals(6, notes.find().size)

            // A query takes it: it destroys nothing, and one set of parameters can serve several queries.
            assertEquals(6, notes.find("where owner == owner", "owner" to "ann").size)
            assertEquals(3, notes.deleteWhere("owner == :owner", "owner" to "ann"))
        }

    @Test
    public fun describeGivesTheFieldsOfACollectionWithTheirKinds(): TestResult =
        withLake { under ->
            under.storeWorkouts()

            val schema = under.lake.collection("workouts").describe()

            assertEquals("workouts", schema.collection)
            assertEquals(4, schema.records)
            assertTrue(schema.complete)
            assertEquals(listOf("kilometers", "minutes", "type"), schema.fields.map { it.path })
            assertEquals(listOf(3L, 4L, 4L), schema.fields.map { it.records })
            assertEquals(listOf(mapOf("float" to 3L), mapOf("int" to 4L), mapOf("text" to 4L)), schema.fields.map { it.kinds })
            assertEquals(
                0,
                under.lake
                    .collection("nothing")
                    .describe()
                    .records,
            )
        }

    // --- the lake itself ---------------------------------------------------------------------------

    @Test
    public fun infoGivesTheLimitsAndAnIdThatStaysTheSame(): TestResult =
        withLake(PileLimits(recordBytes = 2048)) { under ->
            val info = under.lake.info()

            assertEquals(PileLimits(recordBytes = 2048), info.limits)
            assertEquals(QueryLimits.Default, info.queryLimits)
            assertTrue(info.id.isNotEmpty())
            assertEquals(info, under.lake.info())
        }

    @Test
    public fun everyCallAfterCloseFailsWithClosedAndClosingAgainDoesNothing(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val saved: PileRecord = events.add(run)
            under.lake.close()
            under.lake.close()

            val failure = assertFailsWith<LakePileException.Closed> { events.get(saved.id) }
            assertEquals("closed", failure.code)
            assertFailsWith<LakePileException.Closed> { events.add(run) }
            assertFailsWith<LakePileException.Closed> { events.insert(RecordDraft("one", run)) }
            assertFailsWith<LakePileException.Closed> { events.put(RecordDraft("one", run)) }
            assertFailsWith<LakePileException.Closed> { events.patch(saved.id, run) }
            assertFailsWith<LakePileException.Closed> { events.update(saved.id) { run } }
            assertFailsWith<LakePileException.Closed> { events.delete(saved.id) }
            assertFailsWith<LakePileException.Closed> { events.clear() }
            assertFailsWith<LakePileException.Closed> { events.find() }
            assertFailsWith<LakePileException.Closed> { events.find("limit 1") }
            assertFailsWith<LakePileException.Closed> { events.deleteWhere("type == 1") }
            assertFailsWith<LakePileException.Closed> { events.describe() }
            assertFailsWith<LakePileException.Closed> { under.lake.query("from events") }
            assertFailsWith<LakePileException.Closed> { under.lake.explain("from events") }
            assertFailsWith<LakePileException.Closed> { under.lake.collections() }
            assertFailsWith<LakePileException.Closed> { under.lake.dropCollection("events") }
            assertFailsWith<LakePileException.Closed> { under.lake.batch { } }
            assertFailsWith<LakePileException.Closed> { under.lake.info() }
            assertFailsWith<LakePileException.Closed> { under.lake.collection("events") }
        }
}
