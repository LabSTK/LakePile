package dev.labstk.lakepile.buildlogic

import org.gradle.api.GradleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects the choice of the older Java that the library tests run on a second time: it is 17
 * unless the command line names another, and a value that is no Java the libraries run on is an
 * error and not a silent fallback to a run that proves less.
 */
class OlderJavaVersionTest {
    @Test
    fun `the older Java is 17 when none is named`() {
        assertEquals(17, olderJavaVersion(null))
    }

    @Test
    fun `a named version is taken, from the Java the libraries are compiled for on`() {
        assertEquals(11, olderJavaVersion("11"))
        assertEquals(17, olderJavaVersion("17"))
        assertEquals(21, olderJavaVersion(" 21 "))
    }

    @Test
    fun `anything else is refused, and the message says what is accepted`() {
        for (value in listOf("", "seventeen", "1.8", "8", "10", "-17", "17.0.12")) {
            val error = assertFailsWith<GradleException>("the value '$value'") { olderJavaVersion(value) }

            assertTrue("-Plakepile.olderJava" in error.message!! && "'$value'" in error.message!! && "11" in error.message!!, error.message)
        }
    }
}
