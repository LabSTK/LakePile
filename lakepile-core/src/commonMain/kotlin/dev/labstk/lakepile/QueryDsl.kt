@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile

/** Marks the builders of a query, so that a block does not reach into the builder around it. */
@DslMarker
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class QueryDsl

/**
 * Builds a query that reads the collection [from], stage by stage:
 *
 * `query("workouts") { where { field("activity") eq "run" }; sortByDesc(createdAt); limit(12) }`
 *
 * Each call in the block adds one stage, in the order of the calls. The result is the same
 * [Query] that reading the DamQL text of it gives.
 *
 * A condition goes into `where { }`. One that is written straight into the block, or into the block
 * of another stage without becoming a part of it, would be left out of the query, so it is refused
 * with `invalid_query`.
 */
@Throws(LakePileException::class)
public fun query(
    from: String,
    block: QueryBuilder.() -> Unit,
): Query = QueryBuilder(from).apply(block).build()

/**
 * What can be written where an expression is built: fields, parameters, values, operators and
 * the functions of DamQL.
 *
 * Wherever a function here takes a value, it takes an [Expr] or anything [PileValue.of]
 * accepts, which becomes a literal: `field("activity") eq "run"`. A literal never becomes part
 * of the text of a query: it travels as a parameter.
 *
 * The comparisons and `and`/`or` are infix functions and bind alike, so each side of an `and`
 * or `or` goes in parentheses: `(field("a") eq 1) and (field("b") gt 2)`. Without them Kotlin
 * would compare the result of the `and`, which is another query; that is refused with
 * `invalid_query` when the query is built. Comparisons do not chain either:
 * `field("a") gte 1 lte 10` is refused in the same way.
 *
 * A block that gives a condition gives its last line, as every block in Kotlin does. A condition
 * on a line of its own in front of it would be left out of the query, so it is refused with
 * `invalid_query`: join the lines with `and`.
 */
@QueryDsl
public open class ExprScope internal constructor() {
    /** The conditions that were built in this scope and went into no other expression yet. */
    private val openConditions = ArrayList<Expr>()

    /**
     * The field [name] of the row, or a field inside it when [more] names follow:
     * `field("route", "name")` is `route.name`. A name is taken as it is: a dot in it is part of
     * the name, not a step.
     */
    public fun field(
        name: String,
        vararg more: String,
    ): Expr.Field = Expr.Field(listOf(PathStep.Name(name)) + more.map { PathStep.Name(it) })

    /** The field [name] inside this one: `field("route")["name"]` is `route.name`. */
    public operator fun Expr.Field.get(name: String): Expr.Field = Expr.Field(path + PathStep.Name(name))

    /** The item at [index] of the list in this field, counted from 0: `field("tags")[0]`. */
    public operator fun Expr.Field.get(index: Int): Expr.Field = Expr.Field(path + PathStep.Index(index))

    /** When the data of the record was made: `_createdAt`. */
    public val createdAt: Expr.Field get() = field("_createdAt")

    /** When this lake first stored the record: `_ingestedAt`. */
    public val ingestedAt: Expr.Field get() = field("_ingestedAt")

    /** When this version of the record was written: `_updatedAt`. */
    public val updatedAt: Expr.Field get() = field("_updatedAt")

    /** The parameter [name]: a value that is given when the query runs. Written `:name` in text. */
    public fun param(name: String): Expr.Param = Expr.Param(name)

    /**
     * [value] as an expression: an [Expr] as it is, anything else as a literal. It is needed
     * only where a value stands first: `literal(5) lt field("a")`.
     */
    public fun literal(value: Any?): Expr = toExpr(value)

    /** Midnight of a day in the query's time zone: `@2026-11-22`. */
    public fun date(
        year: Int,
        month: Int,
        day: Int,
    ): Expr.LocalTime = Expr.LocalTime(year, month, day)

    /** A date and a time of day in the query's time zone: `@2026-11-22T10:00:00`. For a point in time, pass an `Instant`. */
    public fun localTime(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0,
        millisecond: Int = 0,
    ): Expr.LocalTime = Expr.LocalTime(year, month, day, hour, minute, second, millisecond)

