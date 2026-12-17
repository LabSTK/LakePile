@file:OptIn(InternalLakePileApi::class, ExperimentalSerializationApi::class)

package dev.labstk.lakepile.serialization

import dev.labstk.lakepile.InternalLakePileApi
import dev.labstk.lakepile.LakePile
import dev.labstk.lakepile.LakePileException
import dev.labstk.lakepile.OwnDispatcher
import dev.labstk.lakepile.PileCollection
import dev.labstk.lakepile.PileRecord
import dev.labstk.lakepile.PileValue
import dev.labstk.lakepile.Query
import dev.labstk.lakepile.QueryBuilder
import dev.labstk.lakepile.QueryParams
import dev.labstk.lakepile.RecordDraft
import dev.labstk.lakepile.printable
import dev.labstk.lakepile.queryParamsOf
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.serializer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.typeOf
import kotlin.time.Instant

/**
 * The collection named [name], with its records as values of the class [T]:
 *
 * `val workouts = lake.collection<Workout>("workouts")`
 *
 * [T] is marked `@Serializable`. It is the same collection as `lake.collection(name)`, seen through the
 * class: nothing is created by asking, and records of any other shape can be in it too.
 *
 * Fails with `invalid_argument` when the name is not valid, and when [T] has no serializer or is not
 * stored as an object.
 */
@Throws(LakePileException::class)
public inline fun <reified T : Any> LakePile.collection(name: String): TypedCollection<T> =
    typedCollection(collection(name), serializerOf({ typeOf<T>() }) { serializer<T>() })

@PublishedApi
@Throws(LakePileException::class)
internal fun <T : Any> typedCollection(
    records: PileCollection,
    serializer: KSerializer<T>,
): TypedCollection<T> {
    checkStoredAsObject(serializer.descriptor)
    return TypedCollection(records, serializer)
}

/**
 * A collection whose records are read and written as values of the class [T]. Get one with
 * `lake.collection<Workout>("workouts")`.
 *
 * The lake itself knows no class. A record that does not fit [T] fails the call that reads it with
 * `invalid_argument`, and the message names the record, the field and what is wrong with it.
 *
 * What this has no call for, such as `clear`, `deleteWhere` and `describe`, is on the collection without
 * the class: `lake.collection("workouts")`.
 */
