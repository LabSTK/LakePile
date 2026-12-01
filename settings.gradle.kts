pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "LakePile"

// Published libraries (Kotlin Multiplatform unless marked JVM).
include(
    ":lakepile-core",
    ":lakepile",
    ":lakepile-client",
    ":lakepile-server", // JVM
)

// Not published.
include(
    ":lakepile-server-app", // JVM application
    ":lakepile-testkit",
    ":fuzz", // JVM
)

// lakepile-android/ is a separate Gradle build that includes this one.
