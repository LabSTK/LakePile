plugins {
    id("lakepile.kmp-library")
    id("lakepile.publish")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":lakepile-core"))
        }
    }
}
