package dev.labstk.lakepile.buildlogic

import org.gradle.api.GradleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects what a switch on the command line means: `-Pname=false` must not switch it on, and a
 * value that is neither yes nor no is an error and not a guess.
 */
class SwitchPropertyTest {
    @Test
    fun `a switch without a value, or with true, is on`() {
        assertEquals(true, switchProperty("otherHostsOnly", ""))
        assertEquals(true, switchProperty("otherHostsOnly", "true"))
        assertEquals(true, switchProperty("otherHostsOnly", "TRUE"))
    }

    @Test
    fun `a switch with false is off`() {
        assertEquals(false, switchProperty("otherHostsOnly", "false"))
        assertEquals(false, switchProperty("otherHostsOnly", "False"))
    }

    @Test
    fun `any other value is refused, and the message says what is accepted`() {
        val error = assertFailsWith<GradleException> { switchProperty("otherHostsOnly", "no") }

        assertTrue("-PotherHostsOnly" in error.message!! && "'no'" in error.message!! && "true" in error.message!!, error.message)
    }
}
