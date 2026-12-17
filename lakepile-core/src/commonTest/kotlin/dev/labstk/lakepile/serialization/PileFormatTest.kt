package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.pileListOf
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.testkit.checkProperty
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Contextual
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.jvm.JvmInline
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val SECRET = "what-was-stored"

@Serializable
private enum class Mood {
    @SerialName("good")
    Good,
    Bad,
}

@Serializable
@JvmInline
private value class Vehicle(
    val name: String,
)

@Serializable
private data class Leg(
    val kilometers: Int,
)

@Serializable
private data class Everything(
    val flag: Boolean,
    val byte: Byte,
    val short: Short,
    val int: Int,
    val long: Long,
    val unsignedByte: UByte,
    val unsignedShort: UShort,
    val unsignedInt: UInt,
    val unsignedLong: ULong,
    val float: Float,
    val double: Double,
    val character: Char,
    val text: String,
    val at: Instant,
    val maybeAt: Instant?,
    val times: List<Instant?>,
    val mood: Mood,
    val vehicle: Vehicle,
    val maybe: Int?,
    val legs: List<Leg>,
    val marks: Set<String>,
    val byName: Map<String, Leg>,
    val byVehicle: Map<Vehicle, Double>,
    val byMood: Map<Mood, List<Int>>,
    val pair: Pair<Int, String>,
    val length: Duration,
)

@Serializable
private data class Defaults(
    val activity: String,
    val done: Boolean = false,
    val note: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class Lean(
    val a: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val note: String? = null,
)

@Serializable
private data class Optional(
    val maybe: Int?,
    val needed: Int,
)

@Serializable
private data class Number<T>(
    val value: T,
)

@Serializable
private data class Route(
    val name: String,
    val legs: List<Leg>,
    val byName: Map<String, Leg> = emptyMap(),
)

@Serializable
private sealed interface Event {
    @Serializable
    @SerialName("fuel")
    data class Fuel(
        val litres: Double,
    ) : Event

    @Serializable
    @SerialName("rest")
    data object Rest : Event

    @Serializable
    @SerialName("stops")
    data class Stops(
        val events: List<Event>,
    ) : Event
}

@Serializable
private sealed interface ByName {
    @Serializable
    @SerialName("texts")
    @JvmInline
    value class Texts(
        val byName: Map<String, String>,
    ) : ByName

    @Serializable
    @SerialName("numbers")
    @JvmInline
    value class Numbers(
        val byName: Map<String, Int>,
    ) : ByName
}

@Serializable
private sealed interface Wrapped {
    @Serializable
    @SerialName("number")
    @JvmInline
    value class Number(
        val number: Int,
    ) : Wrapped
}

@Serializable
private sealed class Clash {
    @Serializable
    @SerialName("clash")
    data class One(
        val type: String,
    ) : Clash()
}

@Serializable
private abstract class Open

@Serializable
private data class HoldsOpen(
    val open: Open,
)

@Serializable
private class Node(
    var left: Node? = null,
    var right: Node? = null,
)

@Serializable
private data class Strict(
    val name: String,
) {
    init {
        require(name.length < 5) { "the name was $name" }
    }
}

@Serializable
private data class HoldsStrict(
    val inner: List<Strict>,
)

@Serializable
private data class WithContextual(
    @Contextual val at: Instant,
)

private class Unserializable

private sealed interface Unmarked {
    @Serializable
    data class One(
        val number: Int,
    ) : Unmarked
}

@Serializable
private data class HoldsUnmarked(
    val all: List<Unmarked?>,
)

private object PickySerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("picky", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: String,
    ) = throw IllegalStateException("cannot write $value")

    override fun deserialize(decoder: Decoder): String = throw IllegalStateException("cannot read ${decoder.decodeString()}")
}

private object LowercaseSerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("lowercase", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: String,
    ) = encoder.encodeString(value.lowercase())

    override fun deserialize(decoder: Decoder): String = decoder.decodeString()
}

@Serializable
private data class HoldsPicky(
    @Serializable(with = PickySerializer::class) val picky: String,
)

