package dev.labstk.lakepile

/**
 * The one order of all values, used wherever values are sorted or compared. `null` stands for a
 * field that is missing, and comes first:
 *
 * missing, then Null, then Bool (false before true), then numbers, then Time, then Text, then
 * List, then Object.
 *
 * Int and Float are compared by their exact mathematical value, so a large Int is never mistaken
 * for the Float next to it. Text is ordered by Unicode code point. Lists are compared item by
 * item, and the shorter one comes first when all its items match. Objects are compared by their
 * fields sorted by name: name first, then value.
 *
 * Two values can compare as equal without being equal: `Int(1)` and `Float(1.0)`.
 */
@OptIn(InternalLakePileApi::class)
public object PileValueOrder : Comparator<PileValue?> {
    /** Negative when [a] comes before [b], positive when it comes after, zero when neither does. */
    override fun compare(
        a: PileValue?,
        b: PileValue?,
    ): Int {
        val rankOfA = rank(a)
        val rankOfB = rank(b)
        if (rankOfA != rankOfB) return rankOfA.compareTo(rankOfB)
        return when (a) {
            null, PileValue.Null -> {
                0
            }

            is PileValue.Bool -> {
                a.value.compareTo((b as PileValue.Bool).value)
            }

            is PileValue.Int -> {
                when (b) {
                    is PileValue.Int -> a.value.compareTo(b.value)
                    else -> compareWholeToFraction(a.value, (b as PileValue.Float).value)
                }
            }

            is PileValue.Float -> {
                when (b) {
                    is PileValue.Int -> -compareWholeToFraction(b.value, a.value)
                    else -> compareFractions(a.value, (b as PileValue.Float).value)
                }
            }

            is PileValue.Time -> {
                a.value.compareTo((b as PileValue.Time).value)
            }

            is PileValue.Text -> {
                compareByCodePoint(a.value, (b as PileValue.Text).value)
            }

            is PileValue.List -> {
                compareLists(a.items, (b as PileValue.List).items)
            }

            is PileValue.Object -> {
                compareObjects(a.fields, (b as PileValue.Object).fields)
            }
        }
    }

    private fun rank(value: PileValue?): Int =
        when (value) {
            null -> 0
            PileValue.Null -> 1
            is PileValue.Bool -> 2
            is PileValue.Int, is PileValue.Float -> 3
            is PileValue.Time -> 4
            is PileValue.Text -> 5
            is PileValue.List -> 6
            is PileValue.Object -> 7
        }

    private fun compareFractions(
        a: Double,
        b: Double,
    ): Int =
        when {
            a < b -> -1
            a > b -> 1
            else -> 0 // also 0.0 and -0.0, which are the same number
        }

    /** Compares a 64-bit whole number with a 64-bit fractional one, without rounding either. */
    private fun compareWholeToFraction(
        whole: Long,
        fraction: Double,
    ): Int {
        // 2^63, which is exact as a Double. Every Long is below it, and none is below -2^63.
        if (fraction >= 9.223372036854775807E18) return -1
        if (fraction < -9.223372036854775808E18) return 1
        val wholePart = fraction.toLong() // exact: the fraction is cut off, and the rest fits
        if (whole != wholePart) return whole.compareTo(wholePart)
        val rest = fraction - wholePart.toDouble()
        return when {
            rest > 0.0 -> -1
            rest < 0.0 -> 1
            else -> 0
        }
    }

    private fun compareLists(
        a: List<PileValue>,
        b: List<PileValue>,
    ): Int {
        val shared = minOf(a.size, b.size)
        for (index in 0 until shared) {
            val result = compare(a[index], b[index])
            if (result != 0) return result
        }
        return a.size.compareTo(b.size)
    }

    private fun compareObjects(
        a: Map<String, PileValue>,
        b: Map<String, PileValue>,
    ): Int {
        val keysOfA = a.keys.sortedWith(::compareByCodePoint)
        val keysOfB = b.keys.sortedWith(::compareByCodePoint)
        val shared = minOf(keysOfA.size, keysOfB.size)
        for (index in 0 until shared) {
            val byKey = compareByCodePoint(keysOfA[index], keysOfB[index])
            if (byKey != 0) return byKey
            val byValue = compare(a[keysOfA[index]], b[keysOfB[index]])
            if (byValue != 0) return byValue
        }
        return keysOfA.size.compareTo(keysOfB.size)
    }
}

/**
 * Compares two texts by Unicode code point. Kotlin's own comparison goes by UTF-16 unit, which
 * puts a character outside the basic plane before some characters inside it.
 */
@InternalLakePileApi
public fun compareByCodePoint(
    a: String,
    b: String,
): Int {
    val shared = minOf(a.length, b.length)
    for (index in 0 until shared) {
        val unitOfA = a[index]
        val unitOfB = b[index]
        if (unitOfA != unitOfB) return codePointRank(unitOfA).compareTo(codePointRank(unitOfB))
    }
    return a.length.compareTo(b.length)
}

/** Moves the surrogates above the rest of the basic plane, where the code points they encode are. */
private fun codePointRank(unit: Char): Int {
    val code = unit.code
    return when {
        code < 0xD800 -> code
        code < 0xE000 -> code + 0x2000
        else -> code - 0x800
    }
}
