import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.lint) // refuses what Android 9 does not have
    alias(libs.plugins.sqldelight)
}

// A random test that fails says which seed: it must be in the log of the night.
tasks.withType<Test>().configureEach { testLogging.exceptionFormat = TestExceptionFormat.FULL }

// Same targets as `api`, for the same reasons.
kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors = true }
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
    iosArm64()

    sourceSets {
        commonMain.dependencies {
            api(projects.api)
            implementation(libs.sqlite.bundled)
            implementation(libs.quickjs)
            implementation(libs.serialization.json)
        }
        jvmMain.dependencies { implementation(libs.okhttp) }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            implementation(libs.okhttp.mockwebserver)
        }
    }
}

sqldelight {
    databases {
        create("Tables") {
            packageName = "org.vehicoule.engine.db"
            dialect(libs.sqldelight.dialect)
        }
    }
}
