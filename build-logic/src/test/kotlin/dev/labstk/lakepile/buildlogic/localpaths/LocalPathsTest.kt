package dev.labstk.lakepile.buildlogic.localpaths

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Protects the promise that a published library does not say where, and under whose account, it was
 * built.
 */
class LocalPathsTest {
    @TempDir
    lateinit var directory: File

    private fun file(
        name: String,
        content: ByteArray,
    ): File = directory.resolve(name).also { it.writeBytes(content) }

    @Test
    fun `a file that holds the directory is found among binary content, also at its start and at its end`() {
        val path = "/home/somebody/LakePile"
        val binary = byteArrayOf(0, -1, 47, 104)
        val inside = file("inside", binary + "$path/src/A.kt".encodeToByteArray() + binary)
        val atTheEnd = file("at-the-end", binary + path.encodeToByteArray())
        val relative = file("relative", "lakepile-core/src/A.kt".encodeToByteArray())
        val empty = file("empty", ByteArray(0))

        assertEquals(listOf(inside, atTheEnd), LocalPaths.holding(path, listOf(inside, atTheEnd, relative, empty)))
        val ofWindows = file("windows", "C:/Users/somebody/LakePile/src/A.kt".encodeToByteArray())
        assertEquals(listOf(ofWindows), LocalPaths.holding("C:\\Users\\somebody\\LakePile", listOf(ofWindows, relative)))
    }

    @Test
    fun `the task names the library, and fails when there is none to look at`() {
        val project = ProjectBuilder.builder().withProjectDir(directory).build()
        val task = project.tasks.register("checkLocalPaths", CheckLocalPathsTask::class.java).get()
        task.directory.set("/home/somebody/LakePile")
        task.report.set(directory.resolve("report.txt"))

        val nothing = assertFailsWith<GradleException> { task.check() }
        assertTrue("nothing was checked" in nothing.message!!, nothing.message)

        val clean = file("clean.knt", "src/A.kt".encodeToByteArray())
        task.libraries.from(clean)
        task.check()

        task.libraries.from(file("strings.knt", "/home/somebody/LakePile/src/A.kt".encodeToByteArray()))
        val found = assertFailsWith<GradleException> { task.check() }
        assertTrue("strings.knt" in found.message!! && "clean.knt" !in found.message!!, found.message)
    }
}
