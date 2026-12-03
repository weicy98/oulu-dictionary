plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.compose") version "1.13.0" apply false
    // Version must be declared where the plugin is applied, or in the root
    // plugins block with apply false; Gradle needs one or the other.
    id("dev.nucleusframework") version "3.0.1" apply false
}
