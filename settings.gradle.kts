pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

val jvmOnly = providers.gradleProperty("wearbridge.jvmOnly").orNull.toBoolean()

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (!jvmOnly) {
            google()
        }
        mavenCentral()
    }
}

rootProject.name = "WearBridge"

// Pure Kotlin/JVM modules: no Android dependency, unit-testable anywhere.
include(":core:model")
include(":core:protocol")
include(":device:xiaomi")
include(":device:zeppos")
include(":testing:simulator")

// Android modules: require the Android SDK and Google Maven.
if (!jvmOnly) {
    include(":core:bluetooth")
    include(":core:security")
    include(":core:storage")
    include(":core:ui")
    include(":app")
}
