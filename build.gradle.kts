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

/**
 * Robolectric tests run offline. Left alone, Robolectric downloads its Android runtime jar (about
 * 150 MB) from Maven Central in every CI run, outside Gradle's cache and without retrying; the run
 * for d44f772 failed that way. Gradle resolves the jar instead (cached between CI runs by
 * setup-gradle) and Robolectric reads it from the jar's own cache directory, where it is the only
 * file and has the name Robolectric looks for (`LocalDependencyResolver`: artifact-version.jar).
 */
class RobolectricOffline(
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    val androidAll: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): List<String> = listOf(
        "-Drobolectric.offline=true",
        "-Drobolectric.dependency.dir=${androidAll.singleFile.parentFile.absolutePath}",
    )
}

/** Modules with Robolectric tests; each has a robolectric.properties with sdk=34. */
val robolectricModules = setOf(":app", ":core:storage")
val robolectricAndroidAll = libs.robolectric.android.all
subprojects {
    if (path !in robolectricModules) return@subprojects
    val androidAll = configurations.create("robolectricAndroidAll") {
        isCanBeConsumed = false
        isTransitive = false
    }
    dependencies.addProvider(androidAll.name, robolectricAndroidAll)
    tasks.withType<Test>().configureEach {
        jvmArgumentProviders.add(RobolectricOffline(androidAll))
    }
}

tasks.register("jvmTests") {
    group = "verification"
    description = "Runs unit tests of all pure-Kotlin modules."
    dependsOn(":core:model:test", ":core:protocol:test", ":device:xiaomi:test", ":device:zeppos:test", ":testing:simulator:test")
}
