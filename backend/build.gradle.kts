import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Plain Kotlin, no Android: the NotesBackend interface and its implementations (Nextcloud Notes API first).
// Java 21 class files: dav4jvm 5 needs them (Android's D8 turns them into phone code like any other).
// Its tests run on the PC against a fake web server. It knows nothing about the database or the screens.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    api(libs.okhttp)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // Tasks: CalDAV. dav4jvm talks through Ktor; Ktor's OkHttp engine runs on the OkHttpClient the app hands in.
    implementation(libs.dav4jvm)
    implementation(libs.ktor.client.okhttp)

    testImplementation(kotlin("test"))
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.okhttp.tls)
}

tasks.test {
    useJUnitPlatform()
}
