package dev.labstk.lakepile.guide

import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.toJson
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Protects the page `docs/guide/store-anything.md`: every snippet on it is a region of this
 * file, and each test runs what its snippet shows.
 */
class StoreAnythingExample {
    @Test
    fun `the first program of the guide runs and prints the record it stored`() =
        runTest {
            val printed = ByteArrayOutputStream()
            val standardOutput = System.out
            System.setOut(PrintStream(printed, true))
            try {
                main()
            } finally {
                System.setOut(standardOutput)
            }

            assertEquals("""{"type":"fuel","litres":41.2,"odometer":48210}""", printed.toString().trim())
        }

    @Test
    fun `a record is stored without a class and read back`() =
        runTest {
            // snippet:start store-anything
            val lake = LakePile.inMemory()
            val events = lake.collection("events")

            val saved = events.add(pileObject { "type" to "fuel"; "litres" to 41.2; "odometer" to 48_210 })
            val found = events.get(saved.id)
            // snippet:end store-anything

            assertEquals(saved, found)
            assertEquals(PileValue.Int(48_210), assertNotNull(found).data["odometer"])
            lake.close()
        }

    @Test
    fun `a record says when its data was made, when the lake got it and when it last changed`() =
        runTest {
            val lake = LakePile.inMemory()
            val events = lake.collection("events")
            // snippet:start created-at
            // A reading that was taken on the road and reaches the lake later.
            val measured = Instant.parse("2026-11-22T07:15:00Z")
            val reading = events.add(pileObject { "type" to "fuel"; "litres" to 41.2 }, createdAt = measured)

            val delay = reading.ingestedAt - reading.createdAt // how long the data took to reach this lake
            // snippet:end created-at
            assertEquals(measured, reading.createdAt)
            assertEquals(reading.ingestedAt, reading.updatedAt)
            assertTrue(delay.isPositive())

            val plain = events.add(pileObject { "type" to "fuel" })
            assertEquals(plain.createdAt, plain.ingestedAt, "without a time of its own, a new record was made when the lake got it")
            lake.close()
        }

    @Test
    fun `add, insert and put differ in what they do with an id that exists`() =
        runTest {
            val lake = LakePile.inMemory()
            val events = lake.collection("events")
            // snippet:start add-insert-put
            // add: always a new record, with an id from the lake.
            val added = events.add(pileObject { "type" to "fuel" })

            // insert: a new record under your id. It never overwrites.
            events.insert(RecordDraft("trip-1", pileObject { "type" to "trip"; "kilometers" to 12 }))

            // put: creates the record or replaces it.
            events.put(RecordDraft("trip-1", pileObject { "type" to "trip"; "kilometers" to 15 }))
            // snippet:end add-insert-put

            // snippet:start insert-fails
            val failure =
                runCatching {
                    events.insert(RecordDraft("trip-1", pileObject { "type" to "something else" }))
                }.exceptionOrNull() as LakePileException

            println(failure.code) // already_exists
            println(failure.hint) // Use put to replace the record, or patch to change some of its fields.
            // snippet:end insert-fails
            assertEquals("already_exists", failure.code)
            assertEquals("Use put to replace the record, or patch to change some of its fields.", failure.hint)
            assertNotNull(events.get(added.id))
            lake.close()
        }

    @Test
    fun `a record is changed, deleted and written in a batch`() =
        runTest {
            val lake = LakePile.inMemory()
            val events = lake.collection("events")
            events.put(RecordDraft("trip-1", pileObject { "type" to "trip"; "kilometers" to 15; "note" to "draft" }))
            // snippet:start patch-delete
            // patch: changes the fields you name. A field set to null is removed.
            val patched = events.patch("trip-1", pileObject { "kilometers" to 16; "note" to null })

            events.delete("trip-1")
            // snippet:end patch-delete
            assertEquals("""{"type":"trip","kilometers":16}""", patched.data.toJson())
            assertNull(events.get("trip-1"))

            events.put(RecordDraft("visits", pileObject { "count" to 5 }))
            // snippet:start update
            // update: works out the new content from the old, and no other write comes in between.
            val counted =
                events.update("visits") { data ->
                    val count = (data["count"] as PileValue.Int).value
                    pileObject { "count" to count + 1 }
                }
            // snippet:end update
            assertEquals("""{"count":6}""", counted.data.toJson())

            // snippet:start batch
            // batch: all of it happens, or none of it.
            lake.batch {
                collection("events").put(RecordDraft("trip-2", pileObject { "type" to "trip" }))
                collection("vehicles").put(RecordDraft("car", pileObject { "odometer" to 48_225 }))
            }
            // snippet:end batch
            assertNotNull(lake.collection("vehicles").get("car"))
            assertFailsWith<LakePileException.Closed> {
                lake.close()
                events.get("trip-2")
            }
        }

    @Test
    fun `a limit is raised where the lake is opened`() =
        runTest {
            // snippet:start limits
            val lake = LakePile.inMemory { limits = PileLimits(recordBytes = 4 * 1024 * 1024) }
            // snippet:end limits

            assertEquals(4 * 1024 * 1024, lake.info().limits.recordBytes)
            lake.close()
        }

    @Test
    fun `a value is written as JSON and read back`() {
        // snippet:start json
        val value = pileObject { "type" to "run"; "tags" to listOf("easy", "morning") }

        val json = value.toJson() // {"type":"run","tags":["easy","morning"]}
        val same = PileValue.fromJson(json)
        // snippet:end json
        assertEquals("""{"type":"run","tags":["easy","morning"]}""", json)
        assertEquals<PileValue>(value, same)
    }
}
