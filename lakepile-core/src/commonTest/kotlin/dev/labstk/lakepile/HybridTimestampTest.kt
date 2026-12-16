package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.PileGenerators
import dev.labstk.lakepile.testkit.TestClock
import dev.labstk.lakepile.testkit.checkProperty
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.math.sign
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Protects version stamps: their order, their text, and that the clock never hands out a smaller one. */
class HybridTimestampTest {
    private val replica = ReplicaId(0x0123_4567_89ab_cdefL)

    @Test
    fun aStampHasAFixedWidthTextThatIsReadBack() {
        val stamp = HybridTimestamp(0x0193_582a_6b2eL, 0x00ff, replica)

        assertEquals("0193582a6b2e-00ff-0123456789abcdef", stamp.toString())
        assertEquals(stamp, HybridTimestamp.parse("0193582a6b2e-00ff-0123456789abcdef"))
        assertEquals("e677d21fdbff-ffff-ffffffffffffffff", HybridTimestamp(MAX_TIME_MILLISECONDS, 0xFFFF, ReplicaId(-1)).toString())
        assertEquals("ffffffffffffffff", ReplicaId(-1).toString())
    }

    @Test
    fun textThatIsNotAStampIsRefused() {
        val refused =
            listOf(
                "",
                "0193582a6b2e-00ff-0123456789abcde",
                "0193582a6b2e-00ff-0123456789abcdef0",
                "0193582A6B2E-00FF-0123456789ABCDEF",
                "0193582a6b2e_00ff_0123456789abcdef",
                "0193582a6b2g-00ff-0123456789abcdef",
                "-193582a6b2e-00ff-0123456789abcdef",
                "0193582a6b2e-00ff-0123456789abcde ",
                "e677d21fdc00-0000-0123456789abcdef", // one millisecond after the year 9999
                "ffffffffffff-0000-0123456789abcdef",
            )
        for (text in refused) {
            val failure = assertFailsWith<LakePileException.InvalidArgument>("the text <$text>") { HybridTimestamp.parse(text) }
            assertEquals("invalid_argument", failure.code)
        }
    }

    @Test
    fun aStampOutsideItsRangeCannotBeMade() {
        HybridTimestamp(0, 0, replica)
        HybridTimestamp(MAX_TIME_MILLISECONDS, 0xFFFF, replica)

        assertFailsWith<LakePileException.InvalidArgument> { HybridTimestamp(-1, 0, replica) }
        assertFailsWith<LakePileException.InvalidArgument> { HybridTimestamp(0x1_0000_0000_0000L, 0, replica) }
        assertFailsWith<LakePileException.InvalidArgument> { HybridTimestamp(0, -1, replica) }
        assertFailsWith<LakePileException.InvalidArgument> { HybridTimestamp(0, 0x1_0000, replica) }
        val failure =
            assertFailsWith<LakePileException.InvalidArgument>("a stamp after the last time a record can have") {
                HybridTimestamp(MAX_TIME_MILLISECONDS + 1, 0, replica)
            }
        assertEquals(
            "A version stamp has milliseconds from 1970 to the end of the year 9999 and a counter in 16 bits; this one is outside that.",
            failure.message,
        )
    }

