package dev.labstk.lakepile.testkit

/**
 * A bug planted on purpose, for the test of the fuzz harness. It is not product code and no
 * published artifact contains it.
 *
 * Throws when [bytes] starts with the four bytes `LAKE`, and does nothing for any other input.
 * Each byte is compared in a branch of its own, so a fuzzer that sees which branches an input
 * reaches finds the four bytes one after the other, within a second. A fuzzer that gets no such
 * feedback from this module has to guess all four at once, and does not find them in the time
 * the test allows. `./gradlew :fuzz:fuzzFindsPlantedBug` fails in that case.
 */
public fun failOnPlantedInput(bytes: ByteArray) {
    if (bytes.size < PLANTED_INPUT.length) return
    if (bytes[0] == PLANTED_INPUT[0].code.toByte()) {
        if (bytes[1] == PLANTED_INPUT[1].code.toByte()) {
            if (bytes[2] == PLANTED_INPUT[2].code.toByte()) {
                if (bytes[3] == PLANTED_INPUT[3].code.toByte()) {
                    error(PLANTED_BUG_MESSAGE)
                }
            }
        }
    }
}

// fuzz/build.gradle.kts looks for this text in the result of the fuzzing run.
private const val PLANTED_BUG_MESSAGE = "the planted bug was reached"

private const val PLANTED_INPUT = "LAKE"
