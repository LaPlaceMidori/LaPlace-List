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

rootProject.name = "LaPlaceListAndroid"
include(":app")
include(":laplace-ui")
project(":laplace-ui").projectDir = file("../../LaPlace-DesignSystem/android/laplace-ui")
