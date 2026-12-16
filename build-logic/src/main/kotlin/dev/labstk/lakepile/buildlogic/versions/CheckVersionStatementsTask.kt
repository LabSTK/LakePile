package dev.labstk.lakepile.buildlogic.versions

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.io.Serializable

/** A place in a file that names the current version: [text], with `VERSION` where the version stands. */
data class VersionStatement(
    val path: String,
    val text: String,
) : Serializable

/** Where the repository says which version it is at, and whether each of those places is right. */
object VersionStatements {
    private const val PLACE = "VERSION"
    private const val ANY_VERSION = """(\d+\.\d+\.\d+)"""

    /**
     * What is wrong with [statement] in [content], the content of its file, when the version is
     * [version]; `null` when nothing is. The statement has to be there: one that was reworded would
     * otherwise be checked no more.
     */
    fun fault(
        statement: VersionStatement,
        content: String,
        version: String,
    ): String? {
        val (before, after) = statement.text.split(PLACE).also { require(it.size == 2) { "'${statement.text}' names no $PLACE" } }
        val found =
            Regex(Regex.escape(before) + ANY_VERSION + Regex.escape(after))
                .findAll(content.replace("\r\n", "\n"))
                .map { it.groupValues[1] }
                .toList()
        val wrong = found.firstOrNull { it != version }
        return when {
            found.isEmpty() -> "${statement.path}: there is no '${statement.text}' any more. Put it back, or change the check"
            wrong != null -> "${statement.path}: it says '${statement.text.replace(PLACE, wrong)}', and the version is $version"
            else -> null
        }
    }
}

/** Fails when a file of the repository names another version than the build has. */
@DisableCachingByDefault(because = "It reads a handful of small files")
abstract class CheckVersionStatementsTask : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val statements: ListProperty<VersionStatement>

    @get:Internal
    abstract val repositoryDirectory: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val files: List<File>
        get() = statements.get().map { repositoryDirectory.get().file(it.path).asFile }

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val faults =
            statements.get().mapNotNull { statement ->
                VersionStatements.fault(
                    statement,
                    repositoryDirectory
                        .get()
                        .file(statement.path)
                        .asFile
                        .readText(),
                    version.get(),
                )
            }
        val reportFile = report.get().asFile
        reportFile.parentFile.mkdirs()
        reportFile.writeText("${statements.get().size} statements checked\n" + faults.joinToString("") { "$it\n" })
        if (faults.isNotEmpty()) throw GradleException(faults.joinToString("\n"))
    }
}
