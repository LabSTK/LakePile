package dev.labstk.lakepile.engine

import org.junit.jupiter.api.Tag
import kotlin.test.Test

/**
 * The properties of [QueryPropertiesTest] over many more generated queries and data, with other
 * seeds. It protects the same three things against the faults that only a rare query finds, and
 * runs in the slow check only.
 */
class QueryPropertiesLongRunTest {
    @Test
    @Tag("slow")
    fun `where, sort and limit give what filtering, sorting and cutting by hand gives`() =
        queryTest { under -> filteringSortingAndCuttingByHandGivesTheSame(under, seed = 1001, iterations = 6000) }

    @Test
    @Tag("slow")
    fun `a query gives the same rows with and without what the lake does to answer sooner`() =
        queryTest { under -> answeringSoonerChangesNoRow(under, seed = 1003, iterations = 6000) }

    @Test
    @Tag("slow")
    fun `a query built in Kotlin gives the rows of its own text`() =
        queryTest { under ->
            aBuiltQueryGivesTheRowsOfItsText(under, seed = 1007, iterations = 6000)
        }
}
