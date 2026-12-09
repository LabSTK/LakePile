package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.queryParamsOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One case of the DamQL conformance fixtures: a query text and what reading it gives.
 *
 * The fixtures are the files of `api/conformance/damql`. They are data, written for a program in
 * any language; `api/conformance/README.md` describes their form.
 */
public class DamqlFixture(
    /** The file the case is in, by its path below `api/conformance`. */
    public val file: String,
    /** The name of the case, which is unique in its file. */
    public val name: String,
    /** The query text. */
    public val damql: String,
    /** The parameters the query is checked with, or `null` when the case gives none. */
    public val params: QueryParams?,
    /** The text of the query as the printer writes it, values in place; or `null` for a case that expects diagnostics. */
    public val canonical: String?,
    /** The diagnostics the text gives, in order; or `null` for a case that expects a canonical text. */
    public val diagnostics: List<ExpectedDiagnostic>?,
) {
    /** The file and the name of the case, for a message. */
    override fun toString(): String = "$file, case '$name'"
}

/** A diagnostic a fixture expects: its code and where it stands in the text, and its words when the fixture pins them. */
public class ExpectedDiagnostic(
    /** The code. */
    public val code: String,
    /** Where the fault starts in the text. */
    public val start: Int,
    /** The position just after the fault. */
    public val end: Int,
    /** The message, or `null` when the fixture does not pin it. */
    public val message: String?,
    /** The hint, or `null` when the fixture does not pin it. */
    public val hint: String?,
)

/** The DamQL conformance fixtures, read from the files of `api/conformance/damql`. */
public object DamqlFixtures {
    private val caseKeys = setOf("name", "damql", "params", "canonical", "diagnostics")
    private val diagnosticKeys = setOf("code", "start", "end", "message", "hint")

    /** Every case of every file, in the order of the files and of the cases in them. A file that is not in the expected form fails. */
    public fun all(): List<DamqlFixture> =
        conformanceFixtureFiles
            .filterKeys { it.startsWith("damql/") }
            .flatMap { (file, text) -> casesOf(file, text) }

    private fun casesOf(
        file: String,
        text: String,
    ): List<DamqlFixture> {
        val root = PileValue.fromJson(text) as? PileValue.Object ?: wrong(file, "is not a JSON object")
        if (!root.fields.keys.all { it == "about" || it == "cases" }) wrong(file, "has other members than 'about' and 'cases'")
        val cases = root["cases"] as? PileValue.List ?: wrong(file, "has no list 'cases'")
        val names = HashSet<String>()
        return cases.items.map { item ->
            val case = item as? PileValue.Object ?: wrong(file, "has a case that is not an object")
            val name = (case["name"] as? PileValue.Text)?.value ?: wrong(file, "has a case without a name")
            val where = "$file, case '$name'"
            if (!names.add(name)) wrong(where, "has the name of an earlier case")
            val unknown = case.fields.keys - caseKeys
            if (unknown.isNotEmpty()) wrong(where, "has members that are not known: $unknown")
            val damql = (case["damql"] as? PileValue.Text)?.value ?: wrong(where, "has no text 'damql'")
            val params =
                when (val given = case["params"]) {
                    null -> null
                    is PileValue.Object -> queryParamsOf(*given.fields.map { it.key to it.value }.toTypedArray())
                    else -> wrong(where, "has 'params' that are not an object")
                }
            val canonical =
                when (val given = case["canonical"]) {
                    null -> null
                    is PileValue.Text -> given.value
                    else -> wrong(where, "has a 'canonical' that is not a text")
                }
            val diagnostics =
                when (val given = case["diagnostics"]) {
                    null -> null
                    is PileValue.List -> given.items.map { expectedDiagnostic(where, it) }
                    else -> wrong(where, "has 'diagnostics' that are not a list")
                }
            if ((canonical == null) == (diagnostics == null)) wrong(where, "must have exactly one of 'canonical' and 'diagnostics'")
            if (diagnostics != null &&
                diagnostics.isEmpty()
            ) {
                wrong(where, "expects no diagnostic: give its 'canonical' text in their place")
            }
            DamqlFixture(file, name, damql, params, canonical, diagnostics)
        }
    }

