package dev.labstk.lakepile

import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Makes the id of a record that was added without one. */
public fun interface IdGenerator {
    /** A new id. A lake calls this once for every record added without an id. */
    public fun nextId(): String

    /** The generators that come with LakePile. */
    public companion object {
        /**
         * UUIDs of version 7 (RFC 9562), which is what a lake uses unless told otherwise:
         * `0193582a-6b2e-7c4f-9d1a-3b5e8f2a6c7d`. The first 48 bits are the time of [clock] in
         * milliseconds, so ids made later sort later. The other 74 bits are random and come from
         * the platform's cryptographic random source, so an id cannot be guessed.
         */
        public fun uuidVersion7(clock: Clock = Clock.System): IdGenerator =
            IdGenerator {
                val milliseconds = clock.now().toEpochMilliseconds().coerceIn(0, HybridTimestamp.MAX_MILLISECONDS)
                Uuid.random().toLongs { mostSignificantBits, leastSignificantBits ->
                    // The random UUID gives twelve random bits for the first half; its second half
                    // already has the variant bits a version 7 UUID needs, and 62 random ones.
                    val timeAndVersion = (milliseconds shl 16) or 0x7000L or (mostSignificantBits and 0xFFFL)
                    Uuid.fromLongs(timeAndVersion, leastSignificantBits).toString()
                }
            }

        /**
         * Ids that count up: `id-000001`, `id-000002`, and so on. For tests, where ids have to be
         * the same on every run. Such ids can be guessed, so never use this for real data.
         */
        public fun counting(prefix: String = "id-"): IdGenerator {
            var count = 0L
            return IdGenerator {
                count++
                prefix + count.toString().padStart(6, '0')
            }
        }
    }
}
