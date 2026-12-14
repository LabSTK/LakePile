package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.pileObject
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * Protects what the time zone of a query decides (docs/spec/damql.md §6.2 and §8.7): what moment
 * a time without a zone is, where the windows of `bucket` begin, and what the parts of a date
 * are. The dates are those of 2026 on which the clocks of `Europe/Warsaw` and `America/New_York`
 * changed: a day of 23 hours and one of 25 in each.
 */
class CalendarTest {
    private val now = Instant.parse("2026-12-14T12:00:00Z")

    private val row: Row =
        ColumnRow(
            pileObject {
                "text" to "2026-11-22"
                "number" to 5
                "nothing" to null
            }.fields,
        )

    private fun valueOf(
        text: String,
        zone: String?,
    ): PileValue? {
        val read = DamQL.parseFilter(text)
        assertEquals(emptyList(), read.diagnostics, text)
        val calendar = assertNotNull(Calendar.of(zone), "the time zone $zone is not known on this device")
        return ExprCompiler(QueryParams.Empty, now, RunBudget(QueryLimits.Default, TimeSource.Monotonic, null), calendar)
            .compile(read.expression!!)
            .value(row)
    }

    private class In(
        val zone: String?,
        val test: CalendarTest,
    ) {
        infix fun String.gives(expected: Any?) {
            assertEquals(PileValue.of(expected), test.valueOf(this, zone), "$this in ${zone ?: "UTC"}")
        }

        /** The time [this] is at, written with `Z`. */
        infix fun String.isAt(expected: String) {
            assertEquals(PileValue.Time(Instant.parse(expected)), test.valueOf(this, zone), "$this in ${zone ?: "UTC"}")
        }
    }

    private fun inZone(
        zone: String?,
        block: In.() -> Unit,
    ) = In(zone, this).block()

    @Test
    fun withoutATimeZoneALocalTimeIsTheSameTimeInUtc() =
        inZone(null) {
            "@2026-11-22" isAt "2026-11-22T00:00:00Z"
            "@2026-11-22T10:00:00.250" isAt "2026-11-22T10:00:00.250Z"
            "@2026-11-22 == @2026-11-22T00:00:00Z" gives true
            "@0000-01-01" isAt "0000-01-01T00:00:00Z"
            "@9999-12-31T23:59:59.999" isAt "9999-12-31T23:59:59.999Z"
            // A time with Z or an offset is the same moment in every zone.
            "@2026-11-22T12:00:00+02:00" isAt "2026-11-22T10:00:00Z"
        }

    @Test
    fun aLocalTimeIsTheMomentAtWhichAClockInTheZoneShowsIt() {
        inZone("Europe/Warsaw") {
            "@2026-11-22" isAt "2026-11-21T23:00:00Z"
            "@2026-07-01T12:00:00" isAt "2026-07-01T10:00:00Z"
            "@2026-11-22T12:00:00+02:00" isAt "2026-11-22T10:00:00Z"
            "@2026-11-22T10:00:00Z" isAt "2026-11-22T10:00:00Z"
        }
        inZone("America/New_York") {
            "@2026-11-22" isAt "2026-11-22T05:00:00Z"
            "@2026-07-01T12:00:00" isAt "2026-07-01T16:00:00Z"
        }
        inZone("UTC") { "@2026-11-22" isAt "2026-11-22T00:00:00Z" }
    }