    /** This many seconds: `90s`. */
    public val Int.seconds: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Seconds)

    /** This many minutes: `15m`. */
    public val Int.minutes: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Minutes)

    /** This many hours: `12h`. */
    public val Int.hours: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Hours)

    /** This many days: `7d`. */
    public val Int.days: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Days)

    /** This many weeks: `2w`. */
    public val Int.weeks: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Weeks)

    /** This many months of the calendar: `1mo`. */
    public val Int.months: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Months)

    /** This many years of the calendar: `1y`. */
    public val Int.years: Expr.Duration get() = Expr.Duration(toLong(), Expr.Duration.Unit.Years)

    /** `==`: equal. */
    public infix fun Expr.eq(other: Any?): Expr = binary("==", this, other)

    /** `!=`: not equal. */
    public infix fun Expr.ne(other: Any?): Expr = binary("!=", this, other)

    /** `>`: greater than. */
    public infix fun Expr.gt(other: Any?): Expr = binary(">", this, other)

    /** `>=`: greater than or equal. */
    public infix fun Expr.gte(other: Any?): Expr = binary(">=", this, other)

    /** `<`: less than. */
    public infix fun Expr.lt(other: Any?): Expr = binary("<", this, other)

    /** `<=`: less than or equal. */
    public infix fun Expr.lte(other: Any?): Expr = binary("<=", this, other)

    /** `=~`: equal as text, whatever the letter case. */
    public infix fun Expr.equalsIgnoreCase(other: Any?): Expr = binary("=~", this, other)

    /** `in`: is one of the items of a list: `field("type") isIn listOf("run", "bike")`. */
    public infix fun Expr.isIn(list: Any?): Expr = binary("in", this, list)

    /** `contains`: holds this text, whatever the letter case. */
    public infix fun Expr.contains(text: Any?): Expr = binary("contains", this, text)

    /** `startsWith`: starts with this text, whatever the letter case. */
    public infix fun Expr.startsWith(text: Any?): Expr = binary("startsWith", this, text)

    /** `endsWith`: ends with this text, whatever the letter case. */
    public infix fun Expr.endsWith(text: Any?): Expr = binary("endsWith", this, text)

    /** `like`: fits a pattern in which `*` is any run of characters and `?` is one, whatever the letter case. */
    public infix fun Expr.like(pattern: Any?): Expr = binary("like", this, pattern)

    /** `containsCaseSensitive`: holds this text, in this letter case. */
    public infix fun Expr.containsCaseSensitive(text: Any?): Expr = binary("containsCaseSensitive", this, text)

    /** `startsWithCaseSensitive`: starts with this text, in this letter case. */
    public infix fun Expr.startsWithCaseSensitive(text: Any?): Expr = binary("startsWithCaseSensitive", this, text)

    /** `endsWithCaseSensitive`: ends with this text, in this letter case. */
    public infix fun Expr.endsWithCaseSensitive(text: Any?): Expr = binary("endsWithCaseSensitive", this, text)

    /** `likeCaseSensitive`: fits a pattern of `*` and `?`, in this letter case. */
    public infix fun Expr.likeCaseSensitive(pattern: Any?): Expr = binary("likeCaseSensitive", this, pattern)

    /** `and`: both are true. */
    public infix fun Expr.and(other: Expr): Expr = binary("and", this, other)

    /** `or`: at least one is true. */
    public infix fun Expr.or(other: Expr): Expr = binary("or", this, other)

    /** `not`: true when [condition] is not. */
    public fun not(condition: Expr): Expr = built("not", listOf(condition))

    /** `+`. */
    public operator fun Expr.plus(other: Any?): Expr = binary("+", this, other)

    /** `-`. */
    public operator fun Expr.minus(other: Any?): Expr = binary("-", this, other)

    /** `*`. */
    public operator fun Expr.times(other: Any?): Expr = binary("*", this, other)

    /** `/`. Dividing two whole numbers gives a fractional one. */
    public operator fun Expr.div(other: Any?): Expr = binary("/", this, other)

    /** `%`: the remainder. */
    public operator fun Expr.rem(other: Any?): Expr = binary("%", this, other)

    /** `-` in front of an expression. */
    public operator fun Expr.unaryMinus(): Expr = built("-", listOf(this))

    /**
     * The function [name] with these [arguments], for a function that has no builder of its own
     * here. Whether it exists is found when the query is checked.
     */
    public fun call(
        name: String,
        vararg arguments: Any?,
    ): Expr = built(name, arguments.map { toExpr(it) })

    /** `exists(x)`: whether the field is there, also when it holds null. */
    public fun exists(value: Any?): Expr = call("exists", value)

    /** `if(condition, then, otherwise)`: [then] when the condition is true, [otherwise] when it is not. */
    public fun ifElse(
        condition: Any?,
        then: Any?,
        otherwise: Any?,
    ): Expr = call("if", condition, then, otherwise)

    /** `lower(text)`: the text in lower case. */
    public fun lower(text: Any?): Expr = call("lower", text)

    /** `upper(text)`: the text in upper case. */
    public fun upper(text: Any?): Expr = call("upper", text)

    /** `trim(text)`: the text without the space at its ends. */
    public fun trim(text: Any?): Expr = call("trim", text)

    /** `len(x)`: the length of a text or of a list. */
    public fun len(value: Any?): Expr = call("len", value)

    /** `concat(a, b, …)`: the texts joined into one. */
    public fun concat(
        first: Any?,
        second: Any?,
        vararg more: Any?,
    ): Expr = call("concat", first, second, *more)

    /** `substr(text, start)`: the text from [start] on. */
    public fun substr(
        text: Any?,
        start: Any?,
    ): Expr = call("substr", text, start)

    /** `substr(text, start, length)`: [length] characters of the text from [start] on. */
    public fun substr(
        text: Any?,
        start: Any?,
        length: Any?,
    ): Expr = call("substr", text, start, length)

    /** `abs(x)`: the number without its sign. */
    public fun abs(number: Any?): Expr = call("abs", number)

    /** `round(x)`: the nearest whole number. */
    public fun round(number: Any?): Expr = call("round", number)

    /** `round(x, digits)`: the number rounded to this many digits after the point. */
    public fun round(
        number: Any?,
        digits: Any?,
    ): Expr = call("round", number, digits)

    /** `floor(x)`: the largest whole number that is not greater. */
    public fun floor(number: Any?): Expr = call("floor", number)

    /** `ceil(x)`: the smallest whole number that is not less. */
    public fun ceil(number: Any?): Expr = call("ceil", number)

    /** `toInt(x)`: the value as a whole number. */
    public fun toInt(value: Any?): Expr = call("toInt", value)

    /** `toFloat(x)`: the value as a fractional number. */
    public fun toFloat(value: Any?): Expr = call("toFloat", value)

    /** `now()`: the moment the query runs. Every row sees the same one. */
    public fun now(): Expr = call("now")

    /**
     * `time(x)`: a text or a number of milliseconds as a time. A text is in the full form, with `Z`
     * or an offset: `time("2026-12-01T00:00:00Z")`. Any other, `"2026-12-01"` for one, gives null.
     * For a day, write [date].
     */
    public fun time(value: Any?): Expr = call("time", value)

    /**
     * `bucket(time, unit)`: the start of the window of time that the time lies in:
     * `bucket(createdAt, 1.weeks)`. Seconds, minutes and hours can be several (`15.minutes`); a
     * day, a week, a month and a year come one at a time, in the query's time zone.
     */
    public fun bucket(
        time: Any?,
        unit: Expr.Duration,
    ): Expr = call("bucket", time, unit)

    /** `year(time)`: the year of a time, in the query's time zone. */
    public fun year(time: Any?): Expr = call("year", time)

    /** `month(time)`: the month of a time, 1 to 12, in the query's time zone. */
    public fun month(time: Any?): Expr = call("month", time)

    /** `day(time)`: the day of the month of a time, 1 to 31, in the query's time zone. */
    public fun day(time: Any?): Expr = call("day", time)

    /** `weekday(time)`: the day of the week of a time, 1 for Monday to 7 for Sunday, in the query's time zone. */
    public fun weekday(time: Any?): Expr = call("weekday", time)

    /** `hour(time)`: the hour of a time, 0 to 23, in the query's time zone. */
    public fun hour(time: Any?): Expr = call("hour", time)

    /** `has(list, value)`: whether the list holds the value. */
    public fun has(
        list: Any?,
        value: Any?,
    ): Expr = call("has", list, value)

    /** `typeOf(x)`: the kind of the value, as a text. */
    public fun typeOf(value: Any?): Expr = call("typeOf", value)

    private fun binary(
        name: String,
        left: Expr,
        right: Any?,
    ): Expr {
        if (left is Expr.Call && name in QueryOperators.comparators) checkNotACondition(left)
        return built(name, listOf(left, toExpr(right)))
    }

    /**
     * Refuses [left] as the left-hand side of a comparison when it is what a slip builds. To Kotlin
     * `a eq 1 and b gt 2` without parentheses is ((a eq 1) and b) gt 2, and `a ne 1 ne 2` is
     * (a ne 1) ne 2: queries that mean something else, and with `ne` ones that are true for every
     * row. So they are not built.
     */
    private fun checkNotACondition(left: Expr.Call) {
        val hint =
            when (left.name) {
                QueryOperators.AND, QueryOperators.OR -> {
                    "Put each side of and and or in parentheses: (field(\"a\") eq 1) and (field(\"b\") gt 2)."
                }

                in QueryOperators.comparators -> {
                    "Comparisons do not chain. Write each one whole and join them: (field(\"a\") gte 1) and (field(\"a\") lte 10)."
                }

                else -> {
                    return
                }
            }
        throw LakePileException.InvalidQuery(
            "A comparison is made of the result of '${left.name}'.",
            "$hint To compare a condition on purpose, write it on the right-hand side.",
        )
    }

    /** A call made in this scope. It takes up the conditions among its [arguments], and is remembered when it is one itself. */
    private fun built(
        name: String,
        arguments: List<Expr>,
    ): Expr {
        val call = Expr.Call(name, arguments)
        for (argument in arguments) {
            val index = openConditions.indexOfLast { it === argument }
            if (index >= 0) openConditions.removeAt(index)
        }
        if (name in NAMES_OF_CONDITIONS) openConditions += call
        return call
    }

    /**
     * Fails with `invalid_query` when a condition was built in this scope and is no part of
     * [result]: the block that gave [result] would leave it out without a word.
     */
    internal fun checkEveryConditionIsPartOf(result: Expr) {
        val leftOut = conditionLeftOutOf(listOf(result)) ?: return
        throw LakePileException.InvalidQuery(
            "A condition in the block is no part of its result: ${printable(leftOut.toString())}.",
            "A block gives its last line. Join the lines with and: (field(\"a\") eq 1) and (field(\"b\") gt 2). " +
                "A condition that only one branch of an if uses is built inside that branch.",
        )
    }

    /**
     * Fails with `invalid_query` when a condition was built in this scope and is no part of [used],
     * the expressions that went into the query: it would be left out without a word.
     */
    internal fun checkEveryConditionWentInto(used: List<Expr>) {
        val leftOut = conditionLeftOutOf(used) ?: return
        throw LakePileException.InvalidQuery(
            "A condition was written outside where { … } and is no part of the query: ${printable(leftOut.toString())}.",
            "Write it inside: where { field(\"a\") eq 1 }. A column needs a name: \"same\" to (field(\"a\") eq 1). " +
                "A condition that only one branch of an if uses is built inside that branch.",
        )
    }

    /**
     * The first condition that was built in this scope and is no part of [used], or null. One that
     * is still open here can be in [used] as it is, in a part that was made by hand, or in what the
     * block of a stage inside this one built with it.
     */
    private fun conditionLeftOutOf(used: List<Expr>): Expr? {
        val leftOut = ArrayList(openConditions)
        val toVisit = ArrayDeque(used)
        while (leftOut.isNotEmpty()) {
            val expr = toVisit.removeFirstOrNull() ?: break
            if (expr !is Expr.Call) continue
            val index = leftOut.indexOfFirst { it === expr }
            if (index >= 0) leftOut.removeAt(index)
            toVisit += expr.arguments
        }
        return leftOut.firstOrNull()
    }

    internal fun toExpr(value: Any?): Expr =
        when (value) {
            is Expr -> {
                value
            }

            is AggregateCall -> {
                throw LakePileException.InvalidQuery(
                    "An aggregate cannot stand inside an expression.",
                    "Give the aggregate a column of its own in summarize, and compute with that column in a later stage.",
                )
            }

            else -> {
                Expr.Literal(PileValue.of(value))
            }
        }
}

