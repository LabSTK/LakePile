import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("lakepile.jvm-library")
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

    testImplementation(libs.jazzer.junit)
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
}

// `test` (part of check) replays the saved inputs of every target: the seeds and every crashing
// input ever found, under src/test/resources/.../<Target>Inputs/. `fuzz` (part of slowCheck)
// generates new inputs. A crash it finds is written into that same directory, so it is replayed
// from then on.
val fuzzTarget = providers.gradleProperty("fuzzTarget")
val fuzzDuration = providers.gradleProperty("fuzzDuration").orElse("60s")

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
        useJUnitPlatform()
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

tasks.named("slowCheck") {
    dependsOn(fuzz)
}
