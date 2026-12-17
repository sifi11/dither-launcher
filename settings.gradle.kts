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
        // The Dither design framework (github.com/sifi11/dither-design) is published here.
        maven("https://jitpack.io") { content { includeGroup("com.github.sifi11") } }
    }
}
rootProject.name = "dither-launcher"
include(":app", ":terminal", ":rfb")