/** What gives true or false, and stands for nothing on a line of its own. */
private val NAMES_OF_CONDITIONS: Set<String> =
    (QueryOperators.comparators + listOf(QueryOperators.AND, QueryOperators.OR, QueryOperators.NOT, "exists", "has")).toSet()

/**
 * The condition that [block] gives. Every block that gives one is run here: it fails with
 * `invalid_query` when it built a condition that is no part of what it gives.
 */
internal fun conditionOf(block: ExprScope.() -> Expr): Expr {
    val scope = ExprScope()
    return scope.block().also(scope::checkEveryConditionIsPartOf)
}

/** What this stage works out or looks at: its condition, its columns, its groups and arguments, or its keys. */
private val Stage.expressions: List<Expr>
    get() =
        when (this) {
            is Stage.Where -> listOf(condition)
            is Stage.Extend -> columns.map { it.expr }
            is Stage.Project -> columns.map { it.expr }
            is Stage.Distinct -> columns.map { it.expr }
            is Stage.Summarize -> aggregates.flatMap { it.arguments } + by.map { it.expr }
            is Stage.Sort -> keys.map { it.expr }
            is Stage.Limit -> emptyList()
        }

/** Collects the stages of a [query]. Each call adds one stage. */
@QueryDsl
public class QueryBuilder internal constructor(
    private val from: String?,
) : ExprScope() {
    private val stages = ArrayList<Stage>()

    /**
     * The time zone of the query, such as `"Europe/Warsaw"`: where its days, weeks and months
     * begin, and what a date without a zone means. Default `null`, which is UTC.
     */
    public var timeZone: String? = null

    /**
     * Adds a `where` stage: keeps the rows for which the [condition] is true. The block gives its
     * last line: several conditions are joined with `and`, and one that is left out fails with
     * `invalid_query`.
     */
    public fun where(condition: ExprScope.() -> Expr) {
        stages += Stage.Where(conditionOf(condition))
    }

    /** Adds a `where` stage with a [condition] that exists already, such as one read by `DamQL.parseFilter`. */
    public fun where(condition: Expr) {
        stages += Stage.Where(condition)
    }

    /** Adds an `extend` stage: `extend { "pace" to field("minutes") / field("kilometers") }`. Every column has a name. */
    public fun extend(columns: ColumnsScope.() -> Unit) {
        val scope = ColumnsScope().apply(columns)
        add(Stage.Extend(scope.columns), scope)
    }

    /** Adds a `project` stage, which keeps only its columns: `project { column(field("a")); "total" to field("a") + field("b") }`. */
    public fun project(columns: ColumnsScope.() -> Unit) {
        val scope = ColumnsScope().apply(columns)
        add(Stage.Project(scope.columns), scope)
    }

    /** Adds a `project` stage of these [columns], each named after its expression. */
    public fun project(vararg columns: Expr) {
        stages += Stage.Project(columns.map { Named(null, it) })
    }

    /** Adds a `distinct` stage: one row for each different combination of its columns. */
    public fun distinct(columns: ColumnsScope.() -> Unit) {
        val scope = ColumnsScope().apply(columns)
        add(Stage.Distinct(scope.columns), scope)
    }

    /** Adds a `distinct` stage of these [columns], each named after its expression. */
    public fun distinct(vararg columns: Expr) {
        stages += Stage.Distinct(columns.map { Named(null, it) })
    }

    /**
     * Adds a `summarize` stage: one row for each group, with aggregates over its rows.
     *
     * `summarize { "runs" to count(); "kilometers" to sum(field("kilometers")); by("week" to bucket(createdAt, 1.weeks)) }`
     *
     * An aggregate is a line of its own, and a group goes into `by(…)`. A group that is written
     * like an aggregate fails with `invalid_query`, and so does an aggregate that went into no column.
     */
    public fun summarize(block: SummarizeScope.() -> Unit) {
        val scope = SummarizeScope().apply(block)
        scope.checkEveryGroupWasHandedOver()
        scope.checkEveryAggregateHasAColumn()
        add(Stage.Summarize(scope.aggregates, scope.groups), scope)
    }

    /** Adds a `sort` stage with one key, the smallest first. [nulls] says where null and missing go; default `null`: first. */
    public fun sortBy(
        expr: Expr,
        nulls: NullsPosition? = null,
    ) {
        stages += Stage.Sort(listOf(SortKey(expr, SortDirection.Ascending, nulls)))
    }

    /** Adds a `sort` stage by the field or column [field], the smallest first. */
    public fun sortBy(
        field: String,
        nulls: NullsPosition? = null,
    ) {
        sortBy(field(field), nulls)
    }

    /** Adds a `sort` stage with one key, the largest first. [nulls] says where null and missing go; default `null`: last. */
    public fun sortByDesc(
        expr: Expr,
        nulls: NullsPosition? = null,
    ) {
        stages += Stage.Sort(listOf(SortKey(expr, SortDirection.Descending, nulls)))
    }

    /** Adds a `sort` stage by the field or column [field], the largest first. */
    public fun sortByDesc(
        field: String,
        nulls: NullsPosition? = null,
    ) {
        sortByDesc(field(field), nulls)
    }

    /** Adds a `sort` stage with several keys: `sort { desc(field("week")); asc(field("activity")) }`. */
    public fun sort(keys: SortScope.() -> Unit) {
        val scope = SortScope().apply(keys)
        add(Stage.Sort(scope.keys), scope)
    }

    /** Adds a `limit` stage: skips [offset] rows, then keeps the next [count]. Default offset 0. */
    public fun limit(
        count: Long,
        offset: Long = 0,
    ) {
        stages += Stage.Limit(count, offset)
    }

    /** Adds a `limit` stage: skips [offset] rows, then keeps the next [count]. Default offset 0. */
    public fun limit(
        count: Int,
        offset: Int = 0,
    ) {
        stages += Stage.Limit(count.toLong(), offset.toLong())
    }

    /** Adds [stage], which the block of [scope] gave. It fails with `invalid_query` when the block built a condition that is no part of it. */
    private fun add(
        stage: Stage,
        scope: ExprScope,
    ) {
        scope.checkEveryConditionWentInto(stage.expressions)
        stages += stage
    }

    /** The query of the stages. It fails with `invalid_query` when a condition was built between them and went into none. */
    internal fun build(): Query {
        checkEveryConditionWentInto(stages.flatMap { it.expressions })
        return Query(from, stages, timeZone)
    }
}

