package dev.labstk.lakepile.guide

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects the documentation harness itself: the snippet that `docs/guide/README.md` shows is
 * this code, and this code runs. It shows nothing of LakePile, because there is nothing yet.
 */
class GuideHarnessExample {
    @Test
    fun `the snippet in the guide is code that ran`() {
        // snippet:start join-words
        val words = listOf("lake", "pile")
        val name = words.joinToString("") { word -> word.replaceFirstChar(Char::uppercase) }
        // snippet:end join-words

        assertEquals("LakePile", name)
    }
}
