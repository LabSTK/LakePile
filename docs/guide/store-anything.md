# Store anything, without a class

A lake holds collections of records. A record is JSON-like: text, numbers, times, lists and
nested objects. You do not declare what a record looks like before you store one.

Have a class for it? [Store your own classes](store-your-classes.md) shows the shorter way.

This page uses a lake in memory, which needs nothing but one line. It is gone when the process
ends, which makes it right for tests and for trying things out. A lake that is kept on disk, and
one on a server, are used in exactly the same way; they arrive in later versions.

## The dependency

```text
dependencies {
    implementation("dev.labstk.lakepile:lakepile:0.1.12")
}
```

| Your project | Needs |
|---|---|
| Any | Nothing else: one dependency and no configuration. In a Kotlin Multiplatform project the line goes into `commonMain` |
| JVM: desktop and server | Java 11 or later |
| Android | `minSdk` 26 or later. Use `lakepile`, as everywhere else. Below 26 nothing was tried, and the library uses classes of `java.time` that Android has since 26 |
| iOS | Kotlin 2.4 or later: an older compiler cannot read the library. The targets are `iosArm64` for a device and `iosSimulatorArm64` for the simulator on a Mac with Apple silicon |

LakePile is not published yet. The `0.x` versions are in Maven Local on the machine that built
them (`./gradlew publishToMavenLocal`), so a project that tries one needs `mavenLocal()` among
its repositories.

## A first program

<!-- snippet: FirstProgram.kt#first-program -->
```kotlin
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject

suspend fun main() {
    val lake = LakePile.inMemory()
    val events = lake.collection("events")

    val saved = events.add(pileObject { "type" to "fuel"; "litres" to 41.2; "odometer" to 48_210 })

    println(events.get(saved.id)?.data) // {"type":"fuel","litres":41.2,"odometer":48210}
    lake.close()
}
```
<!-- /snippet -->

The rest of this page takes the parts one at a time.

## Store a record and read it back

<!-- snippet: StoreAnythingExample.kt#store-anything -->
```kotlin
val lake = LakePile.inMemory()
val events = lake.collection("events")

val saved = events.add(pileObject { "type" to "fuel"; "litres" to 41.2; "odometer" to 48_210 })
val found = events.get(saved.id)
```
<!-- /snippet -->

`pileObject { }` builds the content. A value is `null`, a `Boolean`, a whole or fractional
number, a `String`, a `kotlin.time.Instant`, a list of those, or another `pileObject { }`.

What comes back is a `PileRecord`: your content in `data`, and what the lake knows about the
record in `id`, `version` and three times.

Every call that reads or writes is a `suspend` function, and is safe to call from the main
thread.

## The three times of a record

| Time | Says | Set by |
|---|---|---|
| `createdAt` | when the data was made | you, or the lake when you give none |
| `ingestedAt` | when this lake first stored the record | the lake |
| `updatedAt` | when the record was last changed | the lake |

You need none of them to store a record: `events.add(pileObject { … })` gives a new record the
time of the clock in all three. Give `createdAt` when the data was made before it reaches the
lake: a reading taken offline, a line of a log, a record from another system.

<!-- snippet: StoreAnythingExample.kt#created-at -->
```kotlin
// A reading that was taken on the road and reaches the lake later.
val measured = Instant.parse("2026-11-22T07:15:00Z")
val reading = events.add(pileObject { "type" to "fuel"; "litres" to 41.2 }, createdAt = measured)

val delay = reading.ingestedAt - reading.createdAt // how long the data took to reach this lake
```
<!-- /snippet -->

`add` takes `createdAt` next to the content; `insert` and `put` take it in the draft:
`RecordDraft("trip-1", content, createdAt = measured)`. The time is kept in whole milliseconds.
It may be as old as you like, and at most five minutes ahead of the lake's clock: data cannot
have been made in the future, so a later time fails with `invalid_argument`.

`createdAt` is what the writer says, so it is only as good as the writer's clock. `ingestedAt`
and `updatedAt` are the lake's own, and never go backwards, also when the clock of the device
does. A record that is deleted and stored again is a new record, with new times.

## add, insert and put

They differ in what happens when the id already exists.

<!-- snippet: StoreAnythingExample.kt#add-insert-put -->
```kotlin
// add: always a new record, with an id from the lake.
val added = events.add(pileObject { "type" to "fuel" })

// insert: a new record under your id. It never overwrites.
events.insert(RecordDraft("trip-1", pileObject { "type" to "trip"; "kilometers" to 12 }))

// put: creates the record or replaces it.
events.put(RecordDraft("trip-1", pileObject { "type" to "trip"; "kilometers" to 15 }))
```
<!-- /snippet -->

