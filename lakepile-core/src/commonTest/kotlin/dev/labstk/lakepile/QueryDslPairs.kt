package dev.labstk.lakepile

import kotlin.time.Instant

/**
 * The same queries written twice: built in Kotlin, and as DamQL text. The tests of the builders
 * check that each prints as its text, and the tests of the parser that each text reads as the
 * query, so that neither way of writing can do what the other cannot.
 */
internal object QueryDslPairs {
    private fun condition(
        text: String,
        build: ExprScope.() -> Expr,
    ): Pair<Query, String> = query("t") { where(build) } to "from t\n| where $text"

    private val a get() = Expr.Field(listOf(PathStep.Name("a")))
    private val b get() = Expr.Field(listOf(PathStep.Name("b")))

    val whole: List<Pair<Query, String>> =
        listOf(
            query("workouts") {
                where { (field("activity") eq "run") and (field("distanceKilometers") gt 5) }
                summarize {
                    "runs" to count()
                    "kilometers" to sum(field("distanceKilometers"))
                    by("week" to bucket(createdAt, 1.weeks))
                }
                sortByDesc("week")
                limit(12)
            } to
                """
                from workouts
                | where activity == "run" and distanceKilometers > 5
                | summarize runs = count(), kilometers = sum(distanceKilometers) by week = bucket(_createdAt, 1w)
                | sort week desc
                | limit 12
                """.trimIndent(),
            query("events") {
                timeZone = "Europe/Warsaw"
                where(Expr.Call("==", listOf(a, Expr.Param("p"))))
            } to "set timeZone = \"Europe/Warsaw\"\nfrom events\n| where a == :p",
            query("t") {
                extend {
                    "pace" to field("minutes") / field("kilometers")
                    "fast" to (field("pace") lt 5)
                    "one" to 1
                }
            } to
                "from t\n| extend pace = minutes / kilometers, fast = pace < 5, one = 1",
            query("t") {
                project {
                    column(field("a"))
                    "total" to field("a") + field("b")
                }
            } to
                "from t\n| project a, total = a + b",
            query("t") { project(field("a"), field("route", "name")) } to "from t\n| project a, route.name",
            query("t") {
                distinct {
                    column(field("a"))
                    "kind" to lower(field("b"))
                }
            } to "from t\n| distinct a, kind = lower(b)",
            query("t") { distinct(field("a"), field("b")) } to "from t\n| distinct a, b",
            query("t") {
                summarize {
                    column(count())
                    column(count(field("a")))
                    "total" to sum(field("a"))
                    "mean" to avg(field("a"))
                    "low" to min(field("a"))
                    "high" to max(field("a"))
                    "kinds" to countDistinct(field("b"))
                    "earliest" to first(field("a"))
                    "latest" to last(field("a"))
                    "longest" to argMax(field("a"), field("b"))
                    "shortest" to argMin(field("a"), field("b"))
                    "middle" to aggregate("median", field("a"))
                    by(field("b"), field("route", "name"))
                    by("day" to bucket(updatedAt, 1.days), "month" to bucket(ingestedAt, 1.months))
                }
            } to
                "from t\n| summarize count(), count(a), total = sum(a), mean = avg(a), low = min(a), high = max(a), " +
                "kinds = countDistinct(b), earliest = first(a), latest = last(a), longest = argMax(a, b), " +
                "shortest = argMin(a, b), middle = median(a) by b, route.name, day = bucket(_updatedAt, 1d), " +
                "month = bucket(_ingestedAt, 1mo)",
            query("t") {
                sortBy(field("a"))
                sortBy("b", nulls = NullsPosition.Last)
                sortByDesc(field("a") + 1, nulls = NullsPosition.First)
                sortByDesc("b")
                sort {
                    asc(field("a"))
                    desc(field("b"), nulls = NullsPosition.Last)
                    asc(createdAt, nulls = NullsPosition.First)
                }
            } to
                "from t\n| sort a asc\n| sort b asc nulls last\n| sort a + 1 desc nulls first\n| sort b desc\n" +
                "| sort a asc, b desc nulls last, _createdAt asc nulls first",
            query("t") {
                limit(5)
                limit(5, offset = 10)
                limit(5_000_000_000)
                limit(1L, offset = 5_000_000_000)
            } to "from t\n| limit 5\n| limit 5 offset 10\n| limit 5000000000\n| limit 1 offset 5000000000",
        )

