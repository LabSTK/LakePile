package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.testkit.failOnPlantedInput
import org.junit.jupiter.api.Tag

/**
 * Protects the fuzzer's view of the code it fuzzes: Jazzer has to see which branches an input
 * reaches inside the other modules of this build, or it only throws random bytes at them.
 *
 * This target is expected to FAIL when it is fuzzed. `./gradlew :fuzz:fuzzFindsPlantedBug` (part
 * of `slowCheck`) fuzzes it and fails the build when the planted bug is not found. The `fuzz`
 * task leaves it out, by its tag. In `check` it runs once with an empty input, and passes.
 *
 * It must never get an inputs directory under `src/test/resources`: the crashing input found
 * here is the proof, not a regression to keep.
 */
@Tag("planted-bug")
class PlantedBugFuzzTest {
    @FuzzTest
    fun reachesThePlantedBug(data: ByteArray) {
        failOnPlantedInput(data)
    }
}
