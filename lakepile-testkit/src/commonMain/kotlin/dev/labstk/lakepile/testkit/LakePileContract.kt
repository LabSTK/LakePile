package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.BatchCollection
import dev.labstk.lakepile.BatchScope
import dev.labstk.lakepile.CollectionInfo
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.pileListOf
import dev.labstk.lakepile.pileObject
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
        test: suspend TestScope.(LakeUnderTest) -> Unit,
    ): TestResult = lakeTest(::openLake, limits, test = test)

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

    // --- the lake itself ---------------------------------------------------------------------------

    @Test
    public fun infoGivesTheLimitsAndAnIdThatStaysTheSame(): TestResult =
        withLake(PileLimits(recordBytes = 2048)) { under ->
            val info = under.lake.info()

            assertEquals(PileLimits(recordBytes = 2048), info.limits)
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
            assertFailsWith<LakePileException.Closed> { events.delete(saved.id) }
            assertFailsWith<LakePileException.Closed> { events.clear() }
            assertFailsWith<LakePileException.Closed> { under.lake.collections() }
            assertFailsWith<LakePileException.Closed> { under.lake.dropCollection("events") }
            assertFailsWith<LakePileException.Closed> { under.lake.batch { } }
            assertFailsWith<LakePileException.Closed> { under.lake.info() }
            assertFailsWith<LakePileException.Closed> { under.lake.collection("events") }
        }
}
