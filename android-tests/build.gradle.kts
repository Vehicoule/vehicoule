import com.android.build.api.dsl.ManagedVirtualDevice
import com.android.build.api.dsl.ManagedVirtualDevice.PageAlignment

plugins { alias(libs.plugins.android.test) }

// Uses the release app from outside, as a person does: what shrinking breaks shows here.
android {
    namespace = "org.vehicoule.tests"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    targetProjectPath = ":android"
    // Its own process, so that the app can be stopped and started again.
    experimentalProperties["android.experimental.self-instrumenting"] = true

    defaultConfig {
        minSdk = 28
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes { create("release") { signingConfig = signingConfigs.getByName("debug") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // `./gradlew :android-tests:android14ReleaseAndroidTest`. The Google images are under the SDK
    // licence CI machines already accept, unlike the plain ones.
    testOptions.managedDevices.localDevices {
        fun device(name: String, sdk: Int, more: ManagedVirtualDevice.() -> Unit = {}) =
            create(name) {
                device = "Pixel 2"
                sdkVersion = sdk
                systemImageSource = "google"
                require64Bit = true
                more()
            }
        // The oldest we support. This image also runs the code of 32-bit ARM phones.
        device("android9on32bits", 28) {
            require64Bit = false
            testedAbi = "armeabi-v7a"
        }
        device("android9", 28)
        device("android11", 30)
        device("android12", 31)
        device("android13", 33)
        device("android14", 34)
        device("android15", 35)
        device("android16", 36)
        // The newest, with the 16 KB memory pages of recent phones.
        device("android17", 37) { pageAlignment = PageAlignment.FORCE_16KB_PAGES }
    }

    lint { warningsAsErrors = true }
}

kotlin { compilerOptions { allWarningsAsErrors = true } }

androidComponents { beforeVariants { it.enable = it.buildType == "release" } }

dependencies {
    implementation(kotlin("test"))
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.junit)
    implementation(libs.androidx.test.uiautomator)
}
