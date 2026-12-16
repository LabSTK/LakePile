// Kotlin Multiplatform library: jvm (Android, desktop and server use this artifact), iosArm64, iosSimulatorArm64.
import dev.labstk.lakepile.buildlogic.catalogLibrary
import dev.labstk.lakepile.buildlogic.configureFormatting
import dev.labstk.lakepile.buildlogic.configureOlderJavaTest
import dev.labstk.lakepile.buildlogic.configureTestSpeeds
import dev.labstk.lakepile.buildlogic.localpaths.CheckLocalPathsTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.dokka")
    id("lakepile.module-rules")
}

kotlin {
    explicitApi()

    jvm {
        compilerOptions {
            // JVM 11 keeps the artifact usable on Android.
            jvmTarget = JvmTarget.JVM_11
            freeCompilerArgs.add("-Xjdk-release=11")
        }
    }
    iosArm64()
    iosSimulatorArm64()
    targets.withType<KotlinNativeTarget>().configureEach {
        compilerOptions {
            // The compiler writes the path of each source file into the library. Without this it is the path on this machine.
            freeCompilerArgs.add("-Xklib-relative-path-base=${rootProject.projectDir.path}")
        }
    }

    compilerOptions {
        // The compiler's own extra checks (unused and never-read values, redundant code), as errors.
        extraWarnings = true
        allWarningsAsErrors = true
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(catalogLibrary("kotlinx-coroutines-test"))
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 11
}

configureFormatting()

// No library that is published says where it was built: the name of an account is in such a path.
val checkLocalPaths =
    tasks.register<CheckLocalPathsTask>("checkLocalPaths") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Checks that the iOS libraries do not hold the path of the directory they were built in."
        libraries.from(
            kotlin.targets.withType<KotlinNativeTarget>().map {
                it.compilations.named("main").map { main ->
                    main.output.classesDirs
                }
            },
        )
        directory = rootProject.projectDir.path
        report = layout.buildDirectory.file("reports/local-paths/report.txt")
    }

// Two test speeds. `check` is the fast one: the JVM tests that are not tagged slow.
val jvmTestCompilation = kotlin.jvm().compilations.named("test")
val slowCheck =
    configureTestSpeeds(
        fastTestTaskName = "jvmTest",
        slowTestTaskName = "jvmSlowTest",
        testClasses = jvmTestCompilation.map { it.output.classesDirs },
        testRuntimeClasspath = jvmTestCompilation.map { it.runtimeDependencyFiles + it.output.allOutputs },
    )

// The same fast tests once more on an older Java, in the slow run: the libraries are compiled for Java 11.
configureOlderJavaTest(
    olderJavaTestTaskName = "jvmTestOnOlderJava",
    fastTestTaskName = "jvmTest",
    testClasses = jvmTestCompilation.map { it.output.classesDirs },
    testRuntimeClasspath = jvmTestCompilation.map { it.runtimeDependencyFiles + it.output.allOutputs },
)

// The Kotlin plugin makes `check` run the tests of every target, the iOS simulator included.
// The simulator belongs to the slow run, so `check` keeps the JVM tests only.
tasks.named("check") {
    val nativeTestTasks = kotlin.targets.filter { it.platformType == KotlinPlatformType.native }.map { "${it.name}Test" } + "allTests"
    setDependsOn(
        dependsOn.filterNot { dependency ->
            val taskName = (dependency as? TaskProvider<*>)?.name ?: dependency as? String
            taskName in nativeTestTasks
        },
    )
    dependsOn("jvmTest")
    dependsOn(checkLocalPaths)
}
slowCheck.configure {
    // Present on macOS only. On other systems the root slowCheck says that this part was skipped.
    dependsOn(tasks.named { it == "iosSimulatorArm64Test" })
}
