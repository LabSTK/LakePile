package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.Aggregate
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.Named
import dev.labstk.lakepile.NullsPosition
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.SortDirection
import dev.labstk.lakepile.SortKey
import dev.labstk.lakepile.Stage
import kotlin.random.Random

/** Names as a query can hold them: plain ones, every word of the language, and ones that need quoting. */
private val NAMES =
    listOf(
        "a",
        "b",
        "activity",
        "route",
        "name",
        "_id",
        "_createdAt",
        "_data",
        "data",
        "true",
        "False",
        "null",
        "not",
        "NOT",
        "and",
        "or",
        "in",
        "like",
        "contains",
        "by",
        "asc",
        "desc",
        "nulls",
        "first",
        "last",
        "offset",
        "set",
        "from",
        "where",
        "sort",
        "limit",
        "count",
        "literal1",
        "x1",
        "my field",
        "",
        " ",
        "a.b",
        "a`b",
        "quote\"s",
        "back\\slash",
        "line\nbreak",
        "tab\there",
        "\u0001",
        "\u007F",
        "\u2028",
        "\u202E",
        "żółć",
        "日本語",
        "😀",
        "1a",
        "a-b",
        "@time",
        ":p",
        "//",
    )

private val PARAMETER_NAMES = listOf("p", "activity", "literal1", "literal2", "literal3", "literal10", "Literal1", "_x", "x1")

/** Functions the language has, and names it does not know. None is a word of the language. */
private val FUNCTION_NAMES =
    listOf(
        "lower",
        "len",
        "coalesce",
        "if",
        "now",
        "bucket",
        "exists",
        "typeOf",
        "count",
        "sum",
        "foo",
        "myFunction",
        "_f",
        "x1",
        "where",
        "by",
    )

private val AGGREGATE_NAMES =
    listOf("count", "sum", "avg", "min", "max", "countDistinct", "first", "last", "argMax", "lower", "median", "by")

private val BINARY_OPERATORS =
    listOf(
        "or",
        "and",
        "==",
        "!=",
        "<",
        "<=",
        ">",
        ">=",
        "=~",
        "in",
        "contains",
        "startsWith",
        "endsWith",
        "like",
        "containsCaseSensitive",
        "startsWithCaseSensitive",
        "endsWithCaseSensitive",
        "likeCaseSensitive",
        "+",
        "-",
        "*",
        "/",
        "%",
    )

private val SOURCES =
    listOf("events", "workouts", "t", "from", "where", "events-2026.archive", "my events", "", "a`b", "żółć", "_cache", "TRUE")

private val TIME_ZONES = listOf("UTC", "Europe/Warsaw", "America/New_York", "+02:00", "", "no such zone", "with \"quotes\"", "line\nbreak")

private val AMOUNTS = listOf(0L, 1L, 7L, 12L, 90L, Long.MAX_VALUE)

private fun <T> Random.oneOf(items: List<T>): T = items[nextInt(items.size)]

/**
 * Any query that can be made: every kind of stage and expression, names that need quoting,
 * every word of the language used as a name, values of every kind a literal can hold. It need
 * not make sense: a function may not exist, or get the wrong number of arguments. Its
 * expressions are nested at most a handful of levels deep.
 */
public fun Random.nextQuery(): Query =
    Query(
        from = if (nextInt(5) == 0) null else oneOf(SOURCES),
        stages = List(nextInt(6)) { nextStage() },
        timeZone = if (nextInt(4) == 0) oneOf(TIME_ZONES) else null,
    )

private fun Random.nextStage(): Stage =
    when (nextInt(9)) {
        0, 1, 2 -> {
            Stage.Where(nextExpr())
        }

        3 -> {
            Stage.Extend(List(1 + nextInt(3)) { Named(oneOf(NAMES), nextExpr()) })
        }

        4 -> {
            Stage.Project(List(1 + nextInt(3)) { nextColumn() })
        }

        5 -> {
            Stage.Distinct(List(1 + nextInt(3)) { nextColumn() })
        }

        6 -> {
            Stage.Summarize(
                List(1 + nextInt(3)) { Aggregate(nextName(), oneOf(AGGREGATE_NAMES), List(nextInt(3)) { nextExpr(2) }) },
                List(nextInt(3)) { nextColumn() },
            )
        }

        7 -> {
            Stage.Sort(
                List(1 + nextInt(3)) {
                    SortKey(
                        nextExpr(2),
                        if (nextBoolean()) SortDirection.Ascending else SortDirection.Descending,
                        when (nextInt(3)) {
                            0 -> NullsPosition.First
                            1 -> NullsPosition.Last
                            else -> null
                        },
                    )
                },
            )
        }

        else -> {
            Stage.Limit(oneOf(AMOUNTS), if (nextBoolean()) 0 else oneOf(AMOUNTS))
        }
    }

