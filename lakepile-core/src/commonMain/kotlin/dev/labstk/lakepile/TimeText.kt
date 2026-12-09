package dev.labstk.lakepile

import kotlin.time.Instant

private const val MILLISECONDS_PER_DAY = 86_400_000L
private const val LONGEST_TIME_TEXT = 35 // 2026-11-22T10:00:00.123456789+00:00

/**
 * The time as RFC 3339 text in UTC with three fraction digits: `2026-11-22T10:00:00.000Z`.
 * Anything finer than a millisecond is cut off. Fails when the time is outside the years 0000 to 9999.
 */
internal fun formatTime(instant: Instant): String {
    val milliseconds = truncateToMilliseconds(instant).toEpochMilliseconds()
    val days = milliseconds.floorDiv(MILLISECONDS_PER_DAY)
    val millisecondOfDay = milliseconds.mod(MILLISECONDS_PER_DAY).toInt()

    // Days since 1970-01-01 to a date of the Gregorian calendar (Howard Hinnant's civil_from_days).
    val shifted = days + 719_468
    val era = shifted.floorDiv(146_097)
    val dayOfEra = (shifted - era * 146_097).toInt()
    val yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    val shiftedMonth = (5 * dayOfYear + 2) / 153
    val day = dayOfYear - (153 * shiftedMonth + 2) / 5 + 1
    val month = if (shiftedMonth < 10) shiftedMonth + 3 else shiftedMonth - 9
    val year = (yearOfEra + era * 400).toInt() + (if (month <= 2) 1 else 0)

    val text = StringBuilder(24)
    text
        .appendPadded(year, 4)
        .append('-')
        .appendPadded(month, 2)
        .append('-')
        .appendPadded(day, 2)
        .append('T')
    text.appendPadded(millisecondOfDay / 3_600_000, 2).append(':')
    text.appendPadded(millisecondOfDay / 60_000 % 60, 2).append(':')
    text.appendPadded(millisecondOfDay / 1000 % 60, 2).append('.')
    text.appendPadded(millisecondOfDay % 1000, 3).append('Z')
    return text.toString()
}

private fun StringBuilder.appendPadded(
    number: Int,
    width: Int,
): StringBuilder {
    val digits = number.toString()
    repeat(width - digits.length) { append('0') }
    return append(digits)
}

/**
 * Reads RFC 3339 text: a date, `T`, a time with optional fraction of one to nine digits, and `Z`
 * or an offset such as `+02:00`. Returns `null` for anything else, for a date that does not
 * exist, and for a time outside the years 0000 to 9999. Never throws.
 */
internal fun parseTime(text: String): Instant? {
    if (text.length < 20 || text.length > LONGEST_TIME_TEXT) return null
    val year = digits(text, 0, 4)
    val month = digits(text, 5, 2)
    val day = digits(text, 8, 2)
    val hour = digits(text, 11, 2)
    val minute = digits(text, 14, 2)
    val second = digits(text, 17, 2)
    if (year < 0 || month < 0 || day < 0 || hour < 0 || minute < 0 || second < 0) return null
    if (text[4] != '-' || text[7] != '-' || text[10] != 'T' || text[13] != ':' || text[16] != ':') return null
    if (month !in 1..12 || day !in 1..daysInMonth(year, month) || hour > 23 || minute > 59 || second > 59) return null

    var position = 19
    var millisecond = 0
    if (text[position] == '.') {
        position++
        val start = position
        while (position < text.length && text[position] in '0'..'9') {
            val place = position - start
            if (place < 3) millisecond = millisecond * 10 + (text[position] - '0')
            position++
        }
        val fractionDigits = position - start
        if (fractionDigits !in 1..9) return null
        repeat(3 - fractionDigits) { millisecond *= 10 }
    }

    if (position >= text.length) return null
    val offsetMinutes: Int
    when (text[position]) {
        'Z' -> {
            if (position + 1 != text.length) return null
            offsetMinutes = 0
        }

        '+', '-' -> {
            if (position + 6 != text.length || text[position + 3] != ':') return null
            val offsetHour = digits(text, position + 1, 2)
            val offsetMinute = digits(text, position + 4, 2)
            if (offsetHour !in 0..23 || offsetMinute !in 0..59) return null
            val magnitude = offsetHour * 60 + offsetMinute
            offsetMinutes = if (text[position] == '-') -magnitude else magnitude
        }

        else -> {
            return null
        }
    }

    val days = daysFromCivil(year, month, day)
    val milliseconds =
        days * MILLISECONDS_PER_DAY + hour * 3_600_000L + minute * 60_000L + second * 1000L + millisecond - offsetMinutes * 60_000L
    if (milliseconds !in MIN_TIME_MILLISECONDS..MAX_TIME_MILLISECONDS) return null
    return Instant.fromEpochMilliseconds(milliseconds)
}

/** The number written by [count] digits of [text] from [start], or -1 when one of them is not a digit. */
private fun digits(
    text: String,
    start: Int,
    count: Int,
): Int {
    if (start + count > text.length) return -1
    var number = 0
    for (index in start until start + count) {
        val character = text[index]
        if (character !in '0'..'9') return -1
        number = number * 10 + (character - '0')
    }
    return number
}

/** How many days the month has in that year of the Gregorian calendar. */
internal fun daysInMonth(
    year: Int,
    month: Int,
): Int =
    when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

/** A date of the Gregorian calendar to days since 1970-01-01 (Howard Hinnant's days_from_civil). */
private fun daysFromCivil(
    year: Int,
    month: Int,
    day: Int,
): Long {
    val shiftedYear = if (month <= 2) year - 1 else year
    val era = shiftedYear.floorDiv(400)
    val yearOfEra = shiftedYear - era * 400
    val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    return era * 146_097L + dayOfEra - 719_468L
}
