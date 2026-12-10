@file:OptIn(InternalLakePileApi::class)

package dev.labstk.lakepile

// What a query model refuses when it is made, so that a model can always be written as text.
// Each function returns normally or throws `invalid_query`, apart from `checkDepth`, which
// throws `limit_exceeded`.

internal const val NAME_RULE = "A name here starts with a letter or '_', and has letters, digits and '_' only."

/** The items of a list of a model: it has no way to change it, whatever it is cast to. */
private class ReadOnlyList<T>(
    private val items: List<T>,
) : AbstractList<T>() {
    override val size: Int get() = items.size

    override fun get(index: Int): T = items[index]
}

/** A copy of [list] that cannot be changed, also not through a cast or from Java. */
internal fun <T> frozen(list: List<T>): List<T> = ReadOnlyList(list.toList())

/** The names of a map, in the order of the map: a set with no way to change it or the map, whatever it is cast to. */
private class ReadOnlyNames(
    private val map: Map<String, *>,
) : AbstractSet<String>() {
    override val size: Int get() = map.size

    override fun contains(element: String): Boolean = map.containsKey(element)

    override fun iterator(): Iterator<String> {
        val each = map.keys.iterator()
        // An iterator of its own: the one of the map could take a name out of it.
        return object : Iterator<String> {
            override fun hasNext(): Boolean = each.hasNext()

            override fun next(): String = each.next()
        }
    }
}

/** The names of [map] as a set that cannot be changed, also not through a cast or from Java. The map is not copied. */
internal fun frozenNames(map: Map<String, *>): Set<String> = ReadOnlyNames(map)

internal fun checkWritable(
    text: String,
    what: String,
) {
    if (utf8Length(text) < 0) {
        throw LakePileException.InvalidQuery("$what in a query is not valid text: it holds half of a surrogate pair.")
    }
}

/** A literal is a scalar or a list of scalars and lists, and its texts can be written as UTF-8. */
internal fun checkLiteral(value: PileValue) {
    when (value) {
        is PileValue.Text -> {
            checkWritable(value.value, "A text")
        }

        is PileValue.List -> {
            for (item in value.items) checkLiteral(item)
        }

        is PileValue.Object -> {
            throw LakePileException.InvalidQuery(
                "An object cannot be written as a literal in a query.",
                "Pass it as a parameter, and give the value when the query runs.",
            )
        }

        else -> {}
    }
}

internal fun checkDepth(depth: Int) {
    if (depth > QueryLimits.MAX_NESTING_DEPTH) {
        throw LakePileException.LimitExceeded(
            "An expression is nested more than ${QueryLimits.MAX_NESTING_DEPTH} levels deep.",
            "Use 'in' with a list for many alternatives, or split a long condition over several where stages. " +
                "No query nests deeper than ${QueryLimits.MAX_NESTING_DEPTH} levels.",
        )
    }
}

internal fun checkParameterName(name: String) {
    if (!isIdentifier(name)) {
        throw LakePileException.InvalidQuery("'${printable(name)}' cannot be the name of a parameter.", NAME_RULE)
    }
}

/** An operator takes its number of arguments; any other name is the name of a function. */
internal fun checkCall(
    name: String,
    argumentCount: Int,
) {
    val counts = QueryOperators.argumentCounts(name)
    if (counts == null) {
        checkFunctionName(name)
    } else if (argumentCount !in counts) {
        val takes = if (counts.first == counts.last) "${counts.first}" else "${counts.first} or ${counts.last}"
        throw LakePileException.InvalidQuery(
            "The operator '$name' takes $takes ${if (counts.last == 1) "argument" else "arguments"}, not $argumentCount.",
        )
    }
}

/**
 * A function name is an identifier that is no word of the language, and a function of the
 * language is written in its one spelling.
 */
internal fun checkFunctionName(name: String) {
    if (!isIdentifier(name)) {
        throw LakePileException.InvalidQuery("'${printable(name)}' cannot be the name of a function.", NAME_RULE)
    }
    val lowerCase = name.lowercase()
    if (lowerCase in LITERAL_WORDS || QueryOperators.wordIgnoringCase(name) != null) {
        throw LakePileException.InvalidQuery("'$name' is a word of the language and cannot be the name of a function.")
    }
    val known = QueryFunctions.findIgnoringCase(name)
    if (known != null && known.name != name) {
        throw LakePileException.InvalidQuery("The function '$name' is written '${known.name}'.")
    }
}

internal fun checkPath(path: List<PathStep>) {
    if (path.isEmpty()) throw LakePileException.InvalidQuery("The path of a field cannot be empty.")
    if (path[0] !is PathStep.Name) {
        throw LakePileException.InvalidQuery("The path of a field starts with a name, not with an index.")
    }
}

internal fun checkIndex(index: Int) {
    if (index < 0) throw LakePileException.InvalidQuery("An index into a list cannot be negative.")
}

internal fun checkDuration(amount: Long) {
    if (amount < 0) {
        throw LakePileException.InvalidQuery("A duration cannot be negative.", "Subtract it where it is used.")
    }
}

internal fun checkLocalTime(
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int,
    second: Int,
    millisecond: Int,
) {
    val exists =
        year in 0..9999 &&
            month in 1..12 &&
            day in 1..daysInMonth(year, month) &&
            hour in 0..23 &&
            minute in 0..59 &&
            second in 0..59 &&
            millisecond in 0..999
    if (!exists) {
        throw LakePileException.InvalidQuery(
            "There is no such date and time of day.",
            "A date exists in the calendar, in the years 0000 to 9999. The hour is at most 23, minute and second at most 59.",
        )
    }
}

internal fun checkLimit(
    count: Long,
    offset: Long,
) {
    if (count < 0 || offset < 0) {
        throw LakePileException.InvalidQuery("The count and the offset of a limit stage cannot be negative.")
    }
}

internal fun checkNotEmpty(
    list: List<*>,
    message: String,
) {
    if (list.isEmpty()) throw LakePileException.InvalidQuery(message)
}

internal fun checkAllNamed(columns: List<Named>) {
    if (columns.any { it.name == null }) {
        throw LakePileException.InvalidQuery(
            "Every column of an extend stage needs a name.",
            "Write the name in front of the expression: total = a + b.",
        )
    }
}
