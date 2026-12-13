// The editor test app: the editor's workbench, with test notes, a round-trip check and Save to file.
// Kotlin support is built into the Android Gradle Plugin 9, so no kotlin-android plugin is applied.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.metanotes.editortest"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.metanotes.editortest"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1-editor-test"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // The round-trip corpus lives with the editor-core tests; the app bundles the same file as an asset.
    sourceSets {
        getByName("main") {
            assets.directories.add("../editor-core/src/test/resources")
        }
    }
}

dependencies {
    implementation(project(":editor-core"))
    implementation(project(":editor-ui"))

    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
}
