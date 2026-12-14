plugins {
    id("com.android.library")
}

android {
    namespace = "dev.wearbridge.core.security"
}

apply(from = rootProject.file("gradle/android-module.gradle.kts"))

dependencies {
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.android)
}
