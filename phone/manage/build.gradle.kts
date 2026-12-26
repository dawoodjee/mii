plugins { kotlin("multiplatform") }

repositories { mavenCentral() }

// The management app is a page of its own, so that no phone downloads it. It shares these files with the till.
val shared by tasks.registering(Sync::class) {
    from("../src/jsMain/kotlin") { include("mii/Dom.kt") }
    from("../src/commonMain/kotlin") { include("mii/Currency.kt") }
    into(layout.buildDirectory.dir("shared"))
}

kotlin {
    js {
        nodejs()
        useEsModules()
        binaries.executable()
    }
    sourceSets {
        jsMain { kotlin.srcDir(shared) }
    }
}
