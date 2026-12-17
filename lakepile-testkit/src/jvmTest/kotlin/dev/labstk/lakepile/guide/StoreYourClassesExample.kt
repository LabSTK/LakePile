package dev.labstk.lakepile.guide

import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.serialization.PileFormat
import dev.labstk.lakepile.serialization.collection
import dev.labstk.lakepile.toJson
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import dev.labstk.lakepile.guide.typed.main as firstClass

// snippet:start workout
@Serializable
data class Workout(
    val activity: String,
    val minutes: Int,
    val startedAt: Instant? = null, // a time of your own
    val done: Boolean = false,
)
// snippet:end workout

// snippet:start sealed-classes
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
// snippet:end sealed-classes

// snippet:start row-class
@Serializable
data class Total(
    val activity: String,
    val sessions: Int,
    val minutes: Int,
)
// snippet:end row-class

// snippet:start address-classes
@Serializable
data class Address(
    val street: String,
)

@Serializable
data class Person(
    val name: String,
    val home: Address,
)
// snippet:end address-classes

/**
 * Protects the page `docs/guide/store-your-classes.md`: every snippet on it is a region of this file
 * or of `FirstClass.kt`, and each test runs what its snippet shows.
 */
class StoreYourClassesExample {
    @Test
    fun `the first program with a class runs and prints the value it stored`() =
        runTest {
            val printed = ByteArrayOutputStream()
            val standardOutput = System.out
            System.setOut(PrintStream(printed, true))
            try {
                firstClass()
            } finally {
                System.setOut(standardOutput)
            }

            assertEquals("Workout(activity=run, minutes=42, kilometers=8.4)", printed.toString().trim())
        }

    @Test
    fun `a typed collection stores, reads, replaces, changes and deletes`() =
        runTest {
            val lake = LakePile.inMemory()
            // snippet:start calls
            val workouts = lake.collection<Workout>("workouts")

            val saved = workouts.add(Workout("run", minutes = 42)) // a new id from the lake
            workouts.insert("monday", Workout("swim", minutes = 30)) // your id, never overwrites
            workouts.put("monday", Workout("swim", minutes = 35)) // creates or replaces

            workouts.update(saved.id) { it.copy(minutes = it.minutes + 1) } // changes what is there

            val found = workouts.get(saved.id) // null when there is none
            println("${found?.value?.minutes} minutes, stored at ${found?.ingestedAt}")

            workouts.delete("monday")
            // snippet:end calls
            assertEquals(Workout("run", minutes = 43), assertNotNull(found).value)
            assertNull(workouts.get("monday"))
            lake.close()
        }

    @Test
    fun `a query sees a property that was never mentioned, and a time as a time`() =
        runTest {
            val lake = LakePile.inMemory()
            val workouts = lake.collection<Workout>("workouts")
            // snippet:start defaults
            workouts.add(Workout("run", minutes = 42, startedAt = Instant.parse("2026-11-22T07:15:00Z")))

            val open = workouts.find("where done == false") // finds it: the default is stored too
            val november = workouts.find("where startedAt >= @2026-11-01 and startedAt < @2026-12-01")
            // snippet:end defaults
            assertEquals(1, open.size)
            assertEquals(1, november.size)
            lake.close()
        }

    @Test
    fun `a fractional number is found by rounding it`() =
        runTest {
            val lake = LakePile.inMemory()
            val trips = lake.collection<Trip>("trips")
            // snippet:start fractions
            trips.add(Trip(kilometers = 2.8 * 3)) // Kotlin makes 8.399999999999999 of it

            val exact = trips.find("where kilometers == 8.4") // finds nothing
            val rounded = trips.find("where round(kilometers, 1) == 8.4") // finds it
            // snippet:end fractions
            assertEquals(0, exact.size)
            assertEquals(1, rounded.size)
            assertEquals(1, trips.find("where kilometers > 8.3 and kilometers < 8.5").size)
            lake.close()
        }

    @Test
    fun `classes are stored in a batch`() =
        runTest {
            val lake = LakePile.inMemory()
            // snippet:start batch
            lake.batch {
                collection("workouts").add(PileFormat.encodeToPileValue(Workout("run", minutes = 42)) as PileValue.Object)
                collection("events").add(PileFormat.encodeToPileValue<Event>(Trip(kilometers = 8.4)) as PileValue.Object)
            }
            // snippet:end batch
            assertEquals(listOf(Workout("run", minutes = 42)), lake.collection<Workout>("workouts").find().map { it.value })
            assertEquals(listOf<Event>(Trip(kilometers = 8.4)), lake.collection<Event>("events").find().map { it.value })
            lake.close()
        }

    @Test
    fun `a sealed hierarchy is stored in one collection`() =
        runTest {
            val lake = LakePile.inMemory()
            // snippet:start sealed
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
            // snippet:end sealed
            assertEquals(41.2, litres)
            assertEquals(
                setOf("""{"type":"fuel","litres":41.2}""", """{"type":"trip","kilometers":12.0}"""),
                lake
                    .collection("events")
                    .find()
                    .map { it.data.toJson() }
                    .toSet(),
            )
            lake.close()
        }

