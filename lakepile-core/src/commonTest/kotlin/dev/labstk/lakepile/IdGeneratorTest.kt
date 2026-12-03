package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.TestClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Protects the ids a lake makes: valid UUIDs of version 7, ordered by time, and not guessable. */
class IdGeneratorTest {
    @Test
    fun aGeneratedIdIsAVersionSevenUuidThatStartsWithTheTime() {
        val clock = TestClock(Instant.fromEpochMilliseconds(0x0193_582a_6b2eL))

        val id = IdGenerator.uuidVersion7(clock).nextId()

        assertEquals(36, id.length)
        assertEquals("0193582a-6b2e-7", id.substring(0, 15))
        assertTrue(id[19] in "89ab", "the variant of RFC 9562 in $id")
        assertTrue(id.all { it in "0123456789abcdef-" }, id)
        assertEquals(listOf(8, 13, 18, 23), id.indices.filter { id[it] == '-' })
    }

    @Test
    fun idsMadeLaterSortLaterAndNoTwoAreTheSame() {
        val clock = TestClock(Instant.fromEpochMilliseconds(1_700_000_000_000L))
        val generator = IdGenerator.uuidVersion7(clock)

        val earlier = generator.nextId()
        clock.advance(1.milliseconds)
        val later = generator.nextId()
        val manyAtOnce = List(2000) { generator.nextId() }

        assertTrue(later > earlier, "$later after $earlier")
        assertEquals(2000, manyAtOnce.toSet().size)
    }

    @Test
    fun theRandomPartOfAnIdUsesAllOfItsBits() {
        val generator = IdGenerator.uuidVersion7(TestClock())
        val seenAtPosition = Array(36) { HashSet<Char>() }

        repeat(400) {
            val id = generator.nextId()
            for (position in id.indices) seenAtPosition[position].add(id[position])
        }

        val randomPositions = (15..35).filter { it != 18 && it != 19 && it != 23 }
        for (position in randomPositions) {
            assertEquals(16, seenAtPosition[position].size, "position $position saw only ${seenAtPosition[position]}")
        }
        assertEquals(setOf('8', '9', 'a', 'b'), seenAtPosition[19].toSet())
        assertNotEquals(ReplicaId.random(), ReplicaId.random())
    }

    @Test
    fun theCountingGeneratorOfTestsGivesTheSameIdsOnEveryRun() {
        val generator = IdGenerator.counting()

        assertEquals(listOf("id-000001", "id-000002"), listOf(generator.nextId(), generator.nextId()))
        assertEquals("workout-000001", IdGenerator.counting("workout-").nextId())
    }
}
