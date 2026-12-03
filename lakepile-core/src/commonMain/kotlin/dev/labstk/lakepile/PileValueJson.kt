package dev.labstk.lakepile

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * This value as compact JSON text, on one line.
 *
 * By default a time is written as `{"@time": "2026-11-22T10:00:00.000Z"}`, and
 * [PileValue.fromJson] reads the text back as exactly this value. With [plain] set, a time is
 * written as bare text, for a reader that only displays the result; that text does not read back
 * as a time.
 */
public fun PileValue.toJson(plain: Boolean = false): String {
    val sink = StringJsonSink()
    writeJson(this, sink, plain)
    return sink.toString()
}

/** This value as a kotlinx.serialization [JsonElement], by the same rules as [toJson]. */
public fun PileValue.toJsonElement(plain: Boolean = false): JsonElement =
    when (this) {
        PileValue.Null -> {
            JsonNull
        }

        is PileValue.Bool -> {
            JsonPrimitive(value)
        }

        is PileValue.Int -> {
            JsonPrimitive(value)
        }

        is PileValue.Float -> {
            JsonPrimitive(value)
        }

        is PileValue.Text -> {
            JsonPrimitive(value)
        }

        is PileValue.Time -> {
            if (plain) JsonPrimitive(formatTime(value)) else JsonObject(mapOf("@time" to JsonPrimitive(formatTime(value))))
        }

        is PileValue.List -> {
            JsonArray(items.map { it.toJsonElement(plain) })
        }

        is PileValue.Object -> {
            val content = LinkedHashMap<String, JsonElement>()
            for ((key, item) in fields) content[escapedKey(key)] = item.toJsonElement(plain)
            JsonObject(content)
        }
    }

/**
 * The value this kotlinx.serialization [JsonElement] stands for, by the same rules as
 * [PileValue.fromJson], and with the same failures.
 */
public fun JsonElement.toPileValue(): PileValue = PileValue.fromJson(toString())
