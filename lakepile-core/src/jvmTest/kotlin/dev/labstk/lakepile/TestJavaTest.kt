package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects the second run of the tests, on an older Java. Every test task tells its tests which
 * Java it is meant to run them on, so a run that says "Java 17" and quietly uses the Java that
 * runs Gradle fails here.
 */
class TestJavaTest {
    @Test
    fun `the tests run on the Java that their task says they run on`() {
        assertEquals(System.getProperty("lakepile.testJava"), System.getProperty("java.specification.version"))
    }
}
