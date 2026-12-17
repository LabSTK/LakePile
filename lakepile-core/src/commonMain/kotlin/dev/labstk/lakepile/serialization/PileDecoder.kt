@file:OptIn(ExperimentalSerializationApi::class)

package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlin.coroutines.cancellation.CancellationException

/** Reads [value] with [deserializer]. [what] begins the message of a failure. */
internal fun <T> decode(
    deserializer: DeserializationStrategy<T>,
    value: PileValue,
    what: () -> String,
): T {
    val reading = Reading(what)
    val root = RootDecoder(reading, value)
    reading.at = root
    return try {
        root.decodeSerializableValue(deserializer)
    } catch (failure: LakePileException) {
        throw failure
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        reading.fail(refusedBy(failure, reading.at.place()), REFUSED_HINT)
    }
}

/** One run of the reader: what its failures begin with, and where it is. */
private class Reading(
    private val what: () -> String,
) {
    lateinit var at: PileDecoder

    fun fail(
        problem: String,
        hint: String? = null,
    ): Nothing = throw LakePileException.InvalidArgument(what() + problem, hint)
}

/**
 * Hands a serializer the values it asks for. There is one for each object, list and map that is being
 * read; a scalar is read by the one it is in. No value is nested more than
 * [PileValue.MAX_NESTING_DEPTH] levels deep, so neither is this.
 */
