package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.PileValue

/** What a typed `update` stores, and the value that the class reads from it. */
internal class Updated<out T>(
    val data: PileValue.Object,
    val value: T,
)

/**
 * The content that a typed `update` stores, or null when there is none that keeps the fields the class
 * does not have and reads as what the function gave. [before] is what the class made of [stored], and
 * [after] what the function made of that. Fails as [read] does when the class cannot read [after].
 *
 * [keepUnknown] takes what was stored and what was read to belong together one by one. A class need not
 * read like that: a `HashSet` has an order of its own, and a serializer can sort, or read two texts as
 * the same key. Then it would store something else than what the function gave. So what it makes is
 * read again before it is used. Where it is not right, each field of the record that changed is taken
 * as the class has it.
 */
internal fun <T> updatedContent(
    stored: PileValue.Object,
    before: PileValue.Object,
    after: PileValue.Object,
    read: (PileValue.Object) -> T,
    write: (T) -> PileValue.Object,
): Updated<T>? {
    val given = read(after)
    val writtenAgain = write(given)
    for (keep in listOf(::keepUnknown, ::keepUnknownFields)) {
        val content = keep(stored, before, after)
        if (content == after) return Updated(content, given)
        val value =
            try {
                read(content)
            } catch (_: LakePileException) {
                continue
            }
        val readAgain = write(value)
        // A class can write a value in another way once it has read it, such as a set in another order.
        val names = readAgain.fields.keys + after.fields.keys + writtenAgain.fields.keys
        if (names.all { readAgain[it] == after[it] || readAgain[it] == writtenAgain[it] }) return Updated(content, value)
    }
    return null
}

/** [stored], with the fields that differ between [before] and [after] as they are in [after]. */
private fun keepUnknownFields(
    stored: PileValue.Object,
    before: PileValue.Object,
    after: PileValue.Object,
): PileValue.Object {
    val fields = LinkedHashMap(stored.fields)
    for (name in before.fields.keys) if (name !in after.fields) fields.remove(name)
    for ((name, value) in after.fields) if (name !in fields || before[name] != value) fields[name] = value
    return PileValue.Object(fields)
}

/**
 * [stored], with the difference between [before] and [after] applied to it: to its fields, to those of
 * the objects in it, and to the items of its lists. So a field that the class does not have stays.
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

        before == after -> {
            stored
        }

        stored is PileValue.Object && before is PileValue.Object && after is PileValue.Object -> {
            keepUnknown(stored, before, after)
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
