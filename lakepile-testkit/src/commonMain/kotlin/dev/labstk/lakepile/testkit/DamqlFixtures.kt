package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.damql.DamQL
import dev.labstk.lakepile.queryParamsOf
import kotlinx.coroutines.test.TestResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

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
    /** What running the query gives, for a case that runs it; or `null` for a case that only reads the text. */
    public val run: ExpectedRun? = null,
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

/** What a case that runs its query expects: the data it runs on, and its rows or its failure. */
public class ExpectedRun(
    /** The dataset the query runs on: a file of `api/conformance/data`, by its name without `.json`. */
    public val data: String,
    /** The rows the query gives, in order; or `null` for a case that expects a failure. */
    public val rows: List<PileValue.Object>?,
    /** The failure of the query; or `null` for a case that expects rows. */
    public val failure: ExpectedFailure?,
    /** The warnings the result carries, in order; or `null` when the case says nothing about them. */
    public val warnings: List<ExpectedWarning>?,
    /** The most rows the lake may read to answer; or `null` when the case does not say. */
    public val rowsScannedAtMost: Long?,
    /** The kinds of the steps `explain` gives, in lower case; or `null` when the case does not say. */
    public val steps: List<String>?,
    /** The time zone the query runs in, or `null` when the case names none: the query then runs as it is written. */
    public val timeZone: String? = null,
)

/** A failure a fixture expects: the code of the failure, and the codes of its diagnostics in order. */
public class ExpectedFailure(
    /** The code of the failure: `invalid_query` or `limit_exceeded`. */
    public val code: String,
    /** The codes of the diagnostics the failure carries. */
    public val diagnostics: List<String>,
)

/** A warning a fixture expects: its code, and its words when the fixture pins them. */
public class ExpectedWarning(
    /** The code. */
    public val code: String,
    /** The message, or `null` when the fixture does not pin it. */
    public val message: String?,
    /** The hint, or `null` when the fixture does not pin it. */
    public val hint: String?,
)

/** A dataset of the conformance fixtures: the records a case runs its query on. */
public class ConformanceDataset(
    /** The name of the dataset. */
    public val name: String,
    /** The collection its records belong in. */
    public val collection: String,
    /** The records, in the order in which they are stored. */
    public val records: List<RecordDraft>,
)

/** The DamQL conformance fixtures, read from the files of `api/conformance/damql`. */
public object DamqlFixtures {
    private val caseKeys =
        setOf(
            "name",
            "damql",
            "params",
            "canonical",
            "diagnostics",
            "data",
            "timeZone",
            "rows",
            "failure",
            "warnings",
            "rowsScannedAtMost",
            "steps",
        )
    private val warningKeys = setOf("code", "message", "hint")
    private val failureKeys = setOf("code", "diagnostics")
    private val recordKeys = setOf("id", "createdAt", "data")

