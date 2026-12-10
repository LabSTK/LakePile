package dev.labstk.lakepile.engine

import dev.labstk.lakepile.CollectionInfo
import dev.labstk.lakepile.ExperimentalLakePileApi
import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.IdGenerator
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.admin
import dev.labstk.lakepile.openInMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.testkit.TestClock
import dev.labstk.lakepile.testkit.lakeTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource

/**
 * Protects what only the lake on this device does, and what the contract of every lake cannot
 * see: the collections that belong to LakePile itself, and what a deletion leaves in the engine.
 */
@OptIn(ExperimentalLakePileApi::class)
class LocalLakePileTest {
    private val content = pileObject { "state" to "kept" }

    @Test
    fun aCollectionOfLakePilesOwnIsReachedOnlyThroughSystemAccessAndIsNeverListed(): TestResult =
        lakeTest(::openInMemory) { under ->
            val access = under.lake as SystemAccess
            val own = access.systemCollection("_cache")
            own.put(RecordDraft("one", content))
            under.lake.collection("events").put(RecordDraft("one", content))

            assertEquals(content, own.get("one")?.data)
            assertEquals(listOf(CollectionInfo("events", 1)), under.lake.collections())

            val version = HybridTimestamp(under.clock.time.toEpochMilliseconds(), 0, ReplicaId(7))
            val fromOutside = PileOperation.Put("_cache", "two", version, under.clock.time, under.clock.time, content)
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.collection("_cache") }
            assertFailsWith<LakePileException.InvalidArgument> {
                under.lake.batch {
                    collection(
                        "_cache",
                    ).put(RecordDraft("two", content))
                }
            }
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.dropCollection("_cache") }
            assertFailsWith<LakePileException.InvalidArgument> { under.lake.admin().apply(listOf(fromOutside)) }
            assertFailsWith<LakePileException.InvalidArgument> { access.systemCollection("events") }
            assertFailsWith<LakePileException.InvalidArgument> { access.systemCollection("_bad name") }

            assertEquals(content, own.get("one")?.data, "the collection is untouched by what was refused")
            assertEquals(null, own.get("two"))
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aDeletionKeepsTheTimeItsRecordWasCreatedAt(): TestResult =
        runTest {
            val clock = TestClock()
            val engine = InMemoryStorageEngine()
            val lake =
                LocalLakePile(
                    engine = engine,
                    clock = clock,
                    idGenerator = IdGenerator.counting(),
                    replicaId = ReplicaId(1),
                    limits = PileLimits.Default,
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                    queryLimits = QueryLimits.Default,
                    timeSource = TimeSource.Monotonic,
                    lakeId = "lake-under-test",
                )
            val created = lake.collection("events").put(RecordDraft("one", content))
            clock.advance(1.hours)

            lake.collection("events").delete("one")

            val row = engine.snapshot().use { it.get("events", "one") }!!
            assertTrue(row.deleted)
            assertEquals(created.createdAt, row.createdAt, "a deletion carries the creation time of the record it deletes")
            assertEquals(clock.time, row.updatedAt)
            assertTrue(row.version > created.version)
            lake.close()
        }
}
