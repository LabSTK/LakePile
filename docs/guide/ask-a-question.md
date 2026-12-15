# Ask a question

A lake answers questions about many records at once: how many, how much, per week, per kind.
This page shows `summarize` and its aggregates, windows of time with `bucket`, and the time zone
of a query. [Run a query](run-a-query.md) shows how a query is run at all.

The examples use a collection of workouts. Each has an `activity`, its `minutes` and, for most,
a `distanceKilometers`.

## Totals per week

<!-- snippet: AskAQuestionExample.kt#ask -->
```kotlin
val perWeek =
    lake.query(
        """
        from workouts
        | where activity == :activity
        | summarize sessions = count(), kilometers = sum(distanceKilometers) by week = bucket(_createdAt, 1w)
        | sort week desc
        | limit 8
        """,
        "activity" to "run",
    )

val columns = perWeek.columns // week, sessions, kilometers
val latest = perWeek.rows.first() // the week of 2026-10-26T00:00:00Z: 1 session, 6.0 kilometers
```
<!-- /snippet -->

- `summarize` puts the rows into groups and gives one row for each group. What comes after `by`
  says what a group is: here, the week a workout was made in.
- `bucket(_createdAt, 1w)` gives the start of the week that a time lies in, so every workout of
  one week has the same value there.
- `count()` and `sum(…)` are aggregates: each gives one value for the rows of a group.
- A row has the group columns first and then the aggregates.

## The same question, built in Kotlin

<!-- snippet: AskAQuestionExample.kt#ask-built -->
```kotlin
val perWeek =
    lake.query(
        query("workouts") {
            where { field("activity") eq "run" }
            summarize {
                "sessions" to count()
                "kilometers" to sum(field("distanceKilometers"))
                by("week" to bucket(createdAt, 1.weeks))
            }
            sortByDesc("week")
            limit(8)
        },
    )
```
<!-- /snippet -->

A line `"name" to …` with an aggregate adds a column, and `by(…)` takes the groups.

## One row for everything

Without `by`, all rows are one group, and the answer is exactly one row. It is one row also when
the collection is empty: `count()` is then `0`.

<!-- snippet: AskAQuestionExample.kt#one-row -->
```kotlin
val all =
    lake.query(
        """
        from workouts
        | summarize workouts = count(), withDistance = count(distanceKilometers),
            kilometers = sum(distanceKilometers), averageMinutes = avg(minutes),
            longest = max(distanceKilometers), activities = countDistinct(activity)
        """,
    )

val row = all.rows.single()
// {"workouts":7,"withDistance":6,"kilometers":44.0,"averageMinutes":50.42857142857143,"longest":21.0,"activities":3}
```
<!-- /snippet -->

| Aggregate | Gives |
|---|---|
| `count()` | the number of rows |
| `count(x)` | the number of rows that have a value in `x` |
| `sum(x)`, `avg(x)` | the sum and the average of the numbers in `x` |
| `min(x)`, `max(x)` | the smallest and the largest value of `x` |
| `countDistinct(x)` | how many different values `x` has |
| `first(x)`, `last(x)` | the first and the last value of `x`, in the order the rows come in |
| `argMax(by, value)`, `argMin(by, value)` | `value` of the row in which `by` is largest, or smallest |

Every aggregate skips a row in which its value is missing or null. One walk above has no
distance: it counts for `count()` and not for `count(distanceKilometers)`.

## Groups

<!-- snippet: AskAQuestionExample.kt#groups -->
```kotlin
val perActivity =
    lake.query(
        """
        from workouts
        | summarize minutes = sum(minutes), firstAt = min(_createdAt),
            longestSessionAt = argMax(minutes, _createdAt) by activity
        | sort activity
        """,
    )

val activities = perActivity.rows.map { it["activity"] } // run, swim, walk
```
<!-- /snippet -->

Without a `sort`, the groups come in the order in which the first row of each came in. A group
column can be any expression, and there can be several.

## The time zone

A day, a week, a month and a year begin where the query's time zone says. It is UTC unless the
query sets another, in the first line of its text:

<!-- snippet: AskAQuestionExample.kt#time-zone -->
```kotlin
val perWeek =
    lake.query(
        """
        set timeZone = "Europe/Warsaw"
        from workouts
        | where activity == "run"
        | summarize sessions = count() by week = bucket(_createdAt, 1w)
        | sort week asc
        """,
    )

val weeks = perWeek.rows
// the week of 2026-10-18T22:00:00Z, 2 sessions: Monday 19 October, 00:00 in Warsaw
// the week of 2026-10-25T23:00:00Z, 2 sessions: Monday 26 October, 00:00 in Warsaw
```
<!-- /snippet -->

One of the runs was made on Sunday 25 October at 23:30 UTC. In Warsaw that was half past
midnight on Monday, so there it belongs to the next week. With UTC the same query counts three
runs in the first week and one in the second.

- A time zone is `UTC` or a name of the time zone database, written exactly: `Europe/Warsaw`,
  `America/New_York`.
- A time that is stored is a moment and has no zone. The time zone of a query only decides
  where days, weeks, months and years begin, what `year`, `month`, `day`, `weekday` and `hour`
  give, and what a time without a zone means (`@2026-10-25` is the start of that day there).
- A result gives every time in UTC. Showing it on a local clock is the application's part.

An application usually has the zone of its user as a value. It hands the value over next to the
text, like a parameter:

