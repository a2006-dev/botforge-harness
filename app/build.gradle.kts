plugins {
    id("com.android.application")
}

android {
    namespace = "com.botforge.harness.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.botforge.harness.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(project(":harness-core"))
    implementation(project(":harness-runtime"))
    implementation(project(":harness-android"))
    implementation(project(":harness-adapters"))
    implementation(project(":harness-plugins"))
    implementation(project(":harness-tools"))
    implementation(project(":harness-model"))
    implementation(project(":harness-memory"))
    implementation(project(":harness-memory-engine"))
    implementation(project(":memory-storage-android"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("dev.rikka.shizuku:api:13.1.5")
}
