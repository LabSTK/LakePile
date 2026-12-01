// Maven coordinates for a published module. Publishing goes to Maven Local only for now.
plugins {
    `maven-publish`
}

group = "dev.labstk.lakepile"

// Kotlin Multiplatform modules create their own publications; JVM modules need one.
pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
    publishing {
        publications {
            register<MavenPublication>("maven") {
                from(components["java"])
            }
        }
    }
}
