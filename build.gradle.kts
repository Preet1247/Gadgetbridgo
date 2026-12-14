// Plugins are put on the build classpath here (instead of a root `plugins {}` block) so that the
// Android Gradle Plugin is only resolved when Android modules are part of the build.
// See settings.gradle.kts and gradle.properties (wearbridge.jvmOnly).
buildscript {
    val jvmOnly = (project.findProperty("wearbridge.jvmOnly") as String?).toBoolean()
    repositories {
        if (!jvmOnly) {
            google()
        }
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath(libs.kotlin.gradlePlugin)
        classpath(libs.compose.gradlePlugin)
        classpath(libs.ksp.gradlePlugin)
        if (!jvmOnly) {
            classpath(libs.android.gradlePlugin)
            classpath(libs.room.gradlePlugin)
        }
    }
}


tasks.register("jvmTests") {
    group = "verification"
    description = "Runs unit tests of all pure-Kotlin modules."
    dependsOn(":core:model:test", ":core:protocol:test", ":device:xiaomi:test", ":device:zeppos:test", ":testing:simulator:test")
}
