pluginManagement {
pluginManagement {
    repositories {
        google()
        maven("https://googleapis.com")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://googleapis.com")
        mavenCentral()
    }
}
rootProject.name = "UfeiPosSuite"
include(":app")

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
rootProject.name = "UfeiPosSuite"
include(":app")
