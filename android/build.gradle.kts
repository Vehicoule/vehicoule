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
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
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

    // The oldest Android we support. CI runs the checks on it: `./gradlew api28DebugAndroidTest`.
    testOptions.managedDevices.localDevices.create("api28") {
        device = "Pixel 2"
        apiLevel = 28
        // Under the SDK licence CI machines already accept, unlike the plain "aosp" image.
        systemImageSource = "google"
        require64Bit = true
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
    androidTestImplementation(kotlin("test"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
