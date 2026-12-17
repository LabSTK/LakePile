package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.PileValue

/**
 * The content that a typed `update` stores: [stored], with the difference between [before] and [after]
 * applied to it. [before] is what the class made of [stored], and [after] what the function made of
 * that. So a field that the class does not have stays.
 */
internal fun keepUnknown(
    stored: PileValue.Object,
    before: PileValue.Object,
    after: PileValue.Object,
): PileValue.Object {
    val fields = LinkedHashMap(stored.fields)
    for (name in before.fields.keys) if (name !in after.fields) fields.remove(name)
    for ((name, value) in after.fields) fields[name] = keepUnknown(stored[name], before[name], value)
    return PileValue.Object(fields)
}

private fun keepUnknown(
    stored: PileValue?,
    before: PileValue?,
    after: PileValue,
): PileValue =
    when {
        stored == null -> {
            after
        }

        stored is PileValue.Object && before is PileValue.Object && after is PileValue.Object -> {
            keepUnknown(stored, before, after)
        }

        before == after -> {
            stored
        }

        // A set drops an item that is there twice. Then the items stored and the items read do not belong together one by one.
        stored is PileValue.List && before is PileValue.List && after is PileValue.List && stored.items.size == before.items.size -> {
            keepUnknownInItems(stored.items, before.items, after.items)
        }

        else -> {
            after
        }
    }

/**
 * Items that are the same before and after belong together, in order. In a list that is as long as
 * before, so do the ones that are left. In any other list it cannot be known which of them is an old
 * one that changed, and they are taken as they are.
 */
private fun keepUnknownInItems(
    stored: List<PileValue>,
    before: List<PileValue>,
    after: List<PileValue>,
): PileValue.List {
    val places = HashMap<PileValue, ArrayDeque<Int>>()
    before.forEachIndexed { place, item -> places.getOrPut(item) { ArrayDeque() }.addLast(place) }
    val placesBefore = after.map { places[it]?.removeFirstOrNull() }
    val left = ArrayDeque(if (before.size == after.size) places.values.flatten().sorted() else emptyList())
    return PileValue.List(
        after.mapIndexed { index, item ->
            val place = placesBefore[index] ?: left.removeFirstOrNull()
            if (place == null) item else keepUnknown(stored[place], before[place], item)
        },
    )
}