/** Collects the columns of an `extend`, a `project` or a `distinct` stage. */
@QueryDsl
public class ColumnsScope internal constructor() : ExprScope() {
    internal val columns = ArrayList<Named>()

    /**
     * Adds a column named by this string: `"pace" to field("minutes") / field("kilometers")`.
     * A comparison goes in parentheses: `"fast" to (field("pace") lt 5)`.
     */
    public infix fun String.to(value: Any?) {
        columns += Named(this, toExpr(value))
    }

    /** Adds a column without a name. It is named after its expression: a field by its last name. */
    public fun column(expr: Expr) {
        columns += Named(null, expr)
    }
}

/** An aggregate function with its arguments, as the builders of [SummarizeScope] make it. */
public class AggregateCall internal constructor(
    internal val function: String,
    internal val arguments: List<Expr>,
)

/**
 * Collects the aggregates and the groups of a `summarize` stage.
 *
 * An aggregate is written as a line of its own: `"runs" to count()`. A group is handed to
 * [by]: `by("week" to bucket(createdAt, 1.weeks))`. A group that is written like an aggregate,
 * on a line of its own, fails with `invalid_query` when the block ends: it would be left out of
 * the query without a word. So does an aggregate without a name on a line of its own:
 * [column] adds one.
 */
@QueryDsl
public class SummarizeScope internal constructor() : ExprScope() {
    internal val aggregates = ArrayList<Aggregate>()
    internal val groups = ArrayList<Named>()

