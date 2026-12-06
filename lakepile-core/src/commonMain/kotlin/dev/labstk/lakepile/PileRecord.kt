package dev.labstk.lakepile

import kotlin.time.Instant

/**
 * A record as a lake returns it: the content, and what the lake knows about it.
 *
 * `toString` prints the id, the times, the version and the number of fields, and not the
 * content, so that a record written to a log by accident gives nothing away. Print [data] when
 * the content is what is wanted.
 */
public data class PileRecord(
    /** The id, unique within the collection. */
    val id: String,
    /** The content. */
    val data: PileValue.Object,
    /** When the record first appeared in the lake. Set by the lake, and kept by every later version. */
    val createdAt: Instant,
    /** When this version was written. Set by the lake. */
    val updatedAt: Instant,
    /** The version stamp of this version. */
    val version: HybridTimestamp,
    /** `true` for a record that was deleted. A lake returns such a record only when asked for deleted ones. */
    val deleted: Boolean = false,
) {
    init {
        truncateToMilliseconds(createdAt)
        truncateToMilliseconds(updatedAt)
    }

    /**
     * The id, the times, the version and the number of fields. Never the content. An id is cut
     * to 40 characters and shown without its control characters; [id] has it as it is.
     */
    @OptIn(InternalLakePileApi::class)
    override fun toString(): String =
        "PileRecord(id=${printable(id)}, createdAt=${formatTime(createdAt)}, updatedAt=${formatTime(updatedAt)}, " +
            "version=$version, deleted=$deleted, fields=${data.fields.size})"

    /** Reading a record back from JSON. */
    public companion object {
        /**
         * Reads a record from the JSON form that [toJson] writes. Fails with `invalid_argument`
         * when the text is not that form, by the same rules as [PileValue.fromJson].
         */
        public fun fromJson(json: String): PileRecord = JsonReader(json).readSingleRecord()

        /**
         * Reads a record from JSON text given as UTF-8 bytes, by the rules of the other `fromJson`.
         * Bytes that are not valid UTF-8 fail with `invalid_argument`.
         */
        public fun fromJson(utf8: ByteArray): PileRecord = fromJson(decodeUtf8(utf8))
    }
}

/**
 * This record as one line of compact JSON:
 * `{"id":"…","createdAt":"…","updatedAt":"…","version":"…","data":{…}}`, with `"deleted":true`
 * before the data of a deleted record. The times are RFC 3339 text in UTC with milliseconds.
 * [plain] is passed on to the content ([PileValue.toJson]).
 */
public fun PileRecord.toJson(plain: Boolean = false): String {
    val sink = StringJsonSink()
    sink.append("{\"id\":")
    writeJsonString(id, sink)
    sink.append(",\"createdAt\":\"")
    sink.append(formatTime(createdAt))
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
 * A record as an application hands it to a lake: an id and the content. The lake adds the times
 * and the version.
 *
 * `toString` prints the id and the number of fields, and not the content.
 */
public data class RecordDraft(
    /** The id the record gets, unique within the collection. */
    val id: String,
    /** The content. */
    val data: PileValue.Object,
) {
    /** The id, cut and without control characters as in [PileRecord.toString], and the number of fields. Never the content. */
    @OptIn(InternalLakePileApi::class)
    override fun toString(): String = "RecordDraft(id=${printable(id)}, fields=${data.fields.size})"
}
