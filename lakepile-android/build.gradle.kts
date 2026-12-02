plugins {
    alias(libs.plugins.kotlin.jvm) apply false // puts the project's Kotlin version on the classpath for AGP's built-in Kotlin
    alias(libs.plugins.android.library)
}

group = "dev.labstk.lakepile"

android {
    namespace = "dev.labstk.lakepile.android"
    compileSdk =
        libs.versions.android.compileSdk
            .get()
            .toInt()

    defaultConfig {
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin {
    explicitApi()
}

dependencies {
    api(libs.lakepile)
}
