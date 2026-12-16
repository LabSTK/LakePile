package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.CollectionInfo
import dev.labstk.lakepile.ExperimentalLakePileApi
import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.admin
import dev.labstk.lakepile.pileObject
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What `LakePileAdmin.apply` does on every lake that has a maintenance side: changes that arrive
 * with their version, from an import or from another copy of the lake.
 */
@OptIn(ExperimentalLakePileApi::class)
public abstract class LakePileAdminContract {
    /** Opens an empty lake built from [setup]. */
    protected abstract fun openLake(setup: LakeSetup): LakePile

    private fun withLake(
        limits: PileLimits = PileLimits.Default,
        test: suspend TestScope.(LakeUnderTest) -> Unit,
    ): TestResult = lakeTest(::openLake, limits, test = test)

    private val elsewhere = ReplicaId(7)
    private val old = pileObject { "state" to "old" }
    private val new = pileObject { "state" to "new" }

    private fun LakeUnderTest.stamp(
        ahead: kotlin.time.Duration = 0.seconds,
        counter: Int = 0,
    ): HybridTimestamp = HybridTimestamp((clock.time + ahead).toEpochMilliseconds(), counter, elsewhere)

    private fun put(
        id: String,
        version: HybridTimestamp,
        data: PileValue.Object,
        collection: String = "events",
    ): PileOperation.Put {
        val time = Instant.fromEpochMilliseconds(version.milliseconds)
        return PileOperation.Put(collection, id, version, time, time, data)
    }

    private fun delete(
        id: String,
        version: HybridTimestamp,
    ): PileOperation.Delete {
        val time = Instant.fromEpochMilliseconds(version.milliseconds)
        return PileOperation.Delete("events", id, version, time, time)
    }

    @Test
    public fun applyStoresARecordWithTheVersionAndTimesItCarriesAndSaysWhenItArrived(): TestResult =
        withLake { under ->
            val version = under.stamp((-1).minutes)
            val created = Instant.parse("2025-06-01T00:00:00Z")
            val updated = Instant.fromEpochMilliseconds(version.milliseconds)

            val commit = under.lake.admin().apply(listOf(PileOperation.Put("events", "one", version, created, updated, new)))

            val stored = under.lake.collection("events").get("one")
            assertEquals(1, commit.changes)
            assertEquals(new, stored?.data)
            assertEquals(version, stored?.version)
            assertEquals(created, stored?.createdAt)
            assertEquals(updated, stored?.updatedAt)
            assertEquals(under.clock.time, stored?.ingestedAt, "the time of arrival is this lake's own")
        }

    @Test
    public fun anUpdatedAtThatIsNotTheTimeOfTheVersionIsRefusedAndNothingIsApplied(): TestResult =
        withLake { under ->
            val version = under.stamp((-1).minutes)
            val versionTime = Instant.fromEpochMilliseconds(version.milliseconds)
            val fine = put("fine", version, new)
            val admin = under.lake.admin()

            for (other in listOf(versionTime + 1.milliseconds, versionTime - 1.milliseconds, Instant.parse("2030-01-01T00:00:00Z"))) {
                val failure =
                    assertFailsWith<LakePileException.InvalidArgument> {
                        admin.apply(listOf(fine, PileOperation.Put("events", "one", version, versionTime, other, new)))
                    }
                assertEquals("invalid_argument", failure.code)
                assertEquals("The updatedAt of record 'one' in collection 'events' is not the time of its version.", failure.message)
                assertFailsWith<LakePileException.InvalidArgument> {
                    admin.apply(
                        listOf(PileOperation.Delete("events", "one", version, versionTime, other)),
                        acceptVersionsFromTheFuture = true,
                    )
                }
            }

            assertEquals(emptyList(), under.lake.collections())
        }

