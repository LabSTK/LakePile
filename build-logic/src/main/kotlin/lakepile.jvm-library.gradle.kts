// Kotlin JVM library with the same settings as the multiplatform libraries.
import dev.labstk.lakepile.buildlogic.catalogLibrary
import dev.labstk.lakepile.buildlogic.configureFormatting
import dev.labstk.lakepile.buildlogic.configureOlderJavaTest
import dev.labstk.lakepile.buildlogic.configureTestSpeeds
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.dokka")
    id("lakepile.module-rules")
}

kotlin {
    explicitApi()

    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
        freeCompilerArgs.add("-Xjdk-release=11")
        // The compiler's own extra checks (unused and never-read values, redundant code), as errors.
        extraWarnings = true
        allWarningsAsErrors = true
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 11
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

// The same fast tests once more on an older Java, in the slow run: the libraries are compiled for Java 11.
configureOlderJavaTest(
    olderJavaTestTaskName = "testOnOlderJava",
    fastTestTaskName = "test",
    testClasses = sourceSets.test.map { it.output.classesDirs },
    testRuntimeClasspath = sourceSets.test.map { it.runtimeClasspath },
)