    @Test
    fun `the rows of a query become a class`() =
        runTest {
            val lake = LakePile.inMemory()
            val workouts = lake.collection<Workout>("workouts")
            workouts.add(Workout("run", minutes = 42))
            workouts.add(Workout("run", minutes = 30))
            // snippet:start rows
            val result =
                lake.query("from workouts | summarize sessions = count(), minutes = sum(minutes) by activity")

            val totals = result.rows.map { row -> PileFormat.decodeFromPileValue<Total>(row) }
            // snippet:end rows
            assertEquals(listOf(Total("run", sessions = 2, minutes = 72)), totals)
            lake.close()
        }

    @Test
    fun `a record that the class cannot read fails the find and says why`() =
        runTest {
            val lake = LakePile.inMemory()
            val workouts = lake.collection<Workout>("workouts")
            workouts.add(Workout("run", minutes = 42))
            // snippet:start unreadable
            // Something else wrote a text where the class has a number.
            lake.collection("workouts").put(RecordDraft("odd", pileObject { "activity" to "run"; "minutes" to "forty" }))

            val failure = runCatching { workouts.find() }.exceptionOrNull() as LakePileException
            println(failure.message)
            // Record 'odd' in collection 'workouts' cannot be read as Workout: the field 'minutes' holds a text, not a whole number.
            // snippet:end unreadable
            assertEquals(
                "Record 'odd' in collection 'workouts' cannot be read as Workout: the field 'minutes' holds a text, not a whole number.",
                failure.message,
            )
            // snippet:start one-by-one
            val readable =
                lake.collection("workouts").find().mapNotNull { record ->
                    runCatching { PileFormat.decodeFromPileValue<Workout>(record.data) }
                        .onFailure { println("${record.id}: ${it.message}") }
                        .getOrNull()
                }
            // snippet:end one-by-one
            assertEquals(listOf(Workout("run", minutes = 42)), readable)
            lake.close()
        }

    @Test
    fun `update keeps a field that the class does not have, and put removes it`() =
        runTest {
            val lake = LakePile.inMemory()
            val workouts = lake.collection<Workout>("workouts")
            val records = lake.collection("workouts")
            // snippet:start update-or-put
            // Stored by a version of the app whose class had a `mood`.
            records.put(RecordDraft("monday", pileObject { "activity" to "run"; "minutes" to 42; "mood" to "good" }))

            workouts.update("monday") { it.copy(minutes = 45) } // `mood` is still there
            val kept = records.get("monday")?.data?.get("mood")

            workouts.put("monday", Workout("run", minutes = 45)) // `mood` is gone
            val removed = records.get("monday")?.data?.get("mood")
            // snippet:end update-or-put
            assertEquals(PileValue.Text("good"), kept)
            assertNull(removed)
            lake.close()
        }

    @Test
    fun `an object that takes the place of another keeps its hidden fields in an update`() =
        runTest {
            val lake = LakePile.inMemory()
            val records = lake.collection("people")
            // snippet:start same-place
            // A newer version of the app stored `geo`. This one has no such property.
            val home = pileObject { "street" to "Old Road 1"; "geo" to "48.2,16.3" }
            records.put(RecordDraft("ann", pileObject { "name" to "Ann"; "home" to home }))

            val people = lake.collection<Person>("people")
            people.update("ann") { it.copy(home = Address("New Street 9")) }

            println(records.get("ann")?.data?.get("home")) // {"street":"New Street 9","geo":"48.2,16.3"}
            // snippet:end same-place
            assertEquals(
                """{"street":"New Street 9","geo":"48.2,16.3"}""",
                records
                    .get("ann")
                    ?.data
                    ?.get("home")
                    .toString(),
            )
            lake.close()
        }

    @Test
    fun `records move to a new version of a class`() =
        runTest {
            val lake = LakePile.inMemory()
            val workouts = lake.collection<Workout>("workouts")
            val records = lake.collection("workouts")
            records.put(RecordDraft("old", pileObject { "activity" to "run"; "minutes" to 42; "mood" to "good" }))
            records.put(RecordDraft("older", pileObject { "activity" to "run"; "duration" to 42 }))
            // snippet:start rename-property
            // `duration` is called `minutes` now: the records move before the class reads them.
            for (record in records.find("where exists(duration)")) {
                records.update(record.id) { data ->
                    PileValue.Object(data.fields - "duration" + ("minutes" to data.fields.getValue("duration")))
                }
            }
            // snippet:end rename-property
            // snippet:start remove-property
            // `mood` is not in the class any more: put stores what the class has, and nothing else.
            for (workout in workouts.find("where exists(mood)")) {
                workouts.put(workout.id, workout.value)
            }
            // snippet:end remove-property
            assertEquals(listOf(Workout("run", minutes = 42), Workout("run", minutes = 42)), workouts.find().map { it.value })
            assertEquals(0, records.find("where exists(mood) or exists(duration)").size)
            lake.close()
        }
}