    /** The group columns that were made with `to` and not handed to [by] yet. */
    private val notHandedOver = ArrayList<Named>()

    /** The aggregates that were made and went into no column yet. */
    private val withoutAColumn = ArrayList<AggregateCall>()

    /** Adds an aggregate as the column named by this string: `"runs" to count()`. */
    public infix fun String.to(aggregate: AggregateCall) {
        hasAColumn(aggregate)
        aggregates += Aggregate(this, aggregate.function, aggregate.arguments)
    }

    /**
     * Makes a group column named by this string, to hand to [by]: `by("week" to bucket(createdAt, 1.weeks))`.
     * It adds nothing by itself. A comparison goes in parentheses: `by("late" to (field("hour") gt 20))`.
     */
    public infix fun String.to(column: Expr): Named {
        val group = Named(this, column)
        notHandedOver += group
        return group
    }

    /**
     * Always fails with `invalid_query`: a name in `summarize` goes with an aggregate or with an
     * expression, and [value] is neither. It is here so that such a line is refused where it is
     * written and does not make a pair that nothing takes.
     */
    public infix fun String.to(value: Any?): Named =
        throw LakePileException.InvalidQuery(
            "The column '${printable(this)}' in summarize is neither an aggregate nor an expression.",
            "An aggregate is written \"n\" to count(). A group is an expression, handed to by(…): by(\"n\" to field(\"a\")).",
        )

