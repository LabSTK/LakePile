// The root project: what belongs to the repository as a whole and to no single module.
import dev.labstk.lakepile.buildlogic.SLOW_CHECK_TASK_NAME
import dev.labstk.lakepile.buildlogic.configureFormatting
import dev.labstk.lakepile.buildlogic.directionmarks.CheckDirectionMarksTask
import dev.labstk.lakepile.buildlogic.findOlderJava
import dev.labstk.lakepile.buildlogic.guide.CheckGuideSnippetsTask
import dev.labstk.lakepile.buildlogic.guide.UpdateGuideSnippetsTask
import dev.labstk.lakepile.buildlogic.switchProperty
import dev.labstk.lakepile.buildlogic.verification.UpdateVerificationMetadataTask
import dev.labstk.lakepile.buildlogic.versions.CheckVersionStatementsTask
import dev.labstk.lakepile.buildlogic.versions.VersionStatement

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

// No source and no document holds a mark that changes the direction of text, or a line separator, as
// the character itself: it would make the file look different from what it is to whoever reads it.
// Everything in the repository is looked at, apart from what a build or an editor makes, the files
// that .gitattributes calls binary, and the directories that .gitignore names for a lake.
val checkDirectionMarks =
    tasks.register<CheckDirectionMarksTask>("checkDirectionMarks") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks that no source or document holds a mark of text direction or a line separator as the character itself."
        textFiles.from(
            fileTree(layout.projectDirectory) {
                exclude("**/build/**", "**/.gradle/**", "**/.kotlin/**", "**/.cifuzz-corpus/**")
                exclude("**/.idea/**", "**/.fleet/**", "**/.vscode/**", "**/*.iml", "**/xcuserdata/**", "**/DerivedData/**")
                exclude("**/*.jar", "**/*.png", "**/*.zip", "**/*.gz", "fuzz/src/test/resources/**")
                exclude("data/**", "**/lakes/**", "**/*.lake/**", "**/lakepile-data/**")
            },
        )
        repositoryDirectory = layout.projectDirectory
        report = layout.buildDirectory.file("reports/direction-marks/report.txt")
    }

tasks.named("check") {
    dependsOn(checkDirectionMarks)
}

// The places that say which version this is. A new version changes them all, and `check` finds the one that was forgotten.
val checkVersionStatements =
    tasks.register<CheckVersionStatementsTask>("checkVersionStatements") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks that the documents and the lakepile-android build name the version of this build."
        version = providers.gradleProperty("version")
        statements =
            listOf(
                VersionStatement("lakepile-android/gradle.properties", "\nversion=VERSION\n"),
                VersionStatement("docs/guide/store-anything.md", "implementation(\"dev.labstk.lakepile:lakepile:VERSION\")"),
                VersionStatement("docs/spec/damql.md", "Status: version VERSION."),
                VersionStatement("docs/spec/data-model.md", "Status: version VERSION."),
                VersionStatement("docs/security/threat-model.md", "as of\nversion VERSION most controls"),
            )
        repositoryDirectory = layout.projectDirectory
        report = layout.buildDirectory.file("reports/version-statements/report.txt")
    }

tasks.named("check") {
    dependsOn(checkVersionStatements)
}

val isMacOs = providers.systemProperty("os.name").map { it.startsWith("Mac", ignoreCase = true) }

tasks.register(SLOW_CHECK_TASK_NAME) {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description =
        "The slow run, before a phase is done: check, slow tests, the tests on an older Java, fuzzing and the iOS simulator tests."
    dependsOn("check")
    val runsSimulatorTests = isMacOs
    val olderJava = findOlderJava()
    val olderJavaVersion = olderJava.version
    val runsOnOlderJava = olderJava.launcher != null
    doLast {
        if (!runsOnOlderJava) {
            logger.warn(
                "slowCheck: the tests on Java $olderJavaVersion were SKIPPED, because no Java $olderJavaVersion is installed on this " +
                    "machine. The work is not done until slowCheck has passed on a machine that has one.",
            )
        }
        if (!runsSimulatorTests.get()) {
            logger.warn(
                "slowCheck: the iOS simulator tests were SKIPPED, because they need macOS. " +
                    "A phase is not done until slowCheck has passed on a Mac.",
            )
        }
    }
}

// Dependency verification. Run this once, on any machine, after changing a dependency or a plugin.
tasks.register<UpdateVerificationMetadataTask>("updateVerificationMetadata") {
    group = "build setup"
    description = "Updates gradle/verification-metadata.xml: Gradle's writer for this host, then the other hosts' artifacts."
    repositoryDirectory = layout.projectDirectory
    metadataFile = layout.projectDirectory.file("gradle/verification-metadata.xml")
    signersFile = layout.projectDirectory.file("gradle/verification-signers.txt")
    // Tasks that resolve what is only resolved while tasks run (the formatter, the ABI tools, Dokka).
    writerTasks = listOf("check", "assemble", "dokkaGenerate")
    // The repositories in settings.gradle.kts and build-logic/settings.gradle.kts.
    repositories = listOf("https://repo.maven.apache.org/maven2/", "https://plugins.gradle.org/m2/")
    keyServers =
        listOf(
            "https://keyserver.ubuntu.com/pks/lookup?op=get&options=mr&search=0x%s",
            "https://keys.openpgp.org/vks/v1/by-keyid/%s",
        )
    otherHostsOnly = providers.gradleProperty("otherHostsOnly").map { switchProperty("otherHostsOnly", it) }.orElse(false)
}
