// The check of the rules between modules and between packages. The rules themselves are data,
// in gradle/module-rules.txt; this plugin only reads what a module declares and what its main
// sources say. Main sources are the Kotlin and Java files under src/main and src/<name>Main.
import dev.labstk.lakepile.buildlogic.modulerules.CheckModuleRulesTask

plugins {
    `lifecycle-base`
}

val projectConfigurations = configurations

val checkModuleRules =
    tasks.register<CheckModuleRulesTask>("checkModuleRules") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks this module against the module and package rules in gradle/module-rules.txt."
        rulesFile = isolated.rootProject.projectDirectory.file("gradle/module-rules.txt")
        repositoryDirectory = isolated.rootProject.projectDirectory
        moduleName = project.name
        declaredDependencies =
            provider {
                projectConfigurations
                    .filter { !it.name.contains("test", ignoreCase = true) }
                    .flatMap { configuration ->
                        configuration.dependencies.withType<ProjectDependency>().map {
                            "${configuration.name}\t${it.path.substringAfterLast(':')}"
                        }
                    }.distinct()
                    .sorted()
            }
        mainSources.from(
            fileTree("src") {
                include("main/kotlin/**/*.kt", "main/java/**/*.java", "*Main/kotlin/**/*.kt")
            },
        )
        report = layout.buildDirectory.file("reports/module-rules/report.txt")
    }

tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) {
    dependsOn(checkModuleRules)
}
