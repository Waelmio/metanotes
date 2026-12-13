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

rootProject.name = "metanotes"

include(":editor-core")
include(":editor-ui")
include(":editor-test-app")
include(":backend")
include(":app")
include(":fake-server")
