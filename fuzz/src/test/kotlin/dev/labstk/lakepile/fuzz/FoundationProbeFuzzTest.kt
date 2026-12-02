package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.countHighBitBytes
import kotlin.test.assertTrue

/**
 * Protects the fuzz harness itself: a target here can call `internal` code of the module it
 * fuzzes, so no reader has to be made public to be fuzzed. Every later target relies on that.
 *
 * One target per class: in fuzzing mode Jazzer fuzzes one target in each JVM.
 */
class FoundationProbeFuzzTest {
    @FuzzTest
    fun neverCountsMoreBytesThanTheInputHas(data: ByteArray) {
        val count = countHighBitBytes(data)
        assertTrue(count in 0..data.size, "counted $count bytes in an input of ${data.size}")
    }
}
