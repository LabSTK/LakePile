@file:OptIn(ExperimentalSerializationApi::class)

package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileLimits
import dev.labstk.lakepile.PileValue
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

/** Writes [value] as a [PileValue]. [what] begins the message of a failure. */
internal fun <T> encode(
    serializer: SerializationStrategy<T>,
    value: T,
    what: () -> String,
): PileValue {
    val writing = Writing(what)
    val root = RootEncoder(writing)
    writing.at = root
    try {
        root.encodeSerializableValue(serializer, value)
    } catch (failure: LakePileException) {
        throw failure
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        writing.fail(refusedBy(failure, writing.at.place()), REFUSED_HINT)
    }
    return root.result ?: writing.fail("its serializer wrote nothing.")
}

/** One run of the writer: what its failures begin with, where it is, and how much it has written. */
private class Writing(
    val what: () -> String,
) {
    lateinit var at: PileEncoder

    /** No more than the bytes that what was written takes as JSON: an object can hold one part many times, and grow without end. */
    private var bytes = 0L

    fun count(value: PileValue) {
        bytes +=
            when (value) {
                is PileValue.Text -> value.value.length + 2L
                PileValue.Null -> 4L
                is PileValue.List, is PileValue.Object -> 2L
                else -> 1L
            }
        if (bytes > PileLimits.MAX_RECORD_BYTES) {
            throw LakePileException.LimitExceeded(
                what() + "it is more than ${PileLimits.MAX_RECORD_BYTES} bytes as JSON, and no record can be larger.",
                "Look for an object that holds the same part many times, or keep large content somewhere else.",
            )
        }
    }

    fun countName(name: String) {
        bytes += name.length + 3L
    }

    fun failAsTooDeep(): Nothing =
        throw LakePileException.LimitExceeded(
            what() + "it is nested more than ${PileValue.MAX_NESTING_DEPTH} levels deep.",
            "Look for an object that holds itself. Otherwise flatten the structure: no value can be nested deeper.",
        )

    fun fail(
        problem: String,
        hint: String? = null,
    ): Nothing = throw LakePileException.InvalidArgument(what() + problem, hint)
}

/**
 * Takes what a serializer writes and makes values of it. There is one for each object, list and map
 * that is being written; a scalar goes to the one it is in.
 */
