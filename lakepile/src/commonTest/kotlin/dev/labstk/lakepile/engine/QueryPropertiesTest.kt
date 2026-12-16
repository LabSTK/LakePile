package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Aggregate
import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.Named
import dev.labstk.lakepile.NullsPosition
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.PileValueOrder
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.SortDirection
import dev.labstk.lakepile.SortKey
import dev.labstk.lakepile.Stage
import dev.labstk.lakepile.testkit.LakeUnderTest
import dev.labstk.lakepile.testkit.checkProperty
import dev.labstk.lakepile.testkit.nextEventContent
import dev.labstk.lakepile.testkit.nextRunnableAggregate
import dev.labstk.lakepile.testkit.nextRunnableCondition
import dev.labstk.lakepile.testkit.nextRunnableGroup
import dev.labstk.lakepile.testkit.nextRunnableLimit
import dev.labstk.lakepile.testkit.nextRunnableQuery
import dev.labstk.lakepile.testkit.nextRunnableSortKey
import kotlinx.coroutines.test.TestResult
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Protects four things that have to hold for every query and every data, on generated ones:
 * that the stages give what filtering, sorting and cutting by hand gives; that a `summarize`
 * gives what grouping and adding up by hand gives; that what the lake does to answer sooner
 * changes no row; and that a query built in Kotlin gives the rows of its own text, which is the
 * form it travels in.
 */
class QueryPropertiesTest {
    @Test
    fun whereSortAndLimitGiveWhatFilteringSortingAndCuttingByHandGives(): TestResult =
        queryTest { under -> filteringSortingAndCuttingByHandGivesTheSame(under, seed = 3, iterations = 300) }

    @Test
    fun summarizeGivesWhatGroupingAndAddingUpByHandGives(): TestResult =
        queryTest { under -> groupingByHandGivesTheSame(under, seed = 9, iterations = 300) }

    @Test
    fun aQueryGivesTheSameRowsWithAndWithoutWhatTheLakeDoesToAnswerSooner(): TestResult =
        queryTest { under -> answeringSoonerChangesNoRow(under, seed = 5, iterations = 300) }

    @Test
    fun aQueryBuiltInKotlinGivesTheRowsOfItsOwnText(): TestResult =
        queryTest { under ->
            aBuiltQueryGivesTheRowsOfItsText(under, seed = 7, iterations = 300)
        }
}

/** Records to run a generated query on: each with an id, in the groups in which they are stored together. */
internal class GeneratedRecords(
    random: Random,
) {
    /** The records in the order they are handed to the lake; three at a time arrive together. */
    val drafts: List<RecordDraft> =
        (0 until random.nextInt(25)).shuffled(random).map { RecordDraft("r" + it.toString().padStart(2, '0'), random.nextEventContent()) }

    /** The ids in the order of arrival: group by group, and within a group by id. */
    val idsInOrderOfArrival: List<String> get() = drafts.chunked(3).flatMap { group -> group.map { it.id }.sorted() }

    /** Stores the records in [collection], a second between the groups. */
    suspend fun store(
        under: LakeUnderTest,
        collection: String,
    ) {
        for (group in drafts.chunked(3)) {
            under.lake.collection(collection).putAll(group)
            under.clock.advance(1.seconds)
        }
    }

    override fun toString(): String = drafts.joinToString { "${it.id}=${it.data}" }
}

private class FilterSortCut(
    random: Random,
) {
    val records = GeneratedRecords(random)
    val condition: Expr = random.nextRunnableCondition()
    val key: SortKey? = if (random.nextInt(4) == 0) null else random.nextRunnableSortKey()
    val limit: Stage.Limit? = if (random.nextInt(3) == 0) null else random.nextRunnableLimit()
    val stages: List<Stage> = listOfNotNull(Stage.Where(condition), key?.let { Stage.Sort(listOf(it)) }, limit)

    override fun toString(): String = "${Query(null, stages).toDamql(inlineLiterals = true).text} on $records"
}

private class QueryOnRecords(
    random: Random,
) {
    val records = GeneratedRecords(random)
    val stages: List<Stage> = random.nextRunnableQuery("events").stages

    override fun toString(): String = "${Query(null, stages).toDamql(inlineLiterals = true).text} on $records"
}

/** A row as a query sees a record, made by hand: the fields of its content, and the five names of the record over them. */
private fun rowOf(record: PileRecord): Row {
    val columns = LinkedHashMap<String, PileValue>(record.data.fields)
    columns[ID] = PileValue.Text(record.id)
    columns[CREATED_AT] = PileValue.Time(record.createdAt)
    columns[INGESTED_AT] = PileValue.Time(record.ingestedAt)
    columns[UPDATED_AT] = PileValue.Time(record.updatedAt)
    columns[DATA] = record.data
    return ColumnRow(columns)
}

