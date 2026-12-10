package dev.labstk.lakepile.engine

import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.checkProperty
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * What every storage engine does. The engine in memory is the model; the engine on files has to
 * pass the same suite, so the lake above them cannot tell which one it has.
 */
internal abstract class StorageEngineContract {
    /** A new, empty engine. */
    protected abstract fun newEngine(): StorageEngine

    private fun withEngine(test: suspend kotlinx.coroutines.test.TestScope.(StorageEngine) -> Unit): TestResult =
        runTest {
            val engine = newEngine()
            try {
                test(engine)
            } finally {
                engine.close()
            }
        }

    private val replica = ReplicaId(1)
    private val old = pileObject { "state" to "old" }
    private val new = pileObject { "state" to "new" }

    private fun stamp(
        milliseconds: Long,
        counter: Int = 0,
    ): HybridTimestamp = HybridTimestamp(milliseconds, counter, replica)

    private fun put(
        id: String,
        version: HybridTimestamp,
        data: PileValue.Object = new,
        collection: String = "events",
        createdAt: Long = version.milliseconds,
    ): PileOperation.Put =
        PileOperation.Put(
            collection,
            id,
            version,
            Instant.fromEpochMilliseconds(createdAt),
            Instant.fromEpochMilliseconds(version.milliseconds),
            data,
        )

    private fun delete(
        id: String,
        version: HybridTimestamp,
    ): PileOperation.Delete {
        val time = Instant.fromEpochMilliseconds(version.milliseconds)
        return PileOperation.Delete("events", id, version, time, time)
    }

    private val commitTime = Instant.fromEpochMilliseconds(7000)

    /** A commit at [commitTime], for the tests in which the time of the commit does not matter. */
    private suspend fun StorageEngine.commit(operations: List<PileOperation>): CommitResult = commit(operations, commitTime)

    private fun StorageEngine.read(
        id: String,
        collection: String = "events",
    ): StoredRow? = snapshot().use { it.get(collection, id) }

    private fun StorageEngine.scanIds(spec: ScanSpec = ScanSpec()): List<String> =
        snapshot().use { snapshot -> snapshot.scan("events", spec).map { it.id }.toList() }

    @Test
    fun aCommittedRecordIsReadBackAsItWasWritten(): TestResult =
        withEngine { engine ->
            val operation = put("one", stamp(2000), createdAt = 1000)

            val result = engine.commit(listOf(operation))

            val row = engine.read("one")!!
            assertEquals(1, result.applied)
            assertEquals(1, result.sequence)
            assertEquals("one", row.id)
            assertEquals(operation.version, row.version)
            assertEquals(operation.createdAt, row.createdAt)
            assertEquals(operation.updatedAt, row.updatedAt)
            assertEquals(commitTime, row.ingestedAt)
            assertFalse(row.deleted)
            assertEquals(new, row.payload())
            assertEquals(PileValue.Text("new"), row.field("state"))
            assertNull(row.field("absent"))
            assertNull(engine.read("one", collection = "other"))
        }

    @Test
    fun aRecordKeepsTheTimeItWasFirstStoredAtUntilItIsDeleted(): TestResult =
        withEngine { engine ->
            fun at(milliseconds: Long) = Instant.fromEpochMilliseconds(milliseconds)
            engine.commit(listOf(put("one", stamp(1000)), put("one", stamp(1000, counter = 1), old)), at(1000))
            assertEquals(at(1000), engine.read("one")!!.ingestedAt, "a new record is first stored at the time of its commit")

            engine.commit(listOf(put("one", stamp(2000)), put("two", stamp(2000, counter = 1))), at(2000))
            assertEquals(at(1000), engine.read("one")!!.ingestedAt, "a new version keeps the time the record was first stored at")
            assertEquals(at(2000), engine.read("two")!!.ingestedAt)

            engine.commit(listOf(put("one", stamp(1500), old)), at(2500))
            assertEquals(at(1000), engine.read("one")!!.ingestedAt, "a version that is dropped changes nothing")

            engine.commit(listOf(delete("one", stamp(3000))), at(3000))
            assertEquals(at(1000), engine.read("one")!!.ingestedAt, "a deletion keeps the time of the record it deletes")

            engine.commit(listOf(put("one", stamp(4000))), at(4000))
            assertEquals(at(4000), engine.read("one")!!.ingestedAt, "a record written after its deletion is a new record")

            engine.commit(listOf(delete("one", stamp(5000)), put("one", stamp(5000, counter = 1))), at(5000))
            assertEquals(at(5000), engine.read("one")!!.ingestedAt, "also when both happen in one commit")

            engine.commit(listOf(delete("never-seen", stamp(6000))), at(6000))
            assertEquals(at(6000), engine.read("never-seen")!!.ingestedAt)
        }

