plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

android {
    namespace = "com.adawoodjee.mii"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildFeatures { resValues = true }
    defaultConfig {
        // The permanent name of the app. Another one would be another app, without the shop's data.
        applicationId = "com.adawoodjee.mii"
        minSdk = 26
        targetSdk = 37
        versionCode = 12
        // The same as APP_VERSION in Shop.kt.
        versionName = Regex("APP_VERSION = \"(.+)\"").find(file("../../src/commonMain/kotlin/mii/Shop.kt").readText())!!.groupValues[1]
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // Has a name of its own, so that it can be tried next to the real app and removed again.
        debug {
            applicationIdSuffix = ".test"
            resValue("string", "name", "Mii test")
        }
        release {
            resValue("string", "name", "Mii POS")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // As fast and small as the real one, with the name of the test version. For trying it on a phone.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".test"
            resValue("string", "name", "Mii test")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    implementation(project(":ui"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    androidTestImplementation("org.jetbrains.compose.ui:ui-test-junit4:1.13.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("com.google.zxing:core:3.6.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
