package dev.labstk.lakepile.buildlogic.conformance

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Protects the way the conformance fixtures reach the tests of every target: as a Kotlin source
 * made from the fixture files, which gives back each file exactly as it is on disk.
 */
class ConformanceFixturesTest {
    private companion object {
        const val ENTRY_START = "        \""
        const val ENTRY_END = "\" to"
        const val PIECE_START = "                \""
        const val PIECE_END = "\","
    }

    /** Reads the source back as the Kotlin compiler would: every file, from the pieces of its text. */
    private fun filesOf(source: String): Map<String, String> {
        val files = LinkedHashMap<String, String>()
        var path = ""
        for (line in source.lines()) {
            if (line.startsWith(ENTRY_START) && line.endsWith(ENTRY_END)) {
                path = decoded(line.substring(ENTRY_START.length, line.length - ENTRY_END.length))
                files[path] = ""
            } else if (line.startsWith(PIECE_START) && line.endsWith(PIECE_END)) {
                files[path] = files.getValue(path) + decoded(line.substring(PIECE_START.length, line.length - PIECE_END.length))
            }
        }
        return files
    }

    private fun decoded(literal: String): String {
        val text = StringBuilder()
        var index = 0
        while (index < literal.length) {
            val character = literal[index]
            if (character != '\\') {
                text.append(character)
                index++
                continue
            }
            when (val escaped = literal[index + 1]) {
                'n' -> {
                    text.append('\n')
                }

                'r' -> {
                    text.append('\r')
                }

                't' -> {
                    text.append('\t')
                }

                'u' -> {
                    text.append(literal.substring(index + 2, index + 6).toInt(16).toChar())
                    index += 4
                }

                else -> {
                    text.append(escaped)
                }
            }
            index += 2
        }
        return text.toString()
    }

    @Test
    fun `the source holds every file under its path, in the order of the paths`() {
        val files = mapOf("damql/b.json" to "{\"b\": 2}\n", "damql/a.json" to "{\"a\": 1}\n", "protocol/c.json" to "[]")

        val source = ConformanceFixtures.source("dev.example.testkit", files)

        assertTrue(source.startsWith("// Generated from api/conformance by the task generateConformanceFixtures. Do not edit.\n"))
        assertTrue("\npackage dev.example.testkit\n" in source)
        assertTrue("internal val conformanceFixtureFiles: Map<String, String> =" in source)
        assertEquals(listOf("damql/a.json", "damql/b.json", "protocol/c.json"), filesOf(source).keys.toList())
        assertEquals(files, filesOf(source))
    }

    @Test
    fun `a file comes back exactly, whatever a Kotlin string would make of its characters`() {
        val awkward = "a \$name and \${expr} \"quoted\" back\\slash\nline\r\n\ttab \u0001 żółć 日本語 😀 \u2028 end"

        val source = ConformanceFixtures.source("p", mapOf("x.json" to awkward))

        assertEquals(awkward, filesOf(source).getValue("x.json"))
        assertTrue(source.all { it == '\n' || it.code in 0x20..0x7E }, "the source is plain ASCII, so no encoding can change it")
        assertTrue("\$" !in source.replace("\\\$", ""), "no dollar sign is left that Kotlin would read as a template")
    }

    @Test
    fun `a long file is cut into pieces small enough for a class file, and never inside a pair of surrogates`() {
        // The pair of surrogates of the emoji straddles the place where a piece would end.
        val long = "x".repeat(ConformanceFixtures.PIECE_LENGTH - 1) + "😀" + "y".repeat(3 * ConformanceFixtures.PIECE_LENGTH)

        val source = ConformanceFixtures.source("p", mapOf("long.json" to long))

        assertEquals(long, filesOf(source).getValue("long.json"))
        val pieces = source.lines().filter { it.startsWith(PIECE_START) && it.endsWith(PIECE_END) }
        assertEquals(5, pieces.size)
        // A character takes at most three bytes in a class file, and a constant holds at most 65535.
        assertTrue(pieces.all { decoded(it.substring(PIECE_START.length, it.length - PIECE_END.length)).length * 3 <= 65535 })
        assertTrue("\\ud83d\\ude00" in source, "the two halves of the emoji stand in one piece")
    }

    @Test
    fun `no fixture file gives an empty map and an empty file an empty text`() {
        assertTrue("    emptyMap()\n" in ConformanceFixtures.source("p", emptyMap()))
        assertEquals(mapOf("empty.json" to ""), filesOf(ConformanceFixtures.source("p", mapOf("empty.json" to ""))))
    }
}
