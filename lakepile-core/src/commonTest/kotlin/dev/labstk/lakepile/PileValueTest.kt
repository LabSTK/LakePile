package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Protects what a value is: how it is made, that it cannot change, and what can never be one. */
class PileValueTest {
    @Test
    fun aKotlinValueBecomesTheValueOfItsKind() {
        val time = Instant.parse("2026-11-22T10:00:00Z")

        assertEquals(PileValue.Null, PileValue.of(null))
        assertEquals(PileValue.Bool(true), PileValue.of(true))
        assertEquals(PileValue.Int(7), PileValue.of(7))
        assertEquals(PileValue.Int(7), PileValue.of(7L))
        assertEquals(PileValue.Int(7), PileValue.of(7.toShort()))
        assertEquals(PileValue.Int(7), PileValue.of(7.toByte()))
        assertEquals(PileValue.Float(8.4), PileValue.of(8.4))
        assertEquals(PileValue.Float(0.5), PileValue.of(0.5f))
        assertEquals(PileValue.Text("run"), PileValue.of("run"))
        assertEquals(PileValue.Time(time), PileValue.of(time))
        assertEquals(PileValue.List(listOf(PileValue.Int(1), PileValue.Text("a"))), PileValue.of(listOf(1, "a")))
        assertEquals(PileValue.List(listOf(PileValue.Int(1))), PileValue.of(arrayOf(1)))
        assertEquals(pileListOf(1, 2), PileValue.of(intArrayOf(1, 2)))
        assertEquals(pileListOf(1, 2), PileValue.of(longArrayOf(1, 2)))
        assertEquals(pileListOf(1, 2), PileValue.of(shortArrayOf(1, 2)))
        assertEquals(pileListOf(1, 2), PileValue.of(byteArrayOf(1, 2)))
        assertEquals(pileListOf(0.5, 8.4), PileValue.of(doubleArrayOf(0.5, 8.4)))
        assertEquals(pileListOf(0.5), PileValue.of(floatArrayOf(0.5f)))
        assertEquals(pileListOf(true, false), PileValue.of(booleanArrayOf(true, false)))
        assertEquals(pileObject { "numbers" to pileListOf(1, 2) }, pileObject { "numbers" to intArrayOf(1, 2) })
        assertEquals(PileValue.Object(mapOf("a" to PileValue.Int(1))), PileValue.of(mapOf("a" to 1)))
        assertEquals(PileValue.Text("kept"), PileValue.of(PileValue.Text("kept")))
    }

    @Test
    fun aKotlinValueOfAnotherTypeIsRefusedAndTheFailureSaysWhatIsAccepted() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { pileObject { "pair" to Pair(1, 2) } }

