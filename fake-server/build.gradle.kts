import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Never shipped: a small fake of the Nextcloud Notes API that runs on the PC, for tests and for trying sync by
// hand on the virtual phone (which reaches the PC at 10.0.2.2). Run it with: ./gradlew :fake-server:run
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.mockwebserver3)
    implementation(libs.okhttp.tls)
    implementation(libs.kotlinx.serialization.json)
    // QR codes on the control page (Nextcloud's app-password code), like the app's own QR reader.
    implementation(libs.zxing.core)
}

testing {
    suites {
        named<JvmTestSuite>("test") {
            useJUnitJupiter()
        }
    }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(project(":backend"))
}

application {
    mainClass.set("app.metanotes.fakeserver.Main")
}

// Runs from this folder, so the certificate authority is kept in fake-server/local (git-ignored).
tasks.named<JavaExec>("run") {
    workingDir = projectDir
    standardInput = System.`in`
}

/** Makes the certificate authority the debug app trusts, if it isn't there yet. The app's debug build runs this. */
val makeCa by tasks.registering(JavaExec::class) {
    group = "metanotes"
    description = "Makes fake-server/local/fake-server-ca.pem if it is missing."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.metanotes.fakeserver.MakeCa")
    workingDir = projectDir
    args("local")
    outputs.file(layout.projectDirectory.file("local/fake-server-ca.pem"))
}