    /** Adds an aggregate without a name. It is named after its function and the field it is given: `sum_minutes`. */
    public fun column(aggregate: AggregateCall) {
        hasAColumn(aggregate)
        aggregates += Aggregate(null, aggregate.function, aggregate.arguments)
    }

    /** Groups the rows by these [columns], each named after its expression. */
    public fun by(vararg columns: Expr) {
        for (column in columns) groups += Named(null, column)
    }

    /** Groups the rows by these [columns], each with its name: `by("week" to bucket(createdAt, 1.weeks))`. */
    public fun by(vararg columns: Named) {
        for (column in columns) {
            val index = notHandedOver.indexOfFirst { it === column }
            if (index >= 0) notHandedOver.removeAt(index)
            groups += column
        }
    }

    /** Fails with `invalid_query` when a group column was made and not handed to [by]. */
    internal fun checkEveryGroupWasHandedOver() {
        val first = notHandedOver.firstOrNull() ?: return
        val name = printable(first.name.orEmpty())
        throw LakePileException.InvalidQuery(
            "The column '$name' in summarize is no aggregate, and it was not handed to by(…).",
            "Put it in by(…): by(\"$name\" to …).",
        )
    }

    private fun hasAColumn(aggregate: AggregateCall) {
        val index = withoutAColumn.indexOfLast { it === aggregate }
        if (index >= 0) withoutAColumn.removeAt(index)
    }

