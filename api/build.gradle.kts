import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.kotlin.multiplatform) }

// Android and desktop use the same classes; 17 is what both can load.
// Nothing ships on iPhone: compiling for it keeps code that only Java has out of the common part.
kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors = true }
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
    iosArm64()

    // `api/api` describes this module. `./gradlew :api:updateKotlinAbi` accepts a change.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class) abiValidation()

    sourceSets { commonMain.dependencies { api(libs.coroutines) } }
}
