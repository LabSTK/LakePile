plugins {
    id("lakepile.kmp-library")
    id("lakepile.publish")
}

description = "LakePile, the local lake: an embedded data lake for JSON-like records on the device."

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":lakepile-core"))
        }
    }
}