private fun Random.nextName(): String? = if (nextBoolean()) oneOf(NAMES) else null

private fun Random.nextColumn(): Named = Named(nextName(), nextExpr(2))

/** Any expression, nested at most [depth] levels below it. */
public fun Random.nextExpr(depth: Int = 3): Expr =
    when (nextInt(if (depth > 0) 12 else 6)) {
        0, 1 -> Expr.Field(nextPath())
        2 -> Expr.Literal(nextLiteral())
        3 -> Expr.Param(oneOf(PARAMETER_NAMES))
        4 -> Expr.Duration(oneOf(AMOUNTS), oneOf(Expr.Duration.Unit.entries))
        5 -> nextLocalTime()
        6, 7, 8 -> Expr.Call(oneOf(BINARY_OPERATORS), listOf(nextExpr(depth - 1), nextExpr(depth - 1)))
        9 -> Expr.Call(if (nextBoolean()) "not" else "-", listOf(nextExpr(depth - 1)))
        else -> Expr.Call(oneOf(FUNCTION_NAMES), List(nextInt(4)) { nextExpr(depth - 1) })
    }

private fun Random.nextPath(): List<PathStep> {
    val steps = ArrayList<PathStep>()
    steps += PathStep.Name(oneOf(NAMES))
    repeat(nextInt(3)) {
        steps += if (nextInt(3) == 0) PathStep.Index(oneOf(listOf(0, 1, 12, Int.MAX_VALUE))) else PathStep.Name(oneOf(NAMES))
    }
    return steps
}

/** A value a literal can hold: a scalar, or a list of scalars and lists. */
private fun Random.nextLiteral(depth: Int = 2): PileValue =
    when (nextInt(if (depth > 0) 9 else 7)) {
        0 -> PileValue.Null
        1 -> PileValue.Bool(nextBoolean())
        2 -> PileValue.Int(nextWholeNumber())
        3 -> PileValue.Float(nextFraction())
        4, 5 -> PileValue.Text(nextText())
        6 -> PileValue.Time(nextTime())
        else -> PileValue.List(List(nextInt(4)) { nextLiteral(depth - 1) })
    }

private fun Random.nextLocalTime(): Expr.LocalTime {
    val year = oneOf(listOf(0, 1, 999, 1970, 2024, 2026, 9999))
    val month = 1 + nextInt(12)
    val day = if (year == 2024 && month == 2 && nextBoolean()) 29 else 1 + nextInt(28)
    return when (nextInt(3)) {
        0 -> Expr.LocalTime(year, month, day)
        1 -> Expr.LocalTime(year, month, day, nextInt(24), nextInt(60), nextInt(60))
        else -> Expr.LocalTime(year, month, day, nextInt(24), nextInt(60), nextInt(60), nextInt(1000))
    }
}

/**
 * This query with each parameter that [params] names replaced by its value, as a literal. It
 * undoes what printing a query does when it lifts its literals into parameters.
 */
public fun Query.withValues(params: QueryParams): Query = Query(from, stages.map { it.withValues(params) }, timeZone)

private fun Stage.withValues(params: QueryParams): Stage =
    when (this) {
        is Stage.Where -> {
            Stage.Where(condition.withValues(params))
        }

        is Stage.Extend -> {
            Stage.Extend(columns.map { Named(it.name, it.expr.withValues(params)) })
        }

        is Stage.Project -> {
            Stage.Project(columns.map { Named(it.name, it.expr.withValues(params)) })
        }

        is Stage.Distinct -> {
            Stage.Distinct(columns.map { Named(it.name, it.expr.withValues(params)) })
        }

        is Stage.Summarize -> {
            Stage.Summarize(
                aggregates.map { aggregate ->
                    Aggregate(aggregate.name, aggregate.function, aggregate.arguments.map { it.withValues(params) })
                },
                by.map { Named(it.name, it.expr.withValues(params)) },
            )
        }

        is Stage.Sort -> {
            Stage.Sort(keys.map { SortKey(it.expr.withValues(params), it.direction, it.nulls) })
        }

        is Stage.Limit -> {
            this
        }
    }

private fun Expr.withValues(params: QueryParams): Expr =
    when (this) {
        is Expr.Param -> params[name]?.let { Expr.Literal(it) } ?: this
        is Expr.Call -> Expr.Call(name, arguments.map { it.withValues(params) })
        else -> this
    }
