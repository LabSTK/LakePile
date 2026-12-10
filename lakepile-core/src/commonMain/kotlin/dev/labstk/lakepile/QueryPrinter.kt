package dev.labstk.lakepile

/**
 * A query as it travels: DamQL [text], and the [params] that belong to it.
 *
 * Printed the default way, the text holds no value of the query: each is a parameter.
 */
public data class DamqlText(
    /** The canonical text of the query. */
    val text: String,
    /** The values that were lifted out of the text, by the names the text uses for them. */
    val params: QueryParams,
)

/** An expression that is not an operator binds tighter than any operator. */
private const val LEVEL_PRIMARY = 8

private const val HEX = "0123456789abcdef"

/** The canonical text of [query]. See `docs/spec/damql.md`, "Printing". */
internal fun printQuery(
    query: Query,
    inlineLiterals: Boolean,
): DamqlText {
    val writer = DamqlWriter(inlineLiterals, if (inlineLiterals) emptySet() else parameterNames(query))
    writer.query(query)
    return writer.result()
}

/** [expr] as text with its values lifted out. For `toString`: the values themselves go nowhere. */
internal fun printed(expr: Expr): String {
    val names = HashSet<String>()
    collectParameterNames(expr, names)
    return DamqlWriter(inlineLiterals = false, names).also { it.expression(expr) }.result().text
}

/** [stage] as text with its values lifted out. */
internal fun printed(stage: Stage): String {
    val names = HashSet<String>()
    collectParameterNames(stage, names)
    return DamqlWriter(inlineLiterals = false, names).also { it.stage(stage) }.result().text
}

/** [aggregate] as text with its values lifted out. */
internal fun printed(aggregate: Aggregate): String {
    val names = HashSet<String>()
    for (argument in aggregate.arguments) collectParameterNames(argument, names)
    return DamqlWriter(inlineLiterals = false, names).also { it.aggregate(aggregate) }.result().text
}

/** [column] as text with its values lifted out: its name, when it has one, and its expression. */
internal fun printed(column: Named): String {
    val names = HashSet<String>()
    collectParameterNames(column.expr, names)
    return DamqlWriter(inlineLiterals = false, names).also { it.column(column) }.result().text
}

/**
 * [name] as the printer writes a name: as it is when it is an identifier, and in backticks
 * otherwise, with every character that could start a line or turn the text around as an escape.
 */
internal fun printedName(name: String): String =
    DamqlWriter(inlineLiterals = false, emptySet()).also { it.name(name, startsOperand = false) }.result().text

/** The names of the parameters that [query] uses. */
internal fun parameterNames(query: Query): Set<String> {
    val names = HashSet<String>()
    for (stage in query.stages) collectParameterNames(stage, names)
    return names
}

private fun collectParameterNames(
    stage: Stage,
    names: MutableSet<String>,
) {
    when (stage) {
        is Stage.Where -> {
            collectParameterNames(stage.condition, names)
        }

        is Stage.Extend -> {
            for (column in stage.columns) collectParameterNames(column.expr, names)
        }

        is Stage.Project -> {
            for (column in stage.columns) collectParameterNames(column.expr, names)
        }

        is Stage.Distinct -> {
            for (column in stage.columns) collectParameterNames(column.expr, names)
        }

        is Stage.Summarize -> {
            for (aggregate in stage.aggregates) {
                for (argument in aggregate.arguments) collectParameterNames(argument, names)
            }
            for (column in stage.by) collectParameterNames(column.expr, names)
        }

        is Stage.Sort -> {
            for (key in stage.keys) collectParameterNames(key.expr, names)
        }

        is Stage.Limit -> {}
    }
}

private fun collectParameterNames(
    expr: Expr,
    names: MutableSet<String>,
) {
    when (expr) {
        is Expr.Param -> {
            names.add(expr.name)
        }

        is Expr.Call -> {
            for (argument in expr.arguments) collectParameterNames(argument, names)
        }

        else -> {}
    }
}

/**
 * Writes a query, or a part of one, as canonical text. With [inlineLiterals] a literal is
 * written in place; without, it becomes a parameter whose name is none of [usedNames].
 */