    @Test
    fun theLargerVersionOfARecordWinsAndAnythingElseIsDropped(): TestResult =
        withEngine { engine ->
            engine.commit(listOf(put("one", stamp(2000, counter = 5), new)))

            val older = engine.commit(listOf(put("one", stamp(1000), old)))
            val same = engine.commit(listOf(put("one", stamp(2000, counter = 5), old)))
            val smallerCounter = engine.commit(listOf(put("one", stamp(2000, counter = 4), old)))

            assertEquals(listOf(0, 0, 0), listOf(older.applied, same.applied, smallerCounter.applied))
            assertEquals(listOf(1L, 1L, 1L), listOf(older.sequence, same.sequence, smallerCounter.sequence))
            assertEquals(new, engine.read("one")!!.payload())
            assertEquals(1, engine.commit(listOf(put("one", HybridTimestamp(2000, 5, ReplicaId(2)), old))).applied)
            assertEquals(old, engine.read("one")!!.payload())
        }

    @Test
    fun aDeletionIsKeptAsAVersionAndHoldsOffOlderWrites(): TestResult =
        withEngine { engine ->
            engine.commit(listOf(put("one", stamp(1000))))

            engine.commit(listOf(delete("one", stamp(3000))))
            engine.commit(listOf(put("one", stamp(2000), old)))

            val row = engine.read("one")!!
            assertTrue(row.deleted)
            assertEquals(stamp(3000), row.version)
            assertEquals(PileValue.Object(emptyMap()), row.payload())
            assertEquals(emptyList(), engine.scanIds())
            assertEquals(listOf("one"), engine.scanIds(ScanSpec(includeDeleted = true)))
            assertEquals(listOf(CollectionStatistics("events", 0)), engine.snapshot().use { it.collections() })
        }

    @Test
    fun aCommitOfSeveralOperationsBecomesVisibleAsOne(): TestResult =
        withEngine { engine ->
            val result =
                engine.commit(
                    listOf(
                        put("one", stamp(1000)),
                        put("two", stamp(1000, counter = 1), collection = "workouts"),
                        put("one", stamp(1000, counter = 2), old),
                    ),
                )

            assertEquals(3, result.applied)
            assertEquals(1, result.sequence)
            assertEquals(old, engine.read("one")!!.payload())
            assertEquals(
                listOf(CollectionStatistics("events", 1), CollectionStatistics("workouts", 1)),
                engine.snapshot().use { it.collections() },
            )
        }

    @Test
    fun aSnapshotKeepsShowingTheLakeAsItWasWhenItWasTaken(): TestResult =
        withEngine { engine ->
            engine.commit(listOf(put("one", stamp(1000), old), put("two", stamp(1000, counter = 1))))
            val snapshot = engine.snapshot()

            engine.commit(
                listOf(put("one", stamp(2000), new), delete("two", stamp(2000, counter = 1)), put("three", stamp(2000, counter = 2))),
            )
            engine.dropCollection("events")

            assertEquals(1, snapshot.sequence)
            assertEquals(old, snapshot.get("events", "one")!!.payload())
            assertFalse(snapshot.get("events", "two")!!.deleted)
            assertNull(snapshot.get("events", "three"))
            assertEquals(setOf("one", "two"), snapshot.scan("events", ScanSpec()).map { it.id }.toSet())
            assertEquals(listOf(CollectionStatistics("events", 2)), snapshot.collections())
            snapshot.close()
            assertEquals(3, engine.snapshot().use { it.sequence })
        }

