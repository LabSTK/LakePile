package dev.labstk.lakepile.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import dev.labstk.lakepile.IdGenerator
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.ReplicaId
import dev.labstk.lakepile.engine.LocalLakePile
import dev.labstk.lakepile.inMemory
import dev.labstk.lakepile.pileObject
import dev.labstk.lakepile.queryParamsOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Protects the running of a query against hostile text. Whatever the text is, a lake gives rows
 * or refuses the query with `invalid_query` or `limit_exceeded`, and never anything else: an
 * exception of another kind, a hang or exhausted memory is a finding.
 *
 * Three more things are held to. What the lake does to answer sooner changes no row: the same
 * text gives the same rows with it and without. An explanation counts the rows the query gives.
 * And a collection that is handed the text gives records or refuses it in the same two ways, as
 * does a query that is handed the text as its time zone.
 *
 * One target per class: in fuzzing mode Jazzer fuzzes one target in each JVM.
 */
class DamqlRunFuzzTest {
    private val moment = Instant.parse("2026-01-01T00:00:00Z")

    // A lake that depends on nothing outside this class: its clock stands still and its ids count up.
    private val lake: LocalLakePile =
        LakePile.inMemory {
            clock =
                object : Clock {
                    override fun now(): Instant = moment
                }
            idGenerator = IdGenerator.counting()
            replicaId = ReplicaId(1)
            dispatcher = Dispatchers.Unconfined
            // Small enough that a query which makes large values meets a limit soon.
            queryLimits = QueryLimits(rowsReturned = 1000, memoryBytes = 256 * 1024)
        } as LocalLakePile

    private val given = queryParamsOf("p" to 1, "activity" to "run", "since" to moment, "types" to listOf("run", "bike"))

    init {
        // Values of every kind under few names, so that a text the fuzzer finds its way to has something to work on.
        val values: List<Any?> =
            listOf(null, true, false, 2, 2.0, -1.5, Long.MAX_VALUE, moment, "b", "B", "a*b", "", listOf(1, "a"), pileObject { "x" to 1 })
        val drafts =
            values.mapIndexed { index, value ->
                RecordDraft(
                    "r" + index.toString().padStart(2, '0'),
                    pileObject {
                        "a" to value
                        "b" to values[(index * 5 + 3) % values.size]
                        "activity" to if (index % 2 == 0) "run" else "walk"
                        "name" to "record $index"
                    },
                    moment,
                )
            }
        runBlocking { lake.collection("e").putAll(drafts + RecordDraft("bare", PileValue.Object(emptyMap()), moment)) }
    }

    /** The rows a call gives, or the code of its refusal. Anything else it throws is a finding. */
    private fun <T> outcome(call: suspend () -> T): Any? =
        try {
            runBlocking { call() }
        } catch (refusal: LakePileException) {
            assertTrue(refusal.code == "invalid_query" || refusal.code == "limit_exceeded", "a query ended in ${refusal.code}: $refusal")
            refusal.code
        }

    @FuzzTest
    fun runsAQueryOrRefusesIt(data: ByteArray) {
        val text = textOf(data)

        val sooner = outcome { lake.query(text, given).rows }
        lake.rewrites = false
        val asWritten =
            try {
                outcome { lake.query(text, given).rows }
            } finally {
                lake.rewrites = true
            }
        // A limit may be met without what answers sooner and not with it: fewer rows are worked on. Nothing else may differ.
        if (sooner != "limit_exceeded" && asWritten != "limit_exceeded") {
            assertEquals(asWritten, sooner, "what the lake does to answer sooner changed the answer")
        }

        if (sooner is List<*>) {
            val explanation = outcome { lake.explain(text, given) }
            if (explanation is dev.labstk.lakepile.QueryExplanation) {
                assertEquals(
                    sooner.size.toLong(),
                    explanation.statistics.rowsReturned,
                    "an explanation counts other rows than the query gives",
                )
            }
        }
        outcome { lake.collection("e").find(text, given) }
        // The same text as a time zone that is handed over next to a query: it is a zone the lake knows, or refused.
        outcome { lake.query("from e | limit 1 | project day = bucket(:since, 1d)", given, text) }
    }
}
