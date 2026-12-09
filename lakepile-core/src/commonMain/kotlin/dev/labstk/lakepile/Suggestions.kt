package dev.labstk.lakepile

private const val LONGEST_WORD = 64

/**
 * The one of [candidates] that [word] was most likely meant to be, or `null` when none is near:
 * the nearest by the number of letters to change, add, drop or swap with a neighbour, letter
 * case aside. A word longer than 64 characters is not looked at, so the work is bounded
 * whatever the word is.
 */
internal fun nearest(
    word: String,
    candidates: Iterable<String>,
): String? {
    if (word.isEmpty() || word.length > LONGEST_WORD) return null
    val lowerCase = word.lowercase()
    var best: String? = null
    var bestDistance = Int.MAX_VALUE
    for (candidate in candidates) {
        if (candidate.isEmpty() || candidate.length > LONGEST_WORD) continue
        val shorter = minOf(word.length, candidate.length)
        // A third of the letters may differ, and at least one letter must be the same.
        val allowed = minOf(maxOf(1, shorter / 3), shorter - 1)
        val distance = editDistance(lowerCase, candidate.lowercase())
        if (distance <= allowed && distance < bestDistance) {
            best = candidate
            bestDistance = distance
        }
    }
    return best
}

/** The optimal string alignment distance: changes, additions, removals and swaps of two neighbours. */
private fun editDistance(
    first: String,
    second: String,
): Int {
    var beforePrevious = IntArray(second.length + 1)
    var previous = IntArray(second.length + 1) { it }
    var current = IntArray(second.length + 1)
    for (row in 1..first.length) {
        current[0] = row
        for (column in 1..second.length) {
            val cost = if (first[row - 1] == second[column - 1]) 0 else 1
            var distance = minOf(previous[column] + 1, current[column - 1] + 1, previous[column - 1] + cost)
            val swapped =
                row > 1 && column > 1 && first[row - 1] == second[column - 2] && first[row - 2] == second[column - 1]
            if (swapped) distance = minOf(distance, beforePrevious[column - 2] + 1)
            current[column] = distance
        }
        val recycled = beforePrevious
        beforePrevious = previous
        previous = current
        current = recycled
    }
    return previous[second.length]
}
