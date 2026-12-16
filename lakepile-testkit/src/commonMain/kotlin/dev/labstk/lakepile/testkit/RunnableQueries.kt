package dev.labstk.lakepile.testkit

import dev.labstk.lakepile.Aggregate
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.Named
import dev.labstk.lakepile.NullsPosition
import dev.labstk.lakepile.PathStep
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.SortDirection
import dev.labstk.lakepile.SortKey
import dev.labstk.lakepile.Stage
import kotlin.random.Random
import kotlin.time.Instant

// Generators of queries that a lake runs, and of records for them to run on. The records have
// few field names and few different values, of every kind, so that a generated condition is
// true for some of them and false for others, and a generated sort has rows that are equal.

private val NUMBERS: List<PileValue> =
    listOf(
        PileValue.Int(-1),
        PileValue.Int(0),
        PileValue.Int(1),
        PileValue.Int(2),
        PileValue.Float(2.0),
        PileValue.Float(2.5),
        PileValue.Float(-0.0),
        PileValue.Int(10),
        PileValue.Int(Long.MAX_VALUE),
    )
private val TEXTS: List<PileValue> = listOf("", "a", "A", "ab", "Ab", "b", "z", "run", "a*b", "2").map { PileValue.Text(it) }
private val TIMES: List<PileValue> =
    listOf("2025-01-01T00:00:00Z", "2025-06-15T12:30:00Z", "2025-12-31T23:59:59.999Z").map { PileValue.Time(Instant.parse(it)) }
private val BOOLS: List<PileValue> = listOf(PileValue.Bool(true), PileValue.Bool(false))
private val LISTS: List<PileValue> =
    listOf(
        PileValue.List(emptyList()),
        PileValue.List(listOf(PileValue.Int(1), PileValue.Text("a"))),
        PileValue.List(listOf(PileValue.Float(2.0), PileValue.Null)),
    )
private val OBJECTS: List<PileValue> =
    listOf(
        PileValue.Object(mapOf("x" to PileValue.Int(1))),
        PileValue.Object(mapOf("x" to PileValue.Text("a"), "y" to PileValue.Null)),
        PileValue.Object(emptyMap()),
    )

/** The fields of the generated records. Each mostly holds one kind, and now and then another, a null, or is not there. */
private val FIELDS: List<Pair<String, List<PileValue>>> =
    listOf("n" to NUMBERS, "m" to NUMBERS, "s" to TEXTS, "t" to TIMES, "b" to BOOLS, "l" to LISTS, "o" to OBJECTS)

private val EVERY_VALUE: List<PileValue> = NUMBERS + TEXTS + TIMES + BOOLS + LISTS + OBJECTS + PileValue.Null

private val SCALARS: List<PileValue> = NUMBERS + TEXTS + TIMES + BOOLS + PileValue.Null

private fun <T> Random.oneOf(items: List<T>): T = items[nextInt(items.size)]

/** The content of a record for generated queries to run on. */
public fun Random.nextEventContent(): PileValue.Object {
    val fields = LinkedHashMap<String, PileValue>()
    for ((name, values) in FIELDS) {
        when (nextInt(10)) {
            0 -> {}

            1 -> {
                fields[name] = PileValue.Null
            }

            2 -> {
                fields[name] = oneOf(EVERY_VALUE)
            }

            else -> {
                fields[name] = oneOf(values)
            }
        }
    }
    return PileValue.Object(fields)
}

private val COMPARISONS = listOf("==", "!=", "<", "<=", ">", ">=", "=~", "contains", "startsWith", "endsWith", "like", "likeCaseSensitive")
private val ARITHMETIC = listOf("+", "-", "*", "/", "%")
private val FUNCTIONS_OF_ONE =
    listOf("lower", "upper", "trim", "len", "abs", "floor", "ceil", "round", "toInt", "toFloat", "time", "typeOf")
private val PATTERNS = listOf("a*", "*b", "?", "*", "a?", "A*b", "").map { PileValue.Text(it) }

private fun field(vararg names: String): Expr = Expr.Field(names.map { PathStep.Name(it) })

/** A value that a query reads from a row: a field, a step into one, or one of the names of a record. */
private fun Random.nextRead(): Expr =
    when (nextInt(12)) {
        0 -> field("_id")
        1 -> field("_createdAt")
        2 -> field("_ingestedAt")
        3 -> field("o", "x")
        4 -> Expr.Field(listOf(PathStep.Name("l"), PathStep.Index(nextInt(3))))
        5 -> field("absent")
        else -> field(oneOf(FIELDS).first)
    }

