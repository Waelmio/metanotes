pluginManagement {
    repositories {
        google()
        // On GitHub only: Google's copy of Maven Central first. Central itself seems to turn GitHub's shared machines
        // away at times, which Gradle reports as "plugin was not found".
        if (System.getenv("CI") == "true") maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (System.getenv("CI") == "true") maven("https://maven-central.storage-download.googleapis.com/maven2/")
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
