package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.toJson
import kotlin.test.assertEquals

/**
 * Protects the reader of JSON values against hostile text: whatever the bytes are, it either
 * returns a value or throws a [LakePileException], and a value it returns is written and read
 * back as the same value. Any other exception, a hang or an exhausted stack is a finding.
 *
 * One target per class: in fuzzing mode Jazzer fuzzes one target in each JVM.
 */
class PileValueJsonFuzzTest {
    @FuzzTest
    fun readsAValueOrRefusesTheText(data: ByteArray) {
        val value =
            try {
                PileValue.fromJson(data)
            } catch (_: LakePileException) {
                return
            }
        val written = value.toJson()
        assertEquals(value, PileValue.fromJson(written), "the value read from the input is not read back from <$written>")
    }
}