    @Test
    fun aLocalTimeThatTheClockSkipsMovesForwardAndOneItShowsTwiceIsTheEarlier() {
        inZone("Europe/Warsaw") {
            // On 2026-03-29 the clock goes from 02:00 straight to 03:00.
            "@2026-03-29T01:59:59.999" isAt "2026-03-29T00:59:59.999Z"
            "@2026-03-29T02:00:00" isAt "2026-03-29T01:00:00Z"
            "@2026-03-29T02:30:00" isAt "2026-03-29T01:30:00Z"
            "@2026-03-29T02:30:00 == @2026-03-29T03:30:00" gives true
            "@2026-03-29T03:00:00" isAt "2026-03-29T01:00:00Z"
            // On 2026-10-25 it goes from 03:00 back to 02:00.
            "@2026-10-25T01:59:59" isAt "2026-10-24T23:59:59Z"
            "@2026-10-25T02:00:00" isAt "2026-10-25T00:00:00Z"
            "@2026-10-25T02:30:00" isAt "2026-10-25T00:30:00Z"
            "@2026-10-25T03:00:00" isAt "2026-10-25T02:00:00Z"
        }
        inZone("America/New_York") {
            "@2026-03-08T02:30:00" isAt "2026-03-08T07:30:00Z"
            "@2026-11-01T01:30:00" isAt "2026-11-01T05:30:00Z"
            "@2026-11-01T02:00:00" isAt "2026-11-01T07:00:00Z"
        }
        // A day whose midnight is skipped starts with its first moment: Brazil, 2018.
        inZone("America/Sao_Paulo") {
            "@2018-11-04" isAt "2018-11-04T03:00:00Z"
            "bucket(@2018-11-04T15:00:00Z, 1d)" isAt "2018-11-04T03:00:00Z"
            "bucket(@2018-11-04T02:59:59Z, 1d)" isAt "2018-11-03T03:00:00Z"
        }
    }

    @Test
    fun aLocalTimeWhoseMomentLiesOutsideTheYearsOfATimeIsNull() {
        // Warsaw is ahead of UTC, so the first midnight of the year 0000 there is in the year before.
        inZone("Europe/Warsaw") { "@0000-01-01" gives null }
        inZone("America/New_York") { "@9999-12-31T23:59:59" gives null }
        inZone("Europe/Warsaw") { "typeOf(@0000-01-02)" gives "time" }
    }

    @Test
    fun aDayOfBucketIsADayOfTheCalendarAsLongAsThatDayWas() {
        inZone("Europe/Warsaw") {
            // 29 March has 23 hours: from 23:00 UTC the evening before to 22:00 UTC.
            "bucket(@2026-03-28T22:59:59.999Z, 1d)" isAt "2026-03-27T23:00:00Z"
            "bucket(@2026-03-28T23:00:00Z, 1d)" isAt "2026-03-28T23:00:00Z"
            "bucket(@2026-03-29T21:59:59.999Z, 1d)" isAt "2026-03-28T23:00:00Z"
            "bucket(@2026-03-29T22:00:00Z, 1d)" isAt "2026-03-29T22:00:00Z"
            // 25 October has 25 hours: from 22:00 UTC the evening before to 23:00 UTC.
            "bucket(@2026-10-24T22:00:00Z, 1d)" isAt "2026-10-24T22:00:00Z"
            "bucket(@2026-10-25T22:59:59.999Z, 1d)" isAt "2026-10-24T22:00:00Z"
            "bucket(@2026-10-25T23:00:00Z, 1d)" isAt "2026-10-25T23:00:00Z"
            "(bucket(@2026-10-25T23:00:00Z, 1d) - bucket(@2026-10-25T12:00:00Z, 1d)) / 1h" gives 25.0
            "(bucket(@2026-03-29T22:00:00Z, 1d) - bucket(@2026-03-29T12:00:00Z, 1d)) / 1h" gives 23.0
        }
        inZone("America/New_York") {
            "bucket(@2026-03-08T05:00:00Z, 1d)" isAt "2026-03-08T05:00:00Z"
            "bucket(@2026-03-09T03:59:59.999Z, 1d)" isAt "2026-03-08T05:00:00Z"
            "bucket(@2026-03-09T04:00:00Z, 1d)" isAt "2026-03-09T04:00:00Z"
            "bucket(@2026-11-01T04:00:00Z, 1d)" isAt "2026-11-01T04:00:00Z"
            "bucket(@2026-11-02T04:59:59.999Z, 1d)" isAt "2026-11-01T04:00:00Z"
            "bucket(@2026-11-02T05:00:00Z, 1d)" isAt "2026-11-02T05:00:00Z"
        }
        inZone(null) {
            "bucket(@2026-03-29T21:59:59.999Z, 1d)" isAt "2026-03-29T00:00:00Z"
            "bucket(@1969-12-31T23:59:59.999Z, 1d)" isAt "1969-12-31T00:00:00Z"
        }
    }

