package dev.labstk.lakepile.engine

import dev.labstk.lakepile.PileCollection

/**
 * The way to the collections that belong to LakePile itself. Their names start with `_`, which
 * no application can pass: they are never listed, and nobody outside this module reaches them.
 */
internal interface SystemAccess {
    /** The collection named [name], which is `_` followed by a name. */
    fun systemCollection(name: String): PileCollection
}
