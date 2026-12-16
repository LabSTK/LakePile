package dev.labstk.lakepile

import kotlin.time.Instant

/**
 * One change to one record, as a lake keeps it and as it travels between copies of a lake. A
 * change always carries the whole new version of the record, never a difference. It carries
 * what is the same in every copy: when a copy first stored the record ([PileRecord.ingestedAt])
 * is not part of it.
 */
public sealed interface PileOperation {
    /** The collection the record is in. */
    public val collection: String

    /** The id of the record. */
    public val id: String

    /** The version stamp of this change. Of two changes to one record, the larger stamp wins. */
    public val version: HybridTimestamp

    /** When the data of the record was made, at its source. */
    public val createdAt: Instant

    /** When this change was made: the time in [version]. A lake refuses a change in which the two differ. */
    public val updatedAt: Instant

    /** Writes a version of a record, complete with its content. */
    public data class Put
        @Throws(LakePileException::class)
        constructor(
            override val collection: String,
            override val id: String,
            override val version: HybridTimestamp,
            override val createdAt: Instant,
            override val updatedAt: Instant,
            /** The whole content of this version. */
            val data: PileValue.Object,
        ) : PileOperation {
            init {
                truncateToMilliseconds(createdAt)
                truncateToMilliseconds(updatedAt)
            }

            /**
             * Everything but the content, of which only the number of fields is printed. The
             * collection and the id are cut and shown without control characters.
             */
            @OptIn(InternalLakePileApi::class)
            override fun toString(): String =
                "Put(collection=${printable(collection)}, id=${printable(id)}, version=$version, createdAt=${formatTime(createdAt)}, " +
                    "updatedAt=${formatTime(updatedAt)}, fields=${data.fields.size})"
        }

    /** Deletes a record. The deletion is itself a version of the record, and is kept for a while. */
    public data class Delete
        @Throws(LakePileException::class)
        constructor(
            override val collection: String,
            override val id: String,
            override val version: HybridTimestamp,
            override val createdAt: Instant,
            override val updatedAt: Instant,
        ) : PileOperation {
            init {
                truncateToMilliseconds(createdAt)
                truncateToMilliseconds(updatedAt)
            }

            /** The collection and the id, cut and shown without control characters, the version and the times. */
            @OptIn(InternalLakePileApi::class)
            override fun toString(): String =
                "Delete(collection=${printable(collection)}, id=${printable(id)}, version=$version, " +
                    "createdAt=${formatTime(createdAt)}, updatedAt=${formatTime(updatedAt)})"
        }
}
