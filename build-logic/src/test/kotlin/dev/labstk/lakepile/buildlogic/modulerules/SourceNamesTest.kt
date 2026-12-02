package dev.labstk.lakepile.buildlogic.modulerules

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Protects what the module rule check sees in a source file: every qualified name the code
 * imports or mentions, and nothing from comments or string text.
 */
class SourceNamesTest {
    private fun names(source: String): List<String> = readSourceNames(source).uses.map { it.name }

    @Test
    fun `the package and the imports are read`() {
        val source =
            readSourceNames(
                """
                package dev.example.engine

                import dev.example.storage.Segment
                import okio.*
                import dev.example.cache.Entry as CacheEntry
                """.trimIndent(),
            )

        assertEquals("dev.example.engine", source.packageName)
        val uses = source.uses.map { it.name }
        assertEquals(true, "dev.example.storage.Segment" in uses)
        assertEquals(true, "okio" in uses)
        assertEquals(true, "dev.example.cache.Entry" in uses)
        assertEquals(false, "dev.example.engine" in uses, "the package declaration is not a use")
    }

    @Test
    fun `a file without a package declaration is in the default package`() {
        assertEquals("", readSourceNames("val answer = 42").packageName)
    }

    @Test
    fun `a fully qualified name in code is read with its line`() {
        val source = readSourceNames("package a\n\nfun open(): okio.Path =\n    dev.example.storage.Files.open()")

        assertEquals(NameUse("okio.Path", 3), source.uses.single { it.name.startsWith("okio") })
        assertEquals(NameUse("dev.example.storage.Files.open", 4), source.uses.single { it.name.startsWith("dev.") })
    }

    @Test
    fun `a name split over several lines is one name`() {
        assertEquals(true, "dev.example.storage.Segment" in names("val x = dev.example\n    .storage\n    . Segment()"))
    }

    @Test
    fun `a name after a range operator is a name of its own`() {
        assertEquals(
            true,
            "javax.crypto.Cipher.getMaxAllowedKeyLength" in names("val x = 0..javax.crypto.Cipher.getMaxAllowedKeyLength(\"AES\")"),
        )
        assertEquals(true, "okio.Limits.max" in names("val x = 0..<okio.Limits.max"))
        assertEquals(listOf("val", "x", "first", "okio.Limits.max"), names("val x = first..okio.Limits.max"))
        assertEquals(true, "javax.crypto.Cipher" in names("void open(String... javax.crypto.Cipher cipher) {}"))
    }

    @Test
    fun `comments are not code`() {
        val source =
            """
            // import okio.Path
            /* dev.example.storage.Segment /* nested */ okio.Sink */
            /** See [dev.example.storage.Segment]. */
            val x = 1
            """.trimIndent()

        assertEquals(emptyList(), names(source).filter { it.startsWith("okio") || it.startsWith("dev.") })
    }

    @Test
    fun `string text is not code but a template expression is`() {
        val dollar = '$'
        val source =
            """
            val a = "okio.Path and \" dev.example.storage.A"
            val b = ${"\"\"\""}okio.Sink${"\"\"\""}
            val c = "size: $dollar{dev.example.storage.Segment.size("}")}"
            val d = '"'
            val e = javax.crypto.Cipher.getInstance("AES")
            """.trimIndent()

        val found = names(source)
        assertEquals(false, found.any { it.startsWith("okio") }, found.toString())
        assertEquals(false, "dev.example.storage.A" in found, found.toString())
        assertEquals(true, "dev.example.storage.Segment.size" in found, found.toString())
        assertEquals(true, "javax.crypto.Cipher.getInstance" in found, "a char literal holding a quote does not start a string")
    }

    @Test
    fun `a member of some other value is not a qualified name`() {
        val found = names("val a = registry.okio.Path\nval b = lookup()?.okio\nval c = Holder::okio")

        assertEquals(false, found.any { it.startsWith("okio") }, found.toString())
    }

    @Test
    fun `backticks do not hide a name`() {
        assertEquals(true, "okio.Path" in names("val p: `okio`.Path? = null"))
    }
}
