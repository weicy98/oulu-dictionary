import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import java.io.File

val SKIKO_VERSION = "0.150.1"

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    // AOT packaging. Kept in :app only: :core is plain Kotlin and must stay
    // consumable as a normal jar.
    id("org.graalvm.buildtools.native")
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)

    implementation("dev.nucleusframework:nucleus.nucleus-application:2.5.18")
    implementation("dev.nucleusframework:nucleus.decorated-window-tao:2.5.18")
    // Provides MaterialTitleBar: window chrome, the drag region and the
    // native minimise/maximise/close buttons. Without this module
    // DecoratedWindow opens an undecorated frame that cannot be moved.
    implementation("dev.nucleusframework:nucleus.decorated-window-material3:2.5.18")
    implementation("dev.nucleusframework:nucleus.global-hotkey:2.5.18")
    implementation("dev.nucleusframework:nucleus.autolaunch:2.5.18")
    // AOT runtime: ships the Substrate substitutions and metadata that make a
    // Nucleus app survive native-image linking without hand-written config.
    implementation("dev.nucleusframework:nucleus.aot-runtime:2.5.18")

    implementation("io.github.ahatem:qinput:0.2.0")

    // Compose-native tray. The JDK java.awt.SystemTray works but renders an
    // AWT popup menu that ignores the app's Material theme; this library
    // draws the menu with Compose and drives Shell_NotifyIcon directly.
    implementation("dev.nucleusframework:composenativetray-jvm:2.1.7")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "com.oulu.app.MainKt"
    }
}

graalvmNative {
    binaries {
        named("main") {
            mainClass.set("com.oulu.app.MainKt")
            imageName.set("oulu")
            buildArgs.addAll(
                "-H:+UnlockExperimentalVMOptions",
                "--no-fallback",
                "-Ob",
            )
        }
    }
}

// Skiko ships per-OS natives. `compose.desktop.currentOs` only resolves the
// build host's variant, so a jar produced on Linux has no Windows rendering
// backend. This configuration pulls the Windows natives in explicitly so the
// same artifact can be launched on a Windows host.
val windowsNatives: Configuration by configurations.creating

dependencies {
    windowsNatives("org.jetbrains.skiko:skiko-awt-runtime-windows-x64:$SKIKO_VERSION")
}

// Fat jar so the app can be launched on the Windows host (which has a JDK 21
// but no Gradle) without a full jpackage run.
val fatJar by tasks.registering(Jar::class) {
    archiveClassifier.set("all")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes["Main-Class"] = "com.oulu.app.MainKt" }
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith("jar") }
            .map { zipTree(it) }
    })
    from({
        windowsNatives.filter { it.name.endsWith("jar") }.map { zipTree(it) }
    })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/9/module-info.class")
}