    @Test
    fun aScanReturnsRowsInTheOrderAskedFor(): TestResult =
        withEngine { engine ->
            engine.commit(
                listOf(
                    put("b", stamp(5000), createdAt = 2000),
                    put("a", stamp(5000, counter = 1), createdAt = 2000),
                    put("c", stamp(5000, counter = 2), createdAt = 1000),
                    put("d", stamp(5000, counter = 3), createdAt = 3000),
                ),
            )

            assertEquals(listOf("c", "a", "b", "d"), engine.scanIds(ScanSpec(order = ScanOrder.CreatedAscending)))
            assertEquals(listOf("d", "b", "a", "c"), engine.scanIds(ScanSpec(order = ScanOrder.CreatedDescending)))
            assertEquals(setOf("a", "b", "c", "d"), engine.scanIds().toSet())
        }

    @Test
    fun aScanCanBeNarrowedToIdsAndToATimeOfCreation(): TestResult =
        withEngine { engine ->
            engine.commit(List(6) { put("record$it", stamp(9000, counter = it), createdAt = 1000L * it) })
            val range = TimeRange(Instant.fromEpochMilliseconds(2000), Instant.fromEpochMilliseconds(4000))
            val ascending = ScanOrder.CreatedAscending

            assertEquals(
                listOf("record1", "record4"),
                engine.scanIds(ScanSpec(ids = setOf("record4", "record1", "nobody"), order = ascending)),
            )
            val inRange = snapshotRows(engine, ScanSpec(createdRange = range, order = ascending)).filter { it.createdAt in range }
            assertEquals(listOf("record2", "record3"), inRange.map { it.id })
            assertEquals(emptyList(), snapshotRows(engine, ScanSpec(), collection = "nothing-here"))
        }

    private fun snapshotRows(
        engine: StorageEngine,
        spec: ScanSpec,
        collection: String = "events",
    ): List<StoredRow> = engine.snapshot().use { it.scan(collection, spec).toList() }

    /** Five records in three commits: their times of creation and their ids go another way than their arrival. */
    private suspend fun arrivals(engine: StorageEngine) {
        fun at(milliseconds: Long) = Instant.fromEpochMilliseconds(milliseconds)
        engine.commit(listOf(put("m", stamp(5000), createdAt = 9000), put("b", stamp(5000, counter = 1), createdAt = 100)), at(5000))
        engine.commit(listOf(put("z", stamp(6000), createdAt = 50), put("a", stamp(6000, counter = 1), createdAt = 7000)), at(6000))
        engine.commit(listOf(put("k", stamp(7000), data = old, createdAt = 1)), at(7000))
        // A later version of a record does not move it: it arrived when it was first stored.
        engine.commit(listOf(put("b", stamp(8000), createdAt = 100)), at(8000))
    }

    @Test
    fun aScanInTheOrderOfArrivalGoesByWhenARecordWasFirstStoredAndThenByItsId(): TestResult =
        withEngine { engine ->
            arrivals(engine)

            assertEquals(listOf("b", "m", "a", "z", "k"), engine.scanIds(ScanSpec(order = ScanOrder.Arrival)))
            // From the last arrival back, records that arrived together stay in the order of their ids.
            assertEquals(listOf("k", "a", "z", "b", "m"), engine.scanIds(ScanSpec(order = ScanOrder.ArrivalReversed)))
            assertEquals(listOf("m", "a"), engine.scanIds(ScanSpec(ids = setOf("a", "m"), order = ScanOrder.Arrival)))
            assertEquals(listOf("a", "m"), engine.scanIds(ScanSpec(ids = setOf("a", "m"), order = ScanOrder.ArrivalReversed)))
        }