private abstract class PileEncoder(
    protected val writing: Writing,
    private val depth: Int,
) : AbstractEncoder() {
    override val serializersModule: SerializersModule = EmptySerializersModule()

    /** Whether the next number is unsigned. It arrives as the signed number with the same bits. */
    private var unsigned = false

    /** Where the value that is being written stands. */
    abstract fun place(): String

    /** Takes one finished value. */
    protected abstract fun take(value: PileValue)

    fun put(value: PileValue) {
        writing.count(value)
        take(value)
    }

    // The default of a property is stored like any other value, so that a query sees what the class shows.
    override fun shouldEncodeElementDefault(
        descriptor: SerialDescriptor,
        index: Int,
    ): Boolean = true

    override fun encodeNull(): Unit = put(PileValue.Null)

    override fun encodeBoolean(value: Boolean): Unit = put(PileValue.Bool(value))

    override fun encodeByte(value: Byte): Unit = putWhole(value.toLong(), 0xFF)

    override fun encodeShort(value: Short): Unit = putWhole(value.toLong(), 0xFFFF)

    override fun encodeInt(value: Int): Unit = putWhole(value.toLong(), 0xFFFF_FFFF)

    override fun encodeLong(value: Long) {
        if (unsigned && value < 0) {
            writing.fail("${subject(place())} holds a ULong that is larger than the largest Long.", "Store it as a text.")
        }
        putWhole(value, -1)
    }

    private fun putWhole(
        value: Long,
        bits: Long,
    ) {
        put(PileValue.Int(if (unsigned) value and bits else value))
        unsigned = false
    }

    override fun encodeFloat(value: Float): Unit = encodeDouble(value.toDouble())

    override fun encodeDouble(value: Double): Unit = put(checked { PileValue.Float(value) })

    override fun encodeChar(value: Char): Unit = put(PileValue.Text(value.toString()))

    override fun encodeString(value: String): Unit = put(PileValue.Text(value))

    override fun encodeEnum(
        enumDescriptor: SerialDescriptor,
        index: Int,
    ): Unit = put(PileValue.Text(enumDescriptor.getElementName(index)))

    override fun encodeInline(descriptor: SerialDescriptor): Encoder {
        unsigned = descriptor.serialName in UNSIGNED
        return this
    }

    override fun <T> encodeSerializableValue(
        serializer: SerializationStrategy<T>,
        value: T,
    ) {
        // Here and not where the object begins: the serializer of an open class looks for the subclass first, and fails.
        // One that can be null comes here again with the value itself, when there is one.
        val descriptor = serializer.descriptor
        if (descriptor.kind == PolymorphicKind.OPEN && !descriptor.isNullable) writing.fail(openClass(place(), descriptor), OPEN_CLASS_HINT)
        if (value is Instant && descriptor.serialName == INSTANT) {
            put(checked { PileValue.Time(value) })
        } else {
            super.encodeSerializableValue(serializer, value)
        }
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder {
        // An object that holds itself comes here without end.
        if (depth >= PileValue.MAX_NESTING_DEPTH) writing.failAsTooDeep()
        val inner =
            when (descriptor.kind) {
                StructureKind.LIST -> {
                    ListEncoder(writing, this, depth + 1)
                }

                StructureKind.MAP -> {
                    MapEncoder(writing, this, depth + 1)
                }

                PolymorphicKind.SEALED -> {
                    SealedEncoder(writing, this, depth)
                }

                else -> {
                    ObjectEncoder(writing, this, depth + 1)
                }
            }
        writing.at = inner
        return inner
    }

    private inline fun checked(make: () -> PileValue): PileValue =
        try {
            make()
        } catch (failure: LakePileException.InvalidArgument) {
            writing.fail("${subject(place())}: ${failure.message}", failure.hint)
        }
}

internal val UNSIGNED: Set<String> = setOf("kotlin.UByte", "kotlin.UShort", "kotlin.UInt", "kotlin.ULong")

private class RootEncoder(
    writing: Writing,
) : PileEncoder(writing, 0) {
    var result: PileValue? = null

    override fun place(): String = ""

    override fun take(value: PileValue) {
        result = value
    }
}

/** A value with parts, inside of [outer], which gets it when it is finished. */
private abstract class StructureEncoder(
    writing: Writing,
    protected val outer: PileEncoder,
    depth: Int,
) : PileEncoder(writing, depth) {
    protected abstract fun finished(): PileValue

    override fun endStructure(descriptor: SerialDescriptor) {
        writing.at = outer
        outer.put(finished())
    }
}

private class ObjectEncoder(
    writing: Writing,
    outer: PileEncoder,
    depth: Int,
) : StructureEncoder(writing, outer, depth) {
    private val fields = LinkedHashMap<String, PileValue>()
    private var name = ""

    override fun encodeElement(
        descriptor: SerialDescriptor,
        index: Int,
    ): Boolean {
        name = descriptor.getElementName(index)
        writing.countName(name)
        return true
    }

    override fun place(): String = placeInside(outer.place(), name)

    override fun take(value: PileValue) {
        fields[name] = value
    }

    override fun finished(): PileValue = PileValue.Object(fields)
}

private class ListEncoder(
    writing: Writing,
    outer: PileEncoder,
    depth: Int,
) : StructureEncoder(writing, outer, depth) {
    private val items = ArrayList<PileValue>()

    override fun place(): String = "${outer.place()}[${items.size}]"

    override fun take(value: PileValue) {
        items.add(value)
    }

    override fun finished(): PileValue = PileValue.List(items)
}

/** A serializer writes a map as its keys and values in turns. */
private class MapEncoder(
    writing: Writing,
    outer: PileEncoder,
    depth: Int,
) : StructureEncoder(writing, outer, depth) {
    private val fields = LinkedHashMap<String, PileValue>()
    private var key: String? = null

    // A key is data of the application, so no failure shows it.
    override fun place(): String = "${outer.place()}[…]"

    override fun take(value: PileValue) {
        val forKey = key
        if (forKey != null) {
            fields[forKey] = value
            key = null
            return
        }
        val name =
            (value as? PileValue.Text)?.value ?: writing.fail(
                "${subject(outer.place())} is a map with a key that is not stored as a text.",
                "The fields of a record have names. Use String for the keys, or an enum.",
            )
        if (name in fields) {
            writing.fail(
                "${subject(outer.place())} is a map with two keys that are stored as the same text.",
                "Give each key a text of its own.",
            )
        }
        writing.countName("")
        key = name
    }

    override fun finished(): PileValue = PileValue.Object(fields)
}

/** A serializer writes a subclass of a sealed class as its name and then its value. Both go into one object. */
private class SealedEncoder(
    writing: Writing,
    outer: PileEncoder,
    depth: Int,
) : StructureEncoder(writing, outer, depth) {
    private var name: PileValue.Text? = null
    private var subclass: PileValue? = null

    override fun place(): String = outer.place()

    override fun take(value: PileValue) {
        val known = name
        when {
            known == null -> {
                name = value as PileValue.Text
            }

            value !is PileValue.Object -> {
                writing.fail("its subclass '${known.value}' is not stored as an object, so there is no place for its name.")
            }

            DISCRIMINATOR in value.fields -> {
                throw discriminatorTaken(writing.what(), known.value)
            }

            else -> {
                writing.countName(DISCRIMINATOR)
                subclass = PileValue.Object(mapOf<String, PileValue>(DISCRIMINATOR to known) + value.fields)
            }
        }
    }

    override fun finished(): PileValue = subclass ?: writing.fail("its serializer wrote no subclass.")
}

internal fun discriminatorTaken(
    what: String,
    subclass: String,
): LakePileException =
    LakePileException.InvalidArgument(
        "${what}its subclass '$subclass' has a property that is stored as '$DISCRIMINATOR', " +
            "where LakePile stores the name of the subclass.",
        "Give the property another name in the lake: @SerialName(\"kind\").",
    )