    val conditions: List<Pair<Query, String>> =
        listOf(
            condition("a == 1") { field("a") eq 1 },
            condition("a != 1") { field("a") ne 1 },
            condition("a > 1") { field("a") gt 1 },
            condition("a >= 1") { field("a") gte 1 },
            condition("a < 1") { field("a") lt 1 },
            condition("a <= 1") { field("a") lte 1 },
            condition("a =~ \"Run\"") { field("a") equalsIgnoreCase "Run" },
            condition("a in [1, 2]") { field("a") isIn listOf(1, 2) },
            condition("a in :kinds") { field("a") isIn param("kinds") },
            condition("a contains \"knee\"") { field("a") contains "knee" },
            condition("a startsWith \"k\"") { field("a") startsWith "k" },
            condition("a endsWith \"e\"") { field("a") endsWith "e" },
            condition("a like \"k*e?\"") { field("a") like "k*e?" },
            condition("a containsCaseSensitive \"K\"") { field("a") containsCaseSensitive "K" },
            condition("a startsWithCaseSensitive \"K\"") { field("a") startsWithCaseSensitive "K" },
            condition("a endsWithCaseSensitive \"K\"") { field("a") endsWithCaseSensitive "K" },
            condition("a likeCaseSensitive \"K*\"") { field("a") likeCaseSensitive "K*" },
            condition("a == b") { field("a") eq field("b") },
            condition("a and b or not a") { (field("a") and field("b")) or not(field("a")) },
            condition("not (a or b)") { not(field("a") or field("b")) },
            condition("a + 1 - b * 2 / a % 3 == -b") { (field("a") + 1 - field("b") * 2 / field("a") % 3) eq -field("b") },
            condition("5 < a") { literal(5) lt field("a") },
            condition("-5 < a") { literal(-5) lt field("a") },
            condition("-(5) < a") { -literal(5) lt field("a") },
            condition("a == null") { field("a") eq null },
            condition("a == true") { field("a") eq true },
            condition("a == 8.4") { field("a") eq 8.4 },
            condition("a == @2026-11-22T10:00:00.000Z") { field("a") eq Instant.parse("2026-11-22T10:00:00Z") },
            condition("a >= @2026-01-01") { field("a") gte date(2026, 1, 1) },
            condition("a >= @2026-01-01T08:30:00") { field("a") gte localTime(2026, 1, 1, 8, 30) },
            condition("a >= @2026-01-01T08:30:15.250") { field("a") gte localTime(2026, 1, 1, 8, 30, 15, 250) },
            condition("a == :activity") { field("a") eq param("activity") },
            condition("route.name == `first name`") { field("route", "name") eq field("first name") },
            condition("route[\"first name\"] == tags[0]") { field("route")["first name"] eq field("tags")[0] },
            condition("m[1][2].x == 1") { field("m")[1][2]["x"] eq 1 },
            condition(
                "_createdAt < _ingestedAt and _ingestedAt <= _updatedAt",
            ) { (createdAt lt ingestedAt) and (ingestedAt lte updatedAt) },
            condition("a > 90s") { field("a") gt 90.seconds },
            condition("a > 15m") { field("a") gt 15.minutes },
            condition("a > 12h") { field("a") gt 12.hours },
            condition("a > 7d") { field("a") gt 7.days },
            condition("a > 2w") { field("a") gt 2.weeks },
            condition("a > 1mo") { field("a") gt 1.months },
            condition("a > 1y") { field("a") gt 1.years },
            condition("exists(a)") { exists(field("a")) },
            condition("coalesce(a, b, \"none\") == 1") { coalesce(field("a"), field("b"), "none") eq 1 },
            condition("if(a, 1, 2) == 1") { ifElse(field("a"), 1, 2) eq 1 },
            condition("lower(a) == upper(b)") { lower(field("a")) eq upper(field("b")) },
            condition("trim(a) == \"x\"") { trim(field("a")) eq "x" },
            condition("len(a) > 3") { len(field("a")) gt 3 },
            condition("concat(a, \"-\", b) == \"x\"") { concat(field("a"), "-", field("b")) eq "x" },
            condition("substr(a, 1) == substr(a, 1, 2)") { substr(field("a"), 1) eq substr(field("a"), 1, 2) },
            condition("abs(a) > 1") { abs(field("a")) gt 1 },
            condition("round(a) == round(a, 2)") { round(field("a")) eq round(field("a"), 2) },
            condition("floor(a) < ceil(a)") { floor(field("a")) lt ceil(field("a")) },
            condition("integerDivide(a, 2) == 1") { integerDivide(field("a"), 2) eq 1 },
            condition("toInt(a) == toFloat(b)") { toInt(field("a")) eq toFloat(field("b")) },
            condition("now() - _createdAt > 1d") { (now() - createdAt) gt 1.days },
            condition("time(a) < now()") { time(field("a")) lt now() },
            condition("bucket(a, 1w) == shift(b, 1y)") { bucket(field("a"), 1.weeks) eq shift(field("b"), 1.years) },
            condition("year(a) == 2026 and month(a) == 11 and day(a) == 22") {
                (year(field("a")) eq 2026) and (month(field("a")) eq 11) and (day(field("a")) eq 22)
            },
            condition("weekday(a) == 1 and hour(a) == 7") { (weekday(field("a")) eq 1) and (hour(field("a")) eq 7) },
            condition("has(tags, \"race\")") { has(field("tags"), "race") },
            condition("typeOf(a) == \"text\"") { typeOf(field("a")) eq "text" },
            condition("soundsLike(a, \"x\", 2)") { call("soundsLike", field("a"), "x", 2) },
            condition("a == b") { a eq b },
        )

    val all: List<Pair<Query, String>> = whole + conditions
}
