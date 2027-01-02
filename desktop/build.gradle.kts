import dev.nucleusframework.desktop.application.dsl.MacOSDocumentRole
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
    implementation(libs.nucleus.media.control)
    implementation(libs.vorbis.java)
    implementation(projects.app)
    implementation(projects.engine)
    testImplementation(kotlin("test"))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.coroutines.test)
    testImplementation(projects.design)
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
        // Or the names of the days come in the language of the computer that builds the app.
        buildArgs.addAll("-H:+UnlockExperimentalVMOptions", "-H:IncludeLocales=en,fr")
        macOS { minimumSystemVersion = "14.0" }
    }
    nativeDistributions {
        packageName = "Vehicoule"
        // The About page reads the same file.
        packageVersion =
            providers
                .fileContents(
                    rootProject.layout.projectDirectory.file(
                        "app/src/commonMain/composeResources/files/version.txt",
                    ),
                )
                .asText
                .get()
                .trim()
        protocol("org.vehicoule", "vehicoule")
        macOS {
            bundleID = "org.vehicoule"
            fileAssociation(
                mimeType = "application/x-vehicoule",
                extension = "vehicoule",
                description = "Vehicoule",
                role = MacOSDocumentRole.Viewer,
            )
        }
    }
}

// Our libmpv and all it needs. Before the signature, which covers the whole app.
val copyLibmpv by
    tasks.registering(Copy::class) {
        from(providers.environmentVariable("LIBMPV_LGPL_DIR"))
        into(
            layout.buildDirectory.dir(
                "compose/binaries/main/graalvm-app/Vehicoule.app/Contents/Frameworks",
            ),
        )
        mustRunAfter("cleanGraalvmAppBundle")
    }

tasks
    .named { it == "codesignGraalvmDylibs" || it == "codesignGraalvmBundle" }
    .configureEach {
        dependsOn(copyLibmpv)
    }
