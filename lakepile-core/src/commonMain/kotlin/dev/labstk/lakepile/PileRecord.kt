package dev.labstk.lakepile

import kotlin.time.Instant

/**
 * A record as a lake returns it: the content, and what the lake knows about it.
 *
 * `toString` prints the id, the times, the version and the number of fields, and not the
 * content, so that a record written to a log by accident gives nothing away. Print [data] when
 * the content is what is wanted.
 */
public data class PileRecord
    @Throws(LakePileException::class)
    constructor(
        /** The id, unique within the collection. */
        val id: String,
        /** The content. */
        val data: PileValue.Object,
        /** When the data was made, at its source. The write says so, or the lake when the write gives no time. */
        val createdAt: Instant,
        /** When the lake this record was read from first stored it. Every copy of a lake sets its own. */
        val ingestedAt: Instant,
        /** When this version was written: the time in [version]. */
        val updatedAt: Instant,
        /** The version stamp of this version. */
        val version: HybridTimestamp,
        /** `true` for a record that was deleted. A lake returns such a record only when asked for deleted ones. */
        val deleted: Boolean = false,
    ) {
        init {
            truncateToMilliseconds(createdAt)
            truncateToMilliseconds(ingestedAt)
            truncateToMilliseconds(updatedAt)
        }

        /**
         * The id, the times, the version and the number of fields. Never the content. An id is cut
         * to 40 characters and shown without its control characters; [id] has it as it is.
         */
        @OptIn(InternalLakePileApi::class)
        override fun toString(): String =
            "PileRecord(id=${printable(id)}, createdAt=${formatTime(createdAt)}, ingestedAt=${formatTime(ingestedAt)}, " +
                "updatedAt=${formatTime(updatedAt)}, version=$version, deleted=$deleted, fields=${data.fields.size})"

        /** Reading a record back from JSON. */
        public companion object {
            /**
             * Reads a record from the JSON form that [toJson] writes. Fails with `invalid_argument`
             * when the text is not that form, by the same rules as [PileValue.fromJson].
             */
            @Throws(LakePileException::class)
            public fun fromJson(json: String): PileRecord = JsonReader(json).readSingleRecord()

            /**
             * Reads a record from JSON text given as UTF-8 bytes, by the rules of the other `fromJson`.
             * Bytes that are not valid UTF-8 fail with `invalid_argument`.
             */
            @Throws(LakePileException::class)
            public fun fromJson(utf8: ByteArray): PileRecord = fromJson(decodeUtf8(utf8))
        }
    }

/**
 * This record as one line of compact JSON:
 * `{"id":"…","createdAt":"…","ingestedAt":"…","updatedAt":"…","version":"…","data":{…}}`, with
 * `"deleted":true` before the data of a deleted record. The times are RFC 3339 text in UTC with milliseconds.
 * [plain] is passed on to the content ([PileValue.toJson]).
 */
public fun PileRecord.toJson(plain: Boolean = false): String {
    val sink = StringJsonSink()
    sink.append("{\"id\":")
    writeJsonString(id, sink)
    sink.append(",\"createdAt\":\"")
    sink.append(formatTime(createdAt))
    sink.append("\",\"ingestedAt\":\"")
    sink.append(formatTime(ingestedAt))
    sink.append("\",\"updatedAt\":\"")
    sink.append(formatTime(updatedAt))
    sink.append("\",\"version\":\"")
    sink.append(version.toString())
    sink.append('"')
    if (deleted) sink.append(",\"deleted\":true")
    sink.append(",\"data\":")
    writeJson(data, sink, plain)
    sink.append('}')
    return sink.toString()
}

/**
 * A record as an application hands it to a lake: an id, the content and, when the application
 * knows it, the time the data was made. The lake adds the other times and the version.
 *
 * `toString` prints the id and the number of fields, and not the content.
 */
public data class RecordDraft
    @Throws(LakePileException::class)
    constructor(
        /** The id the record gets, unique within the collection. */
        val id: String,
        /** The content. */
        val data: PileValue.Object,
        /**
         * When the data was made, at its source. Default `null`: a new record gets the time of the
         * lake's clock, and a record that exists keeps the time it has. A lake cuts a given time to
         * whole milliseconds, and refuses one that is further ahead of its clock than
         * [PileLimits.aheadOfClock].
         */
        val createdAt: Instant? = null,
    ) {
        init {
            if (createdAt != null) truncateToMilliseconds(createdAt)
        }

        /**
         * The id, cut and without control characters as in [PileRecord.toString], [createdAt] when
         * there is one, and the number of fields. Never the content.
         */
        @OptIn(InternalLakePileApi::class)
        override fun toString(): String =
            "RecordDraft(id=${printable(id)}, " + (if (createdAt == null) "" else "createdAt=${formatTime(createdAt)}, ") +
                "fields=${data.fields.size})"
    }
