# Run a query

A lake runs a query and gives its rows. The query is the one of [the page before](write-a-query.md):
written as DamQL text, or built in Kotlin. This page runs it.

## A first program

The dependency is the one of [the first page](store-anything.md): `lakepile` brings everything
on this page with it.

<!-- snippet: FirstRun.kt#first-run -->
```kotlin
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject

suspend fun main() {
    val lake = LakePile.inMemory()
    val workouts = lake.collection("workouts")
    workouts.add(
        pileObject {
            "activity" to "run"
            "distanceKilometers" to 8.4
            "minutes" to 42
        },
    )
    workouts.add(
        pileObject {
            "activity" to "swim"
            "distanceKilometers" to 1.5
            "minutes" to 35
        },
    )
    workouts.add(
        pileObject {
            "activity" to "run"
            "distanceKilometers" to 21.1
            "minutes" to 118
        },
    )

    // Rows: what a query makes of the records.
    val runs =
        lake.query(
            "from workouts | where activity == :activity | project distanceKilometers, minutes | sort minutes desc",
            "activity" to "run",
        )
    for (row in runs.rows) println(row)
    // {"distanceKilometers":21.1,"minutes":118}
    // {"distanceKilometers":8.4,"minutes":42}

    // Records: the ones a collection finds.
    val longest =
        workouts.find {
            where { field("activity") eq "run" }
            sortByDesc("distanceKilometers")
            limit(1)
        }
    println(longest.single().data)
    // {"activity":"run","distanceKilometers":21.1,"minutes":118}

    lake.close()
}
```
<!-- /snippet -->

The rest of this page takes the parts one at a time. Its examples use a collection of five
workouts: three runs, a swim and a walk.

## Rows from text

<!-- snippet: RunAQueryExample.kt#run-text -->
```kotlin
val longest =
    lake.query(
        """
        from workouts
        | where activity == :activity
        | sort distanceKilometers desc
        | limit 2
        """,
        "activity" to "run",
    )

val distances = longest.rows.map { it["distanceKilometers"] } // 21.1, then 8.4
```
<!-- /snippet -->

- The value of `:activity` is handed over next to the text. It is never made part of the text,
  so it is a value whatever it holds.
- A result has the `rows`, each an object; the names of its `columns`; `statistics` on what the
  run cost; and `warnings`, which are empty when nothing looks wrong.
- Printing a result gives its size, `QueryResult(2 columns, 2 rows)`, and no value, so that a
  result can go to a log. Print `result.rows` to see them.

## The same query, built in Kotlin

<!-- snippet: RunAQueryExample.kt#run-built -->
```kotlin
val longest =
    lake.query(
        query("workouts") {
            where { field("activity") eq "run" }
            sortByDesc("distanceKilometers")
            limit(2)
        },
    )
```
<!-- /snippet -->

Both give the same rows: there is one query model, and one place that runs it.

## Columns of your choosing

A row of a query without `project` is the record: its `_id`, its three times, and the fields of
its content. `project` makes rows with exactly the columns it names.

<!-- snippet: RunAQueryExample.kt#run-project -->
```kotlin
val paces =
    lake.query(
        """
        from workouts
        | where activity == "run"
        | project distanceKilometers, pace = round(minutes / distanceKilometers, 1)
        | sort pace
        """,
    )

val columns = paces.columns // distanceKilometers, pace
val fastest = paces.rows.first() // {"distanceKilometers":8.4,"pace":5.0}
```
<!-- /snippet -->

## The records of a collection

A collection finds its own records. The query names no collection, because the collection is
its source.

<!-- snippet: RunAQueryExample.kt#find -->
```kotlin
val runs: List<PileRecord> = workouts.find("where activity == :activity | sort minutes", "activity" to "run")

val sameRuns = workouts.find { where { field("activity") eq "run" }; sortBy("minutes") }

val everything = workouts.find()
```
<!-- /snippet -->

`find` gives records, so its query may only choose, order and cut: `where`, `sort` and `limit`.
A query that makes other rows is for `lake.query`, and `find` says so:

<!-- snippet: RunAQueryExample.kt#find-refuses -->
```kotlin
val failure =
    runCatching { workouts.find("project activity") }.exceptionOrNull() as LakePileException

val code = failure.code // invalid_query
val message = failure.message // Records are not kept in the project stage, at line 1, column 1.
val hint = failure.hint // Records come from a query of where, sort and limit stages only. Ask for rows to use any other stage.
```
<!-- /snippet -->

## In what order rows come

A query that does not sort gives its rows in the order in which the lake first stored their
records: the order of arrival. A record that is changed keeps its place. One that is deleted and
written again is a new record, and comes last.

