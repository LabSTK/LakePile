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

// The same code quality settings as the convention plugins of the root build give its modules.
// This build is a separate one and cannot apply them, so they are repeated here.
kotlin {
    explicitApi()

    compilerOptions {
        // The compiler's own extra checks (unused and never-read values, redundant code), as errors.
        extraWarnings = true
        allWarningsAsErrors = true
    }
}

dependencies {
    api(libs.lakepile)
}