internal class DamqlWriter(
    private val inlineLiterals: Boolean,
    private val usedNames: Set<String>,
) {
    private val text = StringBuilder()
    private val lifted = LinkedHashMap<String, PileValue>()
    private var lastNumber = 0

    fun result(): DamqlText = DamqlText(text.toString(), if (lifted.isEmpty()) QueryParams.Empty else QueryParams(lifted))

    fun query(query: Query) {
        var firstLine = true

        fun line() {
            if (!firstLine) text.append('\n')
            firstLine = false
        }
        val timeZone = query.timeZone
        if (timeZone != null) {
            line()
            text.append("set timeZone = ")
            quoted(timeZone, '"')
        }
        val from = query.from
        if (from != null) {
            line()
            text.append("from ")
            name(from, startsOperand = false)
        }
        for ((index, stage) in query.stages.withIndex()) {
            line()
            if (from != null || index > 0) text.append("| ")
            stage(stage)
        }
    }

    fun stage(stage: Stage) {
        when (stage) {
            is Stage.Where -> {
                text.append("where ")
                expression(stage.condition)
            }

            is Stage.Extend -> {
                text.append("extend ")
                columns(stage.columns)
            }

            is Stage.Project -> {
                text.append("project ")
                columns(stage.columns)
            }

            is Stage.Distinct -> {
                text.append("distinct ")
                columns(stage.columns)
            }

            is Stage.Summarize -> {
                text.append("summarize ")
                for ((index, aggregate) in stage.aggregates.withIndex()) {
                    if (index > 0) text.append(", ")
                    aggregate(aggregate)
                }
                if (stage.by.isNotEmpty()) {
                    text.append(" by ")
                    columns(stage.by)
                }
            }

            is Stage.Sort -> {
                text.append("sort ")
                for ((index, key) in stage.keys.withIndex()) {
                    if (index > 0) text.append(", ")
                    expression(key.expr)
                    text.append(if (key.direction == SortDirection.Ascending) " asc" else " desc")
                    when (key.nulls) {
                        NullsPosition.First -> {
                            text.append(" nulls first")
                        }

                        NullsPosition.Last -> {
                            text.append(" nulls last")
                        }

                        null -> {}
                    }
                }
            }

            is Stage.Limit -> {
                text.append("limit ").append(stage.count)
                if (stage.offset != 0L) text.append(" offset ").append(stage.offset)
            }
        }
    }

    fun aggregate(aggregate: Aggregate) {
        columnName(aggregate.name)
        text.append(aggregate.function)
        arguments(aggregate.arguments)
    }

    fun column(column: Named) {
        columnName(column.name)
        expression(column.expr)
    }

    private fun columns(columns: List<Named>) {
        for ((index, column) in columns.withIndex()) {
            if (index > 0) text.append(", ")
            column(column)
        }
    }

    private fun columnName(name: String?) {
        if (name == null) return
        name(name, startsOperand = false)
        text.append(" = ")
    }

    fun expression(expr: Expr) {
        when (expr) {
            is Expr.Literal -> literal(expr.value)
            is Expr.Field -> path(expr.path)
            is Expr.Param -> text.append(':').append(expr.name)
            is Expr.Call -> call(expr)
            is Expr.Duration -> text.append(expr.amount).append(expr.unit.symbol)
            is Expr.LocalTime -> localTime(expr)
        }
    }

    private fun call(call: Expr.Call) {
        val arguments = call.arguments
        when {
            QueryOperators.argumentCounts(call.name) == null -> {
                text.append(call.name)
                arguments(arguments)
            }

            arguments.size == 1 && call.name == QueryOperators.NOT -> {
                text.append("not ")
                operand(arguments[0], parentheses = level(arguments[0]) < QueryOperators.LEVEL_NOT)
            }

            arguments.size == 1 -> {
                text.append('-')
                // Around a number that is written in place, so that `-(5)` stays the operator and `-5` the literal.
                val isNumberInPlace = inlineLiterals && isNumber(arguments[0])
                operand(arguments[0], parentheses = level(arguments[0]) < QueryOperators.LEVEL_NEGATION || isNumberInPlace)
            }

            else -> {
                val own = level(call)
                val left = level(arguments[0])
                // A comparison does not chain, so one that stands under another is always in parentheses.
                operand(arguments[0], parentheses = left < own || (left == own && own == QueryOperators.LEVEL_COMPARISON))
                text.append(' ').append(call.name).append(' ')
                operand(arguments[1], parentheses = level(arguments[1]) <= own)
            }
        }
    }

    private fun operand(
        expr: Expr,
        parentheses: Boolean,
    ) {
        if (parentheses) text.append('(')
        expression(expr)
        if (parentheses) text.append(')')
    }

    private fun arguments(arguments: List<Expr>) {
        text.append('(')
        for ((index, argument) in arguments.withIndex()) {
            if (index > 0) text.append(", ")
            expression(argument)
        }
        text.append(')')
    }

    private fun level(expr: Expr): Int =
        if (expr is Expr.Call && QueryOperators.argumentCounts(expr.name) != null) {
            QueryOperators.level(expr.name, expr.arguments.size)
        } else {
            LEVEL_PRIMARY
        }

    private fun isNumber(expr: Expr): Boolean = expr is Expr.Literal && (expr.value is PileValue.Int || expr.value is PileValue.Float)

    private fun path(steps: List<PathStep>) {
        for ((index, step) in steps.withIndex()) {
            when (step) {
                is PathStep.Index -> {
                    text.append('[').append(step.index).append(']')
                }

                is PathStep.Name -> {
                    when {
                        index == 0 -> {
                            name(step.name, startsOperand = true)
                        }

                        isIdentifier(step.name) -> {
                            text.append('.').append(step.name)
                        }

                        else -> {
                            text.append('[')
                            quoted(step.name, '"')
                            text.append(']')
                        }
                    }
                }
            }
        }
    }

    /**
     * A name: as it is when it is an identifier, in backticks otherwise. Where an operand
     * starts, `true`, `false`, `null` and `not` would be read as words, so they are quoted too.
     */
    fun name(
        name: String,
        startsOperand: Boolean,
    ) {
        if (isIdentifier(name) && !(startsOperand && isOperandWord(name))) text.append(name) else quoted(name, '`')
    }

    private fun literal(value: PileValue) {
        if (inlineLiterals) {
            value(value)
            return
        }
        do {
            lastNumber++
        } while ("literal$lastNumber" in usedNames)
        lifted["literal$lastNumber"] = value
        text.append(":literal").append(lastNumber)
    }

    private fun value(value: PileValue) {
        when (value) {
            PileValue.Null -> {
                text.append("null")
            }

            is PileValue.Bool -> {
                text.append(if (value.value) "true" else "false")
            }

            is PileValue.Int -> {
                text.append(value.value)
            }

            is PileValue.Float -> {
                text.append(floatText(value.value))
            }

            is PileValue.Text -> {
                quoted(value.value, '"')
            }

            is PileValue.Time -> {
                text.append('@').append(formatTime(value.value))
            }

            is PileValue.List -> {
                text.append('[')
                for ((index, item) in value.items.withIndex()) {
                    if (index > 0) text.append(", ")
                    value(item)
                }
                text.append(']')
            }

            is PileValue.Object -> {
                // No literal holds an object: `Expr.Literal` refuses one.
                throw IllegalStateException("an object in a literal")
            }
        }
    }

    private fun localTime(time: Expr.LocalTime) {
        text.append('@')
        padded(time.year, 4)
        text.append('-')
        padded(time.month, 2)
        text.append('-')
        padded(time.day, 2)
        if (time.hour == 0 && time.minute == 0 && time.second == 0 && time.millisecond == 0) return
        text.append('T')
        padded(time.hour, 2)
        text.append(':')
        padded(time.minute, 2)
        text.append(':')
        padded(time.second, 2)
        if (time.millisecond != 0) {
            text.append('.')
            padded(time.millisecond, 3)
        }
    }

    private fun padded(
        number: Int,
        width: Int,
    ) {
        val digits = number.toString()
        repeat(width - digits.length) { text.append('0') }
        text.append(digits)
    }

    /**
     * [value] between two [quote]s. The quote and the backslash are escaped, and so is every
     * character that could start a new line or change the direction of the text around it, so
     * that what is printed stays on its line and reads as it is.
     */
    private fun quoted(
        value: String,
        quote: Char,
    ) {
        text.append(quote)
        var index = 0
        while (index < value.length) {
            val character = value[index]
            when {
                character == quote || character == '\\' -> {
                    text.append('\\').append(character)
                }

                character == '\n' -> {
                    text.append("\\n")
                }

                character == '\r' -> {
                    text.append("\\r")
                }

                character == '\t' -> {
                    text.append("\\t")
                }

                character.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate() -> {
                    text.append(character).append(value[index + 1])
                    index++
                }

                isSafeToPrint(character) -> {
                    text.append(character)
                }

                else -> {
                    val code = character.code
                    text.append("\\u")
                    text.append(HEX[code shr 12 and 0xF])
                    text.append(HEX[code shr 8 and 0xF])
                    text.append(HEX[code shr 4 and 0xF])
                    text.append(HEX[code and 0xF])
                }
            }
            index++
        }
        text.append(quote)
    }
}

/** Whether [name], in any letter case, is a word where an operand starts: `true`, `false`, `null`, `not`. */
internal fun isOperandWord(name: String): Boolean {
    val lowerCase = name.lowercase()
    return lowerCase in LITERAL_WORDS || lowerCase == QueryOperators.NOT
}
