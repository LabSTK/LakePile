package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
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
        assertEquals(PileValue.Object(mapOf("a" to PileValue.Int(1))), PileValue.of(mapOf("a" to 1)))
        assertEquals(PileValue.Text("kept"), PileValue.of(PileValue.Text("kept")))
    }

    @Test
    fun aKotlinValueOfAnotherTypeIsRefusedAndTheFailureSaysWhatIsAccepted() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { pileObject { "pair" to Pair(1, 2) } }

        assertEquals("A value of type Pair cannot be stored.", failure.message)
        assertEquals(
            "A value is null, a Boolean, a whole or fractional number, a String, an Instant, a list of values, " +
                "or a Map with String keys. Convert anything else to one of these.",
            failure.hint,
        )
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.of(mapOf(1 to "a")) }
        assertFailsWith<LakePileException.InvalidArgument> { PileValue.of(7UL) }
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
    fun aRecordADraftAndAnOperationPrintNoContentAndAValuePrintsAll() {
        val secret = pileObject { "password" to "the-secret" }
        val time = Instant.parse("2026-11-22T10:00:00Z")
        val version = HybridTimestamp(1, 2, ReplicaId(3))
        val record = PileRecord("one", secret, time, time, version)

        assertEquals(
            "PileRecord(id=one, createdAt=2026-11-22T10:00:00.000Z, updatedAt=2026-11-22T10:00:00.000Z, " +
                "version=000000000001-0002-0000000000000003, deleted=false, fields=1)",
            record.toString(),
        )
        assertEquals("RecordDraft(id=one, fields=1)", RecordDraft("one", secret).toString())
        assertEquals(
            "Put(collection=events, id=one, version=000000000001-0002-0000000000000003, " +
                "createdAt=2026-11-22T10:00:00.000Z, updatedAt=2026-11-22T10:00:00.000Z, fields=1)",
            PileOperation.Put("events", "one", version, time, time, secret).toString(),
        )
        assertEquals("""{"password":"the-secret"}""", secret.toString())
        assertEquals("""{"password":"the-secret"}""", record.data.toString())
    }
}
