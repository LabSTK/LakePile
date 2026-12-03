plugins {
    id("lakepile.kmp-library")
}

description = "Shared tests of LakePile and the examples of its guide. Not published."

// Not published. It has the group so that the separate lakepile-android build can depend on it
// by coordinates for its device tests.
group = "dev.labstk.lakepile"

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":lakepile-core"))
            // The shared suites are test classes, and the modules that run them need these too.
            api(kotlin("test"))
            api(libs.kotlinx.coroutines.test)
            api(libs.kotest.property)
        }
        jvmMain.dependencies {
            // In a main source set the JVM flavour of kotlin-test has to be named.
            api(kotlin("test-junit5"))
            // The fixture that serves an in-memory lake through the server routes, in-process.
            api(project(":lakepile-client"))
            implementation(project(":lakepile"))
            implementation(project(":lakepile-server"))
        }
    }
}
