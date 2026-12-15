@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Diagnostic
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.Finding
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryAnchor
import dev.labstk.lakepile.QueryChecker
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.QueryToRun
import dev.labstk.lakepile.RunChecks
import dev.labstk.lakepile.conditionToRun
import dev.labstk.lakepile.inItsTimeZone
import dev.labstk.lakepile.message
import dev.labstk.lakepile.utf8Length

/**
 * What reading a query text gave.
 *
 * A text that is no query gives no [query] and one diagnostic. A text that reads as a query
 * gives the query, and a diagnostic for each thing that is wrong with it: check that
 * [diagnostics] is empty before the query is used. A lake checks a query again before it runs it.
 */
public data class ParseResult(
    /** The query, when the text could be read as one, or `null`. */
    val query: Query?,
    /**
     * What is wrong with the text or with the query, by where each fault starts in the text. Empty
     * when nothing is.
     */
    val diagnostics: List<Diagnostic>,
)

/** What reading one condition gave. It is read like [ParseResult]. */
public data class FilterParseResult(
    /** The condition, when the text could be read as one, or `null`. */
    val expression: Expr?,
    /**
     * What is wrong with the text or with the condition, by where each fault starts in the text.
     * Empty when nothing is.
     */
    val diagnostics: List<Diagnostic>,
)

/**
 * Reads DamQL, the query language of LakePile, from text.
 *
 * Both functions take any text, also text from somebody who means harm. Neither ever fails:
 * whatever is wrong comes back as a [Diagnostic] with the place of the fault in the text. No
 * diagnostic repeats what a text, a number or a time in the query holds.
 *
 * A value never becomes part of a query by being put into its text. Write `:name` where the
 * value goes, and give the value as a parameter when the query runs.
 */
public object DamQL {
    /**
     * Reads a query: `from workouts | where activity == :activity | sort _createdAt desc | limit 12`.
     *
     * [params] are the parameters the query will run with. Default `null`: they are not known,
     * and a parameter that the query uses is not looked for. [limits] bound the length of the
     * text, how deep an expression is nested and how many stages there are. Default
     * [QueryLimits.Default].
     */
    public fun parse(
        text: String,
        params: QueryParams? = null,
        limits: QueryLimits = QueryLimits.Default,
    ): ParseResult =
        try {
            parseQuery(text, params, limits, recordsOnly = false)
        } catch (failure: Exception) {
            ParseResult(null, listOf(readerFault(text, failure)))
        }

    /**
     * Reads one condition, as a `where` stage takes it: `category == "food" and amount > 30`.
     * It is what a search box needs. [params] and [limits] are as for [parse].
     */
    public fun parseFilter(
        text: String,
        params: QueryParams? = null,
        limits: QueryLimits = QueryLimits.Default,
    ): FilterParseResult =
        try {
            parseCondition(text, params, limits)
        } catch (failure: Exception) {
            FilterParseResult(null, listOf(readerFault(text, failure)))
        }
}

/**
 * Reads the text of a query for a lake that is to run it, with the checks of the language and
 * those of the lake. Never fails: a fault of the reader itself comes back as a diagnostic.
 */
@InternalLakePileApi
public fun readQueryToRun(
    text: String,
    params: QueryParams,
    limits: QueryLimits,
    recordsOnly: Boolean,
    run: RunChecks,
): QueryToRun {
    val unplaced = { finding: Finding -> Diagnostic(finding.code, finding.message(position = null), finding.hint) }
    return try {
        tooLong(text, limits)?.let { return QueryToRun(null, listOf(it), isCondition = false, unplaced) }
        val parser = Parser(text, limits, isCondition = false)
        val parsed = parser.query() ?: return QueryToRun(null, listOf(syntaxDiagnostic(parser, text)), isCondition = false, unplaced)
        val checker = QueryChecker(params.names, limits, run)
        checker.query(parsed.query, recordsOnly)
        val describe = { finding: Finding -> diagnostic(finding, parsed.spans.of(finding.anchor), text) }
        QueryToRun(
            inItsTimeZone(parsed.query, run, checker.findings),
            inTheOrderOfTheText(checker.findings.map(describe)),
            isCondition = false,
            describe,
        )
    } catch (failure: Exception) {
        QueryToRun(null, listOf(readerFault(text, failure)), isCondition = false, unplaced)
    }
}

/** Reads the text of one condition for a lake that is to delete by it. Never fails, like [readQueryToRun]. */
@InternalLakePileApi
public fun readConditionToRun(
    text: String,
    params: QueryParams,
    limits: QueryLimits,
    run: RunChecks = RunChecks(),
): QueryToRun {
    val unplaced = { finding: Finding -> Diagnostic(finding.code, finding.message(position = null), finding.hint) }
    return try {
        tooLong(text, limits)?.let { return QueryToRun(null, listOf(it), isCondition = true, unplaced) }
        val parser = Parser(text, limits, isCondition = true)
        val parsed = parser.condition() ?: return QueryToRun(null, listOf(syntaxDiagnostic(parser, text)), isCondition = true, unplaced)
        val checker = QueryChecker(params.names, limits, run)
        checker.condition(parsed.expr)
        val describe = { finding: Finding ->
            diagnostic(finding, (finding.anchor as? QueryAnchor.Node)?.path?.let { parsed.spans.at(it) }, text)
        }
        conditionToRun(parsed.expr, run, checker.findings, inTheOrderOfTheText(checker.findings.map(describe)), describe)
    } catch (failure: Exception) {
        QueryToRun(null, listOf(readerFault(text, failure)), isCondition = true, unplaced)
    }
}

