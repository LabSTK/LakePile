plugins {
    id("lakepile.kmp-library")
    id("lakepile.publish")
}

description = "LakePile, the local lake: an embedded data lake for JSON-like records on the device."

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":lakepile-core"))
            // `CoroutineDispatcher` is in the options of a lake.
            api(libs.kotlinx.coroutines.core)
            // The calendar and the time zones of a query. No type of it is in a public declaration.
            implementation(libs.kotlinx.datetime)
        }
        commonTest.dependencies {
            implementation(project(":lakepile-testkit"))
        }
    }
}
