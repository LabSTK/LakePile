package dev.labstk.lakepile.buildlogic

import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.language.base.plugins.LifecycleBasePlugin

/** The tag that marks a JVM test as slow: `@Tag("slow")`. Such a test runs only in `slowCheck`. */
const val SLOW_TEST_TAG = "slow"

/** The name of the slow run, next to Gradle's own `check`, which is the fast one. */
const val SLOW_CHECK_TASK_NAME = "slowCheck"

/** Tests can read this system property to see which run they are part of: `fast` or `slow`. */
const val TEST_SPEED_PROPERTY = "lakepile.testSpeed"

internal val Project.versionCatalog: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.catalogLibrary(alias: String): Provider<MinimalExternalModuleDependency> =
    versionCatalog.findLibrary(alias).orElseThrow { IllegalStateException("gradle/libs.versions.toml has no library '$alias'") }

internal fun Project.catalogVersion(alias: String): String =
    versionCatalog
        .findVersion(
            alias,
        ).orElseThrow { IllegalStateException("gradle/libs.versions.toml has no version '$alias'") }
        .requiredVersion

/**
 * What a Gradle property used as a switch says: `-P<name>` and `-P<name>=true` switch it on,
 * `-P<name>=false` switches it off, and any other value is an error.
 */
internal fun switchProperty(
    name: String,
    value: String,
): Boolean =
    when (value.lowercase()) {
        "", "true" -> true
        "false" -> false
        else -> throw GradleException("-P$name is a switch: give it no value, 'true' or 'false', not '$value'")
    }

/**
 * Formatting with ktlint through Spotless. `spotlessCheck` becomes part of `check`, and
 * `spotlessApply` is the task that fixes what it reports.
 */
internal fun Project.configureFormatting(
    kotlinTargets: List<String> = listOf("src/**/*.kt"),
    scriptTargets: List<String> = listOf("*.gradle.kts"),
) {
    pluginManager.apply("com.diffplug.spotless")
    val ktlintVersion = catalogVersion("ktlint")
    extensions.configure<SpotlessExtension> {
        kotlin {
            target(kotlinTargets)
            targetExclude("**/build/**")
            ktlint(ktlintVersion)
        }
        kotlinGradle {
            target(scriptTargets)
            targetExclude("**/build/**")
            ktlint(ktlintVersion)
        }
    }
}

/**
 * Splits the JVM tests of a module into the two speeds.
 *
 * The fast task ([fastTestTaskName]) skips tests tagged [SLOW_TEST_TAG]; a new task
 * ([slowTestTaskName]) runs only those, from the same compiled classes. `slowCheck` runs `check`
 * and then the slow task.
 */
internal fun Project.configureTestSpeeds(
    fastTestTaskName: String,
    slowTestTaskName: String,
    testClasses: Provider<FileCollection>,
    testRuntimeClasspath: Provider<FileCollection>,
): TaskProvider<*> {
    val fastTest =
        tasks.named<Test>(fastTestTaskName) {
            useJUnitPlatform { excludeTags(SLOW_TEST_TAG) }
            systemProperty(TEST_SPEED_PROPERTY, "fast")
        }
    val slowTest =
        tasks.register<Test>(slowTestTaskName) {
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            description = "Runs the JVM tests tagged '$SLOW_TEST_TAG'. Part of $SLOW_CHECK_TASK_NAME, not of check."
            testClassesDirs = files(testClasses)
            classpath = files(testRuntimeClasspath)
            useJUnitPlatform { includeTags(SLOW_TEST_TAG) }
            systemProperty(TEST_SPEED_PROPERTY, "slow")
            shouldRunAfter(fastTest)
        }
    return tasks.register(SLOW_CHECK_TASK_NAME) {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "The slow run, before a phase is done: everything in check, then the slow tests."
        dependsOn(LifecycleBasePlugin.CHECK_TASK_NAME, slowTest)
    }
}
