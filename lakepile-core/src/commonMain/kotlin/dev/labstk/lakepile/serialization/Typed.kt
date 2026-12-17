package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.printable
import kotlin.time.Instant

/**
 * A record of a [TypedCollection]: the value, and what the lake knows about it.
 *
 * `toString` prints the id and the times and not the value, so that a record written to a log by
 * accident gives nothing away. Print [value] when the content is what is wanted.
 */
public data class Typed<out T>(
    /** The id, unique within the collection. */
    val id: String,
    /** The content, as the class reads it. Fields that the class does not have are not in it. */
    val value: T,
    /** When the data was made, at its source. The write says so, or the lake when the write gives no time. */
    val createdAt: Instant,
    /** When the lake this record was read from first stored it. */
    val ingestedAt: Instant,
    /** When the record was last written. */
    val updatedAt: Instant,
) {
    /** The id, cut to 40 characters and without its control characters, and the times. Never the value. */
    @OptIn(InternalLakePileApi::class)
    override fun toString(): String = "Typed(id=${printable(id)}, createdAt=$createdAt, ingestedAt=$ingestedAt, updatedAt=$updatedAt)"
}