- The order is by `_ingestedAt`, and records that arrived in the same millisecond come in the
  order of their ids. The ids a lake makes rise from one millisecond to the next, and within one
  millisecond they do not: add `sort` when the order of records that were written in one go
  matters.
- `sort _ingestedAt desc | limit 20` gives the twenty records that arrived last, and reads no
  other.
- A `sort` keeps rows that it finds equal in the order they came in.

## Times in a query

A time with `Z` or an offset is a value like any other, and times can be subtracted and moved:

```text
from workouts | where _createdAt > now() - 7d
from workouts | where _createdAt >= @2026-11-01T00:00:00Z | extend ageInDays = (now() - _createdAt) / 1d
```

Totals per group, windows of time and the time zone of a query are on the page
[Ask a question](ask-a-question.md).

## When a comparison can never be true

Data without a schema lets a comparison meet values it cannot compare: a time and a text, a
number and a text. Such a comparison is false, and a query whose condition is never true gives
no rows. That looks exactly like "there is nothing", so a lake counts these comparisons and says
so with the result:

<!-- snippet: RunAQueryExample.kt#a-warning -->
```kotlin
// The moment was meant as a time, and is handed over as a text.
val result = lake.query("from workouts | where _createdAt >= :since", "since" to "2026-01-01T00:00:00Z")

val rows = result.rows.size // 0
val warning = result.warnings.single()
// warning.code:    kind_mismatch
// warning.message: The comparison _createdAt >= :since was true for no row: in 5 rows it compared a time with a text
//                  in the where stage, at line 1, column 34.
// warning.hint:    A time and a text are never in order. Give the value as a time: @2026-12-01 in a text, an Instant as
//                  a parameter. time(…) takes a text in its full form only: "2026-12-01T00:00:00Z".
```
<!-- /snippet -->

The rows are the right answer to the query as it was written; the warning says that it probably
was not the query that was meant. Here the value should have been a time:

<!-- snippet: RunAQueryExample.kt#a-warning-fixed -->
```kotlin
val since = Instant.parse("2026-01-01T00:00:00Z")
val fixed = lake.query("from workouts | where _createdAt >= :since", "since" to since)
```
<!-- /snippet -->

## A query that is not valid

A query that cannot run fails before a record is read, with every fault that was found. The
failure has the words of the first one.

<!-- snippet: RunAQueryExample.kt#a-mistake -->
```kotlin
val failure = runCatching { lake.query("from workouts | where activity == :activty", "activity" to "run") }.exceptionOrNull()
failure as LakePileException

val diagnostic = failure.diagnostics.single()
// diagnostic.code:    unknown_parameter
// diagnostic.message: No value was given for the parameter ':activty', which is used in the where stage, at line 1, column 35.
// diagnostic.hint:    Did you mean ':activity'?
```
<!-- /snippet -->

A mistake that the lake can be certain of is refused too. After a `summarize`, a `project` or a
`distinct` it knows every column there is, and a text in quotes is never the name of a field:

<!-- snippet: RunAQueryExample.kt#a-column-that-is-not-there -->
```kotlin
val misspelled =
    runCatching {
        lake.query("from workouts | summarize sessions = count() by kind = activity | sort kin")
    }.exceptionOrNull() as LakePileException
// misspelled.message: Unknown column 'kin' in the sort stage, at line 1, column 72.
// misspelled.hint:    Did you mean 'kind'?

val quoted =
    runCatching {
        lake.query(query("workouts") { summarize { "minutes" to sum("minutes") } })
    }.exceptionOrNull() as LakePileException
// quoted.message: The argument of 'sum' is a text and not a field in the summarize stage (stage 1).
// quoted.hint:    Write the field as field(…): sum(field("minutes")).
```
<!-- /snippet -->

A misspelled field of a record is no such mistake: the next record may have a field of that name.
Such a query gives no rows, or a null. `describe()`, at the end of this page, says which fields
there are.

## Limits

A lake bounds what one query may cost. A query that goes beyond a limit fails with
`limit_exceeded` and gives nothing: no result is ever cut off, because a part of an answer could
be taken for the whole. For the same reason a query has no `limit` unless it says one.

| Limit | Bounds | Default | At most |
|---|---|---|---|
| `rowsScanned` | the rows a query reads from its collection | 10 000 000 | 1 000 000 000 000 |
| `rowsReturned` | the rows of a result, and the records of a `find` | 10 000 | 1 000 000 |
| `memoryBytes` | the data a query holds at one time | 64 MiB | 1 GiB |
| `runTime` | how long a query runs | 30 seconds | 1 hour |

