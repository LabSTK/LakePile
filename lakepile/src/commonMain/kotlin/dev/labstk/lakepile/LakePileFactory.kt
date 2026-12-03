package dev.labstk.lakepile

import dev.labstk.lakepile.engine.InMemoryStorageEngine
import dev.labstk.lakepile.engine.LocalLakePile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlin.time.Clock

/**
 * The options of a lake. Every one has a default, so a lake needs none of them; they are here
 * mostly so that a test can decide what a lake would otherwise take from its surroundings.
 */
public class LakeConfig internal constructor() {
    /** The limits on what is written to the lake. Default: [PileLimits.Default]. */
    public var limits: PileLimits = PileLimits.Default

    /** The clock the lake reads the time from. Default: the system clock. */
    public var clock: Clock = Clock.System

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
        lakeId = IdGenerator.uuidVersion7(config.clock).nextId(),
    )
}
