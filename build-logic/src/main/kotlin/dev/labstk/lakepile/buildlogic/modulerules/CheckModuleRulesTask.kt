package dev.labstk.lakepile.buildlogic.modulerules

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Checks one module against `gradle/module-rules.txt`: the modules its main code depends on, and
 * what each package's main source imports or names. Fails with every broken rule listed.
 */
@CacheableTask
abstract class CheckModuleRulesTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rulesFile: RegularFileProperty

    @get:Input
    abstract val moduleName: Property<String>

    /** One entry per declared dependency on another module: the configuration, a tab, the module. */
    @get:Input
    abstract val declaredDependencies: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val mainSources: ConfigurableFileCollection

    /** Only used to print source paths relative to the repository. */
    @get:Internal
    abstract val repositoryDirectory: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val rules =
            try {
                ModuleRules.parse(rulesFile.get().asFile.readText())
            } catch (e: ModuleRulesException) {
                throw GradleException("${ModuleRulesChecker.RULES_FILE} cannot be read: ${e.message}", e)
            }
        val checker = ModuleRulesChecker(rules)
        val module = moduleName.get()
        val repository = repositoryDirectory.get().asFile

        val dependencies =
            declaredDependencies.get().map { entry ->
                DeclaredDependency(configuration = entry.substringBefore('\t'), module = entry.substringAfter('\t'))
            }
        val sources = mainSources.files.sortedBy { it.path }
        val violations =
            checker.checkDependencies(module, dependencies) +
                sources.flatMap { file ->
                    checker.checkSource(module, file.relativeTo(repository).invariantSeparatorsPath, file.readText())
                }

        val summary = "module '$module': ${dependencies.size} module dependency declarations and ${sources.size} main source files checked"
        report.get().asFile.writeText((listOf(summary) + violations.map { it.message }).joinToString("\n", postfix = "\n"))
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Module rules broken (${violations.size}):\n" + violations.joinToString("\n") { "  - ${it.message}" },
            )
        }
    }
}