    @Test
    fun aWeekStartsOnMondayAndAMonthAndAYearOnTheirFirstDayInTheZone() {
        inZone(null) {
            // 22 November 2026 is a Sunday.
            "bucket(@2026-11-22T10:00:00Z, 1w)" isAt "2026-11-16T00:00:00Z"
            "bucket(@2026-11-16T00:00:00Z, 1w)" isAt "2026-11-16T00:00:00Z"
            "bucket(@2026-11-15T23:59:59.999Z, 1w)" isAt "2026-11-09T00:00:00Z"
            "bucket(@1969-12-31T23:59:59Z, 1w)" isAt "1969-12-29T00:00:00Z"
            "bucket(@2026-02-28T23:00:00Z, 1mo)" isAt "2026-02-01T00:00:00Z"
            "bucket(@2026-12-31T23:59:59Z, 1y)" isAt "2026-01-01T00:00:00Z"
        }
        inZone("Europe/Warsaw") {
            // The week of the day the clocks change: it starts in winter time and ends in summer time.
            "bucket(@2026-03-29T12:00:00Z, 1w)" isAt "2026-03-22T23:00:00Z"
            "bucket(@2026-03-30T10:00:00Z, 1w)" isAt "2026-03-29T22:00:00Z"
            "bucket(@2026-10-25T23:30:00Z, 1w)" isAt "2026-10-25T23:00:00Z"
            "bucket(@2026-10-25T22:30:00Z, 1w)" isAt "2026-10-18T22:00:00Z"
            // Half past midnight on 1 April in Warsaw is still March in UTC.
            "bucket(@2026-03-31T22:30:00Z, 1mo)" isAt "2026-03-31T22:00:00Z"
            "bucket(@2026-03-15T00:00:00Z, 1mo)" isAt "2026-02-28T23:00:00Z"
            "bucket(@2026-06-01T00:00:00Z, 1y)" isAt "2025-12-31T23:00:00Z"
        }
        inZone("America/New_York") {
            "bucket(@2026-11-01T12:00:00Z, 1w)" isAt "2026-10-26T04:00:00Z"
            "bucket(@2026-01-01T03:00:00Z, 1y)" isAt "2025-01-01T05:00:00Z"
            "bucket(@2026-03-01T04:59:59Z, 1mo)" isAt "2026-02-01T05:00:00Z"
        }
    }

    @Test
    fun windowsOfSecondsMinutesAndHoursAreCountedFrom1970AndTheSameInEveryZone() {
        for (zone in listOf(null, "Europe/Warsaw", "America/New_York", "Asia/Kolkata")) {
            inZone(zone) {
                "bucket(@2026-10-25T01:07:30.500Z, 15m)" isAt "2026-10-25T01:00:00Z"
                "bucket(@2026-10-25T01:15:00Z, 15m)" isAt "2026-10-25T01:15:00Z"
                "bucket(@2026-10-25T01:07:30.500Z, 1h)" isAt "2026-10-25T01:00:00Z"
                "bucket(@2026-01-10T07:00:00Z, 6h)" isAt "2026-01-10T06:00:00Z"
                "bucket(@2026-01-10T05:59:59.999Z, 6h)" isAt "2026-01-10T00:00:00Z"
                "bucket(@2026-01-01T00:01:00Z, 90s)" isAt "2026-01-01T00:00:00Z"
                "bucket(@2026-01-01T00:01:30Z, 90s)" isAt "2026-01-01T00:01:30Z"
                "bucket(@2026-01-01T00:00:00.999Z, 1s)" isAt "2026-01-01T00:00:00Z"
                // Before 1970 a window still starts before the time, not after it.
                "bucket(@1969-12-31T23:59:59.999Z, 1s)" isAt "1969-12-31T23:59:59Z"
                "bucket(@1969-12-31T23:59:59.999Z, 1h)" isAt "1969-12-31T23:00:00Z"
                // A window as long as time itself starts where the counting starts, or outside the years of a time.
                "bucket(@2026-01-01T00:00:00Z, 2562047788015h)" isAt "1970-01-01T00:00:00Z"
                "bucket(@1969-12-31T23:59:59Z, 2562047788015h)" gives null
            }
        }
    }

