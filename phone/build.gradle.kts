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
    }
}
