plugins {
    id("lakepile.kmp-library")
    id("lakepile.publish")
    // For the @Serializable classes of the tests. A library needs it for nothing that it publishes.
    id("org.jetbrains.kotlin.plugin.serialization")
}

description = "The shared base of LakePile: values, records, the LakePile interface, queries and the wire types."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // `JsonElement` is in the signatures of the conversion functions.
            api(libs.kotlinx.serialization.json)
        }
    }
}

kotlin {
    sourceSets {
        commonTest.dependencies {
            implementation(project(":lakepile-testkit"))
        }
    }
}
