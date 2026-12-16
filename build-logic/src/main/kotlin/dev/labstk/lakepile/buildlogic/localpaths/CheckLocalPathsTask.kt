package dev.labstk.lakepile.buildlogic.localpaths

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Finds the path of a directory of this machine inside the files that are published.
 *
 * A path tells whoever downloads a library the name of the account that built it, and where on
 * its disk. The Kotlin/Native compiler writes the path of every source file into a library unless
 * it is told what to leave out.
 */
object LocalPaths {
    /** The files among [files] that hold [directory] as text, with the separators of this system or with `/`. */
    fun holding(
        directory: String,
        files: Iterable<File>,
    ): List<File> {
        val forms = setOf(directory, directory.replace('\\', '/')).map { it.encodeToByteArray() }
        return files.filter { file ->
            val bytes = file.readBytes()
            forms.any { bytes.holds(it) }
        }
    }

    private fun ByteArray.holds(part: ByteArray): Boolean {
        if (part.isEmpty()) return false
        for (start in 0..size - part.size) {
            var length = 0
            while (length < part.size && this[start + length] == part[length]) length++
            if (length == part.size) return true
        }
        return false
    }
}

/** Fails when a compiled library holds the path of the directory it was built in. */
@CacheableTask
abstract class CheckLocalPathsTask : DefaultTask() {
    /** The compiled libraries, as the files the compiler writes before they are packed. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val libraries: ConfigurableFileCollection

    /** The directory whose path no library may hold. */
    @get:Input
    abstract val directory: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val files = libraries.asFileTree.files.sortedBy { it.path }
        if (files.isEmpty()) throw GradleException("There is no compiled library to look at, so nothing was checked.")
        val holding = LocalPaths.holding(directory.get(), files)
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText("${files.size} files checked\n" + holding.joinToString("") { "${it.path}\n" })
        if (holding.isNotEmpty()) {
            throw GradleException(
                "A library that is published holds the path of the directory it was built in, ${directory.get()}:\n" +
                    holding.joinToString("\n") { "  ${it.path}" } +
                    "\nThe option -Xklib-relative-path-base of the compiler leaves it out.",
            )
        }
    }
}
