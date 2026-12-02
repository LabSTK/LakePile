// Kotlin JVM application (the server). JVM 21.
import dev.labstk.lakepile.buildlogic.catalogLibrary
import dev.labstk.lakepile.buildlogic.configureFormatting
import dev.labstk.lakepile.buildlogic.configureTestSpeeds
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    application
    id("org.jetbrains.kotlin.jvm")
    id("lakepile.module-rules")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        freeCompilerArgs.add("-Xjdk-release=21")
        // The compiler's own extra checks (unused and never-read values, redundant code), as errors.
        extraWarnings = true
        allWarningsAsErrors = true
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(catalogLibrary("kotlinx-coroutines-test"))
}

configureFormatting()

configureTestSpeeds(
    fastTestTaskName = "test",
    slowTestTaskName = "slowTest",
    testClasses = sourceSets.test.map { it.output.classesDirs },
    testRuntimeClasspath = sourceSets.test.map { it.runtimeClasspath },
)