/** What the stages of [scenario] give for [records], worked out with the lists of Kotlin and none of the steps of the lake. */
private fun byHand(
    records: List<PileRecord>,
    scenario: FilterSortCut,
    now: Instant,
): List<String> {
    val compiler = ExprCompiler(QueryParams.Empty, now)
    val condition = compiler.compile(scenario.condition)
    var rows = records.map { it.id to rowOf(it) }.filter { isTrue(condition.value(it.second)) }
    scenario.key?.let { key ->
        val value = compiler.compile(key.expr)
        val descending = key.direction == SortDirection.Descending
        val nothingFirst = key.nulls?.let { it == NullsPosition.First } ?: !descending
        rows =
            rows
                .map { it to value.value(it.second) }
                .sortedWith { a, b ->
                    val aIsNothing = a.second == null || a.second == PileValue.Null
                    val bIsNothing = b.second == null || b.second == PileValue.Null
                    when {
                        aIsNothing && !bIsNothing -> if (nothingFirst) -1 else 1
                        bIsNothing && !aIsNothing -> if (nothingFirst) 1 else -1
                        descending -> PileValueOrder.compare(b.second, a.second)
                        else -> PileValueOrder.compare(a.second, b.second)
                    }
                }.map { it.first }
    }
    scenario.limit?.let { limit -> rows = rows.drop(limit.offset.toInt()).take(limit.count.toInt()) }
    return rows.map { it.first }
}

internal suspend fun filteringSortingAndCuttingByHandGivesTheSame(
    under: LakeUnderTest,
    seed: Long,
    iterations: Int,
) {
    var round = 0
    checkProperty(seed, ::FilterSortCut, iterations) { scenario ->
        val collection = under.lake.collection("events${round++}")
        scenario.records.store(under, collection.name)

        val found = collection.find(Query(null, scenario.stages)).map { it.id }

        val records = scenario.records.idsInOrderOfArrival.map { checkNotNull(collection.get(it)) }
        assertEquals(byHand(records, scenario, under.clock.time), found)
    }
}

/** The rows of [query], or that it went beyond a limit. A generated query is never refused before it runs: that would show nothing. */
private suspend fun outcome(
    lake: LakePile,
    query: Query,
    params: QueryParams = QueryParams.Empty,
): Any = runCatching { lake.query(query, params).rows }.getOrElse { (it as? LakePileException.LimitExceeded)?.code ?: throw it }

internal suspend fun answeringSoonerChangesNoRow(
    under: LakeUnderTest,
    seed: Long,
    iterations: Int,
) {
    val lake = under.lake as LocalLakePile
    var round = 0
    checkProperty(seed, ::QueryOnRecords, iterations) { scenario ->
        val collection = "events${round++}"
        scenario.records.store(under, collection)
        val query = Query(collection, scenario.stages)

        lake.rewrites = true
        val sooner = outcome(lake, query)
        lake.rewrites = false
        val asWritten = outcome(lake, query)
        lake.rewrites = true

        assertEquals(asWritten, sooner)
    }
}

internal suspend fun aBuiltQueryGivesTheRowsOfItsText(
    under: LakeUnderTest,
    seed: Long,
    iterations: Int,
) {
    var round = 0
    checkProperty(seed, ::QueryOnRecords, iterations) { scenario ->
        val collection = "events${round++}"
        scenario.records.store(under, collection)
        val query = Query(collection, scenario.stages)

        val built = outcome(under.lake, query)

        val lifted = query.toDamql()
        assertEquals(
            built,
            runCatching { under.lake.query(lifted.text, lifted.params).rows }.getOrElse {
                (it as? LakePileException)?.code
                    ?: throw it
            },
        )
        val inPlace = query.toDamql(inlineLiterals = true)
        assertEquals(built, runCatching { under.lake.query(inPlace.text).rows }.getOrElse { (it as? LakePileException)?.code ?: throw it })
    }
}

private class GroupAndAddUp(
    random: Random,
) {
    val records = GeneratedRecords(random)
    val groups: List<Named> = List(random.nextInt(3)) { Named("g$it", random.nextRunnableGroup()) }
    val aggregates: List<Aggregate> = List(1 + random.nextInt(3)) { random.nextRunnableAggregate("a$it") }
    val stage = Stage.Summarize(aggregates, groups)

    override fun toString(): String = "${Query(null, listOf(stage)).toDamql(inlineLiterals = true).text} on $records"
}

private fun isThere(value: PileValue?): Boolean = value != null && value != PileValue.Null

/**
 * The sum of [values] as the specification says it, worked out apart from the lake. The whole
 * numbers of the generated records are small, or the largest there is: so their total is so
 * many times the largest and a little, and it is plain when an `Int` holds it.
 */
