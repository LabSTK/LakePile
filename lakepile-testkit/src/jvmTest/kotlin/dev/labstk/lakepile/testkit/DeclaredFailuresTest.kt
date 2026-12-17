package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.LakePileException
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Modifier
import java.util.concurrent.CancellationException
import kotlin.coroutines.Continuation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Protects callers in Swift: a failure reaches them as an error only from a call that is marked with
 * `@Throws`. From any other call it ends the app, whatever the Swift code catches.
 *
 * The public calls are read from the dumps of the public API, and what each declares from its class.
 * A call is marked, or stands in the list below of those that cannot fail or need no mark. So a new
 * call that nobody thought about fails this test.
 */
class DeclaredFailuresTest {
    /**
     * The builders of a query and of a record. Their calls are made inside a block, and a block that is
     * written in Swift cannot hand an error on: a mark would only make every line of it longer. What
     * goes wrong there is refused by the call the block belongs to, or ends the app as before. An app
     * in Swift writes its queries as text.
     */
    private val scopes = setOf("ExprScope", "ColumnsScope", "SummarizeScope", "SortScope", "QueryBuilder", "PileObjectBuilder")

    /** What is marked as internal to LakePile's own modules, and is called by no application. */
    private val internals =
        setOf(
            "HybridLogicalClock",
            "PileValidator",
            "QueryInternalsKt",
            "QueryValidationKt",
            "QueryToRun",
            "RunChecks",
            "Utf8Kt",
            "damql/DamQLKt",
        )

    /** Types that check nothing of what they are made from: they are what a call gives, or they hold what was checked. */
    private val holders =
        setOf(
            "CollectionInfo",
            "CollectionSchema",
            "CommitInfo",
            "DamqlText",
            "Diagnostic",
            "ExplainStep",
            "FieldSchema",
            "KindMismatch",
            "LakeInfo",
            "PileValue\$Bool",
            "PileValue\$Int",
            "PileValue\$Text",
            "QueryExplanation",
            "QueryResult",
            "QueryStatistics",
            "ReplicaId",
            "SortKey",
            "Stage\$Where",
            "damql/FilterParseResult",
            "damql/ParseResult",
            "serialization/Typed",
        )

    private val cannotFail =
        setOf(
            "HybridTimestamp.compareTo",
            "IdGenerator.nextId",
            "IdGenerator\$Companion.counting",
            "IdGenerator\$Companion.uuidVersion7",
            "LakePile.close",
            "OpenLakeKt.inMemory",
            "PileRecordKt.toJson",
            "PileValue\$Object.get",
            "PileValueJsonKt.toJson",
            "PileValueJsonKt.toJsonElement",
            "PileValueOrder.compare",
            "PileValueOrderKt.compareByCodePoint",
            "Query.isRecordPreserving",
            "Query.toDamql",
            "Query.validate",
            "QueryParams.get",
            "QueryParams.isEmpty",
            "ReplicaId\$Companion.random",
            // They give what is wrong as diagnostics.
            "damql/DamQL.parse",
            "damql/DamQL.parseFilter",
        )

    private val written = setOf("equals", "hashCode", "toString", "copy", "values", "valueOf", "getEntries")

    private fun isGenerated(name: String): Boolean =
        name.substringBefore('-') in written || name.startsWith("component") ||
            (name.length > 3 && (name.startsWith("get") || name.startsWith("set")) && name[3].isUpperCase()) ||
            name.endsWith("\$default")

    private class Call(
        val name: String,
        val executable: Executable,
    ) {
        val isSuspend: Boolean get() = executable.parameterTypes.lastOrNull() == Continuation::class.java

        fun declares(type: Class<*>): Boolean = type in executable.exceptionTypes
    }

    /** The public calls that the dumps list, apart from what the compiler writes by itself. */
    private val calls: List<Call> =
        listOf("../lakepile-core/api/lakepile-core.api", "../lakepile/api/lakepile.api").flatMap { path ->
            var type = ""
            File(path).readLines().flatMap { line ->
                Regex("""^public .*(?:class|interface) dev/labstk/lakepile/(\S+)""").find(line)?.let { type = it.groupValues[1] }
                val name = Regex("""^\tpublic .*fun (\S+) \(""").find(line)?.groupValues?.get(1)
                when {
                    name == null || "synthetic" in line || isGenerated(name) -> emptyList()
                    type.startsWith("LakePileException") -> emptyList()
                    else -> callsOf(type, name)
                }
            }
        }

    private fun callsOf(
        type: String,
        name: String,
    ): List<Call> {
        val java = Class.forName("dev.labstk.lakepile." + type.replace('/', '.'))
        // The compiler writes a constructor without parameters where each has a default. The defaults pass every check.
        val found =
            if (name ==
                "<init>"
            ) {
                java.declaredConstructors.filter { it.parameterCount > 0 }
            } else {
                java.declaredMethods.filter { it.name == name }
            }
        // That of the two kinds of limits takes a Duration, for which the compiler writes it in a form that declares nothing: it is
        // marked in the source, and cannot be looked at here.
        return found.filter { !it.isSynthetic && Modifier.isPublic(it.modifiers) }.map { Call("$type.$name", it) }
    }

    @Test
    fun `every public call that can fail says so, and one that waits says that it can be cancelled`() {
        assertTrue(calls.count { it.isSuspend } >= 28, "the dumps were read: ${calls.size} calls")

        val unmarked =
            calls
                .filterNot { call ->
                    val type = call.name.substringBefore('.')
                    when {
                        call.isSuspend -> call.declares(LakePileException::class.java) && call.declares(CancellationException::class.java)
                        type in scopes || type in internals || type in holders || call.name in cannotFail -> true
                        else -> call.declares(LakePileException::class.java) && !call.declares(CancellationException::class.java)
                    }
                }.map { it.name }
                .distinct()
        assertEquals(emptyList(), unmarked, "mark them with @Throws(LakePileException::class), or say above why not")

        val names = calls.map { it.name }.toSet()
        assertEquals(emptySet(), cannotFail - names, "these are no calls any more")
        assertEquals(
            emptyList(),
            calls.filter { it.name in cannotFail && it.declares(LakePileException::class.java) }.map { it.name },
            "these are marked, so they do not belong in the list",
        )
    }
}
