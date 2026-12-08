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
        // The Kotlin port of astronomy-engine is published on JitPack only.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.cosinekitty") }
        }
    }
}

rootProject.name = "plooum-sky-android"
include(":app")
