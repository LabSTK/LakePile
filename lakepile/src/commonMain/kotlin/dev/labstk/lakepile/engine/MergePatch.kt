package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileValue

/**
 * Applies a JSON merge patch (RFC 7396) to [target]: a field of [patch] replaces the field of the
 * same name, an object is merged into an object field by field, and a field that is null in the
 * patch is removed. Fields keep their place; new ones go to the end.
 */
internal fun mergePatch(
    target: PileValue.Object,
    patch: PileValue.Object,
): PileValue.Object {
    val result = LinkedHashMap(target.fields)
    for ((name, value) in patch.fields) {
        when (value) {
            PileValue.Null -> result.remove(name)
            is PileValue.Object -> result[name] = mergePatch(result[name] as? PileValue.Object ?: EMPTY_OBJECT, value)
            else -> result[name] = value
        }
    }
    return PileValue.Object(result)
}

internal val EMPTY_OBJECT: PileValue.Object = PileValue.Object(emptyMap())