    @Test
    public fun aCreatedAtTooFarAheadOfTheClockIsRefusedAndAcceptedOnlyWhenAskedFor(): TestResult =
        withLake { under ->
            val version = under.stamp()
            val versionTime = Instant.fromEpochMilliseconds(version.milliseconds)
            val atTheLimit = PileOperation.Put("events", "fine", version, under.clock.time + 5.minutes, versionTime, new)
            val tooFar = PileOperation.Put("events", "too-far", version, under.clock.time + 5.minutes + 1.milliseconds, versionTime, new)
            val deletion = PileOperation.Delete("events", "deleted", version, Instant.parse("2031-01-01T00:00:00Z"), versionTime)
            val admin = under.lake.admin()

            val failure = assertFailsWith<LakePileException.InvalidArgument> { admin.apply(listOf(atTheLimit, tooFar)) }

            assertEquals("invalid_argument", failure.code)
            assertEquals(
                "The createdAt of record 'too-far' in collection 'events' is more than 5m ahead of this lake's clock.",
                failure.message,
            )
            assertEquals(
                "Check the clock of the machine the change comes from. To restore data that a wrong clock stamped, " +
                    "pass acceptVersionsFromTheFuture = true.",
                failure.hint,
            )
            assertFailsWith<LakePileException.InvalidArgument> { admin.apply(listOf(deletion)) }
            assertEquals(emptyList(), under.lake.collections(), "nothing of a refused call is applied")

            assertEquals(1, admin.apply(listOf(atTheLimit)).changes)
            assertEquals(2, admin.apply(listOf(tooFar, deletion), acceptVersionsFromTheFuture = true).changes)
            assertEquals(
                under.clock.time + 5.minutes + 1.milliseconds,
                under.lake
                    .collection("events")
                    .get("too-far")
                    ?.createdAt,
            )
        }

    @Test
    public fun afterAVersionFromAheadWasAppliedCreatedAtStillFollowsTheClockOfTheDevice(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val start = under.clock.time
            under.lake.admin().apply(listOf(put("from-elsewhere", under.stamp(4.minutes), old)))

            val atZero = events.add(new)
            under.clock.advance(1.minutes)
            val atOne = events.add(new)
            under.clock.advance(2.minutes)
            val atThree = events.add(new)
            under.clock.advance(2.minutes)
            val atFive = events.add(new)

            assertEquals(
                listOf(start, start + 1.minutes, start + 3.minutes, start + 5.minutes),
                listOf(atZero, atOne, atThree, atFive).map { it.createdAt },
            )
            for (record in listOf(atZero, atOne, atThree)) {
                assertEquals(start + 4.minutes, record.ingestedAt, "the lake's own clock stands at the version it applied")
                assertEquals(start + 4.minutes, record.updatedAt)
            }
            assertEquals(listOf(start + 5.minutes, start + 5.minutes), listOf(atFive.ingestedAt, atFive.updatedAt))
        }

    @Test
    public fun aRecordThatArrivesGetsThisLakesTimeOfArrivalAndARecordTheLakeHoldsKeepsItsOwn(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            val admin = under.lake.admin()
            val start = under.clock.time
            val local = events.put(RecordDraft("local", old))
            under.clock.advance(10.minutes)

            admin.apply(listOf(put("local", under.stamp((-1).minutes), new), put("arrived", under.stamp((-9).minutes), new)))

            assertEquals(start, events.get("local")?.ingestedAt, "a newer version of a record the lake holds keeps its time")
            assertEquals(new, events.get("local")?.data)
            assertTrue(events.get("local")!!.version > local.version)
            assertEquals(start + 10.minutes, events.get("arrived")?.ingestedAt, "not the time of the version: the time it arrived")

            admin.apply(listOf(put("ahead", under.stamp(4.minutes), new)))
            assertEquals(start + 14.minutes, events.get("ahead")?.ingestedAt, "the lake's own clock is past every version it applied")

            under.clock.advance(1.minutes)
            admin.apply(listOf(delete("arrived", under.stamp(4.minutes))))
            under.clock.advance(10.minutes)
            admin.apply(listOf(put("arrived", under.stamp(), old)))
            assertEquals(start + 21.minutes, events.get("arrived")?.ingestedAt, "a record held only as a deletion arrives anew")
        }

    @Test
    public fun ofTwoVersionsOfARecordTheLargerOneStaysInWhateverOrderTheyArrive(): TestResult =
        withLake { under ->
            val older = put("one", under.stamp((-2).minutes), old)
            val newer = put("one", under.stamp((-1).minutes), new)
            val admin = under.lake.admin()

            admin.apply(listOf(newer))
            val commit = admin.apply(listOf(older))

            assertEquals(0, commit.changes)
            assertEquals(
                new,
                under.lake
                    .collection("events")
                    .get("one")
                    ?.data,
            )
            assertEquals(0, admin.apply(listOf(newer, older, newer)).changes, "the same changes again change nothing")
        }

    @Test
    public fun aDeletionKeepsAnOlderVersionFromComingBack(): TestResult =
        withLake { under ->
            val admin = under.lake.admin()
            admin.apply(listOf(delete("one", under.stamp((-1).minutes))))

            admin.apply(listOf(put("one", under.stamp((-2).minutes), old)))

            assertNull(under.lake.collection("events").get("one"))
            assertEquals(listOf(CollectionInfo("events", 0)), under.lake.collections())
            admin.apply(listOf(put("one", under.stamp(), new)))
            assertEquals(
                new,
                under.lake
                    .collection("events")
                    .get("one")
                    ?.data,
            )
        }

