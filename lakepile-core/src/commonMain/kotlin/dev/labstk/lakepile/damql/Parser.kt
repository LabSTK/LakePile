@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile.damql

import dev.labstk.lakepile.Aggregate
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LITERAL_WORDS
import dev.labstk.lakepile.Named
import dev.labstk.lakepile.NullsPosition
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryAnchor
import dev.labstk.lakepile.QueryFunctions
import dev.labstk.lakepile.QueryLimits
import dev.labstk.lakepile.QueryOperators
import dev.labstk.lakepile.SortDirection
import dev.labstk.lakepile.SortKey
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.nearest
import dev.labstk.lakepile.nestingDepth
import dev.labstk.lakepile.printable
import kotlin.time.Instant

/** A stretch of the text, from [start] up to [end]. */
internal class Span(
    val start: Int,
    val end: Int,
)

/**
 * Where an expression stands in the text. It has the shape of the expression: one child for
 * each argument of a call, in order. [name] is where the name of a function or the mark of an
 * operator stands.
 */
internal class ExprSpans(
    val span: Span,
    val name: Span?,
    val children: List<ExprSpans>,
)

/** Where one column, key, aggregate or condition of a stage stands: [column] is its name when it has one, else all of it. */
internal class SlotSpans(
    val column: Span,
    val expr: ExprSpans,
)

internal class StageSpans(
    val keyword: Span,
    val slots: List<SlotSpans>,
)

/** Where the parts of a query stand in the text it was read from. */
internal class QuerySpans(
    private val source: Span?,
    private val stages: List<StageSpans>,
    private val timeZone: Span? = null,
) {
    fun of(anchor: QueryAnchor?): Span? =
        when (anchor) {
            null -> {
                null
            }

            QueryAnchor.Source -> {
                source
            }

            QueryAnchor.TimeZone -> {
                timeZone
            }

            is QueryAnchor.StageAt -> {
                stages.getOrNull(anchor.stage)?.keyword
            }

            is QueryAnchor.Column -> {
                stages
                    .getOrNull(anchor.stage)
                    ?.slots
                    ?.getOrNull(anchor.slot)
                    ?.column
            }

            is QueryAnchor.Node -> {
                stages
                    .getOrNull(anchor.stage)
                    ?.slots
                    ?.getOrNull(anchor.slot)
                    ?.expr
                    ?.at(anchor.path)
            }
        }
}

/** Where the expression that [path] leads to stands: its name when it has one, else all of it. */
internal fun ExprSpans.at(path: List<Int>): Span? {
    var node = this
    for (index in path) node = node.children.getOrNull(index) ?: return null
    return node.name ?: node.span
}

internal class ParsedQuery(
    val query: Query,
    val spans: QuerySpans,
)

internal class ParsedCondition(
    val expr: Expr,
    val spans: ExprSpans,
)

private val STAGE_WORDS = listOf("where", "extend", "project", "summarize", "sort", "limit", "distinct")

/** What a stage is called in other query languages, and the stage of DamQL that does it. */
private val STAGES_OF_OTHER_LANGUAGES: Map<String, String> =
    mapOf(
        "filter" to "where",
        "having" to "where",
        "keep" to "project",
        "fields" to "project",
        "order" to "sort",
        "orderby" to "sort",
        "take" to "limit",
        "top" to "limit",
        "head" to "limit",
        "group" to "summarize",
        "groupby" to "summarize",
        "stats" to "summarize",
        "aggregate" to "summarize",
        "count" to "summarize",
        "let" to "extend",
        "eval" to "extend",
        "mutate" to "extend",
        "derive" to "extend",
        "uniq" to "distinct",
        "unique" to "distinct",
        "dedup" to "distinct",
    )

private const val STAGES_HINT = "Expected a stage: where, extend, project, summarize, sort, limit or distinct."
private const val EXTEND_HINT = "Every column of extend has a name: extend total = a + b."
private const val AGGREGATES_HINT =
    "summarize takes aggregates such as count(), sum(x) and max(x), each with or without a name: summarize total = sum(a)."
private const val AGGREGATE_ALONE_HINT =
    "An aggregate stands alone in summarize. Name it and compute with its column in a later stage: " +
        "summarize total = sum(a) | extend half = total / 2."
private const val LIST_HINT =
    "A list holds values that are written out. Pass a list that is made when the query runs as one parameter: type in :types."
private const val PIPE_HINT = "Put '|' in front of each stage: from events | where a == 1."
private const val WHOLE_NUMBER_HINT = "Write it as a fractional number, such as 1.0e19, when it need not be exact."
private const val NO_REGULAR_EXPRESSIONS_HINT =
    "DamQL has no regular expressions. Use like with * and ?, or contains, startsWith and endsWith."
