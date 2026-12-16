package dev.labstk.lakepile.engine

import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.pileObject
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * Protects what only the engine in memory promises: that deletions, which it keeps, cost a reader
 * nothing, and that it lets go of everything when it is closed.
 */
class InMemoryStorageEngineTest {
    private val moment = Instant.fromEpochMilliseconds(1000)

    private fun stamp(counter: Int) = HybridTimestamp(1000, counter, ReplicaId(1))

    private fun put(
        id: String,
        counter: Int,
    ) = PileOperation.Put("events", id, stamp(counter), moment, moment, pileObject { "id" to id })

    private fun delete(
        id: String,
        counter: Int,
    ) = PileOperation.Delete("events", id, stamp(counter), moment, moment)

    @Test
    fun deletionsAreNoPartOfTheRowsThatAreSortedByArrival(): TestResult =
        runTest {
            val engine = InMemoryStorageEngine()
            engine.commit(List(100) { put("r$it", counter = 0) }, moment)
            engine.commit(List(98) { delete("r$it", counter = 1) }, moment)

            fun ids(spec: ScanSpec) = engine.snapshot().use { snapshot -> snapshot.scan("events", spec).map { it.id }.toList() }

            assertEquals(listOf("r98", "r99"), ids(ScanSpec(order = ScanOrder.Arrival)))
            assertEquals(2, engine.rowsSortedByArrival("events"), "the deletions were sorted too")
            // A reader that asks for the deletions gets them, in the same order.
            assertEquals(100, ids(ScanSpec(order = ScanOrder.Arrival, includeDeleted = true)).size)
            assertEquals(
                ids(ScanSpec(order = ScanOrder.None, includeDeleted = true)).sorted(),
                ids(ScanSpec(order = ScanOrder.ArrivalReversed, includeDeleted = true)),
            )
        }

    @Test
    fun aClosedEngineHoldsNoRecord(): TestResult =
        runTest {
            val engine = InMemoryStorageEngine()
            engine.commit(listOf(put("one", counter = 0)), moment)
            val before = engine.snapshot()

            engine.close()

            assertEquals(emptyList(), engine.snapshot().collections())
            assertEquals("one", before.get("events", "one")?.id, "a reader that had its snapshot goes on")
        }

    @Test
    fun aCommitThatRunsWhileTheEngineIsClosedDoesNotBringItsRecordsBack(): TestResult =
        runTest {
            val engine = InMemoryStorageEngine()
            engine.commit(listOf(put("one", counter = 0)), moment)
            // The engine is closed while the commit goes through its operations.
            val operations =
                object : AbstractList<PileOperation>() {
                    override val size = 1

                    override fun get(index: Int): PileOperation = put("two", counter = 0).also { engine.close() }
                }

            assertEquals(1, engine.commit(operations, moment).applied)
            assertEquals(emptyList(), engine.snapshot().collections())

            engine.commit(listOf(put("three", counter = 0)), moment)
            engine.dropCollection("events")
            assertEquals(emptyList(), engine.snapshot().collections())
        }
}
