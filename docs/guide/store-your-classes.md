# Store your own classes

A class that is marked `@Serializable` can be stored as it is. You write no mapping, and the lake still
asks for no schema: the same collection can be read without the class too, as
[Store anything, without a class](store-anything.md) shows.

## What your project needs

The compiler plugin of kotlinx.serialization, in the version of your Kotlin. The library itself comes
with LakePile.

```text
plugins {
    kotlin("plugin.serialization") version "2.4.21"
}
```

## A first program

<!-- snippet: FirstClass.kt#first-class -->
```kotlin
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.serialization.collection
import kotlinx.serialization.Serializable

@Serializable
data class Workout(
    val activity: String,
    val minutes: Int,
    val kilometers: Double? = null,
)

suspend fun main() {
    val lake = LakePile.inMemory()
    val workouts = lake.collection<Workout>("workouts")

    workouts.add(Workout("run", minutes = 42, kilometers = 8.4))
    val recent =
        workouts.find {
            sortByDesc(createdAt)
            limit(10)
        }

    for (workout in recent) println(workout.value) // Workout(activity=run, minutes=42, kilometers=8.4)
    lake.close()
}
```
<!-- /snippet -->

Mind the line `import dev.labstk.lakepile.serialization.collection`. Without it the compiler says
"No type arguments expected for 'fun collection(name: String)'".

## The calls

The examples below use this class:

<!-- snippet: StoreYourClassesExample.kt#workout -->
```kotlin
@Serializable
data class Workout(
    val activity: String,
    val minutes: Int,
    val startedAt: Instant? = null, // a time of your own
    val done: Boolean = false,
)
```
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#calls -->
```kotlin
val workouts = lake.collection<Workout>("workouts")

val saved = workouts.add(Workout("run", minutes = 42)) // a new id from the lake
workouts.insert("monday", Workout("swim", minutes = 30)) // your id, never overwrites
workouts.put("monday", Workout("swim", minutes = 35)) // creates or replaces

workouts.update(saved.id) { it.copy(minutes = it.minutes + 1) } // changes what is there

val found = workouts.get(saved.id) // null when there is none
println("${found?.value?.minutes} minutes, stored at ${found?.ingestedAt}")

workouts.delete("monday")
```
<!-- /snippet -->

What comes back is a `Typed<Workout>`: your object in `value`, and what the lake knows about the
record in `id`, `createdAt`, `ingestedAt` and `updatedAt`. `add`, `insert` and `put` take a `createdAt`
when the data was made earlier, as they do without a class. `println` of a `Typed` prints the id and
the times and not the value, so that a log gives nothing away.

An `id` of your own in the class is an ordinary field. To make it the id of the record as well, hand it
over: `notes.put(note.id, note)`.

Everything else, such as `clear`, `deleteWhere` and `describe`, is on `lake.collection("workouts")`. It is
the same collection.

## What is stored

Every property is stored, also one that holds its default or null. So a query finds what you see in
the class:

<!-- snippet: StoreYourClassesExample.kt#defaults -->
```kotlin
workouts.add(Workout("run", minutes = 42, startedAt = Instant.parse("2026-11-22T07:15:00Z")))

val open = workouts.find("where done == false") // finds it: the default is stored too
val november = workouts.find("where startedAt >= @2026-11-01 and startedAt < @2026-12-01")
```
<!-- /snippet -->

- A `kotlin.time.Instant` is stored as a time, in whole milliseconds, and queries treat it as one.
- An enum is stored as the name of its entry, a nested class as an object, a map as an object with
  the keys as field names.
- `@SerialName("…")` gives a property or an entry another name in the lake.
- Use `Double` for a fractional number. A Kotlin `Float` has 32 bits and has lost digits before it
  comes to the lake, which keeps all 64.

The whole table is in [the specification](../spec/typed-records.md).

### Find a fractional number

A fractional number that was worked out is seldom exactly the one you would write. Here `Trip` has one
property, `val kilometers: Double`:

