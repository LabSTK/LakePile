package dev.labstk.lakepile

/**
 * Runs a query that is written as DamQL text, with the values of its parameters as pairs:
 *
 * `lake.query("from workouts | where activity == :activity | limit 5", "activity" to "run")`
 *
 * A value is anything [PileValue.of] accepts. It is handed over next to the text and is never
 * made part of it.
 */
public suspend fun LakePile.query(
    damql: String,
    vararg params: Pair<String, Any?>,
): QueryResult = query(damql, queryParamsOf(*params))

/** Explains a query that is written as DamQL text, with the values of its parameters as pairs. */
public suspend fun LakePile.explain(
    damql: String,
    vararg params: Pair<String, Any?>,
): QueryExplanation = explain(damql, queryParamsOf(*params))

/**
 * The records that a query written as DamQL text gives, with the values of its parameters as
 * pairs: `workouts.find("where activity == :activity | limit 20", "activity" to "run")`.
 */
public suspend fun PileCollection.find(
    damql: String,
    vararg params: Pair<String, Any?>,
): List<PileRecord> = find(damql, queryParamsOf(*params))

/**
 * The records that a query built here gives:
 *
 * `workouts.find { where { field("activity") eq "run" }; sortByDesc(createdAt); limit(20) }`
 *
 * The block takes what `query("…") { }` takes, without the name of the collection: it is the
 * one the call is made on.
 */
public suspend fun PileCollection.find(block: QueryBuilder.() -> Unit): List<PileRecord> = find(QueryBuilder(null).apply(block).build())

/**
 * Deletes by a condition written as DamQL text, with the values of its parameters as pairs:
 * `workouts.deleteWhere("activity == :activity", "activity" to "test")`.
 */
public suspend fun PileCollection.deleteWhere(
    condition: String,
    vararg params: Pair<String, Any?>,
): Long = deleteWhere(condition, queryParamsOf(*params))

/**
 * Deletes by a condition built here: `workouts.deleteWhere { field("activity") eq "test" }`. The
 * block takes what `where { }` takes.
 */
public suspend fun PileCollection.deleteWhere(condition: ExprScope.() -> Expr): Long = deleteWhere(ExprScope().condition())
