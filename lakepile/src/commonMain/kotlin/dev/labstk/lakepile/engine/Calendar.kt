@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.timeOfMilliseconds
import kotlinx.datetime.DateTimeArithmeticException
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

// The calendar and the clock of one time zone: docs/spec/damql.md §6.2 and §8.7. This file is
// the only place that uses the date and time library, and the rules of a zone come from the
// zone database of the device.

private const val UTC = "UTC"

private const val MILLISECONDS_OF_A_SECOND = 1_000L
private const val MILLISECONDS_OF_A_MINUTE = 60_000L
private const val MILLISECONDS_OF_AN_HOUR = 3_600_000L
private const val NANOSECONDS_OF_A_MILLISECOND = 1_000_000

/** A part of a date or of a time of day that a function of DamQL gives. */
internal enum class DatePart { Year, Month, Day, Weekday, Hour }

/** The calendar and the clock of the time zone of one query. */
internal class Calendar private constructor(
    private val zone: TimeZone,
) {
    /**
     * The moment at which a clock in the zone shows [local], or null when it lies outside the
     * years of a time. A time that the clock skips is moved forward by what was skipped, and one
     * that it shows twice is the earlier of the two.
     */
    fun timeOf(local: Expr.LocalTime): PileValue =
        guarded {
            LocalDateTime(
                local.year,
                local.month,
                local.day,
                local.hour,
                local.minute,
                local.second,
                local.millisecond * NANOSECONDS_OF_A_MILLISECOND,
            ).toInstant(zone)
        }

    /** The start of the window of the length [unit] that [time] lies in, or null when [time] is no time. */
    fun bucket(
        time: PileValue,
        unit: Expr.Duration,
    ): PileValue {
        if (time !is PileValue.Time) return PileValue.Null
        val fixed =
            when (unit.unit) {
                Expr.Duration.Unit.Seconds -> MILLISECONDS_OF_A_SECOND
                Expr.Duration.Unit.Minutes -> MILLISECONDS_OF_A_MINUTE
                Expr.Duration.Unit.Hours -> MILLISECONDS_OF_AN_HOUR
                else -> null
            }
        if (fixed != null) {
            // The checks of a query refuse a length of zero and one that 64 bits do not hold.
            val length = fixed * unit.amount
            if (unit.amount <= 0 || length / fixed != unit.amount) return PileValue.Null
            val start = time.value.toEpochMilliseconds().floorDiv(length) * length
            return timeOfMilliseconds(start) ?: PileValue.Null
        }
        return guarded {
            val date = time.value.toLocalDateTime(zone).date
            val first =
                when (unit.unit) {
                    Expr.Duration.Unit.Weeks -> date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                    Expr.Duration.Unit.Months -> LocalDate(date.year, date.month, 1)
                    Expr.Duration.Unit.Years -> LocalDate(date.year, 1, 1)
                    else -> date
                }
            // The first moment of the day, also when the day has no midnight.
            first.atStartOfDayIn(zone)
        }
    }

    /** The [part] of [time] that a calendar and a clock in the zone show, or null when [time] is no time. */
    fun part(
        time: PileValue,
        part: DatePart,
    ): PileValue {
        if (time !is PileValue.Time) return PileValue.Null
        return try {
            val local = time.value.toLocalDateTime(zone)
            val number =
                when (part) {
                    DatePart.Year -> local.year
                    DatePart.Month -> local.month.number
                    DatePart.Day -> local.day
                    DatePart.Weekday -> local.dayOfWeek.isoDayNumber
                    DatePart.Hour -> local.hour
                }
            PileValue.Int(number.toLong())
        } catch (_: DateTimeArithmeticException) {
            PileValue.Null
        } catch (_: IllegalArgumentException) {
            PileValue.Null
        }
    }

    /** The time that [moment] gives, in whole milliseconds, or null when it gives none or one outside the years of a time. */
    private inline fun guarded(moment: () -> Instant): PileValue =
        try {
            timeOfMilliseconds(moment().toEpochMilliseconds()) ?: PileValue.Null
        } catch (_: DateTimeArithmeticException) {
            PileValue.Null
        } catch (_: IllegalArgumentException) {
            PileValue.Null
        }

    companion object {
        /** The calendar of UTC, which a query has unless it sets a time zone. */
        val Utc = Calendar(TimeZone.UTC)

        /**
         * The time zones this lake knows: `UTC`, and the names that the zone database of the
         * device lists. They come in the order of their names, so that the nearest name to a
         * misspelled one is the same on every run.
         */
        val names: Set<String> by lazy {
            val listed = runCatching { TimeZone.availableZoneIds }.getOrDefault(emptySet())
            LinkedHashSet((listed + UTC).sorted())
        }

        /**
         * The calendar of the time zone named [name], or `null` when this lake knows no such
         * zone. No name means UTC. Only a name that the device lists is looked up: an offset or
         * another text that the library would read as a zone is none here.
         */
        fun of(name: String?): Calendar? {
            if (name == null || name == UTC) return Utc
            if (name !in names) return null
            return try {
                Calendar(TimeZone.of(name))
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