<!-- snippet: StoreYourClassesExample.kt#fractions -->
```kotlin
trips.add(Trip(kilometers = 2.8 * 3)) // Kotlin makes 8.399999999999999 of it

val exact = trips.find("where kilometers == 8.4") // finds nothing
val rounded = trips.find("where round(kilometers, 1) == 8.4") // finds it
```
<!-- /snippet -->

So compare with `round`, or with a range such as `where kilometers > 8.3 and kilometers < 8.5`. Only you know
how near is near enough.

## Several classes in one collection

<!-- snippet: StoreYourClassesExample.kt#sealed-classes -->
```kotlin
@Serializable
sealed interface Event

@Serializable
@SerialName("fuel")
data class Fuel(
    val litres: Double,
) : Event

@Serializable
@SerialName("trip")
data class Trip(
    val kilometers: Double,
) : Event
```
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#sealed -->
```kotlin
val events = lake.collection<Event>("events")
events.add(Fuel(litres = 41.2)) // {"type":"fuel","litres":41.2}
events.add(Trip(kilometers = 12.0)) // {"type":"trip","kilometers":12.0}

val litres =
    events.find().sumOf { event ->
        when (val value = event.value) {
            is Fuel -> value.litres
            is Trip -> 0.0
        }
    }
```
<!-- /snippet -->

The lake adds the field `type`, and a query can use it: `where type == "fuel"`. Mark the sealed interface
with `@Serializable` too, and not only its subclasses. Give every subclass a `@SerialName`. Without one
the full Kotlin name is stored, and a class that you move to another package can no longer read its
records. A property of your own cannot be called `type` in such a class.

## Rows of a query as a class

<!-- snippet: StoreYourClassesExample.kt#row-class -->
```kotlin
@Serializable
data class Total(
    val activity: String,
    val sessions: Int,
    val minutes: Int,
)
```
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#rows -->
```kotlin
val result =
    lake.query("from workouts | summarize sessions = count(), minutes = sum(minutes) by activity")

val totals = result.rows.map { row -> PileFormat.decodeFromPileValue<Total>(row) }
```
<!-- /snippet -->

`PileFormat` is in the package `dev.labstk.lakepile.serialization`.

## Classes in a batch

A batch takes records without a class. `PileFormat` makes them:

<!-- snippet: StoreYourClassesExample.kt#batch -->
```kotlin
lake.batch {
    collection("workouts").add(PileFormat.encodeToPileValue(Workout("run", minutes = 42)) as PileValue.Object)
    collection("events").add(PileFormat.encodeToPileValue<Event>(Trip(kilometers = 8.4)) as PileValue.Object)
}
```
<!-- /snippet -->

Write the name of a sealed type out, as in `encodeToPileValue<Event>`. Without it Kotlin takes the type `Trip`,
no `type` is stored, and `collection<Event>` cannot read the record.

## When a record does not fit the class

`find` fails, and says which record and which field, and what is wrong. It never leaves a record out
without telling you.

<!-- snippet: StoreYourClassesExample.kt#unreadable -->
```kotlin
// Something else wrote a text where the class has a number.
lake.collection("workouts").put(RecordDraft("odd", pileObject { "activity" to "run"; "minutes" to "forty" }))

val failure = runCatching { workouts.find() }.exceptionOrNull() as LakePileException
println(failure.message)
// Record 'odd' in collection 'workouts' cannot be read as Workout: the field 'minutes' holds a text, not a whole number.
```
<!-- /snippet -->

To go on without the records that do not fit, read them one by one:

<!-- snippet: StoreYourClassesExample.kt#one-by-one -->
```kotlin
val readable =
    lake.collection("workouts").find().mapNotNull { record ->
        runCatching { PileFormat.decodeFromPileValue<Workout>(record.data) }
            .onFailure { println("${record.id}: ${it.message}") }
            .getOrNull()
    }
```
<!-- /snippet -->

## When your class changes

Records that are stored already do not change with your class. What you have to do depends on what
you changed:

