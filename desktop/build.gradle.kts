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

    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.mediaviewer.desktop.MainKt"
        buildTypes.release.proguard {
            configurationFiles.from(project.file("rules.pro"))
        }
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            // From suggestRuntimeModules: DataStore's protobuf uses sun.misc.Unsafe; sqlite-jdbc is a java.sql driver.
            modules("java.instrument", "java.sql", "jdk.unsupported")
            packageName = "media-viewer"
            packageVersion = "0.1.0"
            description = "Media Viewer"
            vendor = "Artur Dudnik"
            linux {
                menuGroup = "AudioVideo"
                debMaintainer = "adudnik@gmail.com"
            }
        }
    }
}

// The video measurement of docs/LINUX_DESKTOP_SPEC.md §4.2; tools/video-bench.sh passes the clips.
tasks.register<JavaExec>("videoBench") {
    group = "verification"
    description = "Plays 12 video tiles, then one full-window video, and prints CPU use and frame counts"
    mainClass.set("com.mediaviewer.desktop.VideoBenchKt")
    classpath = sourceSets["main"].runtimeClasspath
}
