package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.serialization.PileFormat
import dev.labstk.lakepile.serialization.keepUnknown
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * Protects the reading of stored records as classes: whatever a record holds, it either becomes the
 * class or a [LakePileException] is thrown, without a cause that could repeat what was stored. A class
 * that was read is written and read back as the same one, and an update that changes nothing leaves
 * a record that reads the same.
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
        val written =
            try {
                PileFormat.encodeToPileValue(read) as PileValue.Object
            } catch (_: LakePileException.LimitExceeded) {
                return
            }
        assertEquals(read, PileFormat.decodeFromPileValue<Everything>(written), "read back differently from <$written>")
        assertEquals(read, PileFormat.decodeFromPileValue<Everything>(keepUnknown(stored, written, written)), "an update without a change")
    }
}
