pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "botforge-harness"

include(":harness-core")
include(":harness-android")
include(":harness-runtime")
include(":harness-plugins")
include(":harness-memory")
include(":harness-memory-engine")
include(":memory-core")
include(":memory-storage-android")
include(":harness-model")
include(":harness-tools")
include(":harness-mcp")
include(":harness-skills")
include(":harness-adapters")
include(":app")
include(":baselineprofile")
