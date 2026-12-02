package dev.labstk.lakepile.buildlogic.guide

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
import org.gradle.work.DisableCachingByDefault
import java.io.File

/** A guide page as it is on disk and as it should be, given the example sources. */
private class RenderedPage(
    val file: File,
    val path: String,
    val current: String,
    val rendered: String,
)

private fun renderPages(
    pages: Iterable<File>,
    examples: Iterable<File>,
    repository: File,
): List<RenderedPage> {
    try {
        val regions = HashMap<String, Map<String, String>>()
        for (example in examples.sortedBy { it.path }) {
            if (example.name in
                regions
            ) {
                throw GuideSnippetException("two example sources are named '${example.name}': the name must be unique")
            }
            regions[example.name] = GuideSnippets.regionsOf(example.name, example.readText())
        }
        return pages.sortedBy { it.path }.map { page ->
            val path = page.relativeTo(repository).invariantSeparatorsPath
            val current = page.readText().replace("\r\n", "\n")
            RenderedPage(page, path, current, GuideSnippets.render(path, current, regions))
        }
    } catch (e: GuideSnippetException) {
        throw GradleException(e.message!!, e)
    }
}

/** Fails when a guide page does not show exactly the code of the tested example regions it names. */
@CacheableTask
abstract class CheckGuideSnippetsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val guidePages: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val exampleSources: ConfigurableFileCollection

    @get:Internal
    abstract val repositoryDirectory: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val pages = renderPages(guidePages.files, exampleSources.files, repositoryDirectory.get().asFile)
        val stale = pages.filter { it.current != it.rendered }.map { it.path }
        report.get().asFile.writeText("${pages.size} guide pages checked\n" + stale.joinToString("") { "out of date: $it\n" })
        if (stale.isNotEmpty()) {
            throw GradleException(
                "These guide pages do not match their tested example sources: ${stale.joinToString()}.\n" +
                    "Run './gradlew updateGuideSnippets' and commit the result.",
            )
        }
    }
}

/** Rewrites the snippets of every guide page from the tested example sources. */
@DisableCachingByDefault(because = "It edits source files in place")
abstract class UpdateGuideSnippetsTask : DefaultTask() {
    @get:Internal
    abstract val guidePages: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val exampleSources: ConfigurableFileCollection

    @get:Internal
    abstract val repositoryDirectory: DirectoryProperty

    @TaskAction
    fun update() {
        for (page in renderPages(guidePages.files, exampleSources.files, repositoryDirectory.get().asFile)) {
            if (page.current != page.rendered) {
                page.file.writeText(page.rendered)
                logger.lifecycle("Updated ${page.path}")
            }
        }
    }
}
