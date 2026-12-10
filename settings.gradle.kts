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
        // Kadb's wireless-pairing SPAKE2 implementation is published on JitPack.
        maven("https://jitpack.io")
    }
}

rootProject.name = "RealAndriod"
include(":app")
