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
    fun `a region that calls a helper of its example is refused, because a reader does not have it`() {
        fun source(code: String) =
            """
            class Example {
                private suspend fun lakeWithWorkouts(configure: LakeConfig.() -> Unit = {}): LakePile = LakePile.inMemory(configure)

                private fun LakePile.fill() = Unit

                fun runs() {
                    // snippet:start run
                    $code
                    // snippet:end run
                    lakeWithWorkouts().fill()
                }
            }
            """.trimIndent()

        for (code in listOf("val lake = lakeWithWorkouts { limit = 3 }", "val lake = lakeWithWorkouts()", "lake.fill()")) {
            val error = assertFailsWith<GuideSnippetException>(code) { GuideSnippets.regionsOf("Example.kt", source(code)) }
            assertTrue("Example.kt" in error.message!! && "'run'" in error.message!!, error.message)
        }
        // Code of a name that only looks alike, and a helper that stands inside the region, are fine.
        assertEquals(setOf("run"), GuideSnippets.regionsOf("Example.kt", source("lake.fillUp(); val fill = 1")).keys)
        val shown = "// snippet:start a\nprivate fun help() = 1\nval x = help()\n// snippet:end a\n"
        assertEquals(setOf("a"), GuideSnippets.regionsOf("Shown.kt", shown).keys)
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
    fun `a snippet marker that is never closed does not take the closing marker of the next snippet`() {
        val page =
            "<!-- snippet: OpenExample.kt#open -->\n\nProse that must stay.\n\n" +
                "<!-- snippet: OpenExample.kt#close -->\n<!-- /snippet -->\n"

        val error = assertFailsWith<GuideSnippetException> { render(page) }

        assertTrue("docs/guide/page.md:1" in error.message!! && "never closed" in error.message!!, error.message)
    }

    @Test
    fun `a closing marker without a snippet before it is refused`() {
        val error = assertFailsWith<GuideSnippetException> { render("Text.\n<!-- /snippet -->\n") }

        assertTrue("docs/guide/page.md:2" in error.message!!, error.message)
    }

    @Test
    fun `Kotlin code is refused however its block names the language`() {
        for (opening in listOf(
            "```kotlin,ignore",
            "```kts",
            "```Kotlin title=\"Example\"",
            "~~~kt",
            "```{.kotlin .numberLines}",
            "``` kotlin",
        )) {
            val error = assertFailsWith<GuideSnippetException>(opening) { render("Text.\n\n$opening\nval untested = true\n```\n") }

            assertTrue("docs/guide/page.md:3" in error.message!!, error.message)
        }
    }

    @Test
    fun `a code block that names no language is refused, because it could hold Kotlin`() {
        val error = assertFailsWith<GuideSnippetException> { render("Text.\n\n```\nval untested = true\n```\n") }

        assertTrue("docs/guide/page.md:3" in error.message!! && "```text" in error.message!!, error.message)
    }

    @Test
    fun `an indented code block is refused, because it could hold Kotlin`() {
        val error = assertFailsWith<GuideSnippetException> { render("Text.\n\n    val untested = true\n\nMore text.\n") }

        assertTrue("docs/guide/page.md:3" in error.message!! && "indented" in error.message!!, error.message)

        assertFailsWith<GuideSnippetException> { render("\tval untested = true\n") }
        assertFailsWith<GuideSnippetException> { render("1. A step.\n\n       val untested = true\n") }
    }

    @Test
    fun `indented text that is not a code block is left alone`() {
        val pages =
            listOf(
                // The lines of a paragraph may be indented as far as one likes.
                "A paragraph\n    that goes on.\n",
                // The text of a list item, and a list inside a list.
                "1. A step.\n\n   More about the step.\n\n   - A detail.\n\n     More about the detail.\n\n2. The next step.\n",
                "- A point\n    - A point below it\n",
                // A fenced block inside a list item.
                "1. Run it:\n\n   ```bash\n   ./gradlew check\n       --offline\n   ```\n",
            )

        for (page in pages) assertEquals(page, render(page))
    }

    @Test
    fun `code in other languages is left alone`() {
        val page = "```bash\n./gradlew check\n```\n"

        assertEquals(page, render(page))
    }
}
