import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors = true }
    jvm()
    android {
        namespace = "org.vehicoule.app"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 28
        // Or the texts, fonts and icons of the Compose resources stay out of the app.
        androidResources { enable = true }
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }

    // What Android and the computers share, in `javaMain`.
    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("java") {
                withJvm()
                withCompilations { it.platformType == KotlinPlatformType.androidJvm }
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.api)
            implementation(projects.design)
            implementation(libs.coil.compose)
            implementation(libs.navigation3.ui)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
    }
}

compose.resources {
    packageOfResClass = "org.vehicoule.app.res"
    // The library comes through `design`: the plugin does not see it here.
    generateResClass = always
}