    @Test
    public fun aLocalWriteAfterApplyHasALargerVersionThanWhatWasApplied(): TestResult =
        withLake { under ->
            val ahead = under.stamp(4.minutes, counter = 9)
            under.lake.admin().apply(listOf(put("one", ahead, old)))

            val written = under.lake.collection("events").put(RecordDraft("one", new))

            assertTrue(written.version > ahead, "the local write must win over what it replaced")
            assertEquals(
                new,
                under.lake
                    .collection("events")
                    .get("one")
                    ?.data,
            )
        }

    @Test
    public fun aVersionTooFarAheadOfTheClockIsRefusedAndNothingIsApplied(): TestResult =
        withLake { under ->
            val fine = put("fine", under.stamp(5.minutes), new)
            val tooFar = put("too-far", under.stamp(5.minutes + 1.seconds), new)

            val failure = assertFailsWith<LakePileException.InvalidArgument> { under.lake.admin().apply(listOf(fine, tooFar)) }

            assertEquals("invalid_argument", failure.code)
            assertTrue("'too-far'" in failure.message, "the message names the record: ${failure.message}")
            val forged = put("too\nfar", under.stamp(6.minutes), new)
            val shown = assertFailsWith<LakePileException.InvalidArgument> { under.lake.admin().apply(listOf(forged)) }
            assertTrue("'too?far'" in shown.message, "the message shows the id without its line break: ${shown.message}")
            assertNull(under.lake.collection("events").get("fine"))
            assertEquals(
                1,
                under.lake
                    .admin()
                    .apply(listOf(fine))
                    .changes,
            )
        }

    @Test
    public fun aLocalWriteAfterApplyingAVersionOfTheSameMillisecondHasALargerVersion(): TestResult =
        withLake { under ->
            val events = under.lake.collection("events")
            events.put(RecordDraft("warm-up", old)) // the lake's clock now stands at this millisecond
            val sameMillisecond = under.stamp(counter = 500)
            under.lake.admin().apply(listOf(put("one", sameMillisecond, old)))

            val written = events.put(RecordDraft("one", new))

            assertTrue(written.version > sameMillisecond, "the local write must win over what it replaced")
            assertEquals(new, events.get("one")?.data)
        }

    @Test
    public fun theRecordsOfOneWriteArriveAtTheTimeOfItsFirstStamp(): TestResult =
        withLake { under ->
            // One stamp short of the last of this millisecond, so that the next write goes on into the millisecond after it.
            under.lake.admin().apply(listOf(put("before", under.stamp(counter = 0xFFFF - 1), new)))
            val events = under.lake.collection("events")

            events.putAll(List(3) { RecordDraft("r$it", new) })

            val stored = List(3) { events.get("r$it")!! }
            assertEquals(
                listOf(under.clock.time, under.clock.time + 1.milliseconds, under.clock.time + 1.milliseconds),
                stored.map { it.updatedAt },
            )
            assertEquals(List(3) { under.clock.time }, stored.map { it.ingestedAt })
        }

    @Test
    public fun noVersionLiesAfterTheLastTimeARecordCanHaveAndTheLakeStaysWritable(): TestResult =
        withLake { under ->
            val lastMillisecond = 253_402_300_799_999L // 9999-12-31T23:59:59.999Z
            assertFailsWith<LakePileException.InvalidArgument> { HybridTimestamp(lastMillisecond + 1, 0, elsewhere) }
            assertFailsWith<LakePileException.InvalidArgument> { HybridTimestamp(0xFFFF_FFFF_FFFFL, 0, elsewhere) }
            val atTheEnd = put("restored", HybridTimestamp(lastMillisecond, 0, elsewhere), old)
            under.lake.admin().apply(listOf(atTheEnd), acceptVersionsFromTheFuture = true)

            val written = under.lake.collection("events").put(RecordDraft("local", new))

            assertTrue(written.version > atTheEnd.version)
            assertEquals(Instant.fromEpochMilliseconds(lastMillisecond), written.updatedAt)
            assertEquals(
                new,
                under.lake
                    .collection("events")
                    .get("local")
                    ?.data,
            )
            assertTrue(under.lake.collection("events").delete("local"))
        }

    @Test
    public fun aVersionFromTheFutureIsAcceptedOnlyWhenAskedFor(): TestResult =
        withLake { under ->
            val farAhead = put("one", under.stamp(600.minutes), new)

            val commit = under.lake.admin().apply(listOf(farAhead), acceptVersionsFromTheFuture = true)

            assertEquals(1, commit.changes)
            assertEquals(
                new,
                under.lake
                    .collection("events")
                    .get("one")
                    ?.data,
            )
        }

