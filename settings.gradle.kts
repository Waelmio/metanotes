pluginManagement {
    repositories {
        google()
        // On GitHub only: Google's copy of Maven Central first. Central itself sometimes answers GitHub's shared
        // machines "429 Too Many Requests", which Gradle reports as "plugin was not found".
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
        // dav4jvm (CalDAV for tasks) is published only on JitPack. Only that one library is taken from there, and the
        // sites above are not asked for it.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.bitfireAT") }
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
