plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.nucleus) apply false
    alias(libs.plugins.ktfmt)
}

// `./gradlew ktfmtFormat` formats, `./gradlew check` fails on anything unformatted.
allprojects {
    apply(plugin = "com.ncorti.ktfmt.gradle")
    ktfmt { kotlinLangStyle() }
}

// The module rules of docs/ARCHITECTURE.md. A forbidden dependency fails every build.
val mayUse =
    mapOf(
        ":api" to emptySet(),
        ":design" to emptySet(),
        ":engine" to setOf(":api"),
        ":app" to setOf(":api", ":design"),
        ":android" to setOf(":api", ":engine", ":design", ":app"),
        ":android-tests" to setOf(":android"),
        ":desktop" to setOf(":api", ":engine", ":design", ":app"),
    )
val onlyIn = mapOf("dev.nucleusframework" to ":desktop", "androidx.media3" to ":android")

subprojects {
    val module = path
    configurations.configureEach {
        dependencies.configureEach {
            val owner = onlyIn[group]
            check(owner == null || owner == module) { "$module uses $group, only $owner may" }
            val other = (this as? ProjectDependency)?.path
            check(other == null || other == module || other in mayUse.getValue(module)) {
                "$module must not depend on $other"
            }
            check(module !in setOf(":api", ":engine") || group?.contains("compose") != true) {
                "$module must not know Compose"
            }
        }
    }
}