        assertEquals("A value of type Pair cannot be stored.", failure.message)
        assertEquals(
            "A value is null, a Boolean, a whole or fractional number, a String, a kotlin.time.Instant, a list of values, " +
                "or a Map with String keys. Convert anything else to one of these.",
            failure.hint,
        )
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.of(mapOf(1 to "a")) }
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.of(7UL) }

        // Which text a class stores an entry as, only the class knows.
        val entry = assertFailsWith<LakePileException.InvalidArgument> { PileValue.of(DeprecationLevel.ERROR) }
        assertEquals("A value of type DeprecationLevel cannot be stored.", entry.message)
        assertEquals("Give the text that the entry of the enum is stored as: its name, or its @SerialName.", entry.hint)
    }

    @Test
    fun aFieldWhoseNameIsNoStringOrCanBeNullIsRefusedBecauseItWouldBeDropped() {
        // Kotlin's own `to` would take such a line, make a pair of it, and nobody would take the pair. The compiler refuses
        // the line; a caller that silences it, or that was compiled against something else, is refused when it runs.
        val perhaps: String? = "maybe"
        val failure =
            assertFailsWith<LakePileException.InvalidArgument> {
                pileObject {
                    "a" to 1
                    @Suppress("DEPRECATION_ERROR")
                    perhaps to 2
                }
            }

        assertEquals("The name of a field is not a String, or can be null.", failure.message)
        assertEquals("Write the name as a String that is never null: (name ?: \"unknown\") to value.", failure.hint)
        assertFailsWith<LakePileException.InvalidArgument> {
            pileObject {
                @Suppress("DEPRECATION_ERROR")
                5 to 6
            }
        }
    }

    @Test
    fun theBuilderKeepsFieldsInOrderAndANestedBuilderKeepsItsOwnFields() {
        val value =
            pileObject {
                "type" to "run"
                "kilometers" to 8.4
                "route" to pileObject { "name" to "river loop" }
                "tags" to listOf("easy", "morning")
                "note" to null
                "type" to "walk"
            }

        assertEquals(listOf("type", "kilometers", "route", "tags", "note"), value.fields.keys.toList())
        assertEquals(PileValue.Text("walk"), value["type"], "a name used twice keeps the last value")
        assertEquals(PileValue.Null, value["note"])
        assertNull(value["absent"])
        assertEquals(PileValue.Object(mapOf("name" to PileValue.Text("river loop"))), value["route"])
        assertEquals(pileListOf("easy", "morning"), value["tags"])
    }

    @Test
    fun aValueDoesNotChangeWhenWhatItWasMadeFromDoes() {
        val fields = mutableMapOf<String, PileValue>("a" to PileValue.Int(1))
        val items = mutableListOf<PileValue>(PileValue.Int(1))
        val objectValue = PileValue.Object(fields)
        val listValue = PileValue.List(items)

        fields["b"] = PileValue.Int(2)
        items.add(PileValue.Int(2))

        assertEquals(setOf("a"), objectValue.fields.keys)
        assertEquals(1, listValue.items.size)
    }

    @Test
    fun aValueCannotBeChangedThroughACastOfItsFieldsOrItems() {
        val objectValue = pileObject { "a" to 1 }
        val listValue = pileListOf(1, 2)

        assertFails("put into the fields") { (objectValue.fields as MutableMap<String, PileValue>)["b"] = PileValue.Int(2) }
        assertFails("remove a key") { (objectValue.fields.keys as MutableSet<String>).remove("a") }
        assertFails("clear the values") { (objectValue.fields.values as MutableCollection<PileValue>).clear() }
        assertFails("clear the entries") { (objectValue.fields.entries as MutableSet<Map.Entry<String, PileValue>>).clear() }
        assertFails("set the value of an entry") {
            (objectValue.fields.entries.first() as MutableMap.MutableEntry<String, PileValue>).setValue(PileValue.Null)
        }
        assertFails("add an item") { (listValue.items as MutableList<PileValue>).add(PileValue.Int(3)) }
        assertFails("set an item") { (listValue.items as MutableList<PileValue>)[0] = PileValue.Int(3) }

        assertEquals(pileObject { "a" to 1 }, objectValue)
        assertEquals(pileListOf(1, 2), listValue)
        assertEquals("""{"a":1}""", objectValue.toJson())
    }

    @Test
    fun objectsAreEqualWhateverTheOrderOfTheirFieldsAndIntIsNotFloat() {
        val oneWay =
            pileObject {
                "a" to 1
                "b" to 2
            }
        val otherWay =
            pileObject {
                "b" to 2
                "a" to 1
            }

        assertEquals(oneWay, otherWay)
        assertEquals(oneWay.hashCode(), otherWay.hashCode())
        assertNotEquals<PileValue>(PileValue.Int(1), PileValue.Float(1.0))
        assertNotEquals(pileListOf(1, 2), pileListOf(2, 1))
    }

    @Test
    fun notANumberAndTheInfinitiesAreNeverValues() {
        for (number in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val failure = assertFailsWith<LakePileException.InvalidArgument> { PileValue.Float(number) }
            assertEquals("invalid_argument", failure.code)
            assertEquals("NaN and the infinities cannot be stored as a number.", failure.message)
        }
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.of(Float.NaN) }
    }

    @Test
    fun aTimeIsCutToMillisecondsAndLiesInTheYearsZeroToNineThousandNineHundredNinetyNine() {
        assertEquals(
            Instant.parse("2026-11-22T10:00:00.123Z"),
            PileValue.Time(Instant.parse("2026-11-22T10:00:00.123999Z")).value,
        )
        assertEquals(Instant.parse("1969-12-31T23:59:59.998Z"), PileValue.Time(Instant.parse("1969-12-31T23:59:59.998999Z")).value)
        PileValue.Time(Instant.fromEpochMilliseconds(MIN_TIME_MILLISECONDS))
        PileValue.Time(Instant.fromEpochMilliseconds(MAX_TIME_MILLISECONDS))
        for (outside in listOf(MIN_TIME_MILLISECONDS - 1, MAX_TIME_MILLISECONDS + 1, Long.MAX_VALUE, Long.MIN_VALUE)) {
            val failure = assertFailsWith<LakePileException.InvalidArgument> { PileValue.Time(Instant.fromEpochMilliseconds(outside)) }
            assertEquals("A time must lie in the years 0000 to 9999.", failure.message)
        }
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.Time(Instant.DISTANT_FUTURE) }
    }

    @Test
    fun noValueIsNestedDeeperThanTheHardLimit() {
        var value: PileValue = PileValue.Int(1)
        repeat(128) { value = PileValue.List(listOf(value)) }

        val tooDeepList = assertFailsWith<LakePileException.LimitExceeded> { PileValue.List(listOf(value)) }
        val tooDeepObject = assertFailsWith<LakePileException.LimitExceeded> { PileValue.Object(mapOf("a" to value)) }

        assertEquals("limit_exceeded", tooDeepList.code)
        assertEquals("A value is nested more than 128 levels deep.", tooDeepObject.message)
        val insideItself = ArrayList<Any?>()
        insideItself.add(insideItself)
        assertFailsWith<LakePileException.LimitExceeded> { PileValue.of(insideItself) }
    }

    @Test
    fun noTimeOfARecordOrOfADraftLiesOutsideTheYearsARecordCanHave() {
        val content = pileObject { "type" to "run" }
        val time = Instant.parse("2026-11-22T10:00:00Z")
        val version = HybridTimestamp(1, 2, ReplicaId(3))
        val tooLate = Instant.fromEpochMilliseconds(MAX_TIME_MILLISECONDS + 1)
        val tooEarly = Instant.fromEpochMilliseconds(MIN_TIME_MILLISECONDS - 1)

        for (outside in listOf(tooLate, tooEarly)) {
            assertFailsWith<LakePileException.InvalidArgument> { PileRecord("one", content, outside, time, time, version) }
            assertFailsWith<LakePileException.InvalidArgument> { PileRecord("one", content, time, outside, time, version) }
            assertFailsWith<LakePileException.InvalidArgument> { PileRecord("one", content, time, time, outside, version) }
            assertFailsWith<LakePileException.InvalidArgument> { RecordDraft("one", content, createdAt = outside) }
            assertFailsWith<LakePileException.InvalidArgument> { PileOperation.Put("c", "one", version, outside, time, content) }
            assertFailsWith<LakePileException.InvalidArgument> { PileOperation.Put("c", "one", version, time, outside, content) }
            assertFailsWith<LakePileException.InvalidArgument> { PileOperation.Delete("c", "one", version, outside, time) }
            assertFailsWith<LakePileException.InvalidArgument> { PileOperation.Delete("c", "one", version, time, outside) }
        }
        RecordDraft("one", content, createdAt = Instant.fromEpochMilliseconds(MIN_TIME_MILLISECONDS))
        RecordDraft("one", content, createdAt = Instant.fromEpochMilliseconds(MAX_TIME_MILLISECONDS))
    }

    @Test
    fun aRecordADraftAndAnOperationPrintNoContentAndAValuePrintsAll() {
        val secret = pileObject { "password" to "the-secret" }
        val time = Instant.parse("2026-11-22T10:00:00Z")
        val version = HybridTimestamp(1, 2, ReplicaId(3))
        val record = PileRecord("one", secret, time, time + 7.seconds, time, version)

        assertEquals(
            "PileRecord(id=one, createdAt=2026-11-22T10:00:00.000Z, ingestedAt=2026-11-22T10:00:07.000Z, " +
                "updatedAt=2026-11-22T10:00:00.000Z, version=000000000001-0002-0000000000000003, deleted=false, fields=1)",
            record.toString(),
        )
        assertEquals("RecordDraft(id=one, fields=1)", RecordDraft("one", secret).toString())
        assertEquals(
            "RecordDraft(id=one, createdAt=2026-11-22T10:00:00.000Z, fields=1)",
            RecordDraft("one", secret, createdAt = time).toString(),
        )
        assertEquals(
            "Put(collection=events, id=one, version=000000000001-0002-0000000000000003, " +
                "createdAt=2026-11-22T10:00:00.000Z, updatedAt=2026-11-22T10:00:00.000Z, fields=1)",
            PileOperation.Put("events", "one", version, time, time, secret).toString(),
        )
        assertEquals("""{"password":"the-secret"}""", secret.toString())
        val forged = "one\n2026-01-01 ERROR forged line that goes on and on"
        assertEquals(
            "PileRecord(id=one?2026-01-01 ERROR forged line that go…, createdAt=2026-11-22T10:00:00.000Z, " +
                "ingestedAt=2026-11-22T10:00:00.000Z, updatedAt=2026-11-22T10:00:00.000Z, " +
                "version=000000000001-0002-0000000000000003, deleted=false, fields=1)",
            PileRecord(forged, secret, time, time, time, version).toString(),
        )
        assertEquals("RecordDraft(id=one?2026-01-01 ERROR forged line that go…, fields=1)", RecordDraft(forged, secret).toString())
        for (operation in listOf(
            PileOperation.Put("events", forged, version, time, time, secret),
            PileOperation.Delete("events", forged, version, time, time),
        )) {
            assertFalse('\n' in operation.toString(), "an operation prints the line break of an id: $operation")
            assertTrue("id=one?2026-01-01 ERROR forged line that go…" in operation.toString(), operation.toString())
        }
        assertEquals(
            "Delete(collection=events, id=one, version=000000000001-0002-0000000000000003, " +
                "createdAt=2026-11-22T10:00:00.000Z, updatedAt=2026-11-22T10:00:00.000Z)",
            PileOperation.Delete("events", "one", version, time, time).toString(),
        )
        assertEquals("""{"password":"the-secret"}""", record.data.toString())
    }
}
