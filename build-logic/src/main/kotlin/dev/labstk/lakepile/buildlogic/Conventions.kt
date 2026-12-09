package dev.labstk.lakepile.buildlogic

import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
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

/**
 * The Gradle property that names the older Java on which the library tests run a second time,
 * in `slowCheck`: `-Plakepile.olderJava=17`.
 */
const val OLDER_JAVA_PROPERTY = "lakepile.olderJava"

/** Tests can read this system property to see which Java their task means to run them on: `17`, `25`. */
const val TEST_JAVA_PROPERTY = "lakepile.testJava"

/** The older Java when [OLDER_JAVA_PROPERTY] is not given. */
const val DEFAULT_OLDER_JAVA = 17

/** The Java the libraries are compiled for. No older one can run them. */
const val OLDEST_JAVA = 11

/** What [OLDER_JAVA_PROPERTY] says: [DEFAULT_OLDER_JAVA] when it is not given, the version it names, or an error. */
internal fun olderJavaVersion(value: String?): Int {
    if (value == null) return DEFAULT_OLDER_JAVA
    val version = value.trim().toIntOrNull()
    if (version == null || version < OLDEST_JAVA) {
        throw GradleException(
            "-P$OLDER_JAVA_PROPERTY names a version of Java from $OLDEST_JAVA on, such as $DEFAULT_OLDER_JAVA, not '$value'",
        )
    }
    return version
}

/** The older Java of this build: its version, and how to start it when one is installed on this machine. */
internal class OlderJava(
    val version: Int,
    /** `null` when no Java of [version] is installed. */
    val launcher: JavaLauncher?,
)

/** A value that is new on every build. A build that reads it is configured again every time. */
internal abstract class NewOnEveryBuild : ValueSource<Long, ValueSourceParameters.None> {
    override fun obtain(): Long = System.nanoTime()
}

/**
 * Looks for the older Java among the ones installed on this machine. Nothing is downloaded: the
 * build has no repository for Java toolchains, and gets none for this.
 *
 * Call it only while a task of `slowCheck` is being configured. Gradle keeps the outcome in its
 * configuration cache, and would go on answering "none installed" after one was installed. So
 * when there is none, this also reads a value that is new on every build, which makes Gradle
 * look again next time. A Java that was found is kept: if it is removed later, the run fails.
 */
internal fun Project.findOlderJava(): OlderJava {
    val version = olderJavaVersion(providers.gradleProperty(OLDER_JAVA_PROPERTY).orNull)
    pluginManager.apply("jvm-toolchains")
    val wanted = extensions.getByType<JavaToolchainService>().launcherFor { languageVersion.set(JavaLanguageVersion.of(version)) }
    // With no matching Java the provider is not empty: it throws.
    val launcher = runCatching { wanted.get() }.getOrNull()
    if (launcher == null) providers.of(NewOnEveryBuild::class.java) {}.get()
    return OlderJava(version, launcher)
}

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
    // The fast and the slow task run on the Java that runs Gradle.
    val javaOfGradle = JavaVersion.current().majorVersion
    val fastTest =
        tasks.named<Test>(fastTestTaskName) {
            useJUnitPlatform { excludeTags(SLOW_TEST_TAG) }
            systemProperty(TEST_SPEED_PROPERTY, "fast")
            systemProperty(TEST_JAVA_PROPERTY, javaOfGradle)
        }
    val slowTest =
        tasks.register<Test>(slowTestTaskName) {
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            description = "Runs the JVM tests tagged '$SLOW_TEST_TAG'. Part of $SLOW_CHECK_TASK_NAME, not of check."
            testClassesDirs = files(testClasses)
            classpath = files(testRuntimeClasspath)
            useJUnitPlatform { includeTags(SLOW_TEST_TAG) }
            systemProperty(TEST_SPEED_PROPERTY, "slow")
            systemProperty(TEST_JAVA_PROPERTY, javaOfGradle)
            shouldRunAfter(fastTest)
        }
    return tasks.register(SLOW_CHECK_TASK_NAME) {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "The slow run, before a phase is done: everything in check, then the slow tests."
        dependsOn(LifecycleBasePlugin.CHECK_TASK_NAME, slowTest)
    }
}

/**
 * Runs the fast JVM tests of a library a second time, on an older Java, as part of `slowCheck`.
 *
 * The libraries are compiled for Java [OLDEST_JAVA] and run on Android, while every other test
 * task runs on the Java that runs Gradle. The compiler already refuses a Java API that is newer
 * than [OLDEST_JAVA]; this run shows what differs in behaviour. On a machine without that older
 * Java the task is skipped, and the root `slowCheck` says so.
 */
internal fun Project.configureOlderJavaTest(
    olderJavaTestTaskName: String,
    fastTestTaskName: String,
    testClasses: Provider<FileCollection>,
    testRuntimeClasspath: Provider<FileCollection>,
) {
    val olderJavaTest =
        tasks.register<Test>(olderJavaTestTaskName) {
            val olderJava = findOlderJava()
            val version = olderJava.version
            val installed = olderJava.launcher != null
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            description = "Runs the fast JVM tests again on Java $version, when one is installed. Part of $SLOW_CHECK_TASK_NAME."
            testClassesDirs = files(testClasses)
            classpath = files(testRuntimeClasspath)
            useJUnitPlatform { excludeTags(SLOW_TEST_TAG) }
            systemProperty(TEST_SPEED_PROPERTY, "fast")
            systemProperty(TEST_JAVA_PROPERTY, version.toString())
            if (olderJava.launcher != null) javaLauncher.set(olderJava.launcher)
            onlyIf("a Java $version is installed on this machine") { installed }
            shouldRunAfter(fastTestTaskName)
        }
    tasks.named(SLOW_CHECK_TASK_NAME) { dependsOn(olderJavaTest) }
}
