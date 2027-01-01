plugins { kotlin("multiplatform") version "2.4.10" }

repositories { mavenCentral() }

kotlin {
    jvm()
    js {
        nodejs()
        useEsModules()
        binaries.executable()
    }
    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies {
            implementation("org.xerial:sqlite-jdbc:3.55.0.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            implementation("com.google.zxing:core:3.6.0")
        }
    }
}