| You | Old records | What to do |
|---|---|---|
| add a property with a default, or one that can be null | are read; the property has its default, or null | Nothing |
| add a property without a default | cannot be read: the field is missing | Give it a default |
| remove a property | are read; the old field is ignored, and stays in the record | Nothing, or remove the field (below) |
| rename a property | cannot be read, or show the default | Keep the old name with `@SerialName("old")`, or move the records (below) |
| change the type of a property | cannot be read, unless the value fits the new type | Move the records, as for a new name |

### update keeps what your class does not have, put removes it

Suppose a record has a field `mood`, and your class has no such property:

<!-- snippet: StoreYourClassesExample.kt#update-or-put -->
```kotlin
// Stored by a version of the app whose class had a `mood`.
records.put(RecordDraft("monday", pileObject { "activity" to "run"; "minutes" to 42; "mood" to "good" }))

workouts.update("monday") { it.copy(minutes = 45) } // `mood` is still there
val kept = records.get("monday")?.data?.get("mood")

workouts.put("monday", Workout("run", minutes = 45)) // `mood` is gone
val removed = records.get("monday")?.data?.get("mood")
```
<!-- /snippet -->

| Call | Says | The field `mood` |
|---|---|---|
| `update(id) { … }` | "change this in the record" | stays |
| `put(id, value)` | "this is the record" | is removed |

`update` keeps it because the lake cannot know why the class does not have it. You may have removed
it. Or a newer version of your app wrote it, and an older one, on another device, is changing the
record now: it must not delete what it has never heard of.

**What stands in the same place counts as the same thing.** Take these classes:

<!-- snippet: StoreYourClassesExample.kt#address-classes -->
```kotlin
@Serializable
data class Address(
    val street: String,
)

@Serializable
data class Person(
    val name: String,
    val home: Address,
)
```
<!-- /snippet -->

<!-- snippet: StoreYourClassesExample.kt#same-place -->
```kotlin
// A newer version of the app stored `geo`. This one has no such property.
val home = pileObject { "street" to "Old Road 1"; "geo" to "48.2,16.3" }
records.put(RecordDraft("ann", pileObject { "name" to "Ann"; "home" to home }))

val people = lake.collection<Person>("people")
people.update("ann") { it.copy(home = Address("New Street 9")) }

println(records.get("ann")?.data?.get("home")) // {"street":"New Street 9","geo":"48.2,16.3"}
```
<!-- /snippet -->

The lake cannot see whether you corrected an address or gave another one, so `geo` stays, and here it is
the wrong one. An item of a list that takes the place of another is treated in the same way, as long as
the list keeps its length. When a record has to hold what your class has and nothing else, use `put`.

The other way round, fields that your class does not have are lost where the lake cannot tell what
belongs together:

- in an item that changed, when the **list** got longer or shorter in the same step;
- in an entry of a map that got a new key;
- in a property that your class reads in another order than it is stored, a `HashSet` for one, when it
  changed.

Whatever did not change keeps everything.

### Move old records to the new class

Remove a field that your class does not have any more:

<!-- snippet: StoreYourClassesExample.kt#remove-property -->
```kotlin
// `mood` is not in the class any more: put stores what the class has, and nothing else.
for (workout in workouts.find("where exists(mood)")) {
    workouts.put(workout.id, workout.value)
}
```
<!-- /snippet -->

Give a field its new name. The class cannot read these records yet, so this works on the records
without it:

<!-- snippet: StoreYourClassesExample.kt#rename-property -->
```kotlin
// `duration` is called `minutes` now: the records move before the class reads them.
for (record in records.find("where exists(duration)")) {
    records.update(record.id) { data ->
        PileValue.Object(data.fields - "duration" + ("minutes" to data.fields.getValue("duration")))
    }
}
```
<!-- /snippet -->

Both keep `createdAt` and `ingestedAt`, and both can be run again: they find only what is left to do. Run
them when the app starts, before anything else writes to the collection: the first one reads and then
writes, so a change made in between would be lost. `find` fails when it would give more than 10 000
records, unless the lake was opened with a higher limit. For more, add `| limit 1000` and repeat until
nothing is found.
