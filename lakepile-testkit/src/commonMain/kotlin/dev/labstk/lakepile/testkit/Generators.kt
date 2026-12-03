package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.HybridTimestamp
import dev.labstk.lakepile.PileOperation
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.ReplicaId
import io.kotest.common.ExperimentalKotest
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlin.random.Random
import kotlin.time.Instant

private const val TWO_TO_THE_53 = 9_007_199_254_740_992L

private val INTERESTING_WHOLE_NUMBERS =
    listOf(
        0L,
        1L,
        -1L,
        TWO_TO_THE_53 - 1,
        TWO_TO_THE_53,
        TWO_TO_THE_53 + 1,
        -TWO_TO_THE_53 - 1,
        Long.MAX_VALUE,
        Long.MAX_VALUE - 1,
        Long.MIN_VALUE,
        Long.MIN_VALUE + 1,
    )

private val INTERESTING_FRACTIONS =
    listOf(
        0.0,
        -0.0,
        1.0,
        -1.0,
        0.5,
        1.0E-7,
        123456.789,
        9.007199254740992E15,
        9.007199254740994E15,
        9.223372036854775807E18,
        -9.223372036854775808E18,
        1.0E300,
        Double.MAX_VALUE,
        Double.MIN_VALUE,
    )

private val INTERESTING_TEXTS =
    listOf(
        "",
        "a",
        "run",
        "with \"quotes\" and \\ backslash",
        "line\nbreak\tand tab",
        "\u0001 control",
        "żółć",
        "日本語",
        "😀 emoji",
        "￿ before the surrogates in UTF-16, after them by code point",
        "2026-11-22T10:00:00.000Z",
    )

private val INTERESTING_KEYS =
    listOf("type", "a", "", "@time", "@end", "@@time", "@@", "@type", "_id", "with space", "żółć", "😀")

/** Any value, nested at most [depth] levels deep. The edge cases of each kind come up often. */
public fun Random.nextPileValue(depth: Int = 3): PileValue =
    when (nextInt(if (depth > 0) 10 else 7)) {
        0 -> PileValue.Null
        1 -> PileValue.Bool(nextBoolean())
        2 -> PileValue.Int(nextWholeNumber())
        3 -> PileValue.Float(nextFraction())
        4, 5 -> PileValue.Text(nextText())
        6 -> PileValue.Time(nextTime())
        7 -> PileValue.List(List(nextInt(4)) { nextPileValue(depth - 1) })
        else -> nextPileObject(depth - 1)
    }

/** Any object, with values nested at most [depth] levels below it. */
public fun Random.nextPileObject(depth: Int = 3): PileValue.Object {
    val fields = LinkedHashMap<String, PileValue>()
    repeat(nextInt(5)) {
        val key = if (nextInt(3) == 0) INTERESTING_KEYS[nextInt(INTERESTING_KEYS.size)] else "field${nextInt(6)}"
        fields[key] = nextPileValue(depth)
    }
    return PileValue.Object(fields)
}

private fun Random.nextWholeNumber(): Long =
    when (nextInt(3)) {
        0 -> INTERESTING_WHOLE_NUMBERS[nextInt(INTERESTING_WHOLE_NUMBERS.size)]
        1 -> nextLong(-1000, 1000)
        else -> nextLong()
    }

private fun Random.nextFraction(): Double {
    when (nextInt(3)) {
        0 -> return INTERESTING_FRACTIONS[nextInt(INTERESTING_FRACTIONS.size)]
        1 -> return nextDouble(-1000.0, 1000.0)
    }
    while (true) {
        val candidate = Double.fromBits(nextLong())
        if (!candidate.isNaN() && !candidate.isInfinite()) return candidate
    }
}

private fun Random.nextText(): String =
    if (nextBoolean()) {
        INTERESTING_TEXTS[nextInt(INTERESTING_TEXTS.size)]
    } else {
        buildString { repeat(nextInt(12)) { append(('a'.code + nextInt(26)).toChar()) } }
    }

/** A time somewhere in the years 0000 to 9999, in whole milliseconds. */
public fun Random.nextTime(): Instant =
    when (nextInt(4)) {
        0 -> Instant.fromEpochMilliseconds(-62_167_219_200_000L)
        1 -> Instant.fromEpochMilliseconds(253_402_300_799_999L)
        2 -> Instant.fromEpochMilliseconds(nextLong(-62_167_219_200_000L, 253_402_300_799_999L))
        else -> Instant.fromEpochMilliseconds(1_700_000_000_000L + nextLong(0, 100_000_000_000L))
    }

/**
 * Changes to a few records of a few collections, with versions from three replicas and close
 * together in time, so that many of them compete for the same record. A version names one change
 * only, as it does in a real lake: the same record and version drawn twice is the same change.
 */
public fun Random.nextOperations(count: Int = 20): List<PileOperation> {
    val byVersion = HashMap<Triple<String, String, HybridTimestamp>, PileOperation>()
    return List(nextInt(count + 1)) {
        val collection = "collection${nextInt(2)}"
        val id = "record${nextInt(4)}"
        val version = HybridTimestamp(1_700_000_000_000L + nextInt(5), nextInt(3), ReplicaId(nextLong(1, 4)))
        val createdAt = Instant.fromEpochMilliseconds(1_600_000_000_000L + nextInt(3))
        val updatedAt = Instant.fromEpochMilliseconds(version.milliseconds)
        val drawn =
            if (nextInt(4) == 0) {
                PileOperation.Delete(collection, id, version, createdAt, updatedAt)
            } else {
                PileOperation.Put(collection, id, version, createdAt, updatedAt, nextPileObject(1))
            }
        byVersion.getOrPut(Triple(collection, id, version)) { drawn }
    }
}

/** Generators for property tests. */
public object PileArbs {
    /** Any value. */
    public fun value(depth: Int = 3): Arb<PileValue> = arbitrary { it.random.nextPileValue(depth) }

    /** Any object. */
    public fun content(depth: Int = 3): Arb<PileValue.Object> = arbitrary { it.random.nextPileObject(depth) }

    /** Changes that compete for the same few records. */
    public fun operations(count: Int = 20): Arb<List<PileOperation>> = arbitrary { it.random.nextOperations(count) }

    /** A time in the years 0000 to 9999, in whole milliseconds. */
    public fun time(): Arb<Instant> = arbitrary { it.random.nextTime() }

    /** A seed for a test that draws its own values. */
    public fun seed(): Arb<Long> = arbitrary { it.random.nextLong() }
}

/**
 * Checks [property] for [iterations] values of [arb], starting from [seed], so that every run
 * tries the same values. A failure reports the seed and the value.
 */
@OptIn(ExperimentalKotest::class)
public suspend fun <A> checkProperty(
    seed: Long,
    arb: Arb<A>,
    iterations: Int = 300,
    property: suspend (A) -> Unit,
) {
    checkAll(PropTestConfig(seed = seed, iterations = iterations), arb) { value -> property(value) }
}