    @Test
    public fun theLakesClockNeverMovesFurtherAheadThanTheBoundThroughApply(): TestResult =
        withLake { under ->
            checkProperty(seed = 7, generator = PileGenerators.seed(), iterations = 100) { seed ->
                val random = Random(seed)
                val ahead = random.nextLong(-600_000, 1_200_000)
                val version = HybridTimestamp(under.clock.time.toEpochMilliseconds() + ahead, random.nextInt(0, 65_536), elsewhere)
                runCatching { under.lake.admin().apply(listOf(put("record${random.nextInt(3)}", version, new))) }

                val written = under.lake.collection("events").put(RecordDraft("local", old))

                val bound = under.clock.time.toEpochMilliseconds() + 5.minutes.inWholeMilliseconds
                assertTrue(
                    written.version.milliseconds <= bound + 1,
                    "a write after applying a version $ahead ms ahead is stamped ${written.version.milliseconds - bound} ms past the bound",
                )
                under.clock.advance(random.nextLong(0, 2000).milliseconds)
            }
        }

    /** A list that gives the items of [first] when it is read for the first time, and those of [later] after that. */
    private class TurningList(
        private val first: List<PileOperation>,
        private val later: List<PileOperation>,
    ) : AbstractList<PileOperation>() {
        private var reads = 0

        override val size: Int get() = first.size

        override fun get(index: Int): PileOperation = if (reads++ < first.size) first[index] else later[index]
    }

    @Test
    public fun applyChecksAndStoresOneCopyOfItsList(): TestResult =
        withLake { under ->
            // What another thread does to a list while apply waits for its turn: what was checked is not what is there later.
            val fine = listOf(put("one", under.stamp(), new), put("two", under.stamp(), new))
            val neverChecked = listOf(put("", under.stamp(), new, "not a name/../"), put("", under.stamp(30.minutes), new, "_cache"))

            under.lake.admin().apply(TurningList(fine, neverChecked))

            assertEquals(listOf(CollectionInfo("events", 2)), under.lake.collections())
            assertEquals(
                new,
                under.lake
                    .collection("events")
                    .get("one")
                    ?.data,
            )
        }

    @Test
    public fun whatIsAppliedPassesTheSameChecksAsEveryOtherWrite(): TestResult =
        withLake(PileLimits(recordBytes = 64, batchOperations = 2)) { under ->
            val admin = under.lake.admin()
            val version = under.stamp()
            val large = pileObject { "text" to "a".repeat(100) }

            assertFailsWith<LakePileException.InvalidArgument> { admin.apply(listOf(put("one", version, new, collection = "_cache"))) }
            assertFailsWith<LakePileException.InvalidArgument> { admin.apply(listOf(put("one", version, new, collection = "a/b"))) }
            assertFailsWith<LakePileException.InvalidArgument> { admin.apply(listOf(put("", version, new))) }
            assertFailsWith<LakePileException.LimitExceeded> { admin.apply(listOf(put("one", version, large))) }
            assertFailsWith<LakePileException.LimitExceeded> { admin.apply(List(3) { put("record$it", version, new) }) }

            assertEquals(emptyList(), under.lake.collections())
        }

    @Test
    public fun anySetOfChangesEndsInTheSameStateInWhateverOrderAndHoweverOftenItIsApplied(): TestResult =
        withLake { under ->
            under.clock.time = Instant.fromEpochMilliseconds(1_700_000_000_000L)
            var round = 0
            checkProperty(seed = 11, generator = PileGenerators.operations(), iterations = 60) { operations ->
                round++
                val random = Random(round)
                val first = operations.map { it.inRound(round, "a") }
                val second = (operations + operations.shuffled(random).take(5)).shuffled(random).map { it.inRound(round, "b") }

                under.lake.admin().apply(first)
                for (operation in second) under.lake.admin().apply(listOf(operation))

                for (collection in listOf("collection0", "collection1")) {
                    for (record in 0 until 4) {
                        val a = under.lake.collection("$collection-$round-a").get("record$record")
                        val b = under.lake.collection("$collection-$round-b").get("record$record")
                        // When a record arrived depends on the order of arrival, so it is left out.
                        assertEquals(
                            a?.copy(ingestedAt = under.clock.time),
                            b?.copy(ingestedAt = under.clock.time),
                            "record$record of $collection after ${operations.size} changes",
                        )
                    }
                }
            }
        }

    private fun PileOperation.inRound(
        round: Int,
        side: String,
    ): PileOperation =
        when (this) {
            is PileOperation.Put -> copy(collection = "$collection-$round-$side")
            is PileOperation.Delete -> copy(collection = "$collection-$round-$side")
        }
}