    /**
     * The dataset [name]: the file `data/<name>.json`. A record has an `id`, a `createdAt` and its
     * `data`. A file that is not in that form fails.
     */
    public fun dataset(name: String): ConformanceDataset {
        val file = "data/$name.json"
        val root =
            PileValue.fromJson(conformanceFixtureFiles[file] ?: wrong(file, "does not exist")) as? PileValue.Object
                ?: wrong(file, "is not a JSON object")
        if (!root.fields.keys.all {
                it == "about" || it == "collection" || it == "records"
            }
        ) {
            wrong(file, "has other members than 'about', 'collection' and 'records'")
        }
        val collection = (root["collection"] as? PileValue.Text)?.value ?: wrong(file, "has no text 'collection'")
        val records = root["records"] as? PileValue.List ?: wrong(file, "has no list 'records'")
        return ConformanceDataset(
            name,
            collection,
            records.items.map { item ->
                val record = item as? PileValue.Object ?: wrong(file, "has a record that is not an object")
                if (!recordKeys.containsAll(
                        record.fields.keys,
                    )
                ) {
                    wrong(file, "has a record with members that are not known: ${record.fields.keys - recordKeys}")
                }
                val id = (record["id"] as? PileValue.Text)?.value ?: wrong(file, "has a record without an 'id'")
                val createdAt = (record["createdAt"] as? PileValue.Text)?.value ?: wrong(file, "has a record without a 'createdAt'")
                val data = record["data"] as? PileValue.Object ?: wrong(file, "has a record without 'data'")
                RecordDraft(id, data, Instant.parse(createdAt))
            },
        )
    }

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
            val run = expectedRun(where, case)
            if (listOfNotNull(canonical, diagnostics, run).size != 1) {
                wrong(where, "must have exactly one of 'canonical', 'diagnostics', 'rows' and 'failure'")
            }
            if (diagnostics != null &&
                diagnostics.isEmpty()
            ) {
                wrong(where, "expects no diagnostic: give its 'canonical' text in their place")
            }
            DamqlFixture(file, name, damql, params, canonical, diagnostics, run)
        }
    }

    /** What a case that runs its query expects, or `null` for a case that has neither `rows` nor a `failure`. */
    private fun expectedRun(
        where: String,
        case: PileValue.Object,
    ): ExpectedRun? {
        val rows =
            when (val given = case["rows"]) {
                null -> null
                is PileValue.List -> given.items.map { it as? PileValue.Object ?: wrong(where, "has a row that is not an object") }
                else -> wrong(where, "has 'rows' that are not a list")
            }
        val failure =
            when (val given = case["failure"]) {
                null -> {
                    null
                }

                is PileValue.Object -> {
                    if (!failureKeys.containsAll(given.fields.keys)) wrong(where, "has a failure with members that are not known")
                    val codes = given["diagnostics"] as? PileValue.List ?: wrong(where, "has a failure without a list 'diagnostics'")
                    ExpectedFailure(
                        (given["code"] as? PileValue.Text)?.value ?: wrong(where, "has a failure without a 'code'"),
                        codes.items.map {
                            (it as? PileValue.Text)?.value
                                ?: wrong(where, "has a failure with a diagnostic that is not a code")
                        },
                    )
                }

                else -> {
                    wrong(where, "has a 'failure' that is not an object")
                }
            }
        val data = (case["data"] as? PileValue.Text)?.value
        val timeZone =
            when (val given = case["timeZone"]) {
                null -> null
                is PileValue.Text -> given.value
                else -> wrong(where, "has a 'timeZone' that is not a text")
            }
        if (timeZone != null) {
            // The time zone is written into a line in front of the text, so it has to be plain, and the text has no such line.
            if (timeZone.any { it == '"' || it == '\\' || it.code < 0x20 || it.code > 0x7E }) {
                wrong(
                    where,
                    "has a 'timeZone' that is not plain text",
                )
            }
            val text = (case["damql"] as? PileValue.Text)?.value.orEmpty()
            if (text.trimStart().startsWith("set", ignoreCase = true)) wrong(where, "names a 'timeZone' and sets one in its text too")
        }
        val forRowsOnly = listOf("warnings", "rowsScannedAtMost", "steps").filter { case[it] != null }
        if (rows == null && failure == null) {
            if (data != null ||
                timeZone != null ||
                forRowsOnly.isNotEmpty()
            ) {
                wrong(where, "names data or what a run gives, and has neither 'rows' nor a 'failure'")
            }
            return null
        }
        if (rows != null && failure != null) wrong(where, "has both 'rows' and a 'failure'")
        if (data == null) wrong(where, "runs its query and names no 'data'")
        if (rows == null && forRowsOnly.isNotEmpty()) wrong(where, "expects a failure, and $forRowsOnly belong to rows")
        val warnings =
            when (val given = case["warnings"]) {
                null -> null
                is PileValue.List -> given.items.map { expectedWarning(where, it) }
                else -> wrong(where, "has 'warnings' that are not a list")
            }
        val steps =
            when (val given = case["steps"]) {
                null -> null
                is PileValue.List -> given.items.map { (it as? PileValue.Text)?.value ?: wrong(where, "has a step that is not a text") }
                else -> wrong(where, "has 'steps' that are not a list")
            }
        val atMost =
            when (val given = case["rowsScannedAtMost"]) {
                null -> null
                is PileValue.Int -> given.value
                else -> wrong(where, "has a 'rowsScannedAtMost' that is not a whole number")
            }
        return ExpectedRun(data, rows, failure, warnings, atMost, steps, timeZone)
    }

    private fun expectedWarning(
        where: String,
        value: PileValue,
    ): ExpectedWarning {
        val warning = value as? PileValue.Object ?: wrong(where, "has a warning that is not an object")
        if (!warningKeys.containsAll(warning.fields.keys)) wrong(where, "has a warning with members that are not known")
        return ExpectedWarning(
            code = (warning["code"] as? PileValue.Text)?.value ?: wrong(where, "has a warning without a 'code'"),
            message = (warning["message"] as? PileValue.Text)?.value,
            hint = (warning["hint"] as? PileValue.Text)?.value,
        )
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
        // A case that runs its query is for the suite that runs them.
        for (case in DamqlFixtures.all().filter { it.run == null }) {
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

/**
 * Runs the fixtures that run a query: the cases that name a dataset and give the rows of their
 * query, or its failure. It protects the one answer that every lake gives to a query, whatever
 * the lake is made of: a lake in memory, a lake on disk and a lake on a server run these same
 * cases.
 *
 * A module runs it by subclassing it in its tests and saying how to open the lake under test.
 */
public abstract class DamqlRunFixtures {
    /** Opens an empty lake built from [setup]. */
    protected abstract fun openLake(setup: LakeSetup): LakePile

    /** Protects against a case that names a dataset no test runs, and against a build that lost the cases. */
    @Test
    public fun everyCaseThatRunsAQueryNamesADatasetThatATestRuns() {
        val named = DamqlFixtures.all().mapNotNull { it.run?.data }
        assertTrue(named.size >= 50, "the cases that run a query are missing: there are ${named.size}")
        assertEquals(setOf("kinds", "life-log-small", "clock-changes"), named.toSet())
    }

    /** Protects what a query means on data of every kind: the cases on `data/kinds.json`. */
    @Test
    public fun everyQueryOnTheKindsOfValuesGivesItsRows(): TestResult = everyCaseOn("kinds")

    /** Protects the answers on a dataset of some size, and what a lake does to answer sooner: the cases on `data/life-log-small.json`. */
    @Test
    public fun everyQueryOnTheLifeLogGivesItsRows(): TestResult = everyCaseOn("life-log-small")

    /**
     * Protects what the time zone of a query decides, on the days the clocks change: the cases on
     * `data/clock-changes.json`.
     */
    @Test
    public fun everyQueryOnTheClockChangesGivesItsRows(): TestResult = everyCaseOn("clock-changes")

    private fun everyCaseOn(data: String): TestResult =
        lakeTest(::openLake) { under ->
            val dataset = DamqlFixtures.dataset(data)
            // One after the other, a second apart: the order of the file is the order of arrival.
            for (record in dataset.records) {
                under.lake.collection(dataset.collection).put(record)
                under.clock.advance(1.seconds)
            }
            val failures = ArrayList<String>()
            for (case in DamqlFixtures.all()) {
                val run = case.run ?: continue
                if (run.data == data) difference(under.lake, case, run)?.let { failures += "$case: $it" }
            }
            assertEquals(emptyList(), failures, failures.joinToString("\n", prefix = "${failures.size} fixtures failed:\n"))
        }

    private suspend fun difference(
        lake: LakePile,
        case: DamqlFixture,
        run: ExpectedRun,
    ): String? {
        val params = case.params ?: QueryParams.Empty
        // A case that names its time zone apart from the text runs with the line that sets it in front.
        val damql = run.timeZone?.let { "set timeZone = \"$it\"\n${case.damql}" } ?: case.damql
        val outcome = runCatching { lake.query(damql, params) }
        val failure = run.failure
        if (failure != null) {
            val thrown =
                outcome.exceptionOrNull() as? LakePileException
                    ?: return "expected the failure ${failure.code}, got ${outcome.getOrNull() ?: outcome.exceptionOrNull()}"
            val codes = thrown.diagnostics.map { it.code }
            return if (thrown.code == failure.code &&
                codes == failure.diagnostics
            ) {
                null
            } else {
                "expected ${failure.code} with ${failure.diagnostics}, got ${thrown.code} with $codes"
            }
        }
        val result = outcome.getOrElse { return "expected rows, got $it" }
        val expected = run.rows.orEmpty()
        if (result.rows.size != expected.size) return "expected ${expected.size} rows, got ${result.rows.size}: ${result.rows}"
        for ((index, wanted) in expected.withIndex()) {
            val given = withoutTheTimesOfTheLake(result.rows[index], wanted)
            if (given != wanted) return "row ${index + 1} should be $wanted, and is $given"
        }
        run.warnings?.let { wanted ->
            val same =
                wanted.size == result.warnings.size &&
                    wanted.indices.all { index ->
                        val got = result.warnings[index]
                        wanted[index].code == got.code &&
                            (wanted[index].message == null || wanted[index].message == got.message) &&
                            (wanted[index].hint == null || wanted[index].hint == got.hint)
                    }
            if (!same) return "expected the warnings ${wanted.map { listOfNotNull(it.code, it.message, it.hint) }}, got ${result.warnings}"
        }
        if (run.rowsScannedAtMost == null && run.steps == null) return null
        val explanation = lake.explain(damql, params)
        run.rowsScannedAtMost?.let {
            if (explanation.statistics.rowsScanned >
                it
            ) {
                return "should read at most $it rows, and read ${explanation.statistics.rowsScanned}"
            }
        }
        run.steps?.let { wanted ->
            val steps = explanation.steps.map { it.kind.name.lowercase() }
            if (steps != wanted) return "should take the steps $wanted, and took $steps"
        }
        return null
    }

    /**
     * [row] without `_ingestedAt` and `_updatedAt`, unless the case gives them in [wanted]. A lake
     * sets these two itself, so a case that is to hold for every lake cannot say what they are.
     */
    private fun withoutTheTimesOfTheLake(
        row: PileValue.Object,
        wanted: PileValue.Object,
    ): PileValue.Object = PileValue.Object(row.fields.filterKeys { (it != "_ingestedAt" && it != "_updatedAt") || it in wanted.fields })
}
