import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.lint) // refuses what Android 9 does not have
    alias(libs.plugins.sqldelight)
}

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
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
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
