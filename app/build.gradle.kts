// The notes app: database, sync, accounts and all screens. It uses the editor through editor-ui's small API
// and servers through the backend module; neither of those ever depends on this module.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// The database layout is written to app/schemas on every build, so each later change can get a tested migration.
room {
    schemaDirectory("$projectDir/schemas")
}

// A release build on GitHub (.github/workflows/release.yml) passes its version, "1.2.3" or "1.2", and its signing key.
// The number Android compares to allow an update is made from it: 1.2.3 is 10203.
val releaseVersion: String? = providers.gradleProperty("releaseVersion").orNull
val releaseCode: Int? = releaseVersion?.let { v ->
    val parts = v.split('.').map { it.toIntOrNull() ?: error("releaseVersion must look like 1.2.3, not $v") }
    require(parts.size in 2..3 && parts.drop(1).all { it in 0..99 }) { "releaseVersion must look like 1.2.3, not $v" }
    parts[0] * 10_000 + parts[1] * 100 + (parts.getOrNull(2) ?: 0)
}
val signingKeyFile: String? = providers.environmentVariable("SIGNING_KEY_FILE").orNull

android {
    namespace = "app.metanotes"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.metanotes"
        minSdk = 26
        targetSdk = 37
        versionCode = releaseCode ?: 1
        versionName = releaseVersion ?: "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Without the key (any build on a PC) the release APK is left unsigned.
    if (signingKeyFile != null) {
        signingConfigs.create("release") {
            storeFile = file(signingKeyFile)
            storeType = "PKCS12"
            storePassword = providers.environmentVariable("SIGNING_PASSWORD").get()
            keyAlias = "metanotes"
            keyPassword = storePassword
        }
    }

    buildTypes {
        // The test version: an app of its own ("MetaNotes Test"), so it can be installed next to the released one.
        debug {
            applicationIdSuffix = ".test"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        // The round-trip test notes live with the editor-core tests; the database tests read the same files.
        getByName("androidTest") {
            assets.directories.add("../editor-core/src/test/resources")
            assets.directories.add("$projectDir/schemas")
        }
    }
}

/**
 * Debug builds trust the fake server (see src/debug/res/xml/network_security_config.xml): this copies its
 * certificate authority, made once on this PC by :fake-server:makeCa, into the debug build's resources.
 */
abstract class FakeServerCaRes : DefaultTask() {
    @get:InputFile abstract val caFile: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun copy() {
        val raw = outputDir.get().dir("raw").asFile
        raw.deleteRecursively()
        raw.mkdirs()
        caFile.get().asFile.copyTo(raw.resolve("fake_server_ca.pem"), overwrite = true)
    }
}

val fakeServerCaRes = tasks.register<FakeServerCaRes>("fakeServerCaRes") {
    dependsOn(":fake-server:makeCa")
    caFile.set(rootProject.layout.projectDirectory.file("fake-server/local/fake-server-ca.pem"))
    outputDir.set(layout.buildDirectory.dir("generated/fakeServerCa"))
}

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.sources.res?.addGeneratedSourceDirectory(fakeServerCaRes, FakeServerCaRes::outputDir)
    }
}

// dav4jvm (tasks, in backend) brings xpp3, an XML parser for the PC. Android has its own (the same classes), so it is left out.
configurations.configureEach {
    exclude(group = "org.ogce", module = "xpp3")
}

dependencies {
    implementation(project(":editor-core"))
    implementation(project(":editor-ui"))
    implementation(project(":backend"))

    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Hilt 2.61 reads Kotlin class details with kotlin-metadata-jvm 2.4, which refuses classes made by Kotlin 2.5.
    // Build-time only (never in the app): the 2.5 reader, for the step where Hilt puts the app together (javac). Drop when Hilt catches up.
    annotationProcessor(libs.kotlin.metadata.jvm)

    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.lifecycle.viewmodel.navigation3)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.hilt.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.coil.compose)
    implementation(libs.reorderable)
    // The calendar asks for Compose's preview tools, which only Android Studio needs: left out of the app.
    implementation(libs.calendar.compose) { exclude(group = "androidx.compose.ui", module = "ui-tooling") }
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime)
    // Login (Step 6): the browser login in a Custom Tab, and the app-password QR code (CameraX + zxing core, no ML Kit).
    implementation(libs.androidx.browser)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.room.testing)
    // The fake Nextcloud runs inside the sync tests on the phone.
    androidTestImplementation(project(":fake-server"))
    androidTestImplementation(libs.okhttp.tls)
}
