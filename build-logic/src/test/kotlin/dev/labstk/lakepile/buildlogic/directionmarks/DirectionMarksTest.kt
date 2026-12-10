package dev.labstk.lakepile.buildlogic.directionmarks

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Protects the promise that no source and no document of the repository holds a character that
 * makes it look different from what it is: a mark that changes the direction of text, or a line
 * separator, written as itself fails the check, and its escape does not.
 *
 * The characters are made from their codes here, so that this file holds none of them.
 */
class DirectionMarksTest {
    @TempDir
    lateinit var directory: File

    private val backslash = Char(0x5C)
    private val marks = (0x2028..0x202E) + (0x2066..0x2069)

    private fun character(code: Int): String = Char(code).toString()

    /** The escape of [code] as Kotlin and JSON write it: a backslash, `u` and four hex digits. */
    private fun escape(code: Int): String = backslash + "u" + code.toString(16).uppercase().padStart(4, '0')

    @Test
    fun `a mark of direction or a line separator that stands as itself is found, with its place`() {
        for (code in marks) {
            val text = "first line\nval turned = \"a" + character(code) + "b\"\n"

            assertEquals(listOf(RawMark(line = 2, column = 16, code = code)), DirectionMarks.find(text), escape(code))
        }
        val several = character(0x202E) + "x" + character(0x2066) + "\r\n\n " + character(0x2028)
        assertEquals(listOf(RawMark(1, 1, 0x202E), RawMark(1, 3, 0x2066), RawMark(3, 2, 0x2028)), DirectionMarks.find(several))
        assertEquals("U+202E", RawMark(1, 1, 0x202E).name)
        assertEquals("U+2028", RawMark(1, 1, 0x2028).name)
    }

    @Test
    fun `the escape of such a character is not the character, and other characters are left alone`() {
        val escapes = marks.joinToString(" ") { escape(it) }
        assertEquals(emptyList(), DirectionMarks.find("val marks = \"$escapes\"\n"))

        // Letters outside ASCII, an emoji, a space that does not break, and the characters next to the marks.
        val others = listOf(0x17C, 0xA0, 0x2027, 0x202F, 0x2065, 0x206A, 0x65E5).joinToString("") { character(it) }
        assertEquals(emptyList(), DirectionMarks.find("// $others " + String(Character.toChars(0x1F600)) + "\n"))
        assertEquals(emptyList(), DirectionMarks.find(""))
    }

    @Test
    fun `the message names the file, the place and the character, and says what to write`() {
        assertNull(DirectionMarks.message(emptyMap()))

        val message =
            DirectionMarks.message(
                mapOf(
                    "docs/page.md" to listOf(RawMark(38, 12, 0x202E)),
                    "core/src/Text.kt" to listOf(RawMark(18, 25, 0x202E), RawMark(19, 25, 0x2028)),
                ),
            )

        assertEquals(
            "These files hold a mark that changes the direction of text, or a line separator, as the character itself:\n" +
                "  core/src/Text.kt:18:25 U+202E\n" +
                "  core/src/Text.kt:19:25 U+2028\n" +
                "  docs/page.md:38:12 U+202E\n" +
                "Such a character makes a file look different from what it is. Write it as an escape (" + escape(0x202E) +
                " in Kotlin and in JSON), or name it (U+202E) where a document talks about it.",
            message,
        )
    }

    @Test
    fun `a file with such a character fails the task, and a file with its escape passes`() {
        val source = File(directory, "src/Text.kt").also { it.parentFile.mkdirs() }
        val page = File(directory, "docs/page.md").also { it.parentFile.mkdirs() }
        val report = File(directory, "build/report.txt")
        val project = ProjectBuilder.builder().withProjectDir(directory).build()
        val task = project.tasks.register("checkDirectionMarks", CheckDirectionMarksTask::class.java).get()
        task.textFiles.from(source, page)
        task.repositoryDirectory.set(directory)
        task.report.set(report)

        source.writeText("val turned = \"" + escape(0x202E) + "\"\n")
        page.writeText("A mark that turns the text around is written as `" + escape(0x202E) + "`.\n")
        task.check()
        assertEquals("2 files checked\n", report.readText())

        page.writeText("A mark that turns the text around is written as `" + character(0x202E) + "`.\n")
        val failure = assertFailsWith<GradleException> { task.check() }
        assertTrue("  docs/page.md:1:50 U+202E\n" in failure.message!!, failure.message)
        assertTrue("src/Text.kt" !in failure.message!!, failure.message)
        assertEquals("2 files checked\ndocs/page.md:1:50 U+202E\n", report.readText())
    }
}