private const val ALL_STAGES_HINT = "The stages are where, extend, project, summarize, sort, limit and distinct."
private const val COLLECTION_IN_BACKTICKS_HINT = "A collection name that is no plain word is written in backticks: from `my-events`."
private const val LIST_IN_BRACKETS_HINT = "A list is written in brackets: type in [1, 2, 3]."
private const val SORT_WITHOUT_BY_HINT = "sort takes its keys directly, without by: sort happenedAt desc."
private const val SUMMARIZE_WITHOUT_GROUP_HINT = "summarize names its groups after by alone, without group: summarize count() by type."
private const val NO_STAR_HINT = "count() counts the rows. There is no '*' that stands for every column."
private const val LIMIT_PARAMETER_HINT = "The count and the offset of limit are written as numbers. Neither can be a parameter."

/**
 * Reads a query, or one condition, from its text: stage by stage, and each expression by the
 * levels of its operators. It reads from left to right and stops at the first fault.
 *
 * Nothing here recurses deeper than the limit on nesting allows, and nothing is built that the
 * limits refuse, so no text can exhaust the stack or make the reader build something large.
 */
internal class Parser(
    text: String,
    private val limits: QueryLimits,
    private val isCondition: Boolean,
) {
    private val lexer = Lexer(text)
    private val end = Token(TokenKind.End, text.length, text.length)

    /** The first fault, when there is one. Nothing is read after it. */
    var fault: SyntaxFault? = null
        private set

    /** The word of the stage the fault stands in, or `null` when it stands in none. */
    var faultStage: String? = null
        private set

    private var stageWord: String? = null
    private var ahead: Token? = null

    /** How many parentheses, lists, calls and prefix operators are open inside one another. */
    private var nesting = 0
    private var listEnd = 0

    /** The parenthesis that directly follows `in`: a comma inside it is a list written as other languages write one. */
    private var parenthesisAfterIn: Token? = null
    private var current: Token = end

    init {
        advance()
    }

    private class Parsed(
        val expr: Expr,
        val spans: ExprSpans,
        /** The depth of the expression, as the model counts it. */
        val depth: Int,
    )

    private class Arguments(
        val exprs: List<Expr>,
        val spans: List<ExprSpans>,
        val deepest: Int,
        val end: Int,
    )

    // ---- Tokens ----

    /** The next token. Where the lexer met a fault, it is the end of the text, and [reachedFault] says so. */
    private fun read(): Token = lexer.next() ?: end

    /**
     * Moves to the next token. A fault of the lexer is recorded here, when the reader gets to
     * it, and not when the reader only looks ahead: a fault of the reader's own that stands at an
     * earlier token is then the one reported, as the first fault of the text.
     */
    private fun advance() {
        current = ahead ?: read()
        ahead = null
        if (current === end && fault == null) {
            fault = lexer.fault
            faultStage = stageWord
        }
    }

    private fun peek(): Token = ahead ?: read().also { ahead = it }

    /** Whether [token] stands for a fault of the lexer, and not for the end of the text. */
    private fun reachedFault(token: Token): Boolean = token === end

    private fun isWord(
        token: Token,
        word: String,
    ): Boolean = token.kind == TokenKind.Identifier && token.text.equals(word, ignoreCase = true)

    private fun isName(token: Token): Boolean = token.kind == TokenKind.Identifier || token.kind == TokenKind.QuotedName

    private fun span(token: Token): Span = Span(token.start, token.end)

    // ---- Faults ----

    private fun <T> fail(
        code: String,
        what: String,
        hint: String?,
        start: Int,
        end: Int,
    ): T? {
        if (fault == null) {
            fault = SyntaxFault(code, what, hint, start, end)
            faultStage = stageWord
        }
        return null
    }

    private fun <T> unexpected(
        hint: String,
        token: Token = current,
    ): T? = fail("syntax_error", "Unexpected ${describe(token)}", hint, token.start, token.end)

    /** A fault at what follows an operand: [expected], unless what was found is a mistake with a better answer. */
    private fun <T> afterOperand(expected: String): T? {
        val token = current
        val hint =
            when {
                token.kind == TokenKind.Assign -> {
                    "Write '==' to compare two values."
                }

                token.kind != TokenKind.Identifier -> {
                    expected
                }

                else -> {
                    when (token.text.lowercase()) {
                        "not" -> "Write not in front of the comparison: not (a in [1, 2])."
                        "is" -> "Compare with '==': a == null."
                        "between" -> "Write both bounds: a >= 1 and a <= 5."
                        "matches", "regex", "regexp", "rlike" -> NO_REGULAR_EXPRESSIONS_HINT
                        "as" -> "A column is named in front: total = a + b."
                        in STAGE_WORDS -> if (isCondition) expected else PIPE_HINT
                        else -> expected
                    }
                }
            }
        return unexpected(hint)
    }

    private fun <T> tooDeep(
        start: Int,
        end: Int,
    ): T? =
        fail(
            "query_too_deep",
            "An expression is nested more than ${limits.nestingDepth} levels deep",
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "The limit is nestingDepth, at most ${QueryLimits.MAX_NESTING_DEPTH}.",
            start,
            end,
        )

    /** What a token is, for a message. It never repeats what a text, a number or a time holds. */
    private fun describe(token: Token): String =
        when (token.kind) {
            TokenKind.Identifier -> "'${printable(token.text)}'"
            TokenKind.QuotedName -> "name in backticks"
            TokenKind.Text -> "text"
            TokenKind.Whole, TokenKind.Fractional -> "number"
            TokenKind.Duration -> "duration"
            TokenKind.Time, TokenKind.LocalTime -> "time"
            TokenKind.Parameter -> "parameter ':${printable(token.text)}'"
            TokenKind.End -> if (isCondition) "end of the text" else "end of the query"
            TokenKind.Pipe -> "'|'"
            TokenKind.Comma -> "','"
            TokenKind.LeftParenthesis -> "'('"
            TokenKind.RightParenthesis -> "')'"
            TokenKind.LeftBracket -> "'['"
            TokenKind.RightBracket -> "']'"
            TokenKind.Dot -> "'.'"
            TokenKind.Assign -> "'='"
            TokenKind.Equal -> "'=='"
            TokenKind.NotEqual -> "'!='"
            TokenKind.Less -> "'<'"
            TokenKind.LessOrEqual -> "'<='"
            TokenKind.Greater -> "'>'"
            TokenKind.GreaterOrEqual -> "'>='"
            TokenKind.EqualIgnoringCase -> "'=~'"
            TokenKind.Plus -> "'+'"
            TokenKind.Minus -> "'-'"
            TokenKind.Star -> "'*'"
            TokenKind.Slash -> "'/'"
            TokenKind.Percent -> "'%'"
        }

    // ---- Depth ----

    /**
     * Opens a parenthesis, a list, the arguments of a call or the operand of a prefix operator.
     * Each makes the reader go one step deeper, so their number is bounded: at twice the limit
     * on nesting. Parentheses are no levels of an expression, and the canonical text of an
     * expression that is within the limit never opens more than this: at most one pair of
     * parentheses for each of its levels.
     */
    private fun enter(opening: Token): Boolean {
        nesting++
        val most = 2 * limits.nestingDepth
        if (nesting > most) {
            fail<Unit>(
                "query_too_deep",
                "Parentheses, lists and calls are nested more than $most deep",
                "No query needs that many. The limit is twice nestingDepth, which is at most ${QueryLimits.MAX_NESTING_DEPTH}.",
                opening.start,
                opening.end,
            )
            return false
        }
        return true
    }

    private fun leave() {
        nesting--
    }

    /** Whether an expression of this [depth] is within the limit. */
    private fun fits(depth: Int): Boolean = depth <= limits.nestingDepth

    // ---- A query ----

    fun query(): ParsedQuery? {
        var timeZone: String? = null
        if (isWord(current, "set")) timeZone = setting() ?: return null
        var from: String? = null
        var source: Span? = null
        val stages = ArrayList<Stage>()
        val spans = ArrayList<StageSpans>()
        when {
            isWord(current, "from") -> {
                advance()
                when {
                    isName(current) -> {
                        val name = current
                        from = name.text
                        source = span(name)
                        advance()
                        // `from my-events`: a name with '-' or '.' in it is no identifier, and reads as a name and a mark.
                        val continues = (current.kind == TokenKind.Minus || current.kind == TokenKind.Dot) && current.start == name.end
                        if (continues && name.kind == TokenKind.Identifier) return unexpected(COLLECTION_IN_BACKTICKS_HINT)
                    }

                    current.kind == TokenKind.Whole || current.kind == TokenKind.Fractional || current.kind == TokenKind.Duration -> {
                        return unexpected(COLLECTION_IN_BACKTICKS_HINT)
                    }

                    current.kind == TokenKind.Text -> {
                        return unexpected(
                            "Write the name of a collection without quotes, or in backticks when it is no plain word: from `my-events`.",
                        )
                    }

                    else -> {
                        return unexpected("Expected the name of a collection.")
                    }
                }
            }

            current.kind == TokenKind.Pipe -> {
                return unexpected("A query starts with from and a collection, or with its first stage: from events | where a == 1.")
            }

            current.kind != TokenKind.End -> {
                stage(stages, spans, isFirstWord = true) ?: return null
            }
        }
        while (current.kind != TokenKind.End) {
            if (current.kind != TokenKind.Pipe) return afterOperand("Expected '|' or the end of the query.")
            stageWord = null
            advance()
            stage(stages, spans, isFirstWord = false) ?: return null
        }
        if (fault != null) return null
        return ParsedQuery(Query(from, stages, timeZone), QuerySpans(source, spans, timeZoneSpan))
    }

    /** One condition on its own, with nothing after it. */
    fun condition(): ParsedCondition? {
        if (current.kind == TokenKind.End) return unexpected("Expected a condition.")
        val startsWithSet = isWord(current, "set")
        val parsed = expression() ?: return null
        if (startsWithSet && isWord(current, "timeZone")) {
            return unexpected("A condition has no set line. Its time zone is handed over next to it, as timeZone.")
        }
        if (current.kind == TokenKind.Pipe) return unexpected("One condition is read here, not a query. Expected the end of the text.")
        if (current.kind != TokenKind.End) return afterOperand("Expected the end of the text.")
        if (fault != null) return null
        return ParsedCondition(parsed.expr, parsed.spans)
    }

    /** Where the text of the time zone stands, when the query sets one. */
    private var timeZoneSpan: Span? = null

    /** `set timeZone = "…"`. Gives the time zone. */
    private fun setting(): String? {
        advance()
        val option = current
        if (option.kind != TokenKind.Identifier) return unexpected("Expected the name of an option: set timeZone = \"Europe/Warsaw\".")
        when {
            option.text.equals("timeZone", ignoreCase = true) -> {}

            option.text.equals("damql", ignoreCase = true) -> {
                return fail(
                    "unknown_option",
                    "The option 'damql' cannot be set yet",
                    "It is kept for a later version of the language. Leave the line out.",
                    option.start,
                    option.end,
                )
            }

            else -> {
                val nearest = nearest(option.text, listOf("timeZone"))
                return fail(
                    "unknown_option",
                    "Unknown option '${printable(option.text)}'",
                    if (nearest == null) "The one option is timeZone: set timeZone = \"Europe/Warsaw\"." else "Did you mean '$nearest'?",
                    option.start,
                    option.end,
                )
            }
        }
        advance()
        if (current.kind != TokenKind.Assign) return unexpected("Expected '='.")
        advance()
        if (current.kind != TokenKind.Text) return unexpected("Write the time zone as a text: set timeZone = \"Europe/Warsaw\".")
        val timeZone = current.text
        timeZoneSpan = Span(current.start, current.end)
        advance()
        return timeZone
    }

    // ---- Stages ----

    private fun stage(
        stages: MutableList<Stage>,
        spans: MutableList<StageSpans>,
        isFirstWord: Boolean,
    ): Unit? {
        val keyword = current
        if (keyword.kind != TokenKind.Identifier) return unexpected(STAGES_HINT)
        val word = STAGE_WORDS.firstOrNull { keyword.text.equals(it, ignoreCase = true) } ?: return unknownStage(keyword, isFirstWord)
        if (stages.size >= limits.stages) {
            return fail(
                "too_many_stages",
                "The query has more than ${limits.stages} stages",
                "Do the work in fewer stages. The limit is stages, at most ${QueryLimits.MAX_STAGES}.",
                keyword.start,
                keyword.end,
            )
        }
        stageWord = word
        advance()
        val slots = ArrayList<SlotSpans>()
        val stage: Stage =
            when (word) {
                "where" -> {
                    if (current.kind == TokenKind.End || current.kind == TokenKind.Pipe) return unexpected("Expected a condition.")
                    val condition = expression() ?: return null
                    slots += SlotSpans(condition.spans.span, condition.spans)
                    Stage.Where(condition.expr)
                }

                "extend" -> {
                    Stage.Extend(columns(slots, mustBeNamed = true, EXTEND_HINT, "Expected another column.") ?: return null)
                }

                "project" -> {
                    Stage.Project(columns(slots, mustBeNamed = false, "Expected a column.", "Expected another column.") ?: return null)
                }

                "distinct" -> {
                    Stage.Distinct(columns(slots, mustBeNamed = false, "Expected a column.", "Expected another column.") ?: return null)
                }

                "summarize" -> {
                    summarize(slots) ?: return null
                }

                "sort" -> {
                    sort(slots) ?: return null
                }

                else -> {
                    limit() ?: return null
                }
            }
        stages += stage
        spans += StageSpans(span(keyword), slots)
        return Unit
    }

    private fun unknownStage(
        keyword: Token,
        isFirstWord: Boolean,
    ): Unit? {
        val word = keyword.text
        val lowerCase = word.lowercase()
        val elsewhere = STAGES_OF_OTHER_LANGUAGES[lowerCase]
        val hint =
            when {
                lowerCase == "select" -> {
                    "A query starts with its collection and reads on in stages: from events | where a == 1 | project a."
                }

                // A first word with a stage or nothing after it is the name of a collection.
                isFirstWord && (peek().kind == TokenKind.Pipe || (peek().kind == TokenKind.End && !reachedFault(peek()))) -> {
                    "A query starts with from: from events | where a == 1."
                }

                elsewhere != null -> {
                    "Did you mean '$elsewhere'?"
                }

                else -> {
                    val nearest = nearest(word, STAGE_WORDS)
                    if (nearest == null) ALL_STAGES_HINT else "Did you mean '$nearest'?"
                }
            }
        return fail("unknown_stage", "Unknown stage '${printable(word)}'", hint, keyword.start, keyword.end)
    }

    /** `[ name "=" ] expr { "," [ name "=" ] expr }`. */
    private fun columns(
        slots: MutableList<SlotSpans>,
        mustBeNamed: Boolean,
        first: String,
        another: String,
    ): List<Named>? {
        val columns = ArrayList<Named>()
        while (true) {
            val isAtTheEnd = current.kind == TokenKind.End || current.kind == TokenKind.Pipe
            if (isAtTheEnd) return unexpected(if (columns.isEmpty()) first else another)
            var name: String? = null
            var nameSpan: Span? = null
            if (isName(current) && peek().kind == TokenKind.Assign) {
                name = current.text
                nameSpan = span(current)
                advance()
                advance()
            } else if (mustBeNamed) {
                return unexpected(EXTEND_HINT)
            }
            val column = expression() ?: return null
            columns += Named(name, column.expr)
            slots += SlotSpans(nameSpan ?: column.spans.span, column.spans)
            if (current.kind != TokenKind.Comma) return columns
            advance()
        }
    }

    private fun summarize(slots: MutableList<SlotSpans>): Stage? {
        val aggregates = ArrayList<Aggregate>()
        while (true) {
            var name: String? = null
            var nameSpan: Span? = null
            if (isName(current) && peek().kind == TokenKind.Assign) {
                name = current.text
                nameSpan = span(current)
                advance()
                advance()
            }
            val function = current
            val isCall =
                function.kind == TokenKind.Identifier && peek().kind == TokenKind.LeftParenthesis && !isWordOfTheLanguage(function.text)
            if (!isCall) return unexpected(AGGREGATES_HINT)
            val functionName = QueryFunctions.findIgnoringCase(function.text)?.name ?: function.text
            advance()
            val arguments = arguments() ?: return null
            if (!fits(1 + arguments.deepest)) return tooDeep(function.start, arguments.end)
            aggregates += Aggregate(name, functionName, arguments.exprs)
            val functionSpan = span(function)
            slots += SlotSpans(nameSpan ?: functionSpan, ExprSpans(Span(function.start, arguments.end), functionSpan, arguments.spans))
            when {
                current.kind == TokenKind.Comma -> advance()
                infixOperator(current) != null -> return unexpected(AGGREGATE_ALONE_HINT)
                else -> break
            }
        }
        // `group by`, as other languages write it.
        if (isWord(current, "group") && isWord(peek(), "by")) return unexpected(SUMMARIZE_WITHOUT_GROUP_HINT)
        var by: List<Named> = emptyList()
        if (isWord(current, "by")) {
            advance()
            by =
                columns(slots, mustBeNamed = false, "Expected a column to group by.", "Expected another column to group by.")
                    ?: return null
        }
        return Stage.Summarize(aggregates, by)
    }

    private fun sort(slots: MutableList<SlotSpans>): Stage? {
        val keys = ArrayList<SortKey>()
        while (true) {
            if (current.kind == TokenKind.End || current.kind == TokenKind.Pipe) {
                return unexpected(if (keys.isEmpty()) "Expected a key to sort by." else "Expected another key to sort by.")
            }
            val first = current
            val key = expression() ?: return null
            // `sort by a`, as other languages write it. A field that is called by is a key like any other: the
            // mistake is the word by alone with another key directly after it.
            val isBy = keys.isEmpty() && isWord(first, "by") && key.spans.span.end == first.end
            val isDirection = isWord(current, "asc") || isWord(current, "desc") || isWord(current, "nulls")
            if (isBy && startsOperand(current) && !isDirection) return unexpected(SORT_WITHOUT_BY_HINT, first)
            var direction = SortDirection.Ascending
            if (isWord(current, "asc")) {
                advance()
            } else if (isWord(current, "desc")) {
                direction = SortDirection.Descending
                advance()
            }
            var nulls: NullsPosition? = null
            if (isWord(current, "nulls")) {
                advance()
                nulls =
                    when {
                        isWord(current, "first") -> NullsPosition.First
                        isWord(current, "last") -> NullsPosition.Last
                        else -> return unexpected("Expected 'first' or 'last'.")
                    }
                advance()
            }
            keys += SortKey(key.expr, direction, nulls)
            slots += SlotSpans(key.spans.span, key.spans)
            if (current.kind != TokenKind.Comma) return Stage.Sort(keys)
            advance()
        }
    }

    private fun limit(): Stage? {
        val count = wholeNumber() ?: return null
        var offset = 0L
        if (isWord(current, "offset")) {
            advance()
            offset = wholeNumber() ?: return null
        }
        return Stage.Limit(count, offset)
    }

    private fun wholeNumber(): Long? =
        when (current.kind) {
            TokenKind.Whole -> {
                val token = current
                advance()
                token.text.toLongOrNull()
                    ?: fail("syntax_error", "A whole number that does not fit in 64 bits", null, token.start, token.end)
            }

            TokenKind.Minus -> {
                unexpected("limit takes a whole number that is not negative: limit 10.")
            }

            TokenKind.Parameter -> {
                unexpected(LIMIT_PARAMETER_HINT)
            }

            else -> {
                unexpected("Expected a whole number.")
            }
        }

    // ---- Expressions ----

    /** An expression of operators that bind at least as tightly as [minimum]. */
    private fun expression(minimum: Int = QueryOperators.LEVEL_OR): Parsed? {
        var left = operand(minimum) ?: return null
        while (true) {
            val mark = current
            val name = infixOperator(mark) ?: break
            val level = QueryOperators.level(name, 2)
            if (level < minimum) break
            advance()
            if (name == QueryOperators.IN && current.kind == TokenKind.LeftParenthesis) parenthesisAfterIn = current
            // A comparison takes sums on both sides; every other operator groups from the left.
            val right = expression(if (level == QueryOperators.LEVEL_COMPARISON) QueryOperators.LEVEL_SUM else level + 1) ?: return null
            val depth = 1 + maxOf(left.depth, right.depth)
            val start = left.spans.span.start
            val end = right.spans.span.end
            if (!fits(depth)) return tooDeep(start, end)
            left =
                Parsed(
                    Expr.Call(name, listOf(left.expr, right.expr)),
                    ExprSpans(Span(start, end), span(mark), listOf(left.spans, right.spans)),
                    depth,
                )
            if (level == QueryOperators.LEVEL_COMPARISON && isComparator(current)) {
                return unexpected("A comparison takes two values. Join two comparisons with and: a < b and b < c.")
            }
        }
        return left
    }

    /** The operator that [token] is where an operand has just ended, or `null`. */
    private fun infixOperator(token: Token): String? =
        when (token.kind) {
            TokenKind.Equal -> "=="
            TokenKind.NotEqual -> "!="
            TokenKind.Less -> "<"
            TokenKind.LessOrEqual -> "<="
            TokenKind.Greater -> ">"
            TokenKind.GreaterOrEqual -> ">="
            TokenKind.EqualIgnoringCase -> "=~"
            TokenKind.Plus -> "+"
            TokenKind.Minus -> "-"
            TokenKind.Star -> "*"
            TokenKind.Slash -> "/"
            TokenKind.Percent -> "%"
            TokenKind.Identifier -> QueryOperators.wordIgnoringCase(token.text)?.takeIf { it != QueryOperators.NOT }
            else -> null
        }

    private fun isComparator(token: Token): Boolean = infixOperator(token) in QueryOperators.comparators

    /** Whether [token] is one that an operand starts with. */
    private fun startsOperand(token: Token): Boolean =
        when (token.kind) {
            TokenKind.Identifier,
            TokenKind.QuotedName,
            TokenKind.Text,
            TokenKind.Whole,
            TokenKind.Fractional,
            TokenKind.Duration,
            TokenKind.Time,
            TokenKind.LocalTime,
            TokenKind.Parameter,
            TokenKind.LeftParenthesis,
            TokenKind.LeftBracket,
            -> true

            else -> false
        }

    /** `true`, `false`, `null` and the operator words, in any letter case: none can be the name of a function. */
    private fun isWordOfTheLanguage(word: String): Boolean =
        word.lowercase() in LITERAL_WORDS || QueryOperators.wordIgnoringCase(word) != null

    private fun operand(minimum: Int): Parsed? {
        val token = current
        if (isWord(token, QueryOperators.NOT)) {
            if (minimum > QueryOperators.LEVEL_NOT) return unexpected("Put the part with not in parentheses: a == (not b).")
            if (!enter(token)) return null
            advance()
            val inner = expression(QueryOperators.LEVEL_NOT) ?: return null
            leave()
            return prefix(QueryOperators.NOT, token, inner)
        }
        if (token.kind == TokenKind.Minus) {
            advance()
            // A minus directly in front of a number makes a negative number, not the operator.
            if (current.kind == TokenKind.Whole || current.kind == TokenKind.Fractional) {
                val number = current
                val value = number(number, isNegative = true) ?: return null
                advance()
                return leaf(Expr.Literal(value), token.start, number.end)
            }
            if (!enter(token)) return null
            val inner = expression(QueryOperators.LEVEL_NEGATION) ?: return null
            leave()
            return prefix(QueryOperators.MINUS, token, inner)
        }
        return primary()
    }

    private fun prefix(
        name: String,
        mark: Token,
        inner: Parsed,
    ): Parsed? {
        val depth = inner.depth + 1
        val end = inner.spans.span.end
        if (!fits(depth)) return tooDeep(mark.start, end)
        return Parsed(Expr.Call(name, listOf(inner.expr)), ExprSpans(Span(mark.start, end), span(mark), listOf(inner.spans)), depth)
    }

    private fun leaf(
        expr: Expr,
        start: Int,
        end: Int,
    ): Parsed = Parsed(expr, ExprSpans(Span(start, end), null, emptyList()), 1)

    private fun leaf(
        expr: Expr,
        token: Token,
    ): Parsed {
        advance()
        return leaf(expr, token.start, token.end)
    }

    /** The value of a number token, negated when a minus stands in front of it. */
    private fun number(
        token: Token,
        isNegative: Boolean,
    ): PileValue? {
        if (token.kind == TokenKind.Fractional) {
            val value = token.value as Double
            return PileValue.Float(if (isNegative) -value else value)
        }
        val value =
            (if (isNegative) "-${token.text}" else token.text).toLongOrNull()
                ?: return fail("syntax_error", "A whole number that does not fit in 64 bits", WHOLE_NUMBER_HINT, token.start, token.end)
        return PileValue.Int(value)
    }

    private fun primary(): Parsed? {
        val token = current
        return when (token.kind) {
            TokenKind.Whole, TokenKind.Fractional -> {
                val value = number(token, isNegative = false) ?: return null
                leaf(Expr.Literal(value), token)
            }

            TokenKind.Text -> {
                leaf(Expr.Literal(PileValue.Text(token.text)), token)
            }

            TokenKind.Time -> {
                leaf(Expr.Literal(PileValue.Time(token.value as Instant)), token)
            }

            TokenKind.LocalTime -> {
                leaf(token.value as Expr.LocalTime, token)
            }

            TokenKind.Duration -> {
                leaf(token.value as Expr.Duration, token)
            }

            TokenKind.Parameter -> {
                leaf(Expr.Param(token.text), token)
            }

            TokenKind.LeftParenthesis -> {
                parenthesised()
            }

            TokenKind.LeftBracket -> {
                list()
            }

            TokenKind.QuotedName -> {
                path()
            }

            TokenKind.Identifier -> {
                word()
            }

            else -> {
                unexpected("Expected a value, a field or a function.")
            }
        }
    }

    private fun parenthesised(): Parsed? {
        val open = current
        if (!enter(open)) return null
        advance()
        val inner = expression() ?: return null
        if (current.kind == TokenKind.Comma && open === parenthesisAfterIn) return unexpected(LIST_IN_BRACKETS_HINT)
        if (current.kind != TokenKind.RightParenthesis) return afterOperand("Expected ')'.")
        val close = current
        advance()
        leave()
        // Parentheses are no level of the expression: they only say how it groups. A field or a parameter has no name of its
        // own in the spans, and what is wrong with it stands where it stands, and not at the parenthesis.
        val name = inner.spans.name ?: inner.spans.span
        return Parsed(inner.expr, ExprSpans(Span(open.start, close.end), name, inner.spans.children), inner.depth)
    }

    /** A word where an operand starts: `true`, `false` or `null`, the name of a function, or the start of a path. */
    private fun word(): Parsed? {
        val token = current
        when (token.text.lowercase()) {
            "true" -> return leaf(Expr.Literal(PileValue.Bool(true)), token)
            "false" -> return leaf(Expr.Literal(PileValue.Bool(false)), token)
            "null" -> return leaf(Expr.Literal(PileValue.Null), token)
        }
        if (peek().kind != TokenKind.LeftParenthesis) return path()
        val operator = QueryOperators.wordIgnoringCase(token.text)
        if (operator != null) {
            advance()
            return unexpected("'$operator' is written between its operands: a $operator b.")
        }
        val name = QueryFunctions.findIgnoringCase(token.text)?.name ?: token.text
        advance()
        val arguments = arguments() ?: return null
        val depth = 1 + arguments.deepest
        if (!fits(depth)) return tooDeep(token.start, arguments.end)
        return Parsed(Expr.Call(name, arguments.exprs), ExprSpans(Span(token.start, arguments.end), span(token), arguments.spans), depth)
    }

    /** `"(" [ expr { "," expr } ] ")"`, with the opening parenthesis as the current token. */
    private fun arguments(): Arguments? {
        val open = current
        advance()
        if (current.kind == TokenKind.RightParenthesis) {
            val close = current
            advance()
            return Arguments(emptyList(), emptyList(), 0, close.end)
        }
        if (current.kind == TokenKind.Star) return unexpected(NO_STAR_HINT)
        if (!enter(open)) return null
        val exprs = ArrayList<Expr>()
        val spans = ArrayList<ExprSpans>()
        var deepest = 0
        while (true) {
            val argument = expression() ?: return null
            exprs += argument.expr
            spans += argument.spans
            deepest = maxOf(deepest, argument.depth)
            if (current.kind == TokenKind.RightParenthesis) break
            if (current.kind != TokenKind.Comma) return afterOperand("Expected ',' or ')'.")
            advance()
            if (current.kind == TokenKind.RightParenthesis) return unexpected("Expected another argument.")
        }
        val close = current
        advance()
        leave()
        return Arguments(exprs, spans, deepest, close.end)
    }

    /** `name { "." name | "[" whole "]" | "[" text "]" }`. */
    private fun path(): Parsed? {
        val first = current
        val steps = ArrayList<PathStep>()
        steps += PathStep.Name(first.text)
        var end = first.end
        advance()
        while (true) {
            if (current.kind == TokenKind.Dot) {
                advance()
                if (!isName(current)) return unexpected("Expected a field name.")
                steps += PathStep.Name(current.text)
            } else if (current.kind == TokenKind.LeftBracket) {
                advance()
                when (current.kind) {
                    TokenKind.Whole -> {
                        val index =
                            current.text.toIntOrNull()
                                ?: return fail("syntax_error", "A position in a list that is too large", null, current.start, current.end)
                        steps += PathStep.Index(index)
                    }

                    TokenKind.Text -> {
                        steps += PathStep.Name(current.text)
                    }

                    TokenKind.Minus -> {
                        return unexpected("A position in a list counts from 0.")
                    }

                    else -> {
                        return unexpected("Expected a position such as [0], or a name such as [\"first name\"].")
                    }
                }
                advance()
                if (current.kind != TokenKind.RightBracket) return unexpected("Expected ']'.")
            } else {
                break
            }
            end = current.end
            advance()
        }
        return leaf(Expr.Field(steps), first.start, end)
    }

    /** A list literal: values that are written out, and lists of them. */
    private fun list(): Parsed? {
        val open = current
        val value = listValue() ?: return null
        return Parsed(Expr.Literal(value), ExprSpans(Span(open.start, listEnd), null, emptyList()), 1 + nestingDepth(value))
    }

    private fun listValue(): PileValue.List? {
        val open = current
        if (!enter(open)) return null
        advance()
        val items = ArrayList<PileValue>()
        if (current.kind != TokenKind.RightBracket) {
            while (true) {
                items += listItem() ?: return null
                if (current.kind == TokenKind.RightBracket) break
                if (current.kind != TokenKind.Comma) return unexpected("Expected ',' or ']'.")
                advance()
                if (current.kind == TokenKind.RightBracket) return unexpected("Expected another value.")
            }
        }
        // A literal is one level above its list, so a list too deep for a literal is never built.
        val depth = 1 + (items.maxOfOrNull { nestingDepth(it) } ?: 0)
        if (!fits(1 + depth)) return tooDeep(open.start, current.end)
        listEnd = current.end
        advance()
        leave()
        return PileValue.List(items)
    }

    private fun listItem(): PileValue? {
        val token = current
        val value: PileValue =
            when (token.kind) {
                TokenKind.Whole, TokenKind.Fractional -> {
                    number(token, isNegative = false) ?: return null
                }

                TokenKind.Minus -> {
                    advance()
                    if (current.kind != TokenKind.Whole && current.kind != TokenKind.Fractional) return unexpected(LIST_HINT)
                    number(current, isNegative = true) ?: return null
                }

                TokenKind.Text -> {
                    PileValue.Text(token.text)
                }

                TokenKind.Time -> {
                    PileValue.Time(token.value as Instant)
                }

                TokenKind.LocalTime -> {
                    return unexpected("In a list a time has Z or an offset: @2026-11-22T00:00:00Z.")
                }

                TokenKind.LeftBracket -> {
                    return listValue()
                }

                TokenKind.End -> {
                    return unexpected("Expected a value or ']'.")
                }

                TokenKind.Identifier -> {
                    when (token.text.lowercase()) {
                        "true" -> PileValue.Bool(true)
                        "false" -> PileValue.Bool(false)
                        "null" -> PileValue.Null
                        else -> return unexpected(LIST_HINT)
                    }
                }

                else -> {
                    return unexpected(LIST_HINT)
                }
            }
        advance()
        return value
    }
}
