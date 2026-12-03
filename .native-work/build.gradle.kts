plugins {
    kotlin("jvm") version "2.4.10" apply false
    kotlin("plugin.serialization") version "2.4.10" apply false
    // Native-image packaging. Applied only in :app so :core stays a plain jar.
    id("org.graalvm.buildtools.native") version "0.10.6" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
    id("org.jetbrains.compose") version "1.12.0" apply false
}
