val SKIKO_VERSION = "0.156.1"

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    // Provides the packaging DSL and packageGraalvmNative, which merges the
    // five reachability-metadata sources instead of hand-written JSON.
    id("dev.nucleusframework")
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

    implementation("dev.nucleusframework:nucleus.nucleus-application:3.0.1")
    // window-runtime is the renamed decorated-window-tao: the no-AWT Tao
    // backend. window-material3 renamed from decorated-window-material3 and
    // keeps the same class path, so call sites do not change.
    implementation("dev.nucleusframework:nucleus.window-runtime:3.0.1")
    implementation("dev.nucleusframework:nucleus.window-material3:3.0.1")
    implementation("dev.nucleusframework:nucleus.global-hotkey:3.0.1")
    implementation("dev.nucleusframework:nucleus.autolaunch:3.0.1")
    // Official tray module, replacing the third-party composenativetray.
    implementation("dev.nucleusframework:nucleus.tray:3.0.1")

    implementation("io.github.ahatem:qinput:0.2.0")
    // jna-platform carries the Ole32/COM helpers and the VARIANT type needed to
    // read text selection through UI Automation instead of the clipboard.
    implementation("net.java.dev.jna:jna-platform:5.19.1")


    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

nucleus.application {
    mainClass = "com.oulu.app.MainKt"

    graalvm {
        // isEnabled defaults to false, which is why no GraalVM tasks appeared.
        // The plugin then merges reachability metadata from five sources
        // instead of the hand-written JSON that never covered Skiko's JNI
        // callbacks.
        isEnabled = true
        imageName = "oulu"
        // Skip PGO: it needs a profiling run and a committed .iprof file.
        pgo { enabled = false }
        toolchain {
            // A GraalVM 25 is already installed; downloading another copy
            // wastes 250 MB and the build has to wait for it.
            autoDownload = false
            javaLanguageVersion = 25
        }
    }

    nativeDistributions {
        packageName = "oulu-client"
        packageVersion = "0.1.0"
        description = "欧路生词本桌面客户端"
        vendor = "oulu"
        // Required by the Linux packagers; harmless on Windows.
        homepage = "https://github.com/oulu/oulu-client"
        targetFormats(
            dev.nucleusframework.desktop.application.dsl.TargetFormat.Msi,
            dev.nucleusframework.desktop.application.dsl.TargetFormat.Exe,
        )
    }
}