public class TypedCollection<T : Any> internal constructor(
    private val records: PileCollection,
    private val serializer: KSerializer<T>,
) {
    /** The name of the collection. */
    public val name: String get() = records.name

    private val type = className(serializer.descriptor)

    /**
     * Stores [value] as a new record with an id made by the lake. Every property is stored, also one
     * that holds its default or null.
     *
     * [createdAt] says when the data was made, at its source. Default `null`: the time of the lake's
     * clock. It is as in [PileCollection.add].
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun add(
        value: T,
        createdAt: Instant? = null,
    ): Typed<T> {
        val written = working { written(null, value) }
        return typed(records.add(written.data, createdAt), written.readBack)
    }

    /**
     * Stores a new record under [id] and never overwrites: when the id exists with the same content,
     * nothing changes and the existing record is returned; with other content it fails with
     * `already_exists`. [createdAt] is as in [add].
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun insert(
        id: String,
        value: T,
        createdAt: Instant? = null,
    ): Typed<T> {
        val written = working { written(id, value) }
        return typed(records.insert(RecordDraft(id, written.data, createdAt)), written.readBack)
    }

    /**
     * Stores [value] under [id], whether or not the id exists. An existing record is replaced as a
     * whole: **a field that [T] does not have is removed from it.** Use [update] to keep such fields.
     *
     * A record that is replaced keeps its `ingestedAt`, and its `createdAt` unless [createdAt] gives
     * one.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun put(
        id: String,
        value: T,
        createdAt: Instant? = null,
    ): Typed<T> {
        val written = working { written(id, value) }
        return typed(records.put(RecordDraft(id, written.data, createdAt)), written.readBack)
    }

    /** The record with this [id], or `null` when there is none. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun get(id: String): Typed<T>? {
        val record = records.get(id) ?: return null
        return working { read(record) }
    }

    /**
     * Changes the record [id] to what [change] makes of it, and gives the record as it is then:
     *
     * `workouts.update(id) { it.copy(minutes = it.minutes + 1) }`
     *
     * Reading and writing are one step, as in [PileCollection.update]: no other write of this lake
     * comes between them. [change] works out the new value and does nothing else. It calls nothing on
     * the lake, and it can be run more than once. When it throws, nothing is changed. A record that
     * does not exist fails with `not_found`.
     *
     * **A field that [T] does not have stays in the record:** a newer version of the application may
     * have stored it. Use [put] to store what [T] has and nothing else. An object in the place of
     * another counts as the same one, and keeps such fields of the old one. They are lost where it
     * cannot be told what belongs together: in an item that changed while its list got longer or
     * shorter, in an entry of a map under a new key, and in a property that [T] reads in another order
     * than it is stored, when it changed.
     *
     * Fails with `invalid_argument`, and changes nothing, when a field that [T] reads and does not
     * write would hide what [change] gave.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun update(
        id: String,
        change: (T) -> T,
    ): Typed<T> {
        var changed: T? = null
        val record =
            records.update(id) { stored ->
                val value = decoded(id, stored)
                val before = encoded(id, value)
                val after = encoded(id, change(value))
                val updated =
                    updatedContent(stored, before, after, read = { readBack(id, it) }, write = { encoded(id, it) })
                        ?: throw LakePileException.InvalidArgument(
                            cannotBeStored(id) + "next to the fields that the class does not write, " +
                                "it would not be read as what the function gave.",
                            "Use put: it stores what the class has, and nothing else.",
                        )
                changed = updated.value
                updated.data
            }
        return typed(record, checkNotNull(changed))
    }

    /** Deletes the record [id]. Returns `false`, and changes nothing, when there is none. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun delete(id: String): Boolean = records.delete(id)

    /**
     * The records of this collection that a query gives, in the order of the query. Default: every
     * record, in the order in which the lake first stored them. Which queries it takes and which limits
     * hold is as in [PileCollection.find].
     *
     * One record that does not fit [T] makes the call fail: none is ever left out without a word.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(
        query: Query = Query.All,
        params: QueryParams = QueryParams.Empty,
    ): List<Typed<T>> = read(records.find(query, params))

    /**
     * The records that a query written as DamQL text gives, with the values of its parameters as
     * pairs: `workouts.find("where activity == :activity | limit 20", "activity" to "run")`.
     *
     * [timeZone] is the time zone the query runs in. Default `null`: the one the text sets, and
     * UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(
        damql: String,
        vararg params: Pair<String, Any?>,
        timeZone: String? = null,
    ): List<Typed<T>> = find(damql, queryParamsOf(*params), timeZone)

    /**
     * The records that a query written as DamQL text gives, with the values of its parameters as
     * [QueryParams]. [timeZone] is the time zone it runs in. Default `null`: the one the text
     * sets, and UTC when it sets none.
     */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(
        damql: String,
        params: QueryParams,
        timeZone: String? = null,
    ): List<Typed<T>> = read(records.find(damql, params, timeZone))

    /** The records that a query built here gives: `workouts.find { where { field("minutes") gt 30 }; limit(20) }`. */
    @Throws(LakePileException::class, CancellationException::class)
    public suspend fun find(block: QueryBuilder.() -> Unit): List<Typed<T>> = read(records.find(block))

    /** Reading and writing a class takes time as well, so it is not done on the thread of the caller. */
    private suspend fun <R> working(work: () -> R): R = (records as? OwnDispatcher)?.onOwnDispatcher(work) ?: work()

    private suspend fun read(found: List<PileRecord>): List<Typed<T>> = working { found.map(::read) }

    private fun read(record: PileRecord): Typed<T> = typed(record, decoded(record.id, record.data))

    private fun typed(
        record: PileRecord,
        value: T,
    ): Typed<T> = Typed(record.id, value, record.createdAt, record.ingestedAt, record.updatedAt)

    private class Written<T>(
        val data: PileValue.Object,
        val readBack: T,
    )

    /**
     * What [value] is stored as, and what is read from that: times are cut to milliseconds. It is read
     * back before anything is stored, so a class that cannot read what it writes loses no record.
     */
    private fun written(
        id: String?,
        value: T,
    ): Written<T> = encoded(id, value).let { Written(it, readBack(id, it)) }

    private fun encoded(
        id: String?,
        value: T,
    ): PileValue.Object =
        encode(serializer, value) { cannotBeStored(id) } as? PileValue.Object
            ?: throw LakePileException.InvalidArgument(cannotBeStored(id) + "it is not stored as an object.")

    private fun decoded(
        id: String,
        data: PileValue.Object,
    ): T = decode(serializer, data) { "Record '${printable(id)}' in collection '$name' cannot be read as $type: " }

    private fun readBack(
        id: String?,
        data: PileValue.Object,
    ): T = decode(serializer, data) { cannotBeStored(id) + "it could not be read back as $type: " }

    private fun cannotBeStored(id: String?): String =
        if (id == null) {
            "A $type cannot be stored in collection '$name': "
        } else {
            "Record '${printable(id)}' in collection '$name' cannot be stored: "
        }
}

/** Refuses a class that no record can hold, before anything is stored. */
private fun checkStoredAsObject(descriptor: SerialDescriptor) {
    var content = descriptor
    while (content.isInline) content = content.getElementDescriptor(0)
    when (content.kind) {
        StructureKind.CLASS, StructureKind.OBJECT, StructureKind.MAP, PolymorphicKind.SEALED -> {}

        PolymorphicKind.OPEN -> {
            throw LakePileException.InvalidArgument(
                "${className(descriptor)} $OPEN_CLASS, so it is not known which class to read.",
                OPEN_CLASS_HINT,
            )
        }

        else -> {
            throw LakePileException.InvalidArgument(
                "A record holds an object, and ${className(descriptor)} is not stored as one.",
                "Put it into a class: @Serializable data class Reading(val value: Int).",
            )
        }
    }
    checkWhatItHolds(descriptor, descriptor, HashSet(), 0)
}

/**
 * Looks through everything that [descriptor] holds for what could never be stored: an open class, and a
 * sealed class with a subclass that has a property called `type`.
 */
private fun checkWhatItHolds(
    whole: SerialDescriptor,
    descriptor: SerialDescriptor,
    seen: MutableSet<SerialDescriptor>,
    depth: Int,
) {
    if (depth > PileValue.MAX_NESTING_DEPTH || !seen.add(descriptor)) return
    if (descriptor.kind == PolymorphicKind.OPEN) {
        throw LakePileException.InvalidArgument(
            "${className(whole)} cannot be stored: it holds the type ${className(descriptor)}, which $OPEN_CLASS.",
            OPEN_CLASS_HINT,
        )
    }
    if (descriptor.kind == PolymorphicKind.SEALED) {
        for (subclass in subclassesOf(descriptor).elementDescriptors) {
            if (subclass.kind == StructureKind.CLASS && DISCRIMINATOR in subclass.elementNames) {
                throw discriminatorTaken("${className(whole)} cannot be stored: ", subclass.serialName)
            }
        }
    }
    for (element in descriptor.elementDescriptors) checkWhatItHolds(whole, element, seen, depth + 1)
}
