package dev.labstk.lakepile

import kotlin.time.Instant

/**
 * A value in a record: one of eight kinds, and nothing else.
 *
 * `toString` of a value prints its content, as typed JSON. It is the application's own data, so
 * nothing is hidden; [PileRecord] is the type that keeps the content out of its `toString`.
 *
 * Every value is immutable. A [List] or an [Object] copies what it is given, and is never nested
 * more than [MAX_NESTING_DEPTH] levels deep.
 */
public sealed interface PileValue {
    /** The value that says "nothing here". A field holding it is present, which a missing field is not. */
    public data object Null : PileValue {
        /** The value as typed JSON: `null`. */
        override fun toString(): String = "null"
    }

    /** `true` or `false`. */
    public data class Bool(
        /** The Kotlin value. */
        val value: Boolean,
    ) : PileValue {
        /** The value as typed JSON. */
        override fun toString(): String = toJson()
    }

    /** A whole number of 64 bits with a sign. It stays distinct from a [Float]: `1` is not `1.0`. */
    public data class Int(
        /** The Kotlin value. */
        val value: Long,
    ) : PileValue {
        /** The value as typed JSON. */
        override fun toString(): String = toJson()
    }

    /**
     * A fractional number, as a 64-bit IEEE 754 value. NaN and the infinities are not values:
     * creating one fails with `invalid_argument`.
     */
    public data class Float
        @Throws(LakePileException::class)
        constructor(
            /** The Kotlin value. Never NaN or infinite. */
            val value: Double,
        ) : PileValue {
            init {
                if (value.isNaN() || value.isInfinite()) {
                    throw LakePileException.InvalidArgument(
                        "NaN and the infinities cannot be stored as a number.",
                        "Store null, or leave the field out, when there is no number.",
                    )
                }
            }

            /** The value as typed JSON. */
            override fun toString(): String = toJson()
        }

    /** Text. */
    public data class Text(
        /** The Kotlin value. */
        val value: String,
    ) : PileValue {
        /** The value as typed JSON. */
        override fun toString(): String = toJson()
    }

    /**
     * A point in time, with millisecond precision. Anything finer in the [Instant] given is cut
     * off, not rounded. The time must lie in the years 0000 to 9999; any other fails with
     * `invalid_argument`.
     */
    public class Time
        @Throws(LakePileException::class)
        constructor(
            value: Instant,
        ) : PileValue {
            /** The time, cut to whole milliseconds. */
            public val value: Instant = truncateToMilliseconds(value)

            /** Two times are equal when they are the same millisecond. */
            override fun equals(other: Any?): Boolean = other is Time && other.value == value

            /** A hash that agrees with [equals]. */
            override fun hashCode(): kotlin.Int = value.hashCode()

            /** The time as typed JSON. */
            override fun toString(): String = toJson()
        }

    /** A list of values, in order. */
    public class List
        @Throws(LakePileException::class)
        constructor(
            items: kotlin.collections.List<PileValue>,
        ) : PileValue {
            /** The values, in order. A copy of what was given, which cannot be changed, also not through a cast or from Java. */
            public val items: kotlin.collections.List<PileValue> = ReadOnlyItems(items.toList())

            internal val depth: kotlin.Int = nestingDepthOf(this.items)

            /** Two lists are equal when they hold equal values in the same order. */
            override fun equals(other: Any?): Boolean = other is List && other.items == items

            /** A hash that agrees with [equals]. */
            override fun hashCode(): kotlin.Int = items.hashCode()

            /** The list as typed JSON. */
            override fun toString(): String = toJson()
        }

    /**
     * Fields with a name each. The order in which the fields were given is kept, and it is not
     * part of equality: two objects with the same fields in a different order are equal.
     */
    public class Object
        @Throws(LakePileException::class)
        constructor(
            fields: Map<String, PileValue>,
        ) : PileValue {
            /**
             * The fields, in the order they were given. A copy of what was given, which cannot be
             * changed, also not through a cast or from Java.
             */
            public val fields: Map<String, PileValue> = ReadOnlyFields(LinkedHashMap(fields))

            internal val depth: kotlin.Int = nestingDepthOf(this.fields.values)

            /** The value of the field [key], or `null` when the object has no such field. */
            public operator fun get(key: String): PileValue? = fields[key]

            /** Two objects are equal when they have the same fields with equal values, in any order. */
            override fun equals(other: Any?): Boolean = other is Object && other.fields == fields

            /** A hash that agrees with [equals]. */
            override fun hashCode(): kotlin.Int = fields.hashCode()

            /** The object as typed JSON. */
            override fun toString(): String = toJson()
        }

