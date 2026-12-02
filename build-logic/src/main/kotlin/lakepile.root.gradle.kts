// The root project: what belongs to the repository as a whole and to no single module.
import dev.labstk.lakepile.buildlogic.SLOW_CHECK_TASK_NAME
import dev.labstk.lakepile.buildlogic.configureFormatting
import dev.labstk.lakepile.buildlogic.guide.CheckGuideSnippetsTask
import dev.labstk.lakepile.buildlogic.guide.UpdateGuideSnippetsTask

plugins {
    base
}

// Formatting of everything that is not inside a module: the root scripts, the convention plugins
// and the separate lakepile-android build.
configureFormatting(
    kotlinTargets = listOf("build-logic/src/**/*.kt", "lakepile-android/src/**/*.kt"),
    scriptTargets = listOf("*.gradle.kts", "build-logic/**/*.gradle.kts", "lakepile-android/*.gradle.kts"),
)

// The convention plugins have tests of their own (the module rule check among them).
tasks.named("check") {
    dependsOn(gradle.includedBuild("build-logic").task(":check"))
}

// Tested documentation. The Kotlin snippets of docs/guide/ are regions of example sources that
// are compiled and run as JVM tests of lakepile-testkit; `check` fails when a page differs from them.
val guidePageFiles = fileTree("docs/guide") { include("**/*.md") }
val guideExampleFiles = fileTree("lakepile-testkit/src/jvmTest/kotlin/dev/labstk/lakepile/guide") { include("**/*.kt") }

val checkGuideSnippets =
    tasks.register<CheckGuideSnippetsTask>("checkGuideSnippets") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks that every Kotlin snippet in docs/guide/ is the code of a tested example."
        guidePages.from(guidePageFiles)
        exampleSources.from(guideExampleFiles)
        repositoryDirectory = layout.projectDirectory
        report = layout.buildDirectory.file("reports/guide-snippets/report.txt")
    }

tasks.register<UpdateGuideSnippetsTask>("updateGuideSnippets") {
    group = "documentation"
    description = "Rewrites the Kotlin snippets in docs/guide/ from the tested examples."
    guidePages.from(guidePageFiles)
    exampleSources.from(guideExampleFiles)
    repositoryDirectory = layout.projectDirectory
}

tasks.named("check") {
    dependsOn(checkGuideSnippets)
}

val isMacOs = providers.systemProperty("os.name").map { it.startsWith("Mac", ignoreCase = true) }

tasks.register(SLOW_CHECK_TASK_NAME) {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "The slow run, before a phase is done: check, slow tests, fuzzing and the iOS simulator tests."
    dependsOn("check")
    val runsSimulatorTests = isMacOs
    doLast {
        if (!runsSimulatorTests.get()) {
            logger.warn(
                "slowCheck: the iOS simulator tests were SKIPPED, because they need macOS. " +
                    "A phase is not done until slowCheck has passed on a Mac.",
            )
        }
    }
}