/** An expression a lake runs: it uses the functions of this version, and nothing of the calendar. */
public fun Random.nextRunnableExpr(depth: Int = 2): Expr =
    when (nextInt(if (depth > 0) 10 else 4)) {
        0, 1 -> {
            nextRead()
        }

        2 -> {
            Expr.Literal(oneOf(SCALARS))
        }

        3 -> {
            if (nextBoolean()) {
                Expr.Duration(
                    nextLong(0, 3),
                    oneOf(listOf(Expr.Duration.Unit.Seconds, Expr.Duration.Unit.Days)),
                )
            } else {
                Expr.Call("now", emptyList())
            }
        }

        4, 5 -> {
            Expr.Call(oneOf(ARITHMETIC), listOf(nextRunnableExpr(depth - 1), nextRunnableExpr(depth - 1)))
        }

        6 -> {
            // The argument of exists is something that can be missing: a text there is refused as a slip.
            if (nextInt(12) == 0) {
                Expr.Call("exists", listOf(nextRead()))
            } else {
                Expr.Call(oneOf(FUNCTIONS_OF_ONE), listOf(nextRunnableExpr(depth - 1)))
            }
        }

        7 -> {
            Expr.Call("if", listOf(nextRunnableCondition(depth - 1), nextRunnableExpr(depth - 1), nextRunnableExpr(depth - 1)))
        }

        8 -> {
            Expr.Call("concat", listOf(nextRunnableExpr(depth - 1), Expr.Literal(oneOf(TEXTS))))
        }

        else -> {
            Expr.Call("substr", listOf(nextRunnableExpr(depth - 1), Expr.Literal(PileValue.Int(nextLong(0, 3)))))
        }
    }

/** A condition a lake runs: comparisons of what a row holds with values, joined by `and`, `or` and `not`. */
public fun Random.nextRunnableCondition(depth: Int = 2): Expr =
    when (nextInt(if (depth > 0) 10 else 6)) {
        0, 1, 2 -> Expr.Call(oneOf(COMPARISONS.subList(0, 6)), listOf(nextRunnableExpr(depth), Expr.Literal(oneOf(SCALARS))))
        3 -> Expr.Call(oneOf(COMPARISONS), listOf(nextRead(), if (nextBoolean()) Expr.Literal(oneOf(PATTERNS)) else nextRead()))
        4 -> Expr.Call("in", listOf(nextRead(), Expr.Literal(PileValue.List(List(nextInt(4)) { oneOf(SCALARS) }))))
        5 -> if (nextBoolean()) Expr.Call("has", listOf(field("l"), Expr.Literal(oneOf(SCALARS)))) else nextRead()
        6, 7 -> Expr.Call("and", listOf(nextRunnableCondition(depth - 1), nextRunnableCondition(depth - 1)))
        8 -> Expr.Call("or", listOf(nextRunnableCondition(depth - 1), nextRunnableCondition(depth - 1)))
        else -> Expr.Call("not", listOf(nextRunnableCondition(depth - 1)))
    }

/** A key of a sort: mostly a field, so that rows are often equal in it. */
public fun Random.nextRunnableSortKey(): SortKey =
    SortKey(
        if (nextInt(4) == 0) nextRunnableExpr(1) else nextRead(),
        if (nextBoolean()) SortDirection.Ascending else SortDirection.Descending,
        when (nextInt(4)) {
            0 -> NullsPosition.First
            1 -> NullsPosition.Last
            else -> null
        },
    )

/** A `limit` with small numbers, so that it cuts into the few rows there are. */
public fun Random.nextRunnableLimit(): Stage.Limit = Stage.Limit(nextLong(0, 8), if (nextInt(3) == 0) nextLong(0, 4) else 0)

private fun Random.nextColumns(count: Int): List<Named> =
    List(count) {
        Named("c$it", if (nextBoolean()) nextRead() else nextRunnableExpr(1))
    }

private val AGGREGATES_OF_ONE = listOf("count", "sum", "avg", "min", "max", "countDistinct", "first", "last")

