package dev.labstk.lakepile

import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects the split between the two test speeds. The fast task and the slow task each tell
 * their tests which one they are, so a test that runs in the wrong one fails here.
 */
class TestSpeedTest {
    @Test
    fun `a test without a tag runs in the fast check`() {
        assertEquals("fast", System.getProperty("lakepile.testSpeed"))
    }

    @Test
    @Tag("slow")
    fun `a test tagged slow runs only in the slow check`() {
        assertEquals("slow", System.getProperty("lakepile.testSpeed"))
    }
}