| Call | The id is free | The id is taken |
|---|---|---|
| `add` | creates the record | never happens: the lake makes a new id every time |
| `insert` | creates the record | the same content again changes nothing; other content fails with `already_exists` |
| `put` | creates the record | replaces the record; `createdAt` stays unless you give a new one |

No call overwrites silently. `insert` is the one to use when the same request may arrive twice:
repeating it is harmless. (A repeat that gives another `createdAt` than the record has is not the
same request, and fails with `already_exists` too.)

## When something fails

Every failure is a `LakePileException` with a `code` for your program, a `message` for you, and
often a `hint` that says what to do.

<!-- snippet: StoreAnythingExample.kt#insert-fails -->
```kotlin
val failure =
    runCatching {
        events.insert(RecordDraft("trip-1", pileObject { "type" to "something else" }))
    }.exceptionOrNull() as LakePileException

println(failure.code) // already_exists
println(failure.hint) // Use put to replace the record, or patch to change some of its fields.
```
<!-- /snippet -->

A message names the collection and the id. It never contains the content of a record.

In Swift a failure arrives as an error that `do { try await … } catch { … }` catches. The builders
of a query are the exception: what fails inside their block ends the app, so an app in Swift
writes its queries as text.

## Change and delete

<!-- snippet: StoreAnythingExample.kt#patch-delete -->
```kotlin
// patch: changes the fields you name. A field set to null is removed.
val patched = events.patch("trip-1", pileObject { "kilometers" to 16; "note" to null })

events.delete("trip-1")
```
<!-- /snippet -->

`patch` follows JSON merge patch (RFC 7396): objects are merged field by field, anything else is
replaced, and `null` removes a field. To store a field that holds `null`, use `put`.

When the new content depends on the old, as with a counter, use `update`:

<!-- snippet: StoreAnythingExample.kt#update -->
```kotlin
// update: works out the new content from the old, and no other write comes in between.
val counted =
    events.update("visits") { data ->
        val count = (data["count"] as PileValue.Int).value
        pileObject { "count" to count + 1 }
    }
```
<!-- /snippet -->

Two parts of an app that both `get` a 5 and both `put` a 6 lose one of the two. With `update` both
count. The block gets the content and gives the whole new content. It only works out a value:
it calls nothing on the lake, because the lake lets no other write in while it runs.

## Several changes as one

<!-- snippet: StoreAnythingExample.kt#batch -->
```kotlin
// batch: all of it happens, or none of it.
lake.batch {
    collection("events").put(RecordDraft("trip-2", pileObject { "type" to "trip" }))
    collection("vehicles").put(RecordDraft("car", pileObject { "odometer" to 48_225 }))
}
```
<!-- /snippet -->

If one change of a batch fails, none of them happens.

## Records as JSON

<!-- snippet: StoreAnythingExample.kt#json -->
```kotlin
val value = pileObject { "type" to "run"; "tags" to listOf("easy", "morning") }

val json = value.toJson() // {"type":"run","tags":["easy","morning"]}
val same = PileValue.fromJson(json)
```
<!-- /snippet -->

A whole number and a fractional one stay apart: `1` is read as a whole number and `1.0` as a
fractional one. A time is written as `{"@time":"2026-11-22T10:00:00.000Z"}`, so that it is read
back as a time and not as text.

## Printing a record

`println(record)` prints the id, the times and the number of fields, and not the content, so a
record that ends up in a log by accident gives nothing away. Print `record.data` when the content
is what you want to see. A long id is cut to 40 characters there, and a line break in an id is
shown as `?`; `record.id` has the id as it is.

## Limits

A lake refuses what is too large, with the code `limit_exceeded`, and the message says which
limit and how to raise it. By default a record is at most 1 MiB as JSON, nested at most 64 levels
deep, and its id at most 256 bytes. A collection name has 1 to 128 characters: letters, digits,
`_`, `.` and `-`.

A limit is raised where the lake is opened:

<!-- snippet: StoreAnythingExample.kt#limits -->
```kotlin
val lake = LakePile.inMemory { limits = PileLimits(recordBytes = 4 * 1024 * 1024) }
```
<!-- /snippet -->

Every limit has a maximum that no lake goes beyond; for the size of a record it is 16 MiB.

The exact rules are in [the data model](../spec/data-model.md).
