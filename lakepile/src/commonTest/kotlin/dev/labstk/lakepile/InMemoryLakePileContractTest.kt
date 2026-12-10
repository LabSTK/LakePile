package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.LakePileAdminContract
import dev.labstk.lakepile.testkit.LakePileContract
import dev.labstk.lakepile.testkit.LakeSetup

internal fun openInMemory(setup: LakeSetup): LakePile =
    LakePile.inMemory {
        limits = setup.limits
        clock = setup.clock
        idGenerator = setup.idGenerator
        replicaId = setup.replicaId
        dispatcher = setup.dispatcher
        queryLimits = setup.queryLimits
        timeSource = setup.timeSource
    }

/** Protects the lake in memory: it does everything every lake does. */
class InMemoryLakePileContractTest : LakePileContract() {
    override fun openLake(setup: LakeSetup): LakePile = openInMemory(setup)
}

/** Protects the maintenance side of the lake in memory. */
class InMemoryLakePileAdminContractTest : LakePileAdminContract() {
    override fun openLake(setup: LakeSetup): LakePile = openInMemory(setup)
}
