plugins {
    id("lakepile.kmp-library")
    id("lakepile.publish")
}

description = "The LakePile client: the same interface as the local lake, against a LakePile server."

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":lakepile-core"))
        }
    }
}
