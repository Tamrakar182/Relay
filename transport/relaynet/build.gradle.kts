plugins {
    id("relay.published")
}

val nativeDir = layout.projectDirectory.dir("native")

val stageDesktopLibs = tasks.register<Sync>("stageDesktopLibs") {
    into(layout.buildDirectory.dir("desktopLibs"))
    listOf("macos-arm64", "linux-x86_64", "windows-x86_64").forEach { target ->
        from(nativeDir.dir(target)) { into("relaynet/$target") }
    }
}

kotlin {
    android {
        namespace = "np.com.manjultamrakar.relay.nativenet"
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    sourceSets {
        commonMain.dependencies { api(libs.coroutines.core) }
        jvmMain { resources.srcDir(stageDesktopLibs) }
        getByName("androidDeviceTest") {
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.junit)
            }
        }
    }
}
