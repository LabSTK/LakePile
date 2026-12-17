import dev.labstk.lakepile.buildlogic.conformance.GenerateConformanceFixturesTask

plugins {
    id("lakepile.kmp-library")
    // For the @Serializable classes of the tests. A library needs it for nothing that it publishes.
    id("org.jetbrains.kotlin.plugin.serialization")
}

description = "Shared tests of LakePile and the examples of its guide. Not published."

// Not published. It has the group so that the separate lakepile-android build can depend on it
// by coordinates for its device tests.
group = "dev.labstk.lakepile"

// The conformance fixtures are data files in api/conformance, for a program in any language to
// read. A test on the iOS simulator or on an Android device cannot open a file of the repository,
// so the build turns the files into one Kotlin source that every target compiles.
val conformanceDirectory = rootProject.layout.projectDirectory.dir("api/conformance")
val generateConformanceFixtures =
    tasks.register<GenerateConformanceFixturesTask>("generateConformanceFixtures") {
        group = LifecycleBasePlugin.BUILD_GROUP
        description = "Turns the fixture files of api/conformance into a Kotlin source for the tests of every target."
        fixtureDirectory = conformanceDirectory
        fixtureFiles.from(fileTree(conformanceDirectory) { include("**/*.json") })
        packageName = "dev.labstk.lakepile.testkit"
        outputDirectory = layout.buildDirectory.dir("generated/conformance-fixtures/kotlin")
    }

kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(generateConformanceFixtures.flatMap { it.outputDirectory })
        }
        commonMain.dependencies {
            api(project(":lakepile-core"))
            // The shared suites are test classes, and the modules that run them need these too.
            api(kotlin("test"))
            api(libs.kotlinx.coroutines.test)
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