/** Protects `docs/spec/typed-records.md` §2 to §5: how a class becomes a value and a value a class. */
class PileFormatTest {
    private inline fun <reified T : Any> refusal(value: PileValue): LakePileException =
        assertFailsWith<LakePileException.InvalidArgument> { PileFormat.decodeFromPileValue<T>(value) }.also { assertSaysNoSecret(it) }

    private fun assertSaysNoSecret(failure: LakePileException) {
        assertFalse(SECRET in failure.toString(), "a failure repeats what was stored: $failure")
        assertNull(failure.cause, "the cause can repeat what was stored")
    }

    private val everything =
        Everything(
            flag = true,
            byte = -1,
            short = -2,
            int = -3,
            long = Long.MIN_VALUE,
            unsignedByte = 200u,
            unsignedShort = 60_000u,
            unsignedInt = 4_000_000_000u,
            unsignedLong = Long.MAX_VALUE.toULong(),
            float = 0.1f,
            double = 5.0,
            character = 'c',
            text = "text",
            at = Instant.parse("2026-11-22T07:15:00.123Z"),
            maybeAt = null,
            times = listOf(Instant.parse("2026-11-22T07:15:00Z"), null),
            mood = Mood.Good,
            vehicle = Vehicle("car"),
            maybe = null,
            legs = listOf(Leg(1), Leg(2)),
            marks = setOf("a", "b"),
            byName = mapOf("home" to Leg(3)),
            byVehicle = mapOf(Vehicle("bike") to 1.5),
            byMood = mapOf(Mood.Good to listOf(1, 2)),
            pair = 1 to "one",
            length = 90.minutes,
        )

    @Test
    fun everyKindOfPropertyIsStoredAsTheSpecificationSays() {
        val expected =
            pileObject {
                "flag" to true
                "byte" to -1
                "short" to -2
                "int" to -3
                "long" to Long.MIN_VALUE
                "unsignedByte" to 200
                "unsignedShort" to 60_000
                "unsignedInt" to 4_000_000_000L
                "unsignedLong" to Long.MAX_VALUE
                "float" to 0.1f.toDouble()
                "double" to 5.0
                "character" to "c"
                "text" to "text"
                "at" to Instant.parse("2026-11-22T07:15:00.123Z")
                "maybeAt" to null
                "times" to listOf(Instant.parse("2026-11-22T07:15:00Z"), null)
                "mood" to "good"
                "vehicle" to "car"
                "maybe" to null
                "legs" to listOf(pileObject { "kilometers" to 1 }, pileObject { "kilometers" to 2 })
                "marks" to listOf("a", "b")
                "byName" to pileObject { "home" to pileObject { "kilometers" to 3 } }
                "byVehicle" to pileObject { "bike" to 1.5 }
                "byMood" to pileObject { "good" to listOf(1, 2) }
                "pair" to
                    pileObject {
                        "first" to 1
                        "second" to "one"
                    }
                "length" to "PT1H30M"
            }

        val stored = PileFormat.encodeToPileValue(everything)

        assertEquals<PileValue>(expected, stored)
        assertEquals(everything, PileFormat.decodeFromPileValue<Everything>(stored))
    }

    @Test
    fun whatIsStoredComesBackForAnyValues() =
        runTest {
            checkProperty(seed = 20261217, generator = ::randomEverything) { value ->
                assertEquals(value, PileFormat.decodeFromPileValue<Everything>(PileFormat.encodeToPileValue(value)))
            }
        }

