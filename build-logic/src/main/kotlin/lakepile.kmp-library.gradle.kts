// Kotlin Multiplatform library: jvm (Android, desktop and server use this artifact), iosArm64, iosSimulatorArm64.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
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

    compilerOptions {
        allWarningsAsErrors = true
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 11
}
