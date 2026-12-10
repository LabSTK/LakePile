package dev.labstk.lakepile

// The words of DamQL: what an identifier is, the operators, and the functions with the number
// of arguments each takes. What a function does is the executor's business; the signatures are
// here so that a query can be checked wherever it is written, also by a client of a server.

/** Whether [text] is an identifier: a letter `a-z`, `A-Z` or `_`, then letters, digits and `_`. */
internal fun isIdentifier(text: String): Boolean {
    if (text.isEmpty() || !isIdentifierStart(text[0])) return false
    for (index in 1 until text.length) {
        if (!isIdentifierPart(text[index])) return false
    }
    return true
}

internal fun isIdentifierStart(character: Char): Boolean = character in 'a'..'z' || character in 'A'..'Z' || character == '_'

internal fun isIdentifierPart(character: Char): Boolean = isIdentifierStart(character) || character in '0'..'9'

/** The operators of DamQL, by the name a call carries. */
internal object QueryOperators {
    const val OR = "or"
    const val AND = "and"
    const val NOT = "not"
    const val MINUS = "-"
    const val IN = "in"

    /** The comparison operators, which do not chain. */
    val comparators: List<String> =
        listOf(
            "==",
            "!=",
            "<",
            "<=",
            ">",
            ">=",
            "=~",
            IN,
            "contains",
            "startsWith",
            "endsWith",
            "like",
            "containsCaseSensitive",
            "startsWithCaseSensitive",
            "endsWithCaseSensitive",
            "likeCaseSensitive",
        )

    private val additive = listOf("+", MINUS)
    private val multiplicative = listOf("*", "/", "%")
    private val binary: Set<String> = (listOf(OR, AND) + comparators + additive + multiplicative).toSet()

    /** The operators that are written as a word, in their one spelling. */
    val words: List<String> = (binary + NOT).filter { isIdentifier(it) }

    private val wordsByLowerCase: Map<String, String> = words.associateBy { it.lowercase() }

    /** How many arguments the operator [name] takes, or `null` when [name] is no operator. */
    fun argumentCounts(name: String): IntRange? =
        when (name) {
            NOT -> 1..1
            MINUS -> 1..2
            in binary -> 2..2
            else -> null
        }

    /** The operator word that [text] is in any letter case, or `null`. */
    fun wordIgnoringCase(text: String): String? = wordsByLowerCase[text.lowercase()]

    /**
     * How tightly the operator binds: 1 for `or`, the loosest, up to 7 for `-` with one operand.
     * [arguments] tells the two `-` apart.
     */
    fun level(
        name: String,
        arguments: Int,
    ): Int =
        when (name) {
            OR -> LEVEL_OR
            AND -> LEVEL_AND
            NOT -> LEVEL_NOT
            MINUS -> if (arguments == 1) LEVEL_NEGATION else LEVEL_SUM
            "+" -> LEVEL_SUM
            in multiplicative -> LEVEL_PRODUCT
            else -> LEVEL_COMPARISON
        }

    const val LEVEL_OR = 1
    const val LEVEL_AND = 2
    const val LEVEL_NOT = 3
    const val LEVEL_COMPARISON = 4
    const val LEVEL_SUM = 5
    const val LEVEL_PRODUCT = 6
    const val LEVEL_NEGATION = 7
}

/** The words that are a literal where an operand starts. */
internal val LITERAL_WORDS: List<String> = listOf("true", "false", "null")

/** A function of DamQL: its name, how many arguments it takes, and whether it is an aggregate. */
internal class FunctionSignature(
    val name: String,
    val arguments: IntRange,
    val aggregate: Boolean,
)

/**
 * The functions of DamQL. Every one of them is pure: none reads a file, the network, the
 * environment or a clock, apart from `now`, which is the one moment a run of a query shares.
 * Adding a function means adding it here and to `docs/spec/damql.md`.
 */
internal object QueryFunctions {
    private const val MANY = Int.MAX_VALUE

    val all: List<FunctionSignature> =
        listOf(
            function("exists", 1),
            function("coalesce", 2..MANY),
            function("if", 3),
            function("lower", 1),
            function("upper", 1),
            function("trim", 1),
            function("len", 1),
            function("concat", 2..MANY),
            function("substr", 2..3),
            function("abs", 1),
            function("floor", 1),
            function("ceil", 1),
            function("toInt", 1),
            function("toFloat", 1),
            function("round", 1..2),
            function("integerDivide", 2),
            function("now", 0),
            function("time", 1),
            function("year", 1),
            function("month", 1),
            function("day", 1),
            function("weekday", 1),
            function("hour", 1),
            function("bucket", 2),
            function("shift", 2),
            function("has", 2),
            function("typeOf", 1),
            aggregate("count", 0..1),
            aggregate("sum", 1),
            aggregate("avg", 1),
            aggregate("min", 1),
            aggregate("max", 1),
            aggregate("countDistinct", 1),
            aggregate("first", 1),
            aggregate("last", 1),
            aggregate("argMax", 2),
            aggregate("argMin", 2),
        )

    private val byName: Map<String, FunctionSignature> = all.associateBy { it.name }
    private val byLowerCase: Map<String, FunctionSignature> = all.associateBy { it.name.lowercase() }

    /** The function written exactly [name], or `null`. */
    fun find(name: String): FunctionSignature? = byName[name]

    /** The function that [name] is in any letter case, or `null`. */
    fun findIgnoringCase(name: String): FunctionSignature? = byLowerCase[name.lowercase()]

    private fun function(
        name: String,
        arguments: Int,
    ) = FunctionSignature(name, arguments..arguments, aggregate = false)

    private fun function(
        name: String,
        arguments: IntRange,
    ) = FunctionSignature(name, arguments, aggregate = false)

    private fun aggregate(
        name: String,
        arguments: Int,
    ) = FunctionSignature(name, arguments..arguments, aggregate = true)

    private fun aggregate(
        name: String,
        arguments: IntRange,
    ) = FunctionSignature(name, arguments, aggregate = true)
}
