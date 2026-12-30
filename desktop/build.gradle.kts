import dev.nucleusframework.desktop.application.dsl.NativeImageOptimization

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
    alias(libs.plugins.nucleus)
}

kotlin {
    jvmToolchain(25)
    compilerOptions { allWarningsAsErrors = true }
}

dependencies {
    implementation(libs.jaudiotagger)
    implementation(libs.nucleus.application)
    implementation(libs.nucleus.graalvm.runtime)
    implementation(libs.vorbis.java)
    implementation(projects.app)
    implementation(projects.engine)
    testImplementation(kotlin("test"))
}

tasks.test {
    // They play through our libmpv: only the Mac workflow has it.
    val onMac = providers.systemProperty("os.name").map { it.startsWith("Mac") }
    if (!onMac.get()) exclude("**/MpvSound*Test*")
}

nucleus.application {
    mainClass = "org.vehicoule.desktop.MainKt"
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    graalvm {
        isEnabled = true
        javaLanguageVersion = 25
        jvmVendor = JvmVendorSpec.matching("GraalVM Community")
        toolchain { autoDownload = false }
        imageName = "Vehicoule"
        optimization = NativeImageOptimization.SIZE
        maxHeapSize = "128m"
        buildArgs.addAll("--enable-native-access=ALL-UNNAMED")
        macOS { minimumSystemVersion = "14.0" }
    }
    nativeDistributions {
        packageName = "Vehicoule"
        protocol("org.vehicoule", "vehicoule")
    }
}