    /** Ways to make a value. */
    public companion object {
        /** How deep lists and objects can be nested in any value. A lake's own limit is lower by default. */
        public const val MAX_NESTING_DEPTH: kotlin.Int = 128

        /**
         * The value for a Kotlin value: `null`, a `Boolean`, a whole number (`Byte`, `Short`, `Int`,
         * `Long`), a fractional number (`Float`, `Double`), a `String`, an [Instant], a list or an
         * array of these (an `Array`, or an array of numbers or Booleans such as `IntArray`), a
         * `Map` with `String` keys, or a [PileValue] itself.
         *
         * Anything else fails with `invalid_argument`.
         */
        @Throws(LakePileException::class)
        public fun of(value: Any?): PileValue = convert(value, 1)

        /**
         * Reads a value from JSON text.
         *
         * A whole number becomes an [Int] and any other number a [Float]. An object of the form
         * `{"@time": "2026-11-22T10:00:00.000Z"}` becomes a [Time]. A key written with `@@` in
         * front stands for the same key with one `@` less.
         *
         * Fails with `invalid_argument` when the text is not valid JSON, has the same key twice in
         * an object, holds a whole number that does not fit in 64 bits, or misuses `@time`; and
         * with `limit_exceeded` when it is nested more than [MAX_NESTING_DEPTH] levels deep.
         */
        @Throws(LakePileException::class)
        public fun fromJson(json: String): PileValue = JsonReader(json).readSingleValue()

        /**
         * Reads a value from JSON text given as UTF-8 bytes, by the rules of the other `fromJson`.
         * Bytes that are not valid UTF-8 fail with `invalid_argument`; nothing is replaced or skipped.
         */
        @Throws(LakePileException::class)
        public fun fromJson(utf8: ByteArray): PileValue = fromJson(decodeUtf8(utf8))

        private fun convert(
            value: Any?,
            depth: kotlin.Int,
        ): PileValue {
            if (depth > MAX_NESTING_DEPTH + 1) throw nestingTooDeep()
            return when (value) {
                null -> {
                    Null
                }

                is PileValue -> {
                    value
                }

                is Boolean -> {
                    Bool(value)
                }

                is Byte -> {
                    Int(value.toLong())
                }

                is Short -> {
                    Int(value.toLong())
                }

                is kotlin.Int -> {
                    Int(value.toLong())
                }

                is Long -> {
                    Int(value)
                }

                is kotlin.Float -> {
                    Float(value.toDouble())
                }

                is Double -> {
                    Float(value)
                }

                is String -> {
                    Text(value)
                }

                is Instant -> {
                    Time(value)
                }

                is Map<*, *> -> {
                    val fields = LinkedHashMap<String, PileValue>()
                    for ((key, item) in value) {
                        if (key !is String) {
                            throw LakePileException.InvalidArgument(
                                "A map can be stored only when its keys are of type String.",
                                "Turn the keys into text first.",
                            )
                        }
                        fields[key] = convert(item, depth + 1)
                    }
                    Object(fields)
                }

                is Iterable<*> -> {
                    List(value.map { convert(it, depth + 1) })
                }

                is Array<*> -> {
                    List(value.map { convert(it, depth + 1) })
                }

                is IntArray -> {
                    List(value.map { Int(it.toLong()) })
                }

                is LongArray -> {
                    List(value.map { Int(it) })
                }

                is ShortArray -> {
                    List(value.map { Int(it.toLong()) })
                }

                is ByteArray -> {
                    List(value.map { Int(it.toLong()) })
                }

                is DoubleArray -> {
                    List(value.map { Float(it) })
                }

                is FloatArray -> {
                    List(value.map { Float(it.toDouble()) })
                }

                is BooleanArray -> {
                    List(value.map { Bool(it) })
                }

                else -> {
                    val type = value::class.simpleName
                    throw LakePileException.InvalidArgument(
                        "A value of type ${type ?: "unknown"} cannot be stored.",
                        when {
                            type == "Instant" -> {
                                "This is not the Instant of Kotlin, kotlin.time.Instant. " +
                                    "Turn a java.time.Instant into one: value.toKotlinInstant()."
                            }

                            value is Enum<*> -> {
                                "Give the text that the entry of the enum is stored as: its name, or its @SerialName."
                            }

                            else -> {
                                "A value is null, a Boolean, a whole or fractional number, a String, a kotlin.time.Instant, " +
                                    "a list of values, or a Map with String keys. Convert anything else to one of these."
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Collects the fields of a [pileObject]. */
@PileValueDsl
public class PileObjectBuilder internal constructor() {
    private val fields = LinkedHashMap<String, PileValue>()

    /**
     * Adds a field named by this string. The value is anything [PileValue.of] accepts. A name
     * used twice keeps the last value.
     *
     * `to` binds tighter than `?:`, so a value with a default goes in parentheses:
     * `"name" to (nickname ?: "none")`. Without them the field holds [value] as it is, null
     * included, and the default goes nowhere.
     */
    public infix fun String.to(value: Any?) {
        fields[this] = PileValue.of(value)
    }

    /**
     * Cannot be called: the name of a field is a `String` that is never null. It is here so that a
     * line such as `key to 1`, with a `key` that can be null, does not compile. Kotlin's own `to`
     * would make a pair of it, and the field would be left out without a word.
     */
    @Deprecated("The name of a field is a String that is never null: (name ?: \"unknown\") to value.", level = DeprecationLevel.ERROR)
    public infix fun Any?.to(value: Any?): Unit =
        throw LakePileException.InvalidArgument(
            "The name of a field is not a String, or can be null.",
            "Write the name as a String that is never null: (name ?: \"unknown\") to value.",
        )

    internal fun build(): PileValue.Object = PileValue.Object(fields)
}

/**
 * Builds an object value, field by field:
 *
 * `pileObject { "type" to "run"; "kilometers" to 8.4 }`
 *
 * A value is anything [PileValue.of] accepts, including a nested `pileObject { }` and a list.
 */
@Throws(LakePileException::class)
public fun pileObject(block: PileObjectBuilder.() -> Unit): PileValue.Object = PileObjectBuilder().apply(block).build()

/** A list value of the [items], each of which is anything [PileValue.of] accepts. */
@Throws(LakePileException::class)
public fun pileListOf(vararg items: Any?): PileValue.List = PileValue.List(items.map { PileValue.of(it) })

internal const val MIN_TIME_MILLISECONDS: Long = -62_167_219_200_000L // 0000-01-01T00:00:00.000Z
internal const val MAX_TIME_MILLISECONDS: Long = 253_402_300_799_999L // 9999-12-31T23:59:59.999Z

internal fun timeOutOfRange(): LakePileException =
    LakePileException.InvalidArgument(
        "A time must lie in the years 0000 to 9999.",
        "Check the unit of the number the time was made from: seconds and milliseconds are easily mixed up.",
    )

/** [character] is the place in a JSON text at which the value goes too deep, counted from 1, when it came from one. */
internal fun nestingTooDeep(character: Int? = null): LakePileException =
    LakePileException.LimitExceeded(
        "A value is nested more than ${PileValue.MAX_NESTING_DEPTH} levels deep" +
            (if (character == null) "." else ", at character $character."),
        "Flatten the structure. No value can be nested deeper, and a lake takes a record of at most ${PileLimits.MAX_NESTING_DEPTH} levels.",
    )

/** Cuts [instant] to whole milliseconds, and refuses one outside the years 0000 to 9999. */
internal fun truncateToMilliseconds(instant: Instant): Instant {
    val seconds = instant.epochSeconds
    if (seconds < MIN_TIME_MILLISECONDS / 1000 || seconds > MAX_TIME_MILLISECONDS / 1000) throw timeOutOfRange()
    val milliseconds = seconds * 1000 + instant.nanosecondsOfSecond / 1_000_000
    return Instant.fromEpochMilliseconds(milliseconds)
}

/** The items of a list as a list that cannot be changed: it has no way to change it, whatever it is cast to. */
private class ReadOnlyItems(
    private val items: List<PileValue>,
) : AbstractList<PileValue>() {
    override val size: Int get() = items.size

    override fun get(index: Int): PileValue = items[index]
}

/**
 * The fields of an object as a map that cannot be changed. The map, its keys, its values, its
 * entries and each entry have no way to change anything, whatever they are cast to.
 */
private class ReadOnlyFields(
    private val fields: Map<String, PileValue>,
) : AbstractMap<String, PileValue>() {
    override val entries: Set<Map.Entry<String, PileValue>> =
        object : AbstractSet<Map.Entry<String, PileValue>>() {
            override val size: Int get() = fields.size

            override fun iterator(): Iterator<Map.Entry<String, PileValue>> {
                val inside = fields.entries.iterator()
                return object : Iterator<Map.Entry<String, PileValue>> {
                    override fun hasNext(): Boolean = inside.hasNext()

                    override fun next(): Map.Entry<String, PileValue> = inside.next().let { ReadOnlyField(it.key, it.value) }
                }
            }
        }

    override val size: Int get() = fields.size

    // The two below would otherwise search the entries one by one.
    override fun get(key: String): PileValue? = fields[key]

    override fun containsKey(key: String): Boolean = fields.containsKey(key)
}

private class ReadOnlyField(
    override val key: String,
    override val value: PileValue,
) : Map.Entry<String, PileValue> {
    override fun equals(other: Any?): Boolean = other is Map.Entry<*, *> && other.key == key && other.value == value

    // As every entry of a map hashes, so that the hash of the fields is that of any equal map.
    override fun hashCode(): Int = key.hashCode() xor value.hashCode()

    override fun toString(): String = "$key=$value"
}

private fun nestingDepthOf(children: Collection<PileValue>): Int {
    var deepest = 0
    for (child in children) {
        val depth =
            when (child) {
                is PileValue.List -> child.depth
                is PileValue.Object -> child.depth
                else -> 0
            }
        if (depth > deepest) deepest = depth
    }
    if (deepest + 1 > PileValue.MAX_NESTING_DEPTH) throw nestingTooDeep()
    return deepest + 1
}

/** How deep [value] is nested: 0 for a scalar, 1 for a list or an object of scalars, and so on. */
internal fun nestingDepth(value: PileValue): Int =
    when (value) {
        is PileValue.List -> value.depth
        is PileValue.Object -> value.depth
        else -> 0
    }
