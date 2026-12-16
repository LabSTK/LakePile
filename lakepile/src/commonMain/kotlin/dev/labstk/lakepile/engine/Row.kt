package dev.labstk.lakepile.engine

import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.utf8Bytes

internal const val ID = "_id"
internal const val CREATED_AT = "_createdAt"
internal const val INGESTED_AT = "_ingestedAt"
internal const val UPDATED_AT = "_updatedAt"
internal const val DATA = "_data"

/** The names of a record that are written out when a record is returned as a row, in their order. */
internal val NAMES_WRITTEN_OUT = listOf(ID, CREATED_AT, INGESTED_AT, UPDATED_AT)

/**
 * The five names that belong to a record in a query (docs/adr/0010). A field of the content
 * that has one of them is reached through `_data`, and is not a column of the record's row.
 */
private val NAMES_OF_A_RECORD = setOf(ID, CREATED_AT, INGESTED_AT, UPDATED_AT, DATA)

/**
 * What a row that is still a record counts for besides its content and its id, in bytes: the
 * four names and the three times as JSON writes them.
 */
private const val BYTES_OF_THE_NAMES_AND_TIMES = 160L

/** What a column of a row counts for besides its name and its value: the quotes of the name, a colon and a comma. */
private const val BYTES_OF_QUOTES_COLON_AND_COMMA = 4

/**
 * One row of a query as it passes through the stages: names, each with a value. A name that has
 * no value in a row is missing, which `null` stands for here; a null is the value
 * [PileValue.Null].
 */
internal sealed class Row {
    /** The value of the column [name], or `null` when the row has none. */
    abstract fun column(name: String): PileValue?

    /** The row as the object a result gives. */
    abstract fun toObject(): PileValue.Object

    /** What the row counts for against the limit on memory: the bytes of its JSON. Only after [measured]. */
    var bytes: Long = -1
        private set

    /**
     * What the row counts for against the limit on memory. It is measured once, column by column,
     * and each column is counted as work of [budget].
     */
    fun measured(budget: RunBudget): Long {
        if (bytes < 0) bytes = measure(budget)
        return bytes
    }

    protected abstract fun measure(budget: RunBudget): Long

    /**
     * The row with each of [columns] set, from left to right, each seeing the ones before it. A
     * column whose value is missing is taken away. What the row had is copied once, whatever
     * the number of columns, and counted as work of [budget] with each column that is set.
     */
    abstract fun extended(
        columns: List<Pair<String, Compiled>>,
        budget: RunBudget,
    ): Row
}

/** A row that is no longer a record: exactly the columns a `project` or a `distinct` gave it, and what was added since. */
internal class ColumnRow(
    // Not changed once the row is handed on: only `extended` writes to it, while it makes the row.
    private val columns: Map<String, PileValue>,
) : Row() {
    override fun column(name: String): PileValue? = columns[name]

    override fun toObject(): PileValue.Object = PileValue.Object(columns)

    @OptIn(InternalLakePileApi::class)
    override fun measure(budget: RunBudget): Long {
        // The two braces; then for each column its name, a colon, its value and what parts it from the next.
        var total = 2L
        for ((name, value) in columns) total = budget.measured(value, total + BYTES_OF_QUOTES_COLON_AND_COMMA + utf8Bytes(name))
        return total
    }

    override fun extended(
        columns: List<Pair<String, Compiled>>,
        budget: RunBudget,
    ): Row {
        budget.worked(this.columns.size.toLong() + columns.size)
        val changed = LinkedHashMap(this.columns)
        val extended = ColumnRow(changed)
        for ((name, expr) in columns) {
            val value = expr.value(extended)
            if (value == null) changed.remove(name) else changed[name] = value
        }
        return extended
    }
}

/**
 * A row that is still a record. Its content is read from storage only as far as it is asked
 * for. [changes] are the columns that an `extend` set, in the order it set them: a name with no
 * value there is a column that was taken away. They are not changed once the row is handed on:
 * only `extended` writes to them, while it makes the row. [cameBack] are the names that were taken
 * away and set again since: each is a new column, and stands behind what the record has.
 */
internal class RecordRow(
    val stored: StoredRow,
    private val changes: Map<String, PileValue?>? = null,
    private val cameBack: Set<String> = emptySet(),
) : Row() {
    override fun column(name: String): PileValue? {
        if (changes != null && changes.containsKey(name)) return changes[name]
        return when (name) {
            ID -> PileValue.Text(stored.id)
            CREATED_AT -> PileValue.Time(stored.createdAt)
            INGESTED_AT -> PileValue.Time(stored.ingestedAt)
            UPDATED_AT -> PileValue.Time(stored.updatedAt)
            DATA -> stored.payload()
            else -> stored.field(name)
        }
    }

    /**
     * The four names of the record first, then the fields of its content in their order, then
     * what was added. A column that was replaced stands where the one it replaced stood, and one
     * that was taken away and set again is one that was added. `_data`
     * is not written out: it would repeat the content. Nor is a field of the content that has
     * one of the five names of a record: in a query that name means the record's own.
     */
    override fun toObject(): PileValue.Object {
        val columns = LinkedHashMap<String, PileValue>()
        for (name in NAMES_WRITTEN_OUT) if (name !in cameBack) column(name)?.let { columns[name] = it }
        for ((name, value) in stored.payload().fields) {
            if (name in NAMES_OF_A_RECORD || name in cameBack) continue
            if (changes != null && changes.containsKey(name)) changes[name]?.let { columns[name] = it } else columns[name] = value
        }
        if (changes != null) {
            for ((name, value) in changes) {
                if (value != null && name !in columns) columns[name] = value
            }
        }
        return PileValue.Object(columns)
    }

    @OptIn(InternalLakePileApi::class)
    override fun measure(budget: RunBudget): Long {
        var total = budget.measured(stored.payload(), utf8Bytes(stored.id) + BYTES_OF_THE_NAMES_AND_TIMES)
        if (changes != null) {
            for ((name, value) in changes) {
                total += utf8Bytes(name)
                if (value != null) total = budget.measured(value, total)
            }
        }
        return total
    }

    override fun extended(
        columns: List<Pair<String, Compiled>>,
        budget: RunBudget,
    ): Row {
        budget.worked((changes?.size ?: 0).toLong() + columns.size)
        val changed = LinkedHashMap<String, PileValue?>()
        if (changes != null) changed.putAll(changes)
        val back = LinkedHashSet(cameBack)
        val extended = RecordRow(stored, changed, back)
        for ((name, expr) in columns) {
            val value = expr.value(extended)
            if (value != null && name in changed && changed[name] == null) {
                // Set again after it was taken away: from the place it had in the changes it goes to their end.
                changed.remove(name)
                back.add(name)
            }
            changed[name] = value
        }
        return extended
    }
}
