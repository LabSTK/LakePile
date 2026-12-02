package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects the test harness itself: a common test compiles for every target, sees `internal`
 * code of its module, and runs on the JVM in `check` and on the iOS simulator in `slowCheck`.
 */
class FoundationProbeTest {
    @Test
    fun countsTheBytesWhoseHighestBitIsSet() {
        assertEquals(0, countHighBitBytes(byteArrayOf()))
        assertEquals(2, countHighBitBytes(byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte())))
    }
}
