plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

android {
    namespace = "org.vehicoule.android"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "org.vehicoule"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        // The About page reads the same file.
        versionName =
            providers
                .fileContents(
                    rootProject.layout.projectDirectory.file(
                        "app/src/commonMain/composeResources/files/version.txt",
                    ),
                )
                .asText
                .get()
                .trim()
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    buildTypes {
        // Installs next to a released app instead of replacing it.
        debug { applicationIdSuffix = ".debug" }
        release {
            // Only to try it on our own phone, until docs/PLAN.md says how the app is signed.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        checkDependencies = true
        // New library versions are a decision, not a build failure.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin { compilerOptions { allWarningsAsErrors = true } }

dependencies {
    implementation(projects.app)
    implementation(projects.engine)
    implementation(libs.activity.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.coroutines.test)
}