private fun sumByHand(values: List<PileValue?>): PileValue {
    var largest = 0
    var little = 0L
    var fractions = 0.0
    var hasAFraction = false
    for (value in values) {
        when (value) {
            is PileValue.Int -> {
                if (value.value == Long.MAX_VALUE) largest++ else little += value.value
            }

            is PileValue.Float -> {
                fractions += value.value.also { hasAFraction = true }
            }

            else -> {}
        }
    }
    val whole: Long? =
        when {
            largest == 0 -> little
            largest == 1 && little <= 0 -> Long.MAX_VALUE + little
            else -> null
        }
    if (!hasAFraction) return whole?.let { PileValue.Int(it) } ?: PileValue.Null
    return PileValue.Float((whole?.toDouble() ?: (largest * Long.MAX_VALUE.toDouble() + little)) + fractions)
}

private fun averageByHand(values: List<PileValue?>): PileValue {
    val numbers = values.filter { it is PileValue.Int || it is PileValue.Float }
    if (numbers.isEmpty()) return PileValue.Null
    val largest = numbers.count { it is PileValue.Int && it.value == Long.MAX_VALUE }
    val rest = numbers.filter { !(it is PileValue.Int && it.value == Long.MAX_VALUE) }
    val little = rest.filterIsInstance<PileValue.Int>().sumOf { it.value }
    val whole =
        if (largest ==
            0
        ) {
            little.toDouble()
        } else if (largest == 1 &&
            little <= 0
        ) {
            (Long.MAX_VALUE + little).toDouble()
        } else {
            largest * Long.MAX_VALUE.toDouble() + little
        }
    val fractions = rest.filterIsInstance<PileValue.Float>()
    val total = if (fractions.isEmpty()) whole else whole + fractions.fold(0.0) { sum, each -> sum + each.value }
    return PileValue.Float(total / numbers.size)
}

/** What [aggregate] gives for [rows], worked out with the lists of Kotlin and none of the accumulators of the lake. */
private fun aggregateByHand(
    aggregate: Aggregate,
    rows: List<Row>,
    compiler: ExprCompiler,
): PileValue {
    val arguments = aggregate.arguments.map { compiler.compile(it) }
    val values = if (arguments.isEmpty()) emptyList() else rows.map { arguments[0].value(it) }
    val there = values.filter(::isThere).map { it!! }
    return when (aggregate.function) {
        "count" -> {
            PileValue.Int((if (arguments.isEmpty()) rows.size else there.size).toLong())
        }

        "sum" -> {
            sumByHand(values)
        }

        "avg" -> {
            averageByHand(values)
        }

        "min" -> {
            there.firstOrNull { candidate -> there.all { PileValueOrder.compare(candidate, it) <= 0 } } ?: PileValue.Null
        }

        "max" -> {
            there.firstOrNull { candidate -> there.all { PileValueOrder.compare(candidate, it) >= 0 } } ?: PileValue.Null
        }

        "first" -> {
            there.firstOrNull() ?: PileValue.Null
        }

        "last" -> {
            there.lastOrNull() ?: PileValue.Null
        }

        "countDistinct" -> {
            PileValue.Int(there.indices.count { index -> (0 until index).none { sameValue(there[it], there[index]) } }.toLong())
        }

        else -> {
            val largest = aggregate.function == "argMax"
            val withBy = rows.filter { isThere(arguments[0].value(it)) }
            val chosen =
                withBy.firstOrNull { candidate ->
                    withBy.all {
                        val order = PileValueOrder.compare(arguments[0].value(candidate), arguments[0].value(it))
                        if (largest) order >= 0 else order <= 0
                    }
                }
            chosen?.let { arguments[1].value(it) } ?: PileValue.Null
        }
    }
}

internal suspend fun groupingByHandGivesTheSame(
    under: LakeUnderTest,
    seed: Long,
    iterations: Int,
) {
    var round = 0
    checkProperty(seed, ::GroupAndAddUp, iterations) { scenario ->
        val collection = under.lake.collection("events${round++}")
        scenario.records.store(under, collection.name)

        val found = under.lake.query(Query(collection.name, listOf(scenario.stage))).rows

        val compiler = ExprCompiler(QueryParams.Empty, under.clock.time)
        val rows = scenario.records.idsInOrderOfArrival.map { rowOf(checkNotNull(collection.get(it))) }
        val keys = scenario.groups.map { compiler.compile(it.expr) }
        // The groups in the order in which the first row of each came in, each with its rows.
        val groups = ArrayList<Pair<List<PileValue>, MutableList<Row>>>()
        for (row in rows) {
            val key = keys.map { it.value(row) ?: PileValue.Null }
            val group = groups.firstOrNull { (known, _) -> known.indices.all { sameValue(known[it], key[it]) } }
            if (group == null) groups += key to mutableListOf(row) else group.second += row
        }
        if (keys.isEmpty() && groups.isEmpty()) groups += emptyList<PileValue>() to mutableListOf()
        val byHand =
            groups.map { (key, itsRows) ->
                val columns = LinkedHashMap<String, PileValue>()
                scenario.groups.forEachIndexed { index, column -> columns[column.name!!] = key[index] }
                for (aggregate in scenario.aggregates) columns[aggregate.name!!] = aggregateByHand(aggregate, itsRows, compiler)
                PileValue.Object(columns)
            }
        assertEquals(byHand, found)
    }
}