private abstract class PileDecoder(
    protected val reading: Reading,
) : AbstractDecoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()

    /** Whether the next number is unsigned. It is handed over as the signed number with the same bits. */
    private var unsigned = false

    /** The value that is read next. */
    protected abstract val current: PileValue

    /** Where [current] stands. */
    abstract fun place(): String

    override fun decodeNotNullMark(): Boolean = current != PileValue.Null

    override fun decodeNull(): Nothing? = null

    override fun decodeBoolean(): Boolean = (current as? PileValue.Bool ?: wrongKind("a Boolean")).value

    override fun decodeByte(): Byte = if (takeUnsigned()) whole(0, 0xFF, "a UByte").toByte() else whole(-0x80, 0x7F, "a Byte").toByte()

    override fun decodeShort(): Short =
        if (takeUnsigned()) whole(0, 0xFFFF, "a UShort").toShort() else whole(-0x8000, 0x7FFF, "a Short").toShort()

    override fun decodeInt(): Int =
        if (takeUnsigned()) {
            whole(0, 0xFFFF_FFFF, "a UInt").toInt()
        } else {
            whole(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong(), "an Int").toInt()
        }

    override fun decodeLong(): Long =
        if (takeUnsigned()) whole(0, Long.MAX_VALUE, "a ULong") else whole(Long.MIN_VALUE, Long.MAX_VALUE, "a Long")

    private fun takeUnsigned(): Boolean = unsigned.also { unsigned = false }

    private fun whole(
        least: Long,
        most: Long,
        type: String,
    ): Long {
        val number =
            when (val value = current) {
                is PileValue.Int -> {
                    value.value
                }

                // Not below -2^63 and below 2^63: there every number without a fraction is a Long.
                is PileValue.Float -> {
                    val inRange = value.value >= -TWO_TO_THE_63 && value.value < TWO_TO_THE_63
                    if (!inRange || value.value.toLong().toDouble() != value.value) wrongKind("a whole number")
                    value.value.toLong()
                }

                else -> {
                    wrongKind("a whole number")
                }
            }
        if (number !in least..most) reading.fail("${subject(place())} holds a number that $type cannot hold.", "Use a larger type.")
        return number
    }

    override fun decodeFloat(): Float {
        val nearest = decodeDouble().toFloat()
        if (nearest.isInfinite()) reading.fail("${subject(place())} holds a number that a Float cannot hold.", "Use Double.")
        return nearest
    }

    override fun decodeDouble(): Double =
        when (val value = current) {
            is PileValue.Float -> {
                value.value
            }

            is PileValue.Int -> {
                val number = value.value.toDouble()
                // The largest Long becomes 2^63, which turns back into the largest Long although it is not the same number.
                if (number == TWO_TO_THE_63 || number.toLong() != value.value) {
                    reading.fail("${subject(place())} holds a whole number that a Double cannot hold exactly.", "Use Long.")
                }
                number
            }

            else -> {
                wrongKind("a number")
            }
        }

    override fun decodeChar(): Char = decodeString().singleOrNull() ?: wrong("holds a text that is not one character.")

    override fun decodeString(): String = (current as? PileValue.Text ?: wrongKind("a text")).value

    override fun decodeEnum(enumDescriptor: SerialDescriptor): Int {
        val name = decodeString()
        // Asked by its name, a descriptor of another library may throw what it was asked for.
        val index = (0 until enumDescriptor.elementsCount).firstOrNull { enumDescriptor.getElementName(it) == name }
        return index ?: wrong("holds a text that is none of the names of ${className(enumDescriptor)}.")
    }

    override fun decodeInline(descriptor: SerialDescriptor): Decoder {
        unsigned = descriptor.serialName in UNSIGNED
        return this
    }

    @Suppress("UNCHECKED_CAST") // The serializer with this name is the one of Instant, so T is Instant.
    override fun <T> decodeSerializableValue(deserializer: DeserializationStrategy<T>): T =
        if (deserializer.descriptor.serialName == INSTANT) {
            (current as? PileValue.Time ?: wrongKind("a time")).value as T
        } else {
            super.decodeSerializableValue(deserializer)
        }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder {
        val inner =
            when (descriptor.kind) {
                StructureKind.LIST -> {
                    ListDecoder(reading, this, (current as? PileValue.List ?: wrongKind("a list")).items)
                }

                StructureKind.MAP -> {
                    MapDecoder(reading, this, currentObject())
                }

                PolymorphicKind.SEALED -> {
                    SealedDecoder(reading, this, currentObject()).also { it.check(descriptor) }
                }

                PolymorphicKind.OPEN -> {
                    reading.fail("${subject(place())} is of an open class or interface, ${className(descriptor)}.", OPEN_CLASS_HINT)
                }

                else -> {
                    ObjectDecoder(reading, this, currentObject())
                }
            }
        reading.at = inner
        return inner
    }

    private fun currentObject(): PileValue.Object = current as? PileValue.Object ?: wrongKind("an object")

    private fun wrong(problem: String): Nothing = reading.fail("${subject(place())} $problem")

    private fun wrongKind(wanted: String): Nothing {
        if (current == PileValue.Null && place().isNotEmpty()) {
            reading.fail(
                "${subject(place())} holds null, and the property cannot be null.",
                "Make the type of the property nullable, or give the field a value.",
            )
        }
        reading.fail(
            "${subject(place())} holds ${kindOf(current)}, not $wanted.",
            "Change the type of the property, or change what is stored.",
        )
    }
}

private const val TWO_TO_THE_63 = 9_223_372_036_854_775_808.0

private fun kindOf(value: PileValue): String =
    when (value) {
        PileValue.Null -> "null"
        is PileValue.Bool -> "a Boolean"
        is PileValue.Int -> "a whole number"
        is PileValue.Float -> "a fractional number"
        is PileValue.Text -> "a text"
        is PileValue.Time -> "a time"
        is PileValue.List -> "a list"
        is PileValue.Object -> "an object"
    }

private class RootDecoder(
    reading: Reading,
    override val current: PileValue,
) : PileDecoder(reading) {
    override fun place(): String = ""

    // Never asked: the value itself is no part of anything.
    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = CompositeDecoder.DECODE_DONE
}

/** A value with parts, inside of [outer]. */
private abstract class StructureDecoder(
    reading: Reading,
    protected val outer: PileDecoder,
) : PileDecoder(reading) {
    final override var current: PileValue = PileValue.Null

    override fun endStructure(descriptor: SerialDescriptor) {
        reading.at = outer
    }
}

