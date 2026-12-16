package dev.labstk.lakepile.buildlogic.versions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Protects the places in which the repository says which version it is at. Each was found wrong, or
 * could be: a guide that names an old version, a specification that says it describes one.
 */
class VersionStatementsTest {
    private val statement = VersionStatement("docs/guide/page.md", "implementation(\"group:name:VERSION\")")

    private fun fault(content: String): String? = VersionStatements.fault(statement, content, "0.1.11")

    @Test
    fun `a statement that names the version is right, also when it stands twice`() {
        assertNull(fault("before\nimplementation(\"group:name:0.1.11\")\nafter"))
        assertNull(fault("implementation(\"group:name:0.1.11\")\nimplementation(\"group:name:0.1.11\")"))
    }

    @Test
    fun `a statement that names another version is refused, also when another one is right`() {
        val wrong = "docs/guide/page.md: it says 'implementation(\"group:name:0.1.1\")', and the version is 0.1.11"

        assertEquals(wrong, fault("implementation(\"group:name:0.1.1\")"))
        assertEquals(wrong, fault("implementation(\"group:name:0.1.11\")\r\nimplementation(\"group:name:0.1.1\")"))
    }

    @Test
    fun `a statement that is gone is refused, because nothing would be checked any more`() {
        assertEquals(
            "docs/guide/page.md: there is no 'implementation(\"group:name:VERSION\")' any more. Put it back, or change the check",
            fault("implementation(\"group:name:latest\")"),
        )
    }
}
