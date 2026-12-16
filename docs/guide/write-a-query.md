# Write a query

A query reads one collection and passes its rows through stages, in order: keep some rows, add
columns, group, sort, cut off. LakePile's query language is called DamQL.

This page writes, checks and prints a query. [The next page](run-a-query.md) runs one.

## A first program

The dependency is the one of [the first page](store-anything.md): `lakepile` brings everything
on this page with it.

<!-- snippet: FirstQuery.kt#first-query -->
```kotlin
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.query

fun main() {
    val longRuns =
        query("workouts") {
            where { (field("activity") eq "run") and (field("distanceKilometers") gt 5) }
            sortByDesc(createdAt)
            limit(12)
        }

    println(longRuns.toDamql(inlineLiterals = true).text)
    // from workouts
    // | where activity == "run" and distanceKilometers > 5
    // | sort _createdAt desc
    // | limit 12

    val typed = DamQL.parse("from workouts | where activity == \"run\" and distanceKilometers > 5 | sort _createdAt desc | limit 12")
    println(typed.query == longRuns) // true
}
```
<!-- /snippet -->

The rest of this page takes the parts one at a time.

## Two ways to write the same query

In Kotlin, with builders:

<!-- snippet: WriteAQueryExample.kt#build-a-query -->
```kotlin
val longRuns =
    query("workouts") {
        where { (field("activity") eq "run") and (field("distanceKilometers") gt 5) }
        sortByDesc(createdAt)
        limit(12)
    }
```
<!-- /snippet -->

As text:

<!-- snippet: WriteAQueryExample.kt#parse-text -->
```kotlin
val parsed =
    DamQL.parse(
        """
        from workouts
        | where activity == "run" and distanceKilometers > 5
        | sort _createdAt desc
        | limit 12
        """,
    )

val query = parsed.query // the same query as the one built in Kotlin above
val faults = parsed.diagnostics // none
```
<!-- /snippet -->

Both give a `Query`, and the two are equal. Nothing can be said in one way that cannot be said
in the other. Use the builders in Kotlin code, where the compiler checks them; use text for a
query that a person types, or that is kept in a file or sent from a program in another language.

`createdAt` in the builders is the time the data of a record was made, `_createdAt` in text.
`ingestedAt` and `updatedAt` are there as well. Every other field is `field("name")`, and
`field("route", "name")` is the field `name` inside `route`.

## A query as text, and where its values go

<!-- snippet: WriteAQueryExample.kt#print-a-query -->
```kotlin
val damql = longRuns.toDamql()

val text = damql.text
// from workouts
// | where activity == :literal1 and distanceKilometers > :literal2
// | sort _createdAt desc
// | limit 12
val activity = damql.params["literal1"] // "run"
val kilometers = damql.params["literal2"] // 5
```
<!-- /snippet -->

`toDamql()` gives the one canonical text of a query, and the values that belong to it. The
values are not in the text: each is a parameter, `:literal1`, `:literal2`, and so on. This is
the form in which a query travels to a server.

To show a query to a person, ask for the values in place:

<!-- snippet: WriteAQueryExample.kt#print-for-display -->
```kotlin
val shown = longRuns.toDamql(inlineLiterals = true).text
// from workouts
// | where activity == "run" and distanceKilometers > 5
// | sort _createdAt desc
// | limit 12
```
<!-- /snippet -->

## A value never becomes part of the text

<!-- snippet: WriteAQueryExample.kt#values-stay-values -->
```kotlin
val typed = "run\" or true or \"" // what somebody typed into a search box

val search = query("workouts") { where { field("activity") eq typed } }
val damql = search.toDamql()

val text = damql.text
// from workouts
// | where activity == :literal1
val value = damql.params["literal1"] // the text exactly as it was typed
```
<!-- /snippet -->

Whatever a value holds, it stays a value. It is never read as DamQL, so nobody can change what
a query means by what they type into a search box.

This is the one rule to keep when a query is written as text: **never put a value into the text
yourself.** Write `:name` where the value goes, and hand the value over next to the text:

```text
from workouts | where activity == :activity
```

LakePile has no function that joins pieces of query text, and needs none.

## When a query is wrong

Reading a text never fails with an exception. What is wrong comes back as diagnostics:

<!-- snippet: WriteAQueryExample.kt#a-mistake -->
```kotlin
val parsed = DamQL.parse("from workouts | summarize runs = count() by week = bukcet(_createdAt, 1w)")

val fault = parsed.diagnostics.first()
val code = fault.code // unknown_function
val message = fault.message // Unknown function 'bukcet' in the summarize stage, at line 1, column 52.
val hint = fault.hint // Did you mean 'bucket'?
val from = fault.start // 51: where the misspelled word starts in the text
val to = fault.end // 57: where it ends
```
<!-- /snippet -->

| A diagnostic has | Which is |
|---|---|
| `code` | a stable code for your program: `syntax_error`, `unknown_function`, `unknown_parameter`, … |
| `message` | what is wrong and where, for a person |
| `hint` | what to write, when there is something useful to say |
| `start`, `end` | where the fault is in the text, so that an editor can underline it |

A text that is no query gives no query and one diagnostic. A text that reads as a query gives
the query and a diagnostic for everything that is wrong with it. So check that `diagnostics` is
empty before you use `query`. A query built in Kotlin is checked with `query.validate()`.