/** An aggregate named [name], over a value that a row has. */
public fun Random.nextRunnableAggregate(name: String): Aggregate =
    when (nextInt(10)) {
        0 -> Aggregate(name, "count", emptyList())
        1 -> Aggregate(name, if (nextBoolean()) "argMax" else "argMin", listOf(nextRead(), nextRead()))
        else -> Aggregate(name, oneOf(AGGREGATES_OF_ONE), listOf(nextRead()))
    }

/** A value that a `summarize` groups by: mostly a field with few different values. */
public fun Random.nextRunnableGroup(): Expr = if (nextInt(4) == 0) nextRead() else field(oneOf(listOf("n", "s", "b", "t")))

private fun Random.nextRunnableSummarize(): Stage =
    Stage.Summarize(
        List(1 + nextInt(3)) { nextRunnableAggregate("a$it") },
        List(nextInt(3)) { Named("g$it", nextRunnableGroup()) },
    )

private fun Random.nextRunnableStage(): Stage =
    when (nextInt(13)) {
        0, 1, 2 -> Stage.Where(nextRunnableCondition())
        3 -> Stage.Extend(nextColumns(1 + nextInt(2)))
        4 -> Stage.Project(nextColumns(1 + nextInt(3)) + Named("_id", field("_id")))
        5 -> Stage.Distinct(nextColumns(1 + nextInt(2)))
        6, 7 -> Stage.Sort(List(1 + nextInt(2)) { nextRunnableSortKey() })
        8 -> Stage.Sort(listOf(SortKey(field("_ingestedAt"), if (nextBoolean()) SortDirection.Ascending else SortDirection.Descending)))
        9 -> nextRunnableSummarize()
        else -> nextRunnableLimit()
    }

/**
 * A query on [collection] that a lake runs: stages of every kind this version runs, in any
 * order, with conditions on the fields of [nextEventContent]. A stage behind one that names its
 * columns reads those columns only: a lake refuses a query that reads any other.
 */
public fun Random.nextRunnableQuery(collection: String): Query {
    var columns: List<String>? = null
    val stages =
        List(nextInt(6)) {
            val known = columns?.toMutableList()
            val stage = nextRunnableStage().reading { field -> if (known == null) field else known(field, known) }
            columns = columnsAfter(stage, known)
            stage
        }
    return Query(collection, stages)
}

/** [field] when it is one of the columns [known], and else one of them, with the steps of [field] into it. */
private fun Random.known(
    field: Expr.Field,
    known: List<String>,
): Expr.Field =
    if ((field.path[0] as PathStep.Name).name in known) field else Expr.Field(listOf(PathStep.Name(oneOf(known))) + field.path.drop(1))

/** The columns that rows have behind [stage] when they had [before] in front of it; `null` for rows that are still records. */
private fun columnsAfter(
    stage: Stage,
    before: List<String>?,
): List<String>? =
    when (stage) {
        is Stage.Project -> stage.columns.map { it.name!! }
        is Stage.Distinct -> stage.columns.map { it.name!! }
        is Stage.Summarize -> stage.by.map { it.name!! } + stage.aggregates.map { it.name!! }
        is Stage.Extend -> before?.let { (it + stage.columns.map { column -> column.name!! }).distinct() }
        else -> before
    }

/** This stage with every field it reads put through [change]. */
private fun Stage.reading(change: (Expr.Field) -> Expr.Field): Stage {
    fun Expr.changed(): Expr =
        when (this) {
            is Expr.Field -> change(this)
            is Expr.Call -> Expr.Call(name, arguments.map { it.changed() })
            else -> this
        }

    fun List<Named>.changed(): List<Named> = map { Named(it.name, it.expr.changed()) }
    return when (this) {
        is Stage.Where -> {
            Stage.Where(condition.changed())
        }

        is Stage.Extend -> {
            Stage.Extend(columns.changed())
        }

        is Stage.Project -> {
            Stage.Project(columns.changed())
        }

        is Stage.Distinct -> {
            Stage.Distinct(columns.changed())
        }

        is Stage.Sort -> {
            Stage.Sort(keys.map { SortKey(it.expr.changed(), it.direction, it.nulls) })
        }

        is Stage.Summarize -> {
            Stage.Summarize(
                aggregates.map {
                    Aggregate(
                        it.name,
                        it.function,
                        it.arguments.map { argument ->
                            argument.changed()
                        },
                    )
                },
                by.changed(),
            )
        }

        is Stage.Limit -> {
            this
        }
    }
}