    @Test
    fun thePartsOfADateAreThoseOfTheCalendarAndTheClockInTheZone() {
        // Thursday 31 December 2026, half past eleven at night in UTC.
        val moment = "@2026-12-31T23:30:00Z"
        inZone(null) {
            "year($moment)" gives 2026
            "month($moment)" gives 12
            "day($moment)" gives 31
            "weekday($moment)" gives 4
            "hour($moment)" gives 23
        }
        inZone("Europe/Warsaw") {
            // There it is Friday 1 January 2027, half past midnight.
            "year($moment)" gives 2027
            "month($moment)" gives 1
            "day($moment)" gives 1
            "weekday($moment)" gives 5
            "hour($moment)" gives 0
        }
        inZone("America/New_York") {
            "day($moment)" gives 31
            "hour($moment)" gives 18
            // An hour that the clock shows twice is that hour both times, and one it skips is never shown.
            "hour(@2026-11-01T05:30:00Z)" gives 1
            "hour(@2026-11-01T06:30:00Z)" gives 1
            "hour(@2026-03-08T06:59:59Z)" gives 1
            "hour(@2026-03-08T07:00:00Z)" gives 3
        }
        inZone(null) {
            "weekday(@2026-10-26T00:00:00Z)" gives 1
            "weekday(@2026-10-25T12:00:00Z)" gives 7
            "year(@0000-01-01T00:00:00Z)" gives 0
            "year(@9999-12-31T23:59:59Z)" gives 9999
            "month(@2024-02-29T12:00:00Z)" gives 2
            "day(@2024-02-29T12:00:00Z)" gives 29
        }
    }

    @Test
    fun whatIsNoTimeGivesNull() =
        inZone("Europe/Warsaw") {
            for (function in listOf("year", "month", "day", "weekday", "hour")) {
                "$function(text)" gives null
                "$function(number)" gives null
                "$function(nothing)" gives null
                "$function(absent)" gives null
            }
            "bucket(text, 1d)" gives null
            "bucket(number, 1h)" gives null
            "bucket(nothing, 1w)" gives null
            "bucket(absent, 15m)" gives null
            // A text that is a time is turned into one by time(…), as everywhere.
            "year(time(\"2026-11-22T10:00:00Z\"))" gives 2026
        }

    @Test
    fun aDateThatIsWrittenWithoutItsMarkIsANumberAndTheWarningSaysHowATimeIsWritten(): TestResult =
        queryTest { under ->
            under.store(*FIVE_EVENTS)

            // 2026 - 10 - 25 is the number 1991.
            val result = under.lake.query("from events | where _createdAt >= 2026-10-25 | summarize count()")

            assertEquals(listOf(pileObject { "count" to 0 }), result.rows)
            val warning = result.warnings.single()
            assertEquals("kind_mismatch", warning.code)
            assertEquals(
                "A time and a number are never in order. A time is written with @ in front: @2026-11-22, " +
                    "or made from milliseconds: time(…).",
                warning.hint,
            )
        }

    @Test
    fun aLakeKnowsUtcAndTheNamesOfTheZoneDatabaseAndNothingElse() {
        assertNotNull(Calendar.of(null))
        assertNotNull(Calendar.of("UTC"))
        assertNotNull(Calendar.of("Europe/Warsaw"))
        for (unknown in listOf(
            "",
            "europe/warsaw",
            "Europe/Warsaa",
            "+02:00",
            "UTC+2",
            "GMT+1",
            "Z",
            "CEST",
            "Mars/Olympus",
            "x".repeat(10_000),
        )) {
            assertNull(Calendar.of(unknown), unknown)
        }
        val names = Calendar.names.toList()
        assertTrue("Europe/Warsaw" in names && "America/New_York" in names && "UTC" in names)
        assertEquals(names.sorted(), names, "the names come in one order on every device, so that a hint is the same")
        for (name in names) assertNotNull(Calendar.of(name), name)
    }
}
