package dev.labstk.lakepile.engine

import dev.labstk.lakepile.Expr
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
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
import dev.labstk.lakepile.testkit.nextRunnableCondition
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
 * Protects three things that have to hold for every query and every data, on generated ones:
 * that the stages give what filtering, sorting and cutting by hand gives; that what the lake
 * does to answer sooner changes no row; and that a query built in Kotlin gives the rows of its
 * own text, which is the form it travels in.
 */
class QueryPropertiesTest {
    @Test
    fun whereSortAndLimitGiveWhatFilteringSortingAndCuttingByHandGives(): TestResult =
        queryTest { under -> filteringSortingAndCuttingByHandGivesTheSame(under, seed = 3, iterations = 300) }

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

/** The rows of [query], or the code of the failure it ends in. */
private suspend fun outcome(
    lake: LakePile,
    query: Query,
    params: QueryParams = QueryParams.Empty,
): Any = runCatching { lake.query(query, params).rows }.getOrElse { (it as? LakePileException)?.code ?: throw it }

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
