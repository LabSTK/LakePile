package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.serialization.PileFormat
import dev.labstk.lakepile.serialization.updatedContent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * Protects the reading of stored records as classes: whatever a record holds, it either becomes the
 * class or a [LakePileException] is thrown, without a cause that could repeat what was stored. A class
 * that was read is written and read back as the same one. An update stores a record that reads as what
 * was asked for, whether it changes something or nothing, and keeps the fields that the class does not
 * have.
 */
class TypedRecordFuzzTest {
    @Serializable
    enum class Mood {
        @SerialName("good")
        Good,
        Bad,
    }

    @JvmInline
    @Serializable
    value class Name(
        val value: String,
    )

    @Serializable
    data class Everything(
        val b: Boolean = false,
        val i: Int = 0,
        val l: Long? = null,
        val u: UByte = 0u,
        val x: ULong = 0u,
        val f: Float = 0f,
        val d: Double = 0.0,
        val c: Char = 'c',
        val s: String?,
        val t: Instant? = null,
        val m: Mood = Mood.Bad,
        val n: Map<Name, Everything> = emptyMap(),
        val k: Map<Mood, Int> = emptyMap(),
        val a: List<Everything?> = emptyList(),
        val o: Set<Short> = emptySet(),
        val h: HashSet<Int> = HashSet(),
        val e: Event? = null,
    )

    @Serializable
    sealed interface Event {
        @Serializable
        @SerialName("one")
        data class One(
            val v: Int,
        ) : Event

        @Serializable
        @SerialName("two")
        data class Two(
            val inner: Event,
        ) : Event

        @Serializable
        @SerialName("none")
        data object None : Event
    }

    @FuzzTest
    fun readsAClassOrRefusesTheRecord(data: ByteArray) {
        val stored =
            try {
                PileValue.fromJson(data) as? PileValue.Object ?: return
            } catch (_: LakePileException) {
                return
            }
        val read =
            try {
                PileFormat.decodeFromPileValue<Everything>(stored)
            } catch (failure: LakePileException) {
                check(failure.cause == null) { "the failure carries a cause: ${failure.cause}" }
                return
            }
        // An object of the class can be one level deeper than what it was read from: an empty list that was not there.
        val before =
            try {
                write(read)
            } catch (_: LakePileException.LimitExceeded) {
                return
            }
        assertEquals(read, PileFormat.decodeFromPileValue<Everything>(before), "read back differently from <$before>")
        for (changed in listOf(read, changeOf(read))) {
            val after = write(changed)
            val updated = checkNotNull(updatedContent(stored, before, after, { PileFormat.decodeFromPileValue<Everything>(it) }, ::write))
            assertEquals(changed, updated.value, "an update did not give what was asked for")
            assertEquals(changed, PileFormat.decodeFromPileValue<Everything>(updated.data), "an update stored something else")
            for (name in stored.fields.keys - before.fields.keys) {
                assertEquals(stored[name], updated.data[name], "an update lost a field that the class does not have")
            }
        }
    }

    private fun write(value: Everything) = PileFormat.encodeToPileValue(value) as PileValue.Object

    /** Takes something out of everything that holds several, and changes what is left of the rest. */
    private fun changeOf(read: Everything): Everything =
        read.copy(
            i = read.i xor 1,
            a = read.a.drop(1).map { it?.copy(i = it.i xor 1) },
            n =
                read.n.entries
                    .drop(1)
                    .associate { it.key to it.value.copy(b = !it.value.b) },
            k =
                read.k.entries
                    .drop(1)
                    .associate { it.toPair() },
            o = read.o.drop(1).toSet(),
            h = read.h.drop(1).toHashSet(),
            e = if (read.e is Event.One) Event.Two(read.e) else null,
        )
}