    private fun randomEverything(random: Random): Everything {
        fun text() = List(random.nextInt(6)) { "a\"\\\u0000@é😀"[random.nextInt(6)] }.joinToString("")

        fun time() = Instant.fromEpochMilliseconds(random.nextLong(-62_167_219_200_000L, 253_402_300_800_000L))
        return Everything(
            flag = random.nextBoolean(),
            byte = random.nextInt().toByte(),
            short = random.nextInt().toShort(),
            int = random.nextInt(),
            long = random.nextLong(),
            unsignedByte = random.nextInt().toUByte(),
            unsignedShort = random.nextInt().toUShort(),
            unsignedInt = random.nextInt().toUInt(),
            unsignedLong = random.nextLong(Long.MAX_VALUE).toULong(),
            float = random.nextFloat() * 1e10f,
            double = random.nextDouble(-1e300, 1e300),
            character = 'a' + random.nextInt(26),
            text = text(),
            at = time(),
            maybeAt = if (random.nextBoolean()) time() else null,
            times = List(random.nextInt(4)) { if (random.nextBoolean()) time() else null },
            mood = Mood.entries.random(random),
            vehicle = Vehicle(text()),
            maybe = if (random.nextBoolean()) random.nextInt() else null,
            legs = List(random.nextInt(4)) { Leg(random.nextInt()) },
            marks = List(random.nextInt(4)) { text() }.toSet(),
            byName = List(random.nextInt(4)) { text() to Leg(random.nextInt()) }.toMap(),
            byVehicle = List(random.nextInt(4)) { Vehicle(text()) to random.nextDouble() }.toMap(),
            byMood = Mood.entries.filter { random.nextBoolean() }.associateWith { List(random.nextInt(3)) { random.nextInt() } },
            pair = random.nextInt() to text(),
            length = random.nextInt(100_000).minutes,
        )
    }

    @Test
    fun aPropertyThatHoldsItsDefaultOrNullIsStored() {
        assertEquals<PileValue>(
            pileObject {
                "activity" to "run"
                "done" to false
                "note" to null
            },
            PileFormat.encodeToPileValue(Defaults("run")),
        )
        // The one way out is that of kotlinx.serialization, on the property.
        assertEquals<PileValue>(pileObject { "a" to 1 }, PileFormat.encodeToPileValue(Lean(1)))
    }

    @Test
    fun aTimeIsCutToMilliseconds() {
        val stored = PileFormat.encodeToPileValue(Number(Instant.parse("2026-11-22T07:15:00.123999Z")))

        assertEquals(Instant.parse("2026-11-22T07:15:00.123Z"), PileFormat.decodeFromPileValue<Number<Instant>>(stored).value)
        // A class from a project that still marks its times @Contextual means the same time.
        assertEquals<PileValue>(
            pileObject { "at" to Instant.parse("2026-11-22T07:15:00Z") },
            PileFormat.encodeToPileValue(WithContextual(Instant.parse("2026-11-22T07:15:00Z"))),
        )
    }

    @Test
    fun aRecordWithMoreFieldsAndOneWithFewerAreRead() {
        val more =
            pileObject {
                "activity" to "run"
                "mood" to "good"
            }

        assertEquals(Defaults("run", done = false, note = null), PileFormat.decodeFromPileValue<Defaults>(more))
        assertEquals(Optional(null, 1), PileFormat.decodeFromPileValue<Optional>(pileObject { "needed" to 1 }))
    }

    @Test
    fun aNumberIsReadWhenNothingOfItIsLost() {
        fun stored(value: Any?) = pileObject { "value" to value }

        assertEquals(5.0, PileFormat.decodeFromPileValue<Number<Double>>(stored(5)).value)
        assertEquals(5, PileFormat.decodeFromPileValue<Number<Int>>(stored(5.0)).value)
        assertEquals(1L shl 62, PileFormat.decodeFromPileValue<Number<Long>>(stored((1L shl 62).toDouble())).value)
        assertEquals(0.1f, PileFormat.decodeFromPileValue<Number<Float>>(stored(0.1)).value)
        assertEquals(Long.MIN_VALUE.toDouble(), PileFormat.decodeFromPileValue<Number<Double>>(stored(Long.MIN_VALUE)).value)

        refusal<Number<Int>>(stored(1.5))
        refusal<Number<Int>>(stored(Int.MAX_VALUE + 1L))
        refusal<Number<Byte>>(stored(128))
        refusal<Number<UByte>>(stored(-1))
        refusal<Number<UInt>>(stored(1L shl 32))
        refusal<Number<ULong>>(stored(-1))
        refusal<Number<Long>>(stored(9223372036854775808.0))
        refusal<Number<Double>>(stored((1L shl 53) + 1))
        refusal<Number<Double>>(stored(Long.MAX_VALUE))
        refusal<Number<Float>>(stored(1e300))
        refusal<Number<Int>>(stored("5"))
        refusal<Number<Boolean>>(stored(1))
        refusal<Number<String>>(stored(1))
        refusal<Number<Char>>(stored("ab"))
        refusal<Number<Instant>>(stored("2026-11-22T07:15:00Z"))
    }