    @Test
    fun stampsAreOrderedByMillisecondsThenCounterThenReplicaAndTheirTextsSortTheSameWay(): TestResult =
        runTest {
            assertTrue(HybridTimestamp(2, 0, ReplicaId(1)) > HybridTimestamp(1, 9, ReplicaId(9)))
            assertTrue(HybridTimestamp(1, 2, ReplicaId(1)) > HybridTimestamp(1, 1, ReplicaId(9)))
            assertTrue(HybridTimestamp(1, 1, ReplicaId(-1)) > HybridTimestamp(1, 1, ReplicaId(1)), "a replica id has no sign")
            checkProperty(seed = 6, generator = PileGenerators.seed(), iterations = 2000) { seed ->
                val random = Random(seed)

                fun draw() =
                    HybridTimestamp(
                        (random.nextLong(0, 3) * 0x7FFF_FFFF_FFFFL + random.nextLong(0, 3)).coerceAtMost(MAX_TIME_MILLISECONDS),
                        (random.nextInt(0, 3) * 0x7FFF + random.nextInt(0, 3)).coerceAtMost(0xFFFF),
                        ReplicaId(if (random.nextBoolean()) random.nextLong() else random.nextLong(-2, 3)),
                    )
                val a = draw()
                val b = draw()

                assertEquals(a.compareTo(b).sign, a.toString().compareTo(b.toString()).sign, "$a against $b")
                assertEquals(a, HybridTimestamp.parse(a.toString()))
            }
        }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun theClockHandsOutEverLargerStampsWhateverTheWallClockDoes(): TestResult =
        runTest {
            checkProperty(seed = 8, generator = PileGenerators.seed(), iterations = 300) { seed ->
                val random = Random(seed)
                val wall = TestClock(Instant.fromEpochMilliseconds(1_700_000_000_000L))
                val clock = HybridLogicalClock(wall, replica)
                var previous = clock.next()
                repeat(200) {
                    when (random.nextInt(6)) {
                        0 -> {
                            wall.advance(random.nextLong(1, 50).milliseconds)
                        }

                        1 -> {
                            wall.advance(-random.nextLong(1, 100_000).milliseconds)
                        }

                        // the wall clock jumps back
                        2 -> {
                            clock.observe(
                                HybridTimestamp(previous.milliseconds + random.nextLong(-5, 5), random.nextInt(0, 65_536), ReplicaId(9)),
                            )
                        }

                        else -> {} // the wall clock stalls
                    }
                    val next = clock.next()
                    assertTrue(next > previous, "$next after $previous")
                    assertTrue(next.milliseconds >= wall.time.toEpochMilliseconds(), "a stamp is never behind the wall clock")
                    previous = next
                }
            }
        }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun theClockCountsWithinAMillisecondFollowsTheWallClockAndStepsPastAStampItWasShown() {
        val wall = TestClock(Instant.fromEpochMilliseconds(1000))
        val clock = HybridLogicalClock(wall, replica)
        assertNull(clock.last)

        assertEquals(HybridTimestamp(1000, 0, replica), clock.next())
        assertEquals(HybridTimestamp(1000, 1, replica), clock.next())
        wall.advance(5.milliseconds)
        assertEquals(HybridTimestamp(1005, 0, replica), clock.next())
        clock.observe(HybridTimestamp(2000, 7, ReplicaId(9)))
        assertEquals(HybridTimestamp(2000, 8, replica), clock.next())
        clock.observe(HybridTimestamp(1500, 0, ReplicaId(9)))
        assertEquals(HybridTimestamp(2000, 9, replica), clock.next(), "an older stamp changes nothing")
        assertEquals(HybridTimestamp(2000, 9, replica), clock.last)
    }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun theClockGoesByTheReadingOfTheWallClockItIsHanded() {
        val wall = TestClock(Instant.fromEpochMilliseconds(1000))
        val clock = HybridLogicalClock(wall, replica)
        val reading = clock.wallMilliseconds()
        wall.advance(5.milliseconds) // the device's clock moves on while a write is being worked out

        assertEquals(HybridTimestamp(1000, 0, replica), clock.next(reading), "one reading serves a whole write")
        assertEquals(HybridTimestamp(1000, 1, replica), clock.next(reading))
        assertEquals(HybridTimestamp(1005, 0, replica), clock.next())
        assertEquals(HybridTimestamp(1005, 1, replica), clock.next(reading), "a reading behind the clock does not move it back")
        assertEquals(MAX_TIME_MILLISECONDS, clock.next(Long.MAX_VALUE).milliseconds, "a reading is kept inside what a stamp holds")
    }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun aReadingOfTheWallClockLiesInTheYearsAStampCanHold() {
        // The reading is also the createdAt of a record, so it has to be a time a record can have.
        val wall = TestClock(Instant.fromEpochMilliseconds(-5))
        val clock = HybridLogicalClock(wall, replica)
        assertEquals(0, clock.wallMilliseconds())
        wall.time = Instant.fromEpochMilliseconds(MAX_TIME_MILLISECONDS + 1)
        assertEquals(MAX_TIME_MILLISECONDS, clock.wallMilliseconds())
    }

    @Test
    fun aRandomReplicaIdUsesAllOfItsBits() {
        // Of 200 ids, some have each bit set and some do not. That a right generator fails this has a chance of 2 to the -193.
        val ids = List(200) { ReplicaId.random().toString().toULong(16) }

        assertEquals(ULong.MAX_VALUE, ids.reduce { met, id -> met or id }, "a bit that is never set")
        assertEquals(0UL, ids.reduce { met, id -> met and id }, "a bit that is always set")
    }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun aFullCounterMovesTheClockToTheNextMillisecondAndARestoredClockGoesOnFromItsState() {
        val wall = TestClock(Instant.fromEpochMilliseconds(1000))
        val restored = HybridLogicalClock(wall, replica, last = HybridTimestamp(5000, 0xFFFE, replica))

        assertEquals(HybridTimestamp(5000, 0xFFFF, replica), restored.next())
        assertEquals(HybridTimestamp(5001, 0, replica), restored.next())
        wall.time = Instant.fromEpochMilliseconds(-5)
        assertEquals(HybridTimestamp(0, 0, replica), HybridLogicalClock(wall, replica).next(), "a wall clock before 1970 counts as 1970")
    }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun theClockStepsPastAStampOfItsOwnMillisecondThatHasALargerCounter() {
        val wall = TestClock(Instant.fromEpochMilliseconds(1000))
        val clock = HybridLogicalClock(wall, replica)
        assertEquals(HybridTimestamp(1000, 0, replica), clock.next())

        clock.observe(HybridTimestamp(1000, 7, ReplicaId(9)))

        assertEquals(HybridTimestamp(1000, 8, replica), clock.next(), "the next stamp is larger than the one the clock was shown")
        clock.observe(HybridTimestamp(1000, 3, ReplicaId(9)))
        assertEquals(HybridTimestamp(1000, 9, replica), clock.next(), "a smaller counter changes nothing")
    }

    @OptIn(InternalLakePileApi::class)
    @Test
    fun theClockStopsAtTheLastStampThereIsAndNeverLeavesTheRangeOfATime() {
        val wall = TestClock(Instant.fromEpochMilliseconds(1000))
        val atTheEnd = HybridLogicalClock(wall, replica, last = HybridTimestamp(MAX_TIME_MILLISECONDS, 0xFFFE, replica))

        assertEquals(HybridTimestamp(MAX_TIME_MILLISECONDS, 0xFFFF, replica), atTheEnd.next())
        val failure = assertFailsWith<LakePileException.Conflict> { atTheEnd.next() }
        assertEquals("conflict", failure.code)
        wall.time = Instant.fromEpochMilliseconds(Long.MAX_VALUE)
        assertEquals(
            MAX_TIME_MILLISECONDS,
            HybridLogicalClock(wall, replica).next().milliseconds,
            "a wall clock after 9999 counts as its end",
        )
    }
}
