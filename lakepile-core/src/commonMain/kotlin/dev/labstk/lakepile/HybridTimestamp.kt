package dev.labstk.lakepile

import kotlin.uuid.Uuid

private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Identifies one copy of a lake: a random 64-bit number, made once when the lake is created.
 * It is the last part of every [HybridTimestamp] the copy hands out.
 */
public data class ReplicaId(
    /** The 64 bits. They are compared as a number without a sign. */
    val value: Long,
) : Comparable<ReplicaId> {
    /** Orders replica ids as numbers without a sign, which is also the order of their text. */
    override fun compareTo(other: ReplicaId): Int = value.toULong().compareTo(other.value.toULong())

    /** Sixteen lowercase hex digits. */
    override fun toString(): String = hex(value, 16)

    /** Ways to make a replica id. */
    public companion object {
        /** A new replica id from the platform's cryptographic random source. */
        public fun random(): ReplicaId =
            Uuid.random().toLongs { mostSignificantBits, leastSignificantBits ->
                // A random UUID has six fixed bits. These are 48 and 16 of its random ones.
                ReplicaId((mostSignificantBits and -0x10000L) or (leastSignificantBits and 0xFFFFL))
            }
    }
}

/**
 * The version stamp of one write, from a hybrid logical clock: wall-clock milliseconds, a counter
 * for writes within the same millisecond, and the replica that made the write.
 *
 * Stamps are ordered by milliseconds, then counter, then replica. When two copies of a lake
 * changed the same record, the version with the larger stamp wins.
 */
public data class HybridTimestamp
    @Throws(LakePileException::class)
    constructor(
        /**
         * Milliseconds since 1970-01-01T00:00:00Z. They fit in 48 bits and end with the year 9999,
         * so the time of a version is always a time a record can have.
         */
        val milliseconds: Long,
        /** Counts the stamps handed out within one millisecond, in 16 bits. */
        val counter: Int,
        /** The copy of the lake that made the stamp. */
        val replica: ReplicaId,
    ) : Comparable<HybridTimestamp> {
        init {
            if (milliseconds !in 0..MAX_MILLISECONDS || counter !in 0..MAX_COUNTER) {
                throw LakePileException.InvalidArgument(
                    "A version stamp has milliseconds from 1970 to the end of the year 9999 and a counter in 16 bits; " +
                        "this one is outside that.",
                )
            }
        }

        /** Orders stamps by milliseconds, then counter, then replica. */
        override fun compareTo(other: HybridTimestamp): Int {
            if (milliseconds != other.milliseconds) return milliseconds.compareTo(other.milliseconds)
            if (counter != other.counter) return counter.compareTo(other.counter)
            return replica.compareTo(other.replica)
        }

        /**
         * The fixed-width text form, `mmmmmmmmmmmm-cccc-rrrrrrrrrrrrrrrr` in lowercase hex. Texts
         * sort in the same order as the stamps they stand for.
         */
        override fun toString(): String = "${hex(milliseconds, 12)}-${hex(counter.toLong(), 4)}-$replica"

        /** Reading a stamp back from its text. */
        public companion object {
            internal const val MAX_MILLISECONDS: Long = MAX_TIME_MILLISECONDS
            internal const val MAX_COUNTER: Int = 0xFFFF
            private const val TEXT_LENGTH = 34

            /**
             * Reads the text form that [toString] writes. Anything else fails with `invalid_argument`,
             * and so does a stamp after the year 9999.
             */
            @Throws(LakePileException::class)
            public fun parse(text: String): HybridTimestamp =
                parseOrNull(text) ?: throw LakePileException.InvalidArgument(
                    "A version stamp is written as 12, 4 and 16 lowercase hex digits with '-' between them, and does not lie " +
                        "after the year 9999; this text is not one.",
                )

            /** The stamp that [text] is, or `null` when it is none. */
            internal fun parseOrNull(text: String): HybridTimestamp? {
                if (text.length == TEXT_LENGTH && text[12] == '-' && text[17] == '-') {
                    val milliseconds = unhex(text, 0, 12)
                    val counter = unhex(text, 13, 4)
                    val replica = unhex(text, 18, 16)
                    if (milliseconds != null && milliseconds <= MAX_MILLISECONDS.toULong() && counter != null && replica != null) {
                        return HybridTimestamp(milliseconds.toLong(), counter.toInt(), ReplicaId(replica.toLong()))
                    }
                }
                return null
            }
        }
    }

private fun hex(
    value: Long,
    digits: Int,
): String {
    val text = CharArray(digits)
    var rest = value
    for (index in digits - 1 downTo 0) {
        text[index] = HEX_DIGITS[(rest and 0xF).toInt()]
        rest = rest ushr 4
    }
    return text.concatToString()
}

private fun unhex(
    text: String,
    start: Int,
    digits: Int,
): ULong? {
    var value = 0UL
    for (index in start until start + digits) {
        val digit = HEX_DIGITS.indexOf(text[index])
        if (digit < 0) return null
        value = (value shl 4) or digit.toULong()
    }
    return value
}
