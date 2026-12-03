// A published library: Maven coordinates, POM metadata and the committed dump of its public API.
// Publishing goes to Maven Local only (`./gradlew publishToMavenLocal`); signing and Maven Central
// are not set up.
import org.jetbrains.dokka.gradle.DokkaExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    `maven-publish`
}

group = "dev.labstk.lakepile"

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name = project.name
            description = provider { project.description ?: "LakePile: ${project.name}" }
            url = "https://github.com/LabSTK/LakePile"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                }
            }
            developers {
                developer {
                    name = "LabSTK"
                    organization = "LabSTK"
                    organizationUrl = "https://github.com/LabSTK"
                }
            }
            scm {
                url = "https://github.com/LabSTK/LakePile"
                connection = "scm:git:https://github.com/LabSTK/LakePile.git"
            }
        }
    }
}

// The public API of a published library is written to <module>/api/ and checked by `check`
// (`checkKotlinAbi`); `./gradlew updateKotlinAbi` rewrites the dump after a deliberate change.
pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
    extensions.configure<KotlinMultiplatformExtension> {
        @OptIn(ExperimentalAbiValidation::class)
        abiValidation()
    }
}

pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
    extensions.configure<KotlinJvmProjectExtension> {
        @OptIn(ExperimentalAbiValidation::class)
        abiValidation()
    }
    // Kotlin Multiplatform modules create their own publications; JVM modules need one.
    extensions.configure<JavaPluginExtension> {
        withSourcesJar()
    }
    publishing {
        publications {
            register<MavenPublication>("maven") {
                from(components["java"])
            }
        }
    }
}

// Every public symbol of a published library has KDoc. Dokka reports one that has none, and the
// report is an error, so `check` fails on it.
pluginManager.withPlugin("org.jetbrains.dokka") {
    extensions.configure<DokkaExtension> {
        dokkaSourceSets.configureEach {
            reportUndocumented.set(true)
        }
        dokkaPublications.configureEach {
            failOnWarning.set(true)
        }
    }
    tasks.named("check") {
        dependsOn("dokkaGenerate")
    }
}
