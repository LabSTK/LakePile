package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.serializer

/**
 * Turns a value of a class that is marked `@Serializable` into a [PileValue], and back.
 *
 * A collection of a class (`lake.collection<Workout>("workouts")`) does this by itself. Use it for
 * what has no collection of its own: the rows of a query
 * (`result.rows.map { PileFormat.decodeFromPileValue<Total>(it) }`), and a write inside a batch.
 *
 * Every property is stored, also one that holds its default or null. A `kotlin.time.Instant` becomes
 * a time, and a subclass of a sealed class an object whose field `type` has its name.
 */
public object PileFormat {
    /**
     * The value that [value] is stored as. Fails with `invalid_argument` when something in it cannot
     * be stored, such as NaN, and with `limit_exceeded` when it is nested too deep or is larger than
     * any record can be.
     */
    @Throws(LakePileException::class)
    public inline fun <reified T : Any> encodeToPileValue(value: T): PileValue =
        encodeToPileValue(serializerOf(T::class.simpleName) { serializer<T>() }, value)

    /** The value that [value] is stored as when [serializer] writes it. Fails as the other `encodeToPileValue` does. */
    @Throws(LakePileException::class)
    public fun <T> encodeToPileValue(
        serializer: SerializationStrategy<T>,
        value: T,
    ): PileValue = encode(serializer, value) { "A ${className(serializer.descriptor)} cannot be stored: " }

    /**
     * Reads [value] as a [T]. A field that the class does not have is ignored, and a property whose
     * field is missing gets its default, or null when it has none and can be null.
     *
     * Anything else that does not fit fails with `invalid_argument`. The message names the field and
     * what is wrong with it, and never what it holds.
     */
    @Throws(LakePileException::class)
    public inline fun <reified T : Any> decodeFromPileValue(value: PileValue): T =
        decodeFromPileValue(serializerOf(T::class.simpleName) { serializer<T>() }, value)

    /** Reads [value] with [deserializer]. Fails as the other `decodeFromPileValue` does. */
    @Throws(LakePileException::class)
    public fun <T> decodeFromPileValue(
        deserializer: DeserializationStrategy<T>,
        value: PileValue,
    ): T = decode(deserializer, value) { "The value cannot be read as ${className(deserializer.descriptor)}: " }
}

/** The serializer that [find] gives. Where there is none, kotlinx.serialization fails, and here that becomes a failure with a hint. */
@PublishedApi
@Throws(LakePileException::class)
internal fun <T> serializerOf(
    name: String?,
    find: () -> KSerializer<T>,
): KSerializer<T> =
    try {
        find()
    } catch (_: IllegalArgumentException) {
        // SerializationException is one of these. The classes inside a generic one can be what is missing, so it is not certain which.
        throw LakePileException.InvalidArgument(
            "The class ${name ?: "that was given"} has no serializer.",
            "Mark it, and every class it holds, with @Serializable, and add the compiler plugin to the project: " +
                "kotlin(\"plugin.serialization\").",
        )
    }

/** The name of the stored field that says which subclass of a sealed class an object is. */
internal const val DISCRIMINATOR: String = "type"

/** The descriptor of kotlinx.serialization's own serializer of `kotlin.time.Instant`, which writes text. Here it is a time. */
internal const val INSTANT: String = "kotlin.time.Instant"

internal const val OPEN_CLASS_HINT: String =
    "Make the class or interface sealed, so that its subclasses are known when the program is compiled."

/** The name of a class as a failure shows it: without its package. It comes from the program, and not from what is stored. */
internal fun className(descriptor: SerialDescriptor): String = descriptor.serialName.removeSuffix("?").substringAfterLast('.')

/** [name] as the place of something inside of [outer]. */
internal fun placeInside(
    outer: String,
    name: String,
): String = if (outer.isEmpty()) name else "$outer.$name"

/** What a failure says about a [place]: the field, or the value itself when the fault is not inside of it. */
internal fun subject(place: String): String = if (place.isEmpty()) "it" else "the field '$place'"

/** What a failure says when the class itself, or a serializer that is not ours, threw [exception]. Its message can repeat what was stored. */
internal fun refusedBy(
    exception: Exception,
    place: String,
): String {
    val what = if (place.isEmpty()) "it" else "what the field '$place' holds"
    return "$what was refused with ${exception::class.simpleName ?: "an exception"}."
}

internal const val REFUSED_HINT: String =
    "The class or one of its serializers threw it, in its constructor or an init block for one. " +
        "Its message is left out here, because it can repeat what is stored."
