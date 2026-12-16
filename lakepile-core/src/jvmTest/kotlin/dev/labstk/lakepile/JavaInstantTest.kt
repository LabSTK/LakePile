package dev.labstk.lakepile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.toKotlinInstant

/** Protects the hint for the one mistake with a type that shares its name with the right one: `java.time.Instant`. */
class JavaInstantTest {
    @Test
    fun anInstantOfJavaIsRefusedWithTheCallThatTurnsItIntoTheOneOfKotlin() {
        val ofJava = java.time.Instant.parse("2026-11-22T10:00:00Z")

        val failure = assertFailsWith<LakePileException.InvalidArgument> { pileObject { "at" to ofJava } }

        assertEquals("A value of type Instant cannot be stored.", failure.message)
        assertEquals(
            "This is not the Instant of Kotlin, kotlin.time.Instant. Turn a java.time.Instant into one: value.toKotlinInstant().",
            failure.hint,
        )
        assertEquals("""{"at":{"@time":"2026-11-22T10:00:00.000Z"}}""", pileObject { "at" to ofJava.toKotlinInstant() }.toJson())
    }
}