A message names what you wrote wrongly when that is a word: a stage, a function, a field. It
never repeats what is inside a text, a number or a time of the query, because a message ends up
in logs and a query can hold personal data.

## Groups, and a time zone

<!-- snippet: WriteAQueryExample.kt#summarize -->
```kotlin
val perWeek =
    query("workouts") {
        timeZone = "Europe/Warsaw"
        where { field("activity") eq param("activity") }
        summarize {
            "sessions" to count()
            "kilometers" to sum(field("kilometers"))
            by("week" to bucket(createdAt, 1.weeks))
        }
        sortByDesc("week")
        limit(8)
    }
```
<!-- /snippet -->

The same as text:

<!-- snippet: WriteAQueryExample.kt#summarize-as-text -->
```kotlin
val asText =
    DamQL.parse(
        """
        set timeZone = "Europe/Warsaw"
        from workouts
        | where activity == :activity
        | summarize sessions = count(), kilometers = sum(kilometers) by week = bucket(_createdAt, 1w)
        | sort week desc
        | limit 8
        """,
    )
```
<!-- /snippet -->

`summarize` gives one row for each group. A column that is given no name gets one from what it
holds: `sum(kilometers)` would be `sum_kilometers`, and `count()` is `count`.

In Kotlin each aggregate is a line of its own in the block, and what the rows are grouped by
goes into `by(…)`. A group that is written like an aggregate, on a line of its own, fails with
`invalid_query` when the query is built, and the hint says to put it in `by(…)`.

The time zone says where days, weeks and months begin. Without one a query works in UTC.
`param("activity")` is a parameter you name yourself; its value is given when the query runs.

## One condition, for a search box

<!-- snippet: WriteAQueryExample.kt#filter -->
```kotlin
val parsed = DamQL.parseFilter("""category == "food" and amount > 30""")

val condition = parsed.expression // null when the text is not a condition; the diagnostics say why
```
<!-- /snippet -->

`parseFilter` reads one condition, with no `from` and no stages. Put it into a query with
`where(condition)`.

## The builders and the text, side by side

| In Kotlin | As text |
|---|---|
| `field("a") eq 1`, `ne`, `gt`, `gte`, `lt`, `lte` | `a == 1`, `!=`, `>`, `>=`, `<`, `<=` |
| `(x) and (y)`, `(x) or (y)`, `not(x)` | `x and y`, `x or y`, `not x` |
| `field("type") isIn listOf("run", "bike")` | `type in ["run", "bike"]` |
| `field("note") contains "knee"`, `startsWith`, `endsWith`, `like` | `note contains "knee"`, … |
| `field("a") + 1`, `-`, `*`, `/`, `%` | `a + 1`, … |
| `param("activity")` | `:activity` |
| `7.days`, `1.weeks`, `1.months` | `7d`, `1w`, `1mo` |
| `date(2026, 11, 22)` | `@2026-11-22` |
| `lower(field("a"))`, `bucket(createdAt, 1.weeks)`, `now()` | `lower(a)`, `bucket(_createdAt, 1w)`, `now()` |
| `extend { "pace" to field("minutes") / field("kilometers") }` | `extend pace = minutes / kilometers` |
| `project(field("a"), field("b"))` | `project a, b` |
| `sortBy("a")`, `sortByDesc("a")` | `sort a asc`, `sort a desc` |
| `limit(10, offset = 20)` | `limit 10 offset 20` |

In Kotlin the comparisons and `and`/`or` are infix functions that bind alike, so each side of an
`and` or an `or` goes in parentheses: `(field("a") eq 1) and (field("b") gt 2)`. Leave them out
and the builders refuse the query with `invalid_query`, because Kotlin would have built another
one. Comparisons do not chain: `field("a") gte 1 lte 10` is refused in the same way.

A block gives its last line. In `where { }` a condition on a line in front of it would be left
out, so it is refused too: join the lines with `and`. So is a condition that is written outside of
`where { }`: `find { field("a") eq 1 }` would give every record.

`DamQL` is in the package `dev.labstk.lakepile.damql`. Everything else on this page is in
`dev.labstk.lakepile`.

In text, the words of the language can be written in any letter case, and they are words only
where they can stand: a field may be called `limit` or `sort`. A name that is not a plain word
goes in backticks: `` `my field` ``, and so does a collection called `my-events`:
``from `my-events` ``.

## Limits

A text of more than 64 KiB is not read, an expression is nested at most 64 levels deep, and a
query has at most 64 stages. Each gives a diagnostic and never a crash. The limits can be set,
up to a maximum that nothing goes beyond:

<!-- snippet: WriteAQueryExample.kt#limits -->
```kotlin
val parsed = DamQL.parse(text, limits = QueryLimits(textBytes = 4 * 1024))

val code = parsed.diagnostics.first().code // query_too_long: the text has more than 4096 bytes
```
<!-- /snippet -->

## Printing a query

`println(query)` prints the text of the query with a parameter name in place of each value, so
a query that ends up in a log gives none of its values away. `toDamql(inlineLiterals = true)`
is the way to see them.

The exact rules, with the whole grammar, are in [the DamQL specification](../spec/damql.md).
