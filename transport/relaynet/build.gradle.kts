plugins {
    id("relay.published")
}

// Built by scripts/build-native.sh, which must run first. It puts the Android
// libraries in src/androidMain/jniLibs.
val nativeDir = layout.projectDirectory.dir("native")

val stageDesktopLibs by tasks.registering(Sync::class) {
    into(layout.buildDirectory.dir("desktopLibs"))
    listOf("macos-arm64", "linux-x86_64", "windows-x86_64").forEach { target ->
        from(nativeDir.dir(target)) { into("relaynet/$target") }
    }
}

kotlin {
    android {
        namespace = "com.tamrakar.relay.nativenet"
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    sourceSets {
        commonMain.dependencies { api(libs.coroutines.core) }
        jvmMain { resources.srcDir(stageDesktopLibs) }
        jvmTest { kotlin.srcDir("src/jvmSharedTest/kotlin") }
        getByName("androidDeviceTest") {
            kotlin.srcDir("src/jvmSharedTest/kotlin")
            dependencies {
                implementation(kotlin("test-junit"))
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.junit)
            }
        }
    }
}
