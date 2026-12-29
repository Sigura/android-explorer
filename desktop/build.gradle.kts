import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(17)
    // Screens shared with the Android app (docs/LINUX_DESKTOP_SPEC.md §3.3, layout A).
    sourceSets["main"].kotlin.srcDir("../ui/src/main/kotlin")
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.core)
    // Dispatchers.Main on the AWT event thread, which the view model runs on.
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.androidx.datastore.preferences.core)
    implementation(libs.jetbrains.lifecycle.viewmodel)
    // Android has org.json built in; SettingsStore keeps lists in it.
    implementation(libs.json)
    implementation(libs.sqlite.jdbc)
    implementation(libs.gst1.java.core)
    implementation(libs.jna)
    implementation(libs.pdfbox)
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport)

    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.mediaviewer.desktop.MainKt"
        // G1 keeps the heap it grew to while browsing a large folder; this hands the unused part back to
        // the system after a minute without a collection. Ignored where the JVM picks the serial collector.
        jvmArgs += listOf("-XX:G1PeriodicGCInterval=60000")
        buildTypes.release.proguard {
            // ProGuard's optimiser broke FolderScreen: it drops a dead store into half of a long's two
            // local slots and writes a stack map that still says long, so the JVM rejects the class (VerifyError).
            optimize.set(false)
            configurationFiles.from(project.file("rules.pro"))
        }
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            // From suggestRuntimeModules: DataStore's protobuf uses sun.misc.Unsafe; sqlite-jdbc is a java.sql driver;
            // dbus-java (MPRIS) reads the user id for the bus's EXTERNAL login from jdk.security.auth.
            modules("java.instrument", "java.sql", "jdk.security.auth", "jdk.unsupported")
            packageName = "media-viewer"
            packageVersion = "0.1.0"
            description = "Media Viewer"
            vendor = "Artur Dudnik"
            linux {
                menuGroup = "AudioVideo"
                debMaintainer = "adudnik@gmail.com"
                // Rendered from icon.svg by tools/desktop-icon.sh.
                iconFile.set(project.file("icon.png"))
            }
        }
    }
}

// The package as jpackage leaves it, edited by deb/finish-deb.sh (docs/LINUX_DESKTOP_SPEC.md §7.3): the menu
// entry lists the types the app opens, folders included, which the plugin's fileAssociation() can't register
// (and it would redefine the system's types); the package depends on GStreamer, which jpackage can't see;
// and the notices.
tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>()
    .matching { it.name == "packageDeb" || it.name == "packageReleaseDeb" }
    .configureEach {
        val templates = project.file("deb")
        val out = destinationDir
        // Shown in the crash report; build-deb.sh passes -PgitHash.
        val variant = if (name == "packageReleaseDeb") "release" else "debug"
        val gitHash = providers.gradleProperty("gitHash").orElse("dev")
        inputs.dir(templates)
        inputs.property("gitHash", gitHash)
        doLast {
            val script = File(templates, "finish-deb.sh").path
            val p = ProcessBuilder("bash", script, out.get().asFile.path, variant, gitHash.get()).inheritIO().start()
            check(p.waitFor() == 0) { "deb/finish-deb.sh failed" }
        }
    }

// Every class of the release jars has to link (VerifyJars.kt) before jpackage packs them.
val verifyReleaseJars = tasks.register<JavaExec>("verifyReleaseJars") {
    group = "verification"
    description = "Links every class of the ProGuard output; fails on bytecode the JVM rejects"
    val jars = tasks.named<org.jetbrains.compose.desktop.application.tasks.AbstractProguardTask>("proguardReleaseJars")
        .flatMap { it.destinationDir }
    inputs.dir(jars)
    mainClass.set("com.mediaviewer.desktop.VerifyJarsKt")
    classpath = sourceSets["main"].runtimeClasspath
    argumentProviders += CommandLineArgumentProvider { listOf(jars.get().asFile.path) }
}
tasks.matching { it.name == "packageReleaseDeb" }.configureEach { dependsOn(verifyReleaseJars) }

// The window's own icon.
tasks.named<ProcessResources>("processResources") {
    from("icon.png") { rename { "media-viewer.png" } }
}

// The video measurement of docs/LINUX_DESKTOP_SPEC.md §4.2; tools/video-bench.sh passes the clips.
tasks.register<JavaExec>("videoBench") {
    group = "verification"
    description = "Plays 12 video tiles, then one full-window video, and prints CPU use and frame counts"
    mainClass.set("com.mediaviewer.desktop.VideoBenchKt")
    classpath = sourceSets["main"].runtimeClasspath
}
