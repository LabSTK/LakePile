package dev.labstk.lakepile

/**
 * What a query gave: its rows, and what the lake can say about the run.
 *
 * `toString` gives the numbers of columns and rows and no value, so a result can be logged.
 */
public class QueryResult(
    columns: List<String>,
    rows: List<PileValue.Object>,
    /** What the run cost, and the comparisons in it that could not be made. */
    public val statistics: QueryStatistics,
    warnings: List<Diagnostic> = emptyList(),
) {
    /**
     * The names of the columns, in order. After a `project` or a `distinct`, the names that stage
     * gives and those a later `extend` adds, whether or not a row has a value for each. For rows
     * that are still records, the four names of a record and then every other name a row has.
     */
    public val columns: List<String> = frozen(columns)

    /** The rows, in the order of the query: each an object with the columns it has. */
    public val rows: List<PileValue.Object> = frozen(rows)

    /**
     * What the query may not have meant. A result with a warning is the whole and right answer
     * to the query as it was written. At most 100 come back; [statistics] has every comparison
     * that could not be made.
     */
    public val warnings: List<Diagnostic> = frozen(warnings)

    /** The numbers of columns and rows. No value is printed. */
    override fun toString(): String = "QueryResult(${counted(columns.size, "column")}, ${counted(rows.size, "row")})"
}

/** What a run of a query cost. */
public data class QueryStatistics(
    /** How many rows the lake read from the collection. */
    val rowsScanned: Long,
    /** How many rows the query gave. */
    val rowsReturned: Long,
    /**
     * The comparisons that were false because of the kinds of their two sides, one entry for
     * each comparison and each pair of kinds it met. Default: none.
     */
    val kindMismatches: List<KindMismatch> = emptyList(),
)

/**
 * A comparison that could not be made in some rows: both sides held a value, and the two were
 * of kinds that cannot be compared, a time and a text for example. Such a comparison is false,
 * and without this count nothing would say so.
 */
public data class KindMismatch(
    /** The comparison, as the query prints it without its values: `happenedAt >= :since`. */
    val comparison: String,
    /** The kind of its left side, as `typeOf` names it: `time`. */
    val leftKind: String,
    /** The kind of its right side, as `typeOf` names it: `text`. */
    val rightKind: String,
    /** In how many rows the comparison met these two kinds. */
    val rows: Long,
)

/**
 * What a lake did to answer a query: its steps, with the rows that went through each.
 *
 * `toString` gives the kinds of the steps with their numbers of rows and no value. [text] shows
 * the query with its literals in place; whoever prints it decides where it goes.
 */
public class QueryExplanation(
    steps: List<ExplainStep>,
    /**
     * The query and its steps as text for a person. Its wording can change: a program reads
     * [steps]. A parameter is shown by its name, never by its value, and of the records only
     * numbers are shown.
     */
    public val text: String,
    /** What the run cost, as in a [QueryResult]. */
    public val statistics: QueryStatistics,
    warnings: List<Diagnostic> = emptyList(),
) {
    /** What the lake did, in order. */
    public val steps: List<ExplainStep> = frozen(steps)

    /** What the query may not have meant, as in a [QueryResult]. */
    public val warnings: List<Diagnostic> = frozen(warnings)

    /** The kinds of the steps and their numbers of rows. No value is printed. */
    override fun toString(): String = steps.joinToString(prefix = "QueryExplanation(", postfix = ")") { "${it.kind} ${it.rowsOut}" }
}

/** One step of what a lake did to answer a query. */
public class ExplainStep(
    /** What kind of step it is. */
    public val kind: Kind,
    /**
     * The part of the query the step carries out, as DamQL text with its literals in place and
     * its parameters by name: `where activity == "run"`.
     */
    public val damql: String,
    /**
     * What else there is to say about the step, or `null`: of a [Kind.Read], in which direction
     * it read and what the lake told its storage so that it could skip records.
     */
    public val note: String?,
    /** How many rows came into the step, or `null` for a [Kind.Read], which has none before it. */
    public val rowsIn: Long?,
    /** How many rows left the step. */
    public val rowsOut: Long,
) {
    /** The kinds of step. */
    public enum class Kind {
        /** Reads the rows of the collection. */
        Read,

        /** Keeps the rows for which a condition is true. */
        Where,

        /** Adds columns to each row. */
        Extend,

        /** Makes rows with only the columns named. */
        Project,

        /** Keeps one row for each different combination of values. */
        Distinct,

        /** Puts the rows into groups and gives one row for each group. */
        Summarize,

        /** Puts all rows in order. */
        Sort,

        /** A `sort` and the `limit` after it as one step, which holds only the rows it will give. */
        Top,

        /** Drops rows at the start and stops after a number of rows. */
        Limit,
    }

    /** The kind of the step and its numbers of rows. */
    override fun toString(): String = if (rowsIn == null) "$kind $rowsOut" else "$kind $rowsIn in, $rowsOut out"
}

/**
 * What the records of a collection hold, found by looking at them: a lake asks for no schema.
 *
 * It holds names and numbers and no value of any record. `toString` gives the numbers of
 * records and of fields, and no name.
 */
public class CollectionSchema(
    /** The name of the collection. */
    public val collection: String,
    /** How many records were looked at. */
    public val records: Long,
    /**
     * Whether that was every record and every field of the collection. `false` when a limit on
     * running a query was reached first, or when the records have more than a thousand fields.
     */
    public val complete: Boolean,
    fields: List<FieldSchema>,
) {
    /** The fields that were found, by their paths. */
    public val fields: List<FieldSchema> = frozen(fields)

    /** The numbers of records and of fields. No name is printed. */
    override fun toString(): String = "CollectionSchema(${counted(records, "record")}, ${counted(fields.size, "field")})"
}

/** One field of the records of a collection: at the top of their content, or one level below it, inside an object. */
public class FieldSchema(
    /** Where the field is, as DamQL writes a path: `distanceKilometers`, `route.name`. */
    public val path: String,
    /** In how many of the records the field is there. */
    public val records: Long,
    kinds: Map<String, Long>,
) {
    /**
     * The kinds of value the field holds, each with the number of records that hold one. A kind
     * is named as `typeOf` names it: `null`, `bool`, `int`, `float`, `text`, `time`, `list`,
     * `object`.
     */
    public val kinds: Map<String, Long> = FrozenMap(LinkedHashMap(kinds))

    /** The number of records the field is in. No name is printed. */
    override fun toString(): String = "FieldSchema(${counted(records, "record")})"
}

/** A map that cannot be changed, also not through a cast. */
private class FrozenMap<K, V>(
    private val map: Map<K, V>,
) : AbstractMap<K, V>() {
    override val entries: Set<Map.Entry<K, V>> = FrozenSet(map.entries)

    override fun get(key: K): V? = map[key]

    override fun containsKey(key: K): Boolean = map.containsKey(key)
}

private class FrozenSet<E>(
    private val set: Set<E>,
) : AbstractSet<E>() {
    override val size: Int get() = set.size

    override fun iterator(): Iterator<E> {
        val inner = set.iterator()
        return object : Iterator<E> {
            override fun hasNext(): Boolean = inner.hasNext()

            override fun next(): E = inner.next()
        }
    }
}

/** `1 row`, `5 rows`. */
private fun counted(
    count: Long,
    what: String,
): String = if (count == 1L) "1 $what" else "$count ${what}s"

private fun counted(
    count: Int,
    what: String,
): String = counted(count.toLong(), what)
