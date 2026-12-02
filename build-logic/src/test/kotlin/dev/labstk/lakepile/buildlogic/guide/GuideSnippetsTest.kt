package dev.labstk.lakepile.buildlogic.guide

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects the promise that every Kotlin snippet in the guide is code that was compiled and run:
 * a guide page takes its snippets from marked regions of tested example sources, and a page
 * that differs from those sources, or shows Kotlin from anywhere else, is refused.
 */
class GuideSnippetsTest {
    private val example =
        """
        class OpenExample {
            @Test
            fun opens() {
                // snippet:start open
                val lake = open("data")
                if (lake.isEmpty()) {
                    fill(lake)
                }
                // snippet:end open
                assertTrue(lake.isNotEmpty())
            }

            // snippet:start close
            fun close() = Unit
            // snippet:end close
        }
        """.trimIndent()

    private val regions = mapOf("OpenExample.kt" to GuideSnippets.regionsOf("OpenExample.kt", example))

    private fun render(page: String): String = GuideSnippets.render("docs/guide/page.md", page, regions)

    @Test
    fun `a region is the lines between its markers, without their common indentation`() {
        val open = regions.getValue("OpenExample.kt").getValue("open")

        assertEquals("val lake = open(\"data\")\nif (lake.isEmpty()) {\n    fill(lake)\n}", open)
        assertEquals("fun close() = Unit", regions.getValue("OpenExample.kt").getValue("close"))
    }

    @Test
    fun `a region that is opened and not closed is refused`() {
        val error = assertFailsWith<GuideSnippetException> { GuideSnippets.regionsOf("Broken.kt", "// snippet:start a\nval x = 1\n") }

        assertTrue("Broken.kt" in error.message!! && "'a'" in error.message!!, error.message)
    }

    @Test
    fun `a region name used twice in one file is refused`() {
        val source = "// snippet:start a\n// snippet:end a\n// snippet:start a\n// snippet:end a\n"

        assertFailsWith<GuideSnippetException> { GuideSnippets.regionsOf("Twice.kt", source) }
    }

    @Test
    fun `a page gets the code of the region it names`() {
        val page = "# Opening\n\n<!-- snippet: OpenExample.kt#close -->\n<!-- /snippet -->\n\nDone.\n"

        assertEquals(
            "# Opening\n\n<!-- snippet: OpenExample.kt#close -->\n```kotlin\nfun close() = Unit\n```\n<!-- /snippet -->\n\nDone.\n",
            render(page),
        )
    }

    @Test
    fun `rendering replaces what was between the markers and is stable`() {
        val stale = "<!-- snippet: OpenExample.kt#close -->\n```kotlin\nfun close() = TODO()\n```\n<!-- /snippet -->\n"

        val fresh = render(stale)
        assertTrue("fun close() = Unit" in fresh && "TODO" !in fresh, fresh)
        assertEquals(fresh, render(fresh))
    }

    @Test
    fun `a page that names a missing file or region is refused`() {
        val missingFile = assertFailsWith<GuideSnippetException> { render("<!-- snippet: Nope.kt#a -->\n<!-- /snippet -->\n") }
        assertTrue("docs/guide/page.md:1" in missingFile.message!! && "Nope.kt" in missingFile.message!!, missingFile.message)

        val missingRegion =
            assertFailsWith<GuideSnippetException> { render("\n<!-- snippet: OpenExample.kt#nope -->\n<!-- /snippet -->\n") }
        assertTrue("docs/guide/page.md:2" in missingRegion.message!! && "'nope'" in missingRegion.message!!, missingRegion.message)
    }

    @Test
    fun `a snippet marker that is never closed is refused`() {
        assertFailsWith<GuideSnippetException> { render("<!-- snippet: OpenExample.kt#close -->\n```kotlin\n```\n") }
    }

    @Test
    fun `Kotlin code that does not come from a tested example is refused`() {
        val error = assertFailsWith<GuideSnippetException> { render("Text.\n\n```kotlin\nval untested = true\n```\n") }

        assertTrue("docs/guide/page.md:3" in error.message!!, error.message)
    }

    @Test
    fun `code in other languages is left alone`() {
        val page = "```bash\n./gradlew check\n```\n"

        assertEquals(page, render(page))
    }
}
