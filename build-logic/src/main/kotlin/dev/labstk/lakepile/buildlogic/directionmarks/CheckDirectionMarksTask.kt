package dev.labstk.lakepile.buildlogic.directionmarks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Fails when a source or a document holds a mark that changes the direction of text, or a line
 * separator, as the character itself. Every such character is listed with its file and its place.
 */
@CacheableTask
abstract class CheckDirectionMarksTask : DefaultTask() {
    /** The files that are looked at: text, read as UTF-8. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val textFiles: ConfigurableFileCollection

    /** Only used to print paths relative to the repository. */
    @get:Internal
    abstract val repositoryDirectory: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val repository = repositoryDirectory.get().asFile
        val files = textFiles.files.filter { it.isFile }.sortedBy { it.path }
        val found = LinkedHashMap<String, List<RawMark>>()
        for (file in files) {
            val marks = DirectionMarks.find(file.readText())
            if (marks.isNotEmpty()) found[file.relativeTo(repository).invariantSeparatorsPath] = marks
        }
        val lines = found.keys.sorted().flatMap { path -> found.getValue(path).map { DirectionMarks.place(path, it) } }
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText("${files.size} files checked\n" + lines.joinToString("") { "$it\n" })
        DirectionMarks.message(found)?.let { throw GradleException(it) }
    }
}