    /** Fails with `invalid_query` when an aggregate was made and went into no column. */
    internal fun checkEveryAggregateHasAColumn() {
        val name = printable((withoutAColumn.firstOrNull() ?: return).function)
        throw LakePileException.InvalidQuery(
            "The aggregate '$name' in summarize went into no column.",
            "Give it a name: \"total\" to $name(…). Or add it without one: column($name(…)).",
        )
    }

    /** `count()`: how many rows. */
    public fun count(): AggregateCall = aggregate("count")

    /** `count(x)`: how many rows in which the value is there and not null. */
    public fun count(value: Any?): AggregateCall = aggregate("count", value)

    /** `sum(x)`: the sum of the numbers. */
    public fun sum(value: Any?): AggregateCall = aggregate("sum", value)

    /** `avg(x)`: the mean of the numbers. */
    public fun avg(value: Any?): AggregateCall = aggregate("avg", value)

    /** `min(x)`: the smallest value. */
    public fun min(value: Any?): AggregateCall = aggregate("min", value)

    /** `max(x)`: the largest value. */
    public fun max(value: Any?): AggregateCall = aggregate("max", value)

    /** `countDistinct(x)`: how many different values. */
    public fun countDistinct(value: Any?): AggregateCall = aggregate("countDistinct", value)

    /** `first(x)`: the value of the first row. */
    public fun first(value: Any?): AggregateCall = aggregate("first", value)

    /** `last(x)`: the value of the last row. */
    public fun last(value: Any?): AggregateCall = aggregate("last", value)

    /** `argMax(by, value)`: the [value] of the row in which [by] is largest. */
    public fun argMax(
        by: Any?,
        value: Any?,
    ): AggregateCall = aggregate("argMax", by, value)

    /** `argMin(by, value)`: the [value] of the row in which [by] is smallest. */
    public fun argMin(
        by: Any?,
        value: Any?,
    ): AggregateCall = aggregate("argMin", by, value)

    /** The aggregate function [name] with these [arguments], for one that has no builder of its own here. */
    public fun aggregate(
        name: String,
        vararg arguments: Any?,
    ): AggregateCall = AggregateCall(name, arguments.map { toExpr(it) }).also { withoutAColumn += it }
}

/** Collects the keys of a `sort` stage with several keys. */
@QueryDsl
public class SortScope internal constructor() : ExprScope() {
    internal val keys = ArrayList<SortKey>()

    /** Adds a key, the smallest first. [nulls] says where null and missing go; default `null`: first. */
    public fun asc(
        expr: Expr,
        nulls: NullsPosition? = null,
    ) {
        keys += SortKey(expr, SortDirection.Ascending, nulls)
    }

    /** Adds a key, the largest first. [nulls] says where null and missing go; default `null`: last. */
    public fun desc(
        expr: Expr,
        nulls: NullsPosition? = null,
    ) {
        keys += SortKey(expr, SortDirection.Descending, nulls)
    }
}
