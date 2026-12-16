plugins {
    kotlin("jvm")
}

dependencies {
    implementation(project(":harness-core"))
    implementation(project(":harness-model"))
    implementation(project(":harness-tools"))
    implementation(project(":harness-memory"))
    implementation(project(":harness-plugins"))
    implementation(project(":harness-mcp"))
    implementation(project(":harness-skills"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(17)
}
