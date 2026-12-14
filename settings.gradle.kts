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
        // dav4jvm (CalDAV for tasks) is published only on JitPack. Only that one library is taken from there.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.bitfireAT") }
        }
    }
}

rootProject.name = "metanotes"

include(":editor-core")
include(":editor-ui")
include(":editor-test-app")
include(":backend")
include(":app")
include(":fake-server")