/**
 * Reads a query. This is the reader itself, without the net of [DamQL.parse]: a fault of the
 * reader shows as an exception here, which is what its tests and its fuzz target want.
 */
internal fun parseQuery(
    text: String,
    params: QueryParams?,
    limits: QueryLimits,
    recordsOnly: Boolean,
): ParseResult {
    tooLong(text, limits)?.let { return ParseResult(null, listOf(it)) }
    val parser = Parser(text, limits, isCondition = false)
    val parsed = parser.query() ?: return ParseResult(null, listOf(syntaxDiagnostic(parser, text)))
    val checker = QueryChecker(params?.names, limits)
    checker.query(parsed.query, recordsOnly)
    return ParseResult(parsed.query, inTheOrderOfTheText(checker.findings.map { diagnostic(it, parsed.spans.of(it.anchor), text) }))
}

/** Reads one condition, without the net of [DamQL.parseFilter]. */
internal fun parseCondition(
    text: String,
    params: QueryParams?,
    limits: QueryLimits,
): FilterParseResult {
    tooLong(text, limits)?.let { return FilterParseResult(null, listOf(it)) }
    val parser = Parser(text, limits, isCondition = true)
    val parsed = parser.condition() ?: return FilterParseResult(null, listOf(syntaxDiagnostic(parser, text)))
    val checker = QueryChecker(params?.names, limits)
    checker.condition(parsed.expr)
    return FilterParseResult(
        parsed.expr,
        inTheOrderOfTheText(
            checker.findings.map { finding ->
                val path = (finding.anchor as? QueryAnchor.Node)?.path
                diagnostic(finding, path?.let { parsed.spans.at(it) }, text)
            },
        ),
    )
}

/**
 * [diagnostics] by where each starts in the text. Two that start at the same place stay in the
 * order they were found, and one without a place comes last.
 */
private fun inTheOrderOfTheText(diagnostics: List<Diagnostic>): List<Diagnostic> = diagnostics.sortedBy { it.start ?: Int.MAX_VALUE }

/** The diagnostic for a text longer than the limit, or `null` when it is not. Nothing of such a text is read. */
private fun tooLong(
    text: String,
    limits: QueryLimits,
): Diagnostic? {
    // A character takes at least one byte, so a text with more characters than the limit has bytes is too long.
    if (text.length <= limits.textBytes && utf8Length(text) <= limits.textBytes) return null
    return Diagnostic(
        "query_too_long",
        "The query text is longer than ${limits.textBytes} bytes.",
        "Pass long lists of values as a parameter. The limit is textBytes, at most ${QueryLimits.MAX_TEXT_BYTES}.",
        start = 0,
        end = text.length,
    )
}

private fun syntaxDiagnostic(
    parser: Parser,
    text: String,
): Diagnostic {
    val fault = checkNotNull(parser.fault) { "the reader gave nothing and no fault" }
    val finding = Finding(fault.code, fault.what, fault.hint, anchor = null, stageWord = parser.faultStage, stageNumber = 0)
    return Diagnostic(fault.code, finding.message(position(text, fault.start)), fault.hint, start = fault.start, end = fault.end)
}

private fun diagnostic(
    finding: Finding,
    span: Span?,
    text: String,
): Diagnostic =
    if (span == null) {
        Diagnostic(finding.code, finding.message(position = null), finding.hint)
    } else {
        Diagnostic(finding.code, finding.message(position(text, span.start)), finding.hint, start = span.start, end = span.end)
    }

/** Where [offset] lies in [text], as a message says it: the line and the column, each counted from 1. */
private fun position(
    text: String,
    offset: Int,
): String {
    var line = 1
    var lineStart = 0
    for (index in 0 until minOf(offset, text.length)) {
        if (text[index] == '\n') {
            line++
            lineStart = index + 1
        }
    }
    return "at line $line, column ${offset - lineStart + 1}"
}

/**
 * The diagnostic for a text that made the reader itself fail. It should not happen; when it
 * does, the caller still gets a diagnostic and no exception, and nothing of the text is used.
 */
private fun readerFault(
    text: String,
    failure: Exception,
): Diagnostic =
    Diagnostic(
        "syntax_error",
        "The query could not be read.",
        "This is a fault of LakePile (${failure::class.simpleName ?: "unknown"}), not of the query. Please report it.",
        start = 0,
        end = text.length,
    )