    private fun expectedDiagnostic(
        where: String,
        value: PileValue,
    ): ExpectedDiagnostic {
        val diagnostic = value as? PileValue.Object ?: wrong(where, "has a diagnostic that is not an object")
        val unknown = diagnostic.fields.keys - diagnosticKeys
        if (unknown.isNotEmpty()) wrong(where, "has a diagnostic with members that are not known: $unknown")
        return ExpectedDiagnostic(
            code = (diagnostic["code"] as? PileValue.Text)?.value ?: wrong(where, "has a diagnostic without a 'code'"),
            start = (diagnostic["start"] as? PileValue.Int)?.value?.toInt() ?: wrong(where, "has a diagnostic without a 'start'"),
            end = (diagnostic["end"] as? PileValue.Int)?.value?.toInt() ?: wrong(where, "has a diagnostic without an 'end'"),
            message = (diagnostic["message"] as? PileValue.Text)?.value,
            hint = (diagnostic["hint"] as? PileValue.Text)?.value,
        )
    }

    private fun wrong(
        where: String,
        what: String,
    ): Nothing = throw IllegalStateException("The conformance fixture $where $what.")
}

/**
 * Runs the parse fixtures: the cases that give a query text and either its canonical text or
 * its diagnostics. It protects the one definition of the language that every reader of DamQL,
 * in whatever language it is written, is held to.
 *
 * A module runs it by subclassing it in its tests.
 */
public abstract class DamqlParseFixtures {
    /** Protects against a build that quietly stopped handing the fixture files to the tests. */
    @Test
    public fun theFixtureFilesReachTheTests() {
        val files = DamqlFixtures.all().map { it.file }.toSet()

        assertTrue("damql/syntax.json" in files, "the fixtures of the syntax are missing; the files are $files")
        assertTrue("damql/errors.json" in files, "the fixtures of the faults are missing; the files are $files")
    }

    /** Protects what each query text of the fixtures reads as. */
    @Test
    public fun everyTextGivesItsCanonicalTextOrItsDiagnostics() {
        val failures = ArrayList<String>()
        for (case in DamqlFixtures.all()) {
            val result = DamQL.parse(case.damql, case.params)
            val canonical = case.canonical
            if (canonical != null) {
                val query = result.query
                val text = query?.toDamql(inlineLiterals = true)?.text
                when {
                    result.diagnostics.isNotEmpty() -> failures += "$case: expected no diagnostic, got ${result.diagnostics}"
                    text != canonical -> failures += "$case: expected the canonical text <$canonical>, got <$text>"
                    DamQL.parse(canonical, case.params).query != query -> failures += "$case: its canonical text reads as another query"
                }
            } else {
                val problem = difference(case.diagnostics.orEmpty(), result.diagnostics)
                if (problem != null) failures += "$case: $problem"
            }
        }

        assertEquals(emptyList(), failures, failures.joinToString("\n", prefix = "${failures.size} fixtures failed:\n"))
    }

    private fun difference(
        expected: List<ExpectedDiagnostic>,
        actual: List<Diagnostic>,
    ): String? {
        if (expected.size != actual.size) return "expected ${expected.size} diagnostics, got $actual"
        for ((index, wanted) in expected.withIndex()) {
            val got = actual[index]
            val same =
                wanted.code == got.code &&
                    wanted.start == got.start &&
                    wanted.end == got.end &&
                    (wanted.message == null || wanted.message == got.message) &&
                    (wanted.hint == null || wanted.hint == got.hint)
            if (!same) {
                return "diagnostic ${index + 1} should be ${wanted.code} from ${wanted.start} to ${wanted.end}" +
                    (wanted.message?.let { " with the message <$it>" } ?: "") +
                    (wanted.hint?.let { " and the hint <$it>" } ?: "") +
                    ", and is $got"
            }
        }
        return null
    }
}