<!-- snippet: AskAQuestionExample.kt#time-zone-value -->
```kotlin
val zone = "Europe/Warsaw" // in an application: from the device, or from the settings of its user

val perDay =
    lake.query(
        "from workouts | where activity == :activity | summarize sessions = count() by day = bucket(_createdAt, 1d)",
        "activity" to "run",
        timeZone = zone,
    )
```
<!-- /snippet -->

Never write a value into the text of a query, a time zone included: whatever stands in the value
would be read as part of the query. `query`, `explain`, `find` and `deleteWhere` all take
`timeZone`. A text that sets one zone and is handed another is refused.

In a query built in Kotlin the time zone is a property:

<!-- snippet: AskAQuestionExample.kt#time-zone-built -->
```kotlin
val perHour =
    lake.query(
        query("workouts") {
            timeZone = "America/New_York"
            where { field("activity") eq "swim" }
            summarize {
                "sessions" to count()
                by("hour" to hour(createdAt))
            }
        },
    )

val hours = perHour.rows // {"hour":2,"sessions":2}: a quarter past six in the morning in UTC is two at night in New York
```
<!-- /snippet -->

A zone that the lake does not know is refused before the query runs:

<!-- snippet: AskAQuestionExample.kt#unknown-zone -->
```kotlin
val failure =
    runCatching {
        lake.query("set timeZone = \"Europe/Warsaa\" from workouts | summarize count() by day = bucket(_createdAt, 1d)")
    }.exceptionOrNull() as LakePileException

val code = failure.diagnostics.single().code // unknown_time_zone
val message = failure.message // Unknown time zone 'Europe/Warsaa', at line 1, column 16.
val hint = failure.hint // Did you mean 'Europe/Warsaw'?
```
<!-- /snippet -->

## When the clocks change

On the night of 25 October 2026 the clocks in Warsaw went back from 03:00 to 02:00, so that
Sunday was 25 hours long. A day of `bucket` is a day of the calendar, as long as the day was:

<!-- snippet: AskAQuestionExample.kt#long-day -->
```kotlin
val perDay =
    lake.query(
        """
        set timeZone = "Europe/Warsaw"
        from workouts
        | where _createdAt >= @2026-10-25 and _createdAt < @2026-10-27
        | summarize workouts = count() by day = bucket(_createdAt, 1d), weekday = weekday(_createdAt)
        | sort day
        """,
    )

val days = perDay.rows
// the day of 2026-10-24T22:00:00Z, weekday 7, 1 workout: Sunday, which starts at 22:00 UTC
// the day of 2026-10-25T23:00:00Z, weekday 1, 1 workout: Monday, 25 hours later
```
<!-- /snippet -->

- `weekday` is 1 for Monday to 7 for Sunday. A week of `bucket` starts on Monday.
- A time without a zone that the clocks skipped is moved forward by what was skipped: in
  Warsaw, `@2026-03-29T02:30:00` is the moment at which the clock shows 03:30. One that the
  clock shows twice, `@2026-10-25T02:30:00`, is the earlier of the two. No query fails because
  of a date.
- When summer time starts in a zone is in the time zone database of the device the lake runs
  on. For dates in the past every device agrees.

## Windows shorter than a day

Seconds, minutes and hours can be several: `bucket(t, 15m)`, `bucket(t, 6h)`.

<!-- snippet: AskAQuestionExample.kt#windows -->
```kotlin
val perQuarter =
    lake.query(
        """
        from workouts
        | where activity == "swim"
        | project window = bucket(_createdAt, 15m)
        | sort window
        """,
    )

val windows = perQuarter.rows // 06:15 and 06:10 lie in the windows that start at 06:15 and at 06:00
```
<!-- /snippet -->

These windows are counted from 1970-01-01T00:00:00Z and do not depend on the time zone or on
when the query runs, so two runs of a query can be compared. Those of `6h` start at 00:00,
06:00, 12:00 and 18:00 UTC. Days, weeks, months and years come one at a time: `1d`, `1w`, `1mo`,
`1y`.

For periods counted back from now, use arithmetic. This gives the number of whole days since a
record was made, and the records of the last seven days:

```text
from workouts | extend daysAgo = floor((now() - _createdAt) / 1d)
from workouts | where _createdAt > now() - 7d
```

## Large and fractional sums

A sum of whole numbers is exact, in whatever order the rows come. A whole number has 64 bits;
when a total does not fit, it is null and the result says so with a warning. It is never made
approximate without a word:

<!-- snippet: AskAQuestionExample.kt#too-large -->
```kotlin
val total = lake.query("from counters | summarize ticks = sum(ticks), average = avg(ticks)")

val row = total.rows.single() // {"ticks":null,"average":4.611686018427388E18}
val warning = total.warnings.single()
// sum_too_large: The column 'ticks' is too large for a whole number in 1 group, and is null there
// in the summarize stage, at line 1, column 35.
// Hint: A whole number has 64 bits. For an approximate total, add fractional numbers: sum(toFloat(x)).
```
<!-- /snippet -->

A sum with a fractional number in it is a fractional number, and approximate in its last
digits: `0.1` is not exactly a tenth before anything is added. Store amounts that have to be
exact, money for example, as whole numbers: cents.

## Not in the language

- Moving a date by months or years, such as "the same day next month". A query gives the date,
  and the application works out the other one. A length of time is added and subtracted:
  `_createdAt + 7d`.
- Windows of several days, weeks, months or years.
- Percentiles, and joins between collections.
