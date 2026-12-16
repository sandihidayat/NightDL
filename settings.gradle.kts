pluginManagement {
    repositories {
        maven { url = uri("file:///home/hatch/workspace/android-dev/local-repo") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("file:///home/hatch/workspace/android-dev/local-repo") }
        google()
        mavenCentral()
    }
}
rootProject.name = "NightDL"
include(":app")
