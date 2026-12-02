package dev.labstk.lakepile.buildlogic.modulerules

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Protects the promise that `checkModuleRules` can fail: a real Gradle build with a deliberately
 * wrong dependency fails, and so does one with a deliberately wrong import. Without these two
 * tests a check that always passes would go unnoticed.
 */
class CheckModuleRulesFunctionalTest {
    @TempDir
    lateinit var projectDirectory: File

    @Test
    fun `a build that follows the rules passes, and check runs the task`() {
        writeFixture()

        val result = runner("checkModuleRules").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":core:checkModuleRules")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":local:checkModuleRules")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":client:checkModuleRules")?.outcome)

        val check = runner("check", "--dry-run").build()
        assertTrue(":local:checkModuleRules" in check.output, check.output)
    }

    @Test
    fun `a deliberately wrong dependency fails the build`() {
        writeFixture()
        file("client/build.gradle.kts").appendText("\ndependencies { implementation(project(\":local\")) }\n")

        val result = runner("checkModuleRules", "--continue").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":client:checkModuleRules")?.outcome)
        assertTrue("module 'client' depends on module 'local'" in result.output, result.output)
        assertEquals(TaskOutcome.SUCCESS, result.task(":local:checkModuleRules")?.outcome)
    }

    @Test
    fun `a deliberately wrong import fails the build`() {
        writeFixture()
        file("local/src/commonMain/kotlin/dev/example/local/engine/Engine.kt").writeText(
            "package dev.example.local.engine\n\nimport dev.example.local.storage.Segment\n\ninternal class Engine(val segment: Segment)\n",
        )

        val result = runner("checkModuleRules", "--continue").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":local:checkModuleRules")?.outcome)
        assertTrue("local/src/commonMain/kotlin/dev/example/local/engine/Engine.kt:3" in result.output, result.output)
        assertTrue("must not use dev.example.local.storage.Segment" in result.output, result.output)
    }

    @Test
    fun `a configuration that main code is not compiled from is not a dependency of the module`() {
        // Plugins keep configurations of their own with project dependencies in them (the Kotlin
        // plugin does, for Swift packages). They say nothing about what the module's code may use.
        writeFixture()
        file("client/build.gradle.kts").appendText(
            "\nval pluginInternalClasspathDependencies by configurations.creating\n" +
                "dependencies { pluginInternalClasspathDependencies(project(\":local\")) }\n",
        )

        assertEquals(TaskOutcome.SUCCESS, runner("checkModuleRules").build().task(":client:checkModuleRules")?.outcome)
    }

    @Test
    fun `a wrong dependency that reaches main code through another configuration still fails`() {
        writeFixture()
        file("client/build.gradle.kts").appendText(
            "\nval shared by configurations.creating\nconfigurations.implementation { extendsFrom(shared) }\n" +
                "dependencies { shared(project(\":local\")) }\n",
        )

        val result = runner("checkModuleRules", "--continue").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":client:checkModuleRules")?.outcome)
        assertTrue("module 'client' depends on module 'local'" in result.output, result.output)
    }

    @Test
    fun `test sources are not held to the rules of main code`() {
        writeFixture()
        file("local/src/commonTest/kotlin/dev/example/local/engine/EngineTest.kt").writeText(
            "package dev.example.local.engine\n\nimport dev.example.local.storage.Segment\n",
        )

        assertEquals(TaskOutcome.SUCCESS, runner("checkModuleRules").build().task(":local:checkModuleRules")?.outcome)
    }

    @Test
    fun `a Java file in a multiplatform main source set is held to the rules`() {
        writeFixture()
        file("local/src/jvmMain/java/dev/example/local/engine/JavaEngine.java").writeText(
            "package dev.example.local.engine;\n\nimport dev.example.local.storage.Segment;\n\nclass JavaEngine {}\n",
        )

        val result = runner("checkModuleRules", "--continue").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":local:checkModuleRules")?.outcome)
        assertTrue("local/src/jvmMain/java/dev/example/local/engine/JavaEngine.java:3" in result.output, result.output)
    }

    @Test
    fun `a Kotlin file in the java directory of a main source set is held to the rules`() {
        // The Kotlin compiler reads src/main/java too, so a Kotlin file there is compiled.
        writeFixture()
        file("local/src/main/java/dev/example/local/engine/Engine.kt").writeText(
            "package dev.example.local.engine\n\nimport dev.example.local.storage.Segment\n\ninternal class Engine(val segment: Segment)\n",
        )

        val result = runner("checkModuleRules", "--continue").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":local:checkModuleRules")?.outcome)
        assertTrue("local/src/main/java/dev/example/local/engine/Engine.kt:3" in result.output, result.output)
    }

    @Test
    fun `a Java file in the kotlin directory of a main source set is held to the rules`() {
        writeFixture()
        file("local/src/main/kotlin/dev/example/local/engine/JavaEngine.java").writeText(
            "package dev.example.local.engine;\n\nimport dev.example.local.storage.Segment;\n\nclass JavaEngine {}\n",
        )

        val result = runner("checkModuleRules", "--continue").buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":local:checkModuleRules")?.outcome)
        assertTrue("local/src/main/kotlin/dev/example/local/engine/JavaEngine.java:3" in result.output, result.output)
    }

    private fun runner(vararg arguments: String): GradleRunner =
        GradleRunner
            .create()
            .withProjectDir(projectDirectory)
            .withPluginClasspath()
            .withArguments(*arguments, "--stacktrace")

    private fun file(path: String): File = File(projectDirectory, path).also { it.parentFile.mkdirs() }

    private fun writeFixture() {
        file("settings.gradle.kts").writeText("rootProject.name = \"fixture\"\ninclude(\"core\", \"local\", \"client\")\n")
        file("gradle/module-rules.txt").writeText(
            """
            module core:
            module local: core
            module client: core

            package core dev.example:
            package local dev.example.local:
            package local dev.example.local.engine: dev.example.local.storage
            package local dev.example.local.storage:
            package client dev.example.client:
            """.trimIndent(),
        )
        val plugins = "plugins {\n    `java-library`\n    id(\"lakepile.module-rules\")\n}\n"
        file("core/build.gradle.kts").writeText(plugins)
        file("local/build.gradle.kts").writeText(plugins + "\ndependencies { api(project(\":core\")) }\n")
        file("client/build.gradle.kts").writeText(plugins + "\ndependencies { api(project(\":core\")) }\n")
        file("core/src/main/kotlin/dev/example/Value.kt").writeText("package dev.example\n\nclass Value\n")
        file("local/src/commonMain/kotlin/dev/example/local/storage/Segment.kt").writeText(
            "package dev.example.local.storage\n\nimport dev.example.Value\n\ninternal class Segment(val value: Value)\n",
        )
        file("client/src/main/kotlin/dev/example/client/Client.kt").writeText("package dev.example.client\n\nclass Client\n")
    }
}
