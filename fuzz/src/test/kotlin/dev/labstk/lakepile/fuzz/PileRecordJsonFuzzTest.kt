package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.toJson
import kotlin.test.assertEquals

/**
 * Protects the reader of records, one line of an export or of a request, against hostile text:
 * it returns a record or throws a [LakePileException], and a record it returns is written and
 * read back as the same record.
 *
 * One target per class: in fuzzing mode Jazzer fuzzes one target in each JVM.
 */
class PileRecordJsonFuzzTest {
    @FuzzTest
    fun readsARecordOrRefusesTheText(data: ByteArray) {
        val record =
            try {
                PileRecord.fromJson(data)
            } catch (_: LakePileException) {
                return
            }
        val written = record.toJson()
        assertEquals(record, PileRecord.fromJson(written), "the record read from the input is not read back from <$written>")
    }
}
