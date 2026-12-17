package dev.labstk.lakepile.testkit

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.jvm.JvmInline
import kotlin.time.Instant

// The classes that the typed part of LakePileContract stores.

@Serializable
internal data class TypedWorkout(
    val activity: String,
    val minutes: Int,
    val startedAt: Instant? = null,
    val done: Boolean = false,
)

@Serializable
internal sealed interface TypedEvent {
    @Serializable
    @SerialName("fuel")
    data class Fuel(
        val litres: Double,
    ) : TypedEvent

    @Serializable
    @SerialName("trip")
    data class Trip(
        val kilometers: Int,
    ) : TypedEvent
}

@Serializable
internal sealed interface TypedClash {
    @Serializable
    @SerialName("car")
    data class Car(
        val type: String,
    ) : TypedClash
}

@Serializable
internal data class HoldsClash(
    val clashes: List<TypedClash>,
)

/** A class that can hold itself, in two places. */
@Serializable
internal data class TypedNode(
    val left: TypedNode? = null,
    val right: TypedNode? = null,
)

@Serializable
@JvmInline
internal value class TypedLength(
    val kilometers: Double,
)

@Serializable
@JvmInline
internal value class Planned(
    val workout: TypedWorkout,
)

@Serializable
internal abstract class TypedOpen

/** Its subclasses are marked and it is not. That is easily forgotten, and the compiler does not say so. */
internal sealed interface Unmarked {
    @Serializable
    @SerialName("one")
    data class One(
        val number: Int,
    ) : Unmarked
}

@Serializable
internal data class HoldsUnmarked(
    val all: List<Unmarked>,
)

/** A class that cannot read what it writes. */
@Serializable
internal class OneWay(
    val minutes: Int,
    var seconds: Int = minutes * 60,
) {
    init {
        require(seconds != 60) { "one minute was $seconds" }
    }
}

internal class WithoutSerializer

/** A class that calls [look] each time it is read. */
@Serializable
internal class WatchedClass(
    val number: Int,
) {
    init {
        look()
    }

    companion object {
        var look: () -> Unit = {}
    }
}

@Serializable
internal data class TypedTag(
    val name: String,
)

/** Reads a list in the order of the names, whatever the order it is stored in. A `HashSet` does the same with an order of its own. */
internal object TagsByName : KSerializer<List<TypedTag>> {
    private val list = ListSerializer(TypedTag.serializer())
    override val descriptor: SerialDescriptor = list.descriptor

    override fun serialize(
        encoder: Encoder,
        value: List<TypedTag>,
    ) = list.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<TypedTag> = list.deserialize(decoder).sortedBy { it.name }
}

/** Reads a text in small letters, as a `Uuid` or a `Duration` reads several texts as one value. */
internal object InSmallLetters : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("InSmallLetters", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: String,
    ) = encoder.encodeString(value)

    override fun deserialize(decoder: Decoder): String = decoder.decodeString().lowercase()
}

/** A class that does not read one for one what is stored. */
@Serializable
internal data class ReadInItsOwnWay(
    val title: String = "",
    @Serializable(with = TagsByName::class) val tags: List<TypedTag> = emptyList(),
    val counts: Map<
        @Serializable(with = InSmallLetters::class)
        String,
        Int,
    > = emptyMap(),
)

@Serializable
internal data class StoredSession(
    val minutes: Int? = null,
    val duration: Int? = null,
)

/** Reads the name that a field had before, and writes the one that it has now. */
internal object SessionSerializer : KSerializer<RenamingSession> {
    override val descriptor: SerialDescriptor = StoredSession.serializer().descriptor

    override fun serialize(
        encoder: Encoder,
        value: RenamingSession,
    ) = StoredSession.serializer().serialize(encoder, StoredSession(minutes = value.minutes))

    override fun deserialize(decoder: Decoder): RenamingSession {
        val stored = StoredSession.serializer().deserialize(decoder)
        return RenamingSession(stored.duration ?: stored.minutes ?: 0)
    }
}

@Serializable(with = SessionSerializer::class)
internal data class RenamingSession(
    val minutes: Int,
)
