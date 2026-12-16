package dev.labstk.lakepile.engine

import dev.labstk.lakepile.LakePileException

/** The most characters a pattern of `like` can have. The time `like` takes grows with its pattern. */
internal const val MAX_PATTERN_CHARACTERS = 256

/** In pieces of how many steps the matcher of `like` counts its work. */
private const val STEPS_COUNTED_AT_ONCE = 4096

private const val STAR = '*'.code
private const val QUESTION_MARK = '?'.code

/** How many characters, which are Unicode code points, [text] has. A pair of surrogates is one. */
internal fun characterCount(text: String): Int {
    var count = 0
    var index = 0
    while (index < text.length) {
        index += unitsAt(text, index)
        count++
    }
    return count
}

/** How many units of UTF-16 the character at [index] takes: two for a pair of surrogates, else one. */
private fun unitsAt(
    text: String,
    index: Int,
): Int = if (text[index].isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) 2 else 1

/** Where the character number [characters] after [from] starts, or the end of [text] when it has fewer. */
private fun offsetAfter(
    text: String,
    from: Int,
    characters: Long,
): Int {
    var index = from
    var left = characters
    while (left > 0 && index < text.length) {
        index += unitsAt(text, index)
        left--
    }
    return index
}

/** Where the part of [text] from the character [start] on lies, [length] characters long or to the end when [length] is `null`. */
internal fun rangeFrom(
    text: String,
    start: Long,
    length: Long?,
): IntRange {
    val first = offsetAfter(text, 0, start)
    val end = if (length == null) text.length else offsetAfter(text, first, length)
    return first until end
}

/** The characters of [text] as code points. */
private fun codePoints(text: String): IntArray {
    val points = IntArray(characterCount(text))
    var index = 0
    var count = 0
    while (index < text.length) {
        val units = unitsAt(text, index)
        points[count++] =
            if (units == 2) {
                0x10000 + ((text[index].code - 0xD800) shl 10) + (text[index + 1].code - 0xDC00)
            } else {
                text[index].code
            }
        index += units
    }
    return points
}

/**
 * Whether [needle] stands somewhere in [haystack]. The search never goes back in the haystack
 * (Knuth, Morris and Pratt), so it takes time in proportion to the two lengths whatever the
 * texts hold: a search that tries every place anew can be made to take their product.
 */
internal fun containsText(
    haystack: String,
    needle: String,
): Boolean {
    if (needle.isEmpty()) return true
    if (needle.length > haystack.length) return false
    // For each start of the needle, how much of it is also its own start.
    val fallback = IntArray(needle.length)
    var matched = 0
    for (index in 1 until needle.length) {
        while (matched > 0 && needle[index] != needle[matched]) matched = fallback[matched - 1]
        if (needle[index] == needle[matched]) matched++
        fallback[index] = matched
    }
    matched = 0
    for (character in haystack) {
        while (matched > 0 && character != needle[matched]) matched = fallback[matched - 1]
        if (character == needle[matched]) matched++
        if (matched == needle.length) return true
    }
    return false
}

/**
 * Whether the whole of [text] fits [pattern], in which `*` stands for any characters, none
 * included, and `?` for exactly one. The work is at most the product of the two lengths, which
 * the limit on the pattern bounds; a longer pattern fails with `limit_exceeded`. The steps are
 * counted as work of the run from inside the loop, so a long text does not outrun the limit on
 * time.
 */
internal fun fitsPattern(
    text: String,
    pattern: String,
    budget: RunBudget,
): Boolean {
    val wanted = codePoints(pattern)
    val given = codePoints(text)
    var inText = 0
    var inPattern = 0
    var star = -1
    var afterStar = 0
    var steps = 0
    while (inText < given.size) {
        if (++steps == STEPS_COUNTED_AT_ONCE) {
            budget.worked(steps.toLong())
            steps = 0
        }
        when {
            inPattern < wanted.size && wanted[inPattern] == STAR -> {
                star = inPattern++
                afterStar = inText
            }

            inPattern < wanted.size && (wanted[inPattern] == QUESTION_MARK || wanted[inPattern] == given[inText]) -> {
                inPattern++
                inText++
            }

            // The last star takes one character more, and the rest of the pattern is tried again.
            star >= 0 -> {
                inPattern = star + 1
                inText = ++afterStar
            }

            else -> {
                return false
            }
        }
    }
    budget.worked(steps.toLong())
    while (inPattern < wanted.size && wanted[inPattern] == STAR) inPattern++
    return inPattern == wanted.size
}

/** Fails when [pattern] has more characters than a pattern of `like` can have. */
internal fun checkPattern(pattern: String) {
    // A character takes at least one unit, so a pattern of few units needs no count.
    if (pattern.length > MAX_PATTERN_CHARACTERS && characterCount(pattern) > MAX_PATTERN_CHARACTERS) {
        throw LakePileException.LimitExceeded(
            "A pattern of like is longer than $MAX_PATTERN_CHARACTERS characters.",
            "Use contains to look for a long text, or a shorter pattern.",
        )
    }
}

/** Where [text] lies without the white space at its two ends. */
internal fun trimmedRange(text: String): IntRange {
    var start = 0
    var end = text.length
    while (start < end && isWhiteSpace(text[start])) start++
    while (end > start && isWhiteSpace(text[end - 1])) end--
    return start until end
}

/**
 * The characters that Unicode gives the property White_Space. The list is written out here so
 * that every runtime trims the same characters.
 */
private fun isWhiteSpace(character: Char): Boolean {
    val code = character.code
    return code in 0x0009..0x000D ||
        code == 0x0020 ||
        code == 0x0085 ||
        code == 0x00A0 ||
        code == 0x1680 ||
        code in 0x2000..0x200A ||
        code == 0x2028 ||
        code == 0x2029 ||
        code == 0x202F ||
        code == 0x205F ||
        code == 0x3000
}

/** Where the digits of a whole number as DamQL writes one end in [text], from [start]: `0`, or digits that do not start with `0`. -1 when none is there. */
private fun endOfWholeNumber(
    text: String,
    start: Int,
): Int {
    if (start >= text.length || text[start] !in '0'..'9') return -1
    if (text[start] == '0') return start + 1
    return endOfDigits(text, start)
}

private fun endOfDigits(
    text: String,
    start: Int,
): Int {
    var index = start
    while (index < text.length && text[index] in '0'..'9') index++
    return index
}

/** The whole number that [text] is, written as DamQL writes one with or without `-` in front, or `null`. */
internal fun wholeNumberOf(text: String): Long? {
    val start = if (text.startsWith('-')) 1 else 0
    if (endOfWholeNumber(text, start) != text.length) return null
    return text.toLongOrNull()
}

/** The number that [text] is, written as DamQL writes one with or without `-` in front, or `null`. */
internal fun numberOf(text: String): Double? {
    var index = endOfWholeNumber(text, if (text.startsWith('-')) 1 else 0)
    if (index < 0) return null
    if (index < text.length && text[index] == '.') {
        val end = endOfDigits(text, index + 1)
        if (end == index + 1) return null
        index = end
    }
    if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
        var digits = index + 1
        if (digits < text.length && (text[digits] == '+' || text[digits] == '-')) digits++
        val end = endOfDigits(text, digits)
        if (end == digits) return null
        index = end
    }
    if (index != text.length) return null
    return text.toDoubleOrNull()?.takeIf { it.isFinite() }
}
