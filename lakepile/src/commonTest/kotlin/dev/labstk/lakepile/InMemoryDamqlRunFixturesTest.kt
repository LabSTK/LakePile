package dev.labstk.lakepile

import dev.labstk.lakepile.testkit.DamqlRunFixtures
import dev.labstk.lakepile.testkit.LakeSetup

/** Runs the fixtures of `api/conformance/damql` that run a query against the lake in memory. */
class InMemoryDamqlRunFixturesTest : DamqlRunFixtures() {
    override fun openLake(setup: LakeSetup): LakePile = openInMemory(setup)
}
