import java.util.Base64

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("com.android.kotlin.multiplatform.library")
}

val compose = "1.13.0"

// The till that the web app has too, and its test server.
val testServer by tasks.registering(Sync::class) {
    from("../../src/jvmTest/kotlin") { include("mii/TestPhone.kt") }
    into(layout.buildDirectory.dir("test-server"))
}

// The logo as code, because each system would keep a file of the shared part in another place.
val logo by tasks.registering {
    val picture = layout.projectDirectory.file("logo.webp")
    val folder = layout.buildDirectory.dir("logo")
    inputs.file(picture)
    outputs.dir(folder)
    doLast {
        val text = Base64.getEncoder().encodeToString(picture.asFile.readBytes())
        folder.get().file("mii/Logo.kt").asFile.apply { parentFile.mkdirs() }.writeText("package mii\n\ninternal const val LOGO = \"$text\"\n")
    }
}

kotlin {
    compilerOptions { optIn.addAll("kotlin.time.ExperimentalTime", "kotlin.uuid.ExperimentalUuidApi") }
    android {
        namespace = "com.adawoodjee.mii.ui"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 26
    }
    // Only for the tests and pictures of the screens.
    jvm()
    for (ios in listOf(iosArm64(), iosSimulatorArm64())) ios.binaries.framework {
        baseName = "MiiUI"
        isStatic = true
    }

    sourceSets {
        commonMain {
            kotlin.srcDir("../../src/commonMain/kotlin")
            kotlin.srcDir(logo)
            dependencies {
                api("org.jetbrains.compose.runtime:runtime:$compose")
                implementation("org.jetbrains.compose.foundation:foundation:$compose")
                implementation("org.jetbrains.compose.ui:ui:$compose")
                implementation("org.jetbrains.compose.ui:ui-backhandler:$compose")
                implementation("org.jetbrains.compose.components:components-resources:$compose")
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
                implementation("androidx.sqlite:sqlite-bundled:2.7.1")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.9.1")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            }
        }
        androidMain {
            kotlin.srcDir("src/javaMain/kotlin")
            dependencies {
                implementation("androidx.activity:activity-compose:1.13.1")
                implementation("androidx.core:core:1.17.0")
                for (part in listOf("camera2", "lifecycle", "view")) implementation("androidx.camera:camera-$part:1.7.0")
                implementation("com.google.zxing:core:3.6.0")
            }
        }
        jvmMain { kotlin.srcDir("src/javaMain/kotlin") }
        iosTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
        jvmTest {
            kotlin.srcDir(testServer)
            dependencies {
                implementation(kotlin("test-junit"))
                implementation("org.jetbrains.compose.ui:ui-test-junit4:$compose")
                implementation("org.jetbrains.compose.desktop:desktop-jvm-linux-x64:$compose")
                implementation("org.xerial:sqlite-jdbc:3.55.0.0")
            }
        }
    }
}

tasks.withType<Test> { systemProperty("pictures", layout.buildDirectory.dir("pictures").get().asFile.path) }
