package dev.labstk.lakepile

import dev.labstk.lakepile.engine.InMemoryStorageEngine
import dev.labstk.lakepile.engine.LocalLakePile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * The options of a lake. Every one has a default, so a lake needs none of them; they are here
 * mostly so that a test can decide what a lake would otherwise take from its surroundings.
 */
public class LakeConfig internal constructor() {
    /** The limits on what is written to the lake. Default: [PileLimits.Default]. */
    public var limits: PileLimits = PileLimits.Default

    /**
     * The limits on a query: how long its text may be, and how many rows, how much memory and how
     * much time running it may take. Default: [QueryLimits.Default].
     */
    public var queryLimits: QueryLimits = QueryLimits.Default

    /** The clock the lake reads the time from. Default: the system clock. */
    public var clock: Clock = Clock.System

    /**
     * The clock the lake measures the run of a query with, for the limit on its time. Default:
     * one that only runs forward, whatever happens to the clock of the device.
     */
    public var timeSource: TimeSource = TimeSource.Monotonic

    /**
     * Makes the ids of records added without one. Default: UUIDs of version 7 with the time of
     * [clock], which cannot be guessed ([IdGenerator.uuidVersion7]). The lake calls it from one
     * thread at a time.
     */
    public var idGenerator: IdGenerator? = null

    /** Identifies this copy of the lake in the versions it hands out. Default: a random one. */
    public var replicaId: ReplicaId? = null

    /** The dispatcher the lake does its work on, whatever thread it is called from. Default: `Dispatchers.Default`. */
    public var dispatcher: CoroutineDispatcher = Dispatchers.Default
}

/**
 * A lake that lives in memory: for tests and for data that need not outlast the process. It is
 * empty when created, and everything in it is gone when it is closed.
 *
 * `val lake = LakePile.inMemory()`
 */
public fun LakePile.Companion.inMemory(configure: LakeConfig.() -> Unit = {}): LakePile {
    val config = LakeConfig().apply(configure)
    return LocalLakePile(
        engine = InMemoryStorageEngine(),
        clock = config.clock,
        idGenerator = config.idGenerator ?: IdGenerator.uuidVersion7(config.clock),
        replicaId = config.replicaId ?: ReplicaId.random(),
        limits = config.limits,
        dispatcher = config.dispatcher,
        queryLimits = config.queryLimits,
        timeSource = config.timeSource,
        lakeId = IdGenerator.uuidVersion7(config.clock).nextId(),
    )
}