    @Test
    fun aScanCanBeNarrowedToATimeOfArrivalAndAHintOnAFieldNeverLosesARowThatFits(): TestResult =
        withEngine { engine ->
            arrivals(engine)
            val arrived = TimeRange(Instant.fromEpochMilliseconds(6000), Instant.fromEpochMilliseconds(7000))

            val inRange =
                snapshotRows(engine, ScanSpec(order = ScanOrder.Arrival, ingestedRange = arrived)).filter {
                    it.ingestedAt in
                        arrived
                }
            assertEquals(listOf("a", "z"), inRange.map { it.id })

            val state = PileValue.Text("new")
            val hinted = ScanSpec(order = ScanOrder.Arrival, fieldRanges = listOf(FieldRange("state", state, true, state, true)))
            val fitting = snapshotRows(engine, hinted).filter { it.field("state") == state }
            assertEquals(listOf("b", "m", "a", "z"), fitting.map { it.id })
        }

    @Test
    fun droppingACollectionForgetsItCompletely(): TestResult =
        withEngine { engine ->
            engine.commit(listOf(put("one", stamp(5000)), put("one", stamp(5000, counter = 1), collection = "workouts")))

            val dropped = engine.dropCollection("events")
            val droppedAgain = engine.dropCollection("events")

            assertEquals(2, dropped.sequence)
            assertEquals(2, droppedAgain.sequence)
            assertNull(engine.read("one"))
            assertEquals(listOf(CollectionStatistics("workouts", 1)), engine.snapshot().use { it.collections() })
            assertEquals(1, engine.commit(listOf(put("one", stamp(1000), old))).applied, "an older write is new to a dropped collection")
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun everyCommitThatChangesSomethingIsAnnouncedInOrder(): TestResult =
        withEngine { engine ->
            val events = ArrayList<CommitEvent>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { engine.commits.take(3).toList(events) }
            val first = put("one", stamp(2000))
            val second = put("two", stamp(2000, counter = 1), collection = "workouts")

            engine.commit(listOf(first, second))
            engine.commit(listOf(put("one", stamp(1000), old))) // changes nothing
            engine.commit(listOf(delete("one", stamp(3000))))
            engine.dropCollection("workouts")
            collector.join()

            assertEquals(listOf(1L, 2L, 3L), events.map { it.sequence })
            assertEquals(setOf("events", "workouts"), events[0].collections)
            assertEquals(listOf<PileOperation>(first, second), events[0].operations)
            assertEquals(setOf("events"), events[1].collections)
            assertEquals(setOf("workouts"), events[2].collections)
            assertEquals(emptyList(), events[2].operations)
        }

    @Test
    fun anySetOfOperationsEndsInTheSameStateInWhateverOrderAndHoweverOftenItIsCommitted(): TestResult =
        runTest {
            var round = 0
            checkProperty(seed = 5, generator = PileGenerators.operations(30)) { operations ->
                round++
                val random = Random(round)
                val oneCommit = newEngine()
                val oneByOne = newEngine()
                try {
                    oneCommit.commit(operations)
                    val repeated = (operations + operations.shuffled(random).take(operations.size / 2)).shuffled(random)
                    for (operation in repeated) oneByOne.commit(listOf(operation))

                    assertEquals(stateOf(oneCommit), stateOf(oneByOne))
                } finally {
                    oneCommit.close()
                    oneByOne.close()
                }
            }
        }

    /** Everything an engine holds, in a form that can be compared. */
    private fun stateOf(engine: StorageEngine): Map<String, List<List<Any>>> =
        engine.snapshot().use { snapshot ->
            snapshot.collections().associate { collection ->
                collection.name to
                    snapshot
                        .scan(collection.name, ScanSpec(order = ScanOrder.CreatedAscending, includeDeleted = true))
                        .map { listOf(it.id, it.version, it.createdAt, it.updatedAt, it.deleted, it.payload()) }
                        .toList()
            }
        }
}

/** Protects the engine in memory, which is the model every other engine is compared with. */
internal class InMemoryStorageEngineContractTest : StorageEngineContract() {
    override fun newEngine(): StorageEngine = InMemoryStorageEngine()
}