/** Goes through the properties of the class, not the fields of the object: what the class does not have is never looked at. */
private class ObjectDecoder(
    reading: Reading,
    outer: PileDecoder,
    private val stored: PileValue.Object,
) : StructureDecoder(reading, outer) {
    private var next = 0
    private var name = ""

    override fun place(): String = placeInside(outer.place(), name)

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        while (next < descriptor.elementsCount) {
            val index = next++
            name = descriptor.getElementName(index)
            val value = stored[name]
            when {
                value != null -> {
                    current = value
                    return index
                }

                descriptor.isElementOptional(index) -> {}

                descriptor.getElementDescriptor(index).isNullable -> {
                    current = PileValue.Null
                    return index
                }

                else -> {
                    reading.fail(
                        "${subject(place())} is missing.",
                        "Give the property a default, or make it nullable, when records can be without it.",
                    )
                }
            }
        }
        return CompositeDecoder.DECODE_DONE
    }
}

private class ListDecoder(
    reading: Reading,
    outer: PileDecoder,
    private val items: List<PileValue>,
) : StructureDecoder(reading, outer) {
    private var next = 0

    override fun place(): String = "${outer.place()}[${next - 1}]"

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        if (next == items.size) return CompositeDecoder.DECODE_DONE
        current = items[next]
        return next++
    }
}

/** A serializer reads a map as its keys and values in turns. */
private class MapDecoder(
    reading: Reading,
    outer: PileDecoder,
    stored: PileValue.Object,
) : StructureDecoder(reading, outer) {
    private val entries = stored.fields.entries.iterator()
    private var value: PileValue? = null
    private var next = 0

    // A key is stored data, so no failure shows it.
    override fun place(): String = "${outer.place()}[…]"

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        val ofLastKey = value
        if (ofLastKey != null) {
            current = ofLastKey
            value = null
        } else {
            if (!entries.hasNext()) return CompositeDecoder.DECODE_DONE
            val entry = entries.next()
            current = PileValue.Text(entry.key)
            value = entry.value
        }
        return next++
    }
}

/** A serializer reads a subclass of a sealed class as its name and then its value. Both are in one object. */
private class SealedDecoder(
    reading: Reading,
    outer: PileDecoder,
    private val stored: PileValue.Object,
) : StructureDecoder(reading, outer) {
    private var next = 0

    override fun place(): String = outer.place()

    /** The name is looked up among the subclasses here, because the failure of kotlinx.serialization would repeat it. */
    fun check(descriptor: SerialDescriptor) {
        val field = subject(placeInside(outer.place(), DISCRIMINATOR))
        val name =
            when (val value = stored[DISCRIMINATOR]) {
                null -> {
                    reading.fail("$field is missing.", "It says which subclass of ${className(descriptor)} the object is.")
                }

                is PileValue.Text -> {
                    value.value
                }

                else -> {
                    reading.fail(
                        "$field holds ${kindOf(value)}, not a text.",
                        "It says which subclass of ${className(descriptor)} the object is.",
                    )
                }
            }
        if (subclassesOf(descriptor).elementNames.none { it == name }) {
            reading.fail(
                "$field holds a text that names no subclass of ${className(descriptor)}.",
                "A subclass is known by its @SerialName, or by its full name. Was one renamed, moved or removed?",
            )
        }
    }

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        if (next == 2) return CompositeDecoder.DECODE_DONE
        // Without the name: to a subclass that is a map it would be an entry.
        current = if (next == 0) stored.fields.getValue(DISCRIMINATOR) else PileValue.Object(stored.fields - DISCRIMINATOR)
        return next++
    }
}

/** The descriptor of a sealed class has two parts, the name and the value, and that of the value has one for each subclass. */
internal fun subclassesOf(sealed: SerialDescriptor): SerialDescriptor = sealed.getElementDescriptor(1)
