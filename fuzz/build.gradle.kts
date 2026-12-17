import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("lakepile.jvm-library")
    // For the @Serializable classes of the tests. A library needs it for nothing that it publishes.
    id("org.jetbrains.kotlin.plugin.serialization")
}

description = "Coverage-guided fuzz targets for every parser and reader. Not published."

// The modules whose parsers and readers are fuzzed. The targets are compiled as a friend of
// these modules, as a module's own tests are, so they can call `internal` code and nothing has
// to be made public to be fuzzed.
val fuzzed = configurations.dependencyScope("fuzzed")
configurations.testImplementation {
    extendsFrom(fuzzed.get())
}

dependencies {
    fuzzed(project(":lakepile-core"))
    fuzzed(project(":lakepile"))

    testImplementation(libs.jazzer.junit)
    // The bug planted for the test of the harness itself (fuzzFindsPlantedBug).
    testImplementation(project(":lakepile-testkit"))
}

val fuzzedProjects =
    fuzzed.map { scope ->
        scope.dependencies
            .withType<ProjectDependency>()
            .map { it.path }
            .toSet()
    }
val fuzzedArtifacts =
    configurations.testCompileClasspath.map { classpath ->
        val projects = fuzzedProjects.get()
        classpath.incoming
            .artifactView {
                componentFilter { it is ProjectComponentIdentifier && it.projectPath in projects }
            }.files
    }

tasks.named<KotlinCompile>("compileTestKotlin") {
    friendPaths.from(fuzzedArtifacts)
}

// Jazzer loads a native library and attaches a Java agent to its own process. Java 24 and later
// print warnings about both, and about the memory access its hooks use, unless these flags say
// that it is intended. They apply to the test JVMs of this module only.
val jazzerJvmArguments =
    listOf(
        "--enable-native-access=ALL-UNNAMED",
        "-XX:+EnableDynamicAgentLoading",
        "--sun-misc-unsafe-memory-access=allow",
        "-Xshare:off",
    )

tasks.withType<Test>().configureEach {
    jvmArgs(jazzerJvmArguments)
    // Coverage feedback from the code under test. Left alone, Jazzer instruments only the classes
    // of this module, which are the targets themselves: the modules they call arrive as jars and
    // would be fuzzed blind. `fuzzFindsPlantedBug` fails when this stops working.
    systemProperty("jazzer.instrument", "dev.labstk.lakepile.**")
}

// The convention plugin gives every JVM library a second run of its tests on an older Java. This
// module is no library: its targets are replayed and fuzzed on the Java that runs Gradle only,
// which is the Java that Jazzer's flags above are written for.
tasks.named("testOnOlderJava") {
    enabled = false
}

// `test` (part of check) replays the saved inputs of every target: the seeds and every crashing
// input ever found, under src/test/resources/.../<Target>Inputs/. `fuzz` (part of slowCheck)
// generates new inputs. A crash it finds is written into that same directory, so it is replayed
// from then on.
val fuzzTarget = providers.gradleProperty("fuzzTarget")
val fuzzDuration = providers.gradleProperty("fuzzDuration").orElse("60s")

// The tag of the one target that is expected to fail when fuzzed: the test of the harness itself.
val plantedBugTag = "planted-bug"

val fuzz =
    tasks.register<Test>("fuzz") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description =
            "Fuzzes every target for -PfuzzDuration each (default 60s), or only the class named by -PfuzzTarget. Part of slowCheck."
        testClassesDirs =
            sourceSets.test
                .get()
                .output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        useJUnitPlatform { excludeTags(plantedBugTag) }
        environment("JAZZER_FUZZ", "1")
        systemProperty("jazzer.max_duration", fuzzDuration.get())
        // Jazzer fuzzes one target in each JVM, so every target class gets a JVM of its own.
        forkEvery = 1
        maxParallelForks = 1
        if (fuzzTarget.isPresent) {
            filter.includeTestsMatching(fuzzTarget.get())
        }
        // A fuzzing run is new work every time.
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }

// The test of the harness itself. It fuzzes the one target that has a bug planted in another
// module of this build, and fails unless Jazzer finds that bug. Jazzer finds it only when it gets
// coverage feedback from that module, so a harness that fuzzes blind cannot pass.
val plantedBugMessage = "the planted bug was reached"
val plantedBugDirectory = layout.buildDirectory.dir("fuzz-finds-planted-bug")

val fuzzFindsPlantedBug =
    tasks.register<Test>("fuzzFindsPlantedBug") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Fuzzes the target with a planted bug and fails unless the bug is found. Part of slowCheck."
        testClassesDirs =
            sourceSets.test
                .get()
                .output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        useJUnitPlatform { includeTags(plantedBugTag) }
        environment("JAZZER_FUZZ", "1")
        // Found within a second when the harness works. The limit is what a broken one costs.
        systemProperty("jazzer.max_duration", "60s")
        forkEvery = 1
        maxParallelForks = 1
        // The crashing input is written to the working directory. It is the proof and not a
        // regression to keep, so it goes under build/ and not into the sources.
        val directory = plantedBugDirectory
        workingDir(directory)
        doFirst {
            directory.get().asFile.let {
                it.deleteRecursively()
                it.mkdirs()
            }
        }
        // The target is expected to fail: what counts is why, and that is checked below.
        ignoreFailures = true
        val results = reports.junitXml.outputLocation
        val expected = plantedBugMessage
        doLast {
            val reported =
                results
                    .get()
                    .asFile
                    .walk()
                    .filter { it.extension == "xml" }
                    .map { it.readText() }
                    .toList()
            if (reported.none { expected in it }) {
                throw GradleException(
                    "The fuzz harness did not find the planted bug (dev.labstk.lakepile.testkit.failOnPlantedInput).\n" +
                        "Jazzer gets no coverage feedback from the modules it fuzzes, so every target is fuzzed blind.\n" +
                        "Check the 'jazzer.instrument' setting in fuzz/build.gradle.kts.",
                )
            }
        }
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }

tasks.named("slowCheck") {
    dependsOn(fuzz, fuzzFindsPlantedBug)
}
