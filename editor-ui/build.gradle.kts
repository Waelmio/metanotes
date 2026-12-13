// The live Markdown editor as an Android library: text boxes, table grids and the editor's small public API
// (MarkdownEditor, EditorState, EditorSettings, EditorTools, EditorTableBar). It depends only on editor-core and Compose,
// never on app code (database, sync, accounts, navigation).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.metanotes.editor.ui"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":editor-core"))

    // Back closes the formatting panel (BackHandler). Already used by the app; AndroidX, no app code.
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
}
