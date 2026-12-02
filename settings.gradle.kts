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

rootProject.name = "VirtualBetterDriver"

// BetterDriver's Kotlin Multiplatform core, from the submodule, without its Android modules (FBBD-489).
// The included build reads betterdriver.coreOnly as a Gradle property; a system property with the
// org.gradle.project prefix is one, and reaches the included build too.
System.setProperty("org.gradle.project.betterdriver.coreOnly", "true")
includeBuild("betterdriver")

include(":iracing", ":assettocorsa", ":bridge", ":coach", ":cli", ":app")