    @Test
    fun aNumberThatCannotBeStoredIsRefusedWithItsPlace() {
        val unsigned = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue(Number(ULong.MAX_VALUE)) }
        val notANumber = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue(Number(Double.NaN)) }

        assertEquals("A Number cannot be stored: the field 'value' holds a ULong that is larger than the largest Long.", unsigned.message)
        assertEquals(
            "A Number cannot be stored: the field 'value': NaN and the infinities cannot be stored as a number.",
            notANumber.message,
        )
        assertNotNull(notANumber.hint)
    }

    @Test
    fun aFailureNamesThePlaceAndWhatIsWrongAndNeverTheValue() {
        fun route(leg: Any?) =
            pileObject {
                "name" to "n"
                "legs" to listOf(pileObject { "kilometers" to 1 }, leg)
            }

        assertEquals(
            "The value cannot be read as Route: the field 'legs[1].kilometers' holds a text, not a whole number.",
            refusal<Route>(route(pileObject { "kilometers" to SECRET })).message,
        )
        assertEquals(
            "The value cannot be read as Route: the field 'legs[1].kilometers' is missing.",
            refusal<Route>(route(pileObject { SECRET to 1 })).message,
        )
        assertEquals(
            "The value cannot be read as Route: the field 'legs[1]' holds a text, not an object.",
            refusal<Route>(route(SECRET)).message,
        )
        assertEquals(
            "The value cannot be read as Defaults: the field 'done' holds null, and the property cannot be null.",
            refusal<Defaults>(
                pileObject {
                    "activity" to SECRET
                    "done" to null
                },
            ).message,
        )
        assertEquals(
            "The value cannot be read as Route: the field 'byName[…].kilometers' holds a time, not a whole number.",
            refusal<Route>(
                pileObject {
                    "name" to "n"
                    "legs" to listOf<Any>()
                    "byName" to pileObject { SECRET to pileObject { "kilometers" to Instant.fromEpochMilliseconds(0) } }
                },
            ).message,
        )
        assertEquals(
            "The value cannot be read as Number: the field 'value' holds a text that is none of the names of Mood.",
            refusal<Number<Mood>>(pileObject { "value" to SECRET }).message,
        )
        assertEquals("The value cannot be read as Leg: it holds a text, not an object.", refusal<Leg>(PileValue.Text(SECRET)).message)
        assertNotNull(refusal<Leg>(pileObject { }).hint)
    }

    @Test
    fun whatAClassOrASerializerThrowsIsNotRepeated() {
        assertEquals(
            "The value cannot be read as HoldsStrict: what the field 'inner[1]' holds was refused with IllegalArgumentException.",
            refusal<HoldsStrict>(pileObject { "inner" to listOf(pileObject { "name" to "ok" }, pileObject { "name" to SECRET }) }).message,
        )
        assertEquals(
            "The value cannot be read as HoldsPicky: what the field 'picky' holds was refused with IllegalStateException.",
            refusal<HoldsPicky>(pileObject { "picky" to SECRET }).message,
        )
        val writing = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue(HoldsPicky(SECRET)) }
        assertSaysNoSecret(writing)
        assertEquals("A HoldsPicky cannot be stored: what the field 'picky' holds was refused with IllegalStateException.", writing.message)
        // kotlin.time.Duration reads its own text, and its failure repeats it.
        refusal<Number<Duration>>(pileObject { "value" to SECRET })
    }

    @Test
    fun aSealedHierarchyIsStoredWithTheNameOfTheSubclassFirst() {
        val events = Event.Stops(listOf(Event.Fuel(1.0), Event.Rest))

        val stored = PileFormat.encodeToPileValue<Event>(events)

        assertEquals(
            """{"type":"stops","events":[{"type":"fuel","litres":1.0},{"type":"rest"}]}""",
            stored.toString(),
        )
        assertEquals(events, PileFormat.decodeFromPileValue<Event>(stored))
        assertEquals<PileValue>(pileObject { "litres" to 1.0 }, PileFormat.encodeToPileValue(Event.Fuel(1.0)))
    }

    @Test
    fun theNameOfASubclassThatIsAMapIsNoEntryOfTheMap() {
        for (value in listOf(ByName.Texts(mapOf("a" to "b")), ByName.Numbers(mapOf("a" to 1)))) {
            val stored = PileFormat.encodeToPileValue<ByName>(value)

            assertEquals(setOf("type", "a"), (stored as PileValue.Object).fields.keys)
            assertEquals(value, PileFormat.decodeFromPileValue<ByName>(stored))
        }
        // Stored under the name, an entry would take its place.
        assertFailsWith<LakePileException.InvalidArgument> {
            PileFormat.encodeToPileValue<ByName>(ByName.Texts(mapOf("type" to "b")))
        }
    }

    @Test
    fun storedDataChoosesOnlyAmongTheSubclassesThatAreKnown() {
        assertEquals(
            "The value cannot be read as Event: the field 'type' holds a text that names no subclass of Event.",
            refusal<Event>(pileObject { "type" to SECRET }).message,
        )
        assertEquals(
            "The value cannot be read as Event: the field 'type' is missing.",
            refusal<Event>(pileObject { "litres" to 1.0 }).message,
        )
        assertEquals(
            "The value cannot be read as Event: the field 'type' holds a whole number, not a text.",
            refusal<Event>(
                pileObject {
                    "type" to
                        1
                },
            ).message,
        )
        val open =
            assertFailsWith<LakePileException.InvalidArgument> {
                PileFormat.decodeFromPileValue<HoldsOpen>(
                    pileObject {
                        "open" to
                            pileObject { }
                    },
                )
            }
        assertTrue("sealed" in assertNotNull(open.hint), "the hint says what to do: ${open.hint}")
    }

    @Test
    fun aPropertyInThePlaceOfTheNameOfTheSubclassIsRefused() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue<Clash>(Clash.One("x")) }

        assertEquals(
            "A Clash cannot be stored: its subclass 'clash' has a property that is stored as 'type', where LakePile stores the name of the subclass.",
            failure.message,
        )
        assertEquals("Give the property another name in the lake: @SerialName(\"kind\").", failure.hint)
    }

    @Test
    fun aSubclassThatIsNoObjectIsRefusedBecauseThereIsNoPlaceForItsName() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue<Wrapped>(Wrapped.Number(1)) }

        assertEquals(
            "A Wrapped cannot be stored: its subclass 'number' is not stored as an object, so there is no place for its name.",
            failure.message,
        )
    }

    @Test
    fun aValueWithMoreTextThanAnyRecordCanHoldIsRefused() {
        val part = "a".repeat(1 shl 20)

        val failure = assertFailsWith<LakePileException.LimitExceeded> { PileFormat.encodeToPileValue(Number(List(17) { part })) }

        assertEquals("A Number cannot be stored: it is more than 16777216 bytes as JSON, and no record can be larger.", failure.message)
    }

    @Test
    fun anObjectThatHoldsItselfOrOnePartManyTimesIsRefused() {
        val circle = Node().apply { left = this }
        val endless = assertFailsWith<LakePileException.LimitExceeded> { PileFormat.encodeToPileValue(circle) }
        assertEquals("A Node cannot be stored: it is nested more than 128 levels deep.", endless.message)
        assertEquals("Look for an object that holds itself. Otherwise flatten the structure: no value can be nested deeper.", endless.hint)

        var doubled = Node()
        repeat(60) { doubled = Node(doubled, doubled) }
        assertFailsWith<LakePileException.LimitExceeded> { PileFormat.encodeToPileValue(doubled) }
    }

    @Test
    fun aKeyThatIsNoTextIsRefused() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue(Number(mapOf(1 to "one"))) }

        assertEquals("A Number cannot be stored: the field 'value' is a map with a key that is not stored as a text.", failure.message)
    }

    @Test
    fun twoKeysThatAreStoredAsTheSameTextAreRefused() {
        val keys = MapSerializer(LowercaseSerializer, Int.serializer())

        assertEquals<PileValue>(pileObject { "a" to 1 }, PileFormat.encodeToPileValue(keys, mapOf("A" to 1)))
        val failure =
            assertFailsWith<LakePileException.InvalidArgument> {
                PileFormat.encodeToPileValue(
                    keys,
                    mapOf(
                        SECRET to 1,
                        SECRET.uppercase() to 2,
                    ),
                )
            }
        assertSaysNoSecret(failure)
    }

    @Test
    fun aClassWithoutASerializerIsRefused() {
        val failure = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue(Unserializable()) }

        assertEquals("The class Unserializable has no serializer.", failure.message)
        assertTrue("@Serializable" in assertNotNull(failure.hint))

        // What is missing is the serializer of a class inside, so the whole type is named.
        val inside =
            assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue(mapOf("a" to listOf(Unserializable()))) }
        assertEquals("The class Map<String, List<Unserializable>> has no serializer.", inside.message)
    }

    @Test
    fun anInterfaceThatIsNotMarkedIsNamedAndTheHintSaysToMarkIt() {
        // For the interface itself kotlinx.serialization has the serializer of an open class on the JVM, and none on iOS.
        val alone = assertFailsWith<LakePileException.InvalidArgument> { PileFormat.encodeToPileValue<Unmarked>(Unmarked.One(1)) }
        assertTrue("Unmarked" in alone.message, alone.message)
        assertTrue("with @Serializable" in assertNotNull(alone.hint), alone.hint)
        assertEquals(
            "The value cannot be read as Open: it is an open class or interface, or is not marked @Serializable.",
            refusal<Open>(pileObject { "type" to SECRET }).message,
        )

        val written =
            assertFailsWith<LakePileException.InvalidArgument> {
                PileFormat.encodeToPileValue(
                    HoldsUnmarked(listOf(null, Unmarked.One(1))),
                )
            }
        assertEquals(
            "A HoldsUnmarked cannot be stored: the field 'all[1]' has the type Unmarked, which is an open class or interface, " +
                "or is not marked @Serializable.",
            written.message,
        )
        val read = refusal<HoldsUnmarked>(pileObject { "all" to listOf(pileObject { "type" to SECRET }) })
        assertEquals(
            "The value cannot be read as HoldsUnmarked: the field 'all[0]' has the type Unmarked, which is an open class or interface, " +
                "or is not marked @Serializable.",
            read.message,
        )
        for (failure in listOf(written, read)) assertTrue("Mark the class or interface itself" in assertNotNull(failure.hint))
    }

    @Test
    fun aMapIsCalledAMapWhateverClassMakesIt() {
        assertEquals(
            "The value cannot be read as Map: the field '[…]' holds a text, not a whole number.",
            refusal<Map<String, Int>>(pileObject { "a" to SECRET }).message,
        )
        assertEquals("The value cannot be read as Set: it holds an object, not a list.", refusal<Set<Int>>(pileObject { }).message)
    }

    @Test
    fun aListIsAValueOnItsOwn() {
        assertEquals<PileValue>(pileListOf(1, 2), PileFormat.encodeToPileValue(listOf(1, 2)))
        assertEquals(listOf(1, 2), PileFormat.decodeFromPileValue<List<Int>>(pileListOf(1, 2)))
    }
}