<!-- snippet: RunAQueryExample.kt#limits -->
```kotlin
val lake = LakePile.inMemory { queryLimits = QueryLimits(rowsReturned = 3) }
repeat(4) { lake.collection("workouts").add(pileObject { "minutes" to 30 + it }) }

val failure = runCatching { lake.query("from workouts") }.exceptionOrNull() as LakePileException
// failure.code:    limit_exceeded
// failure.message: The query gives more than 3 rows.
// failure.hint:    Add a limit stage to the query, or raise the limit where the lake is opened:
//                  queryLimits = QueryLimits(rowsReturned = …), at most 1000000.

val firstThree = lake.query("from workouts | limit 3") // a query says itself how many rows it wants
```
<!-- /snippet -->

## What the lake did

`explain` runs a query and gives, in place of its rows, the steps the lake took and the number
of rows that went through each.

<!-- snippet: RunAQueryExample.kt#explain -->
```kotlin
val explanation = lake.explain("from workouts | where activity == :activity | sort minutes desc | limit 2", "activity" to "run")

val steps = explanation.steps.map { it.kind } // Read, Where, Top
val read = explanation.statistics.rowsScanned // 5
println(explanation.text)
```
<!-- /snippet -->

```text
from workouts
| where activity == :activity
| sort minutes desc
| limit 2

1. from workouts, in the order of arrival; a hint for storage on activity: 5 rows
2. where activity == :activity: 5 rows in, 3 out
3. sort minutes desc | limit 2, as one step that holds 2 rows at most: 3 rows in, 2 out

Rows read: 5. Rows returned: 2.
```

A parameter is shown by its name, never by its value, and of the records only numbers are shown.

A query built in Kotlin is explained in the same way. A program reads `steps`, and leaves the
text to people:

<!-- snippet: RunAQueryExample.kt#explain-built -->
```kotlin
val ofBuilt =
    lake.explain(
        query("workouts") {
            where { field("activity") eq "run" }
            sortByDesc("minutes")
            limit(2)
        },
    )

val kinds = ofBuilt.steps.map { it.kind } // Read, Where, Top
val rowsOfEach = ofBuilt.steps.map { it.rowsOut } // 5, 3, 2
```
<!-- /snippet -->

## Delete by a condition

<!-- snippet: RunAQueryExample.kt#delete-where -->
```kotlin
val deleted = workouts.deleteWhere("activity == :activity", "activity" to "swim") // 1

val alsoDeleted = workouts.deleteWhere { field("minutes") gt 100 } // 1
```
<!-- /snippet -->

The lake first finds the records, and deletes none before it has found them all. A record it
found is then deleted by its id, also when it was written again in the meantime. A condition
that is true without looking at a record would empty the collection, so it is refused; `clear()`
does that, and says so by its name.

<!-- snippet: RunAQueryExample.kt#delete-everything -->
```kotlin
val failure = runCatching { workouts.deleteWhere("true") }.exceptionOrNull() as LakePileException
// failure.code:    invalid_query
// failure.message: The condition is true for every record.
// failure.hint:    To delete every record of a collection, call clear(). It says what it does.

val all = workouts.clear() // 3
```
<!-- /snippet -->

Two slips would delete more than was meant, and are refused before anything is deleted:

<!-- snippet: RunAQueryExample.kt#delete-slips -->
```kotlin
// The colon is forgotten: `activity == activity` is true for every record.
val noColon =
    runCatching {
        workouts.deleteWhere("activity == activity", "activity" to "swim")
    }.exceptionOrNull() as LakePileException
// noColon.message: The parameter 'activity' was given, and the condition does not use it.
// noColon.hint:    Write :activity where its value belongs, or leave the parameter out.

// Two lines that are not joined: a block gives its last line, and the first would be dropped.
val notJoined =
    runCatching {
        workouts.deleteWhere {
            field("activity") eq "run"
            field("minutes") lt 60
        }
    }.exceptionOrNull() as LakePileException
// notJoined.message: A condition in the block is no part of its result: activity == :literal1.

val deleted = workouts.deleteWhere { (field("activity") eq "run") and (field("minutes") lt 60) } // 2
```
<!-- /snippet -->

A time without a zone in the condition is read in UTC, unless you say whose clock is meant. This
deletes what was made before the new year began in Warsaw:

<!-- snippet: RunAQueryExample.kt#delete-before-a-day -->
```kotlin
val deletedOfLastYear = workouts.deleteWhere("_createdAt < @2026-01-01", timeZone = "Europe/Warsaw")
```
<!-- /snippet -->

## What a collection holds

A lake asks for no schema. `describe` reads the records of a collection and says which fields
they have, with the kinds of value in each.

<!-- snippet: RunAQueryExample.kt#describe -->
```kotlin
val schema = workouts.describe()

val fields = schema.fields.map { "${it.path}: ${it.kinds}, in ${it.records} of ${schema.records}" }
// activity: {text=5}, in 5 of 5
// distanceKilometers: {float=4}, in 4 of 5
// minutes: {int=5}, in 5 of 5
```
<!-- /snippet -->
