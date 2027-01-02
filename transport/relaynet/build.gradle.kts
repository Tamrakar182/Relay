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

val stageLicenses = tasks.register<Sync>("stageLicenses") {
    into(layout.buildDirectory.dir("licenses"))
    from(rootProject.file("apps/THIRD_PARTY_LICENSES.txt")) { into("META-INF/relay-relaynet") }
}

kotlin {
    android {
        namespace = "np.com.manjultamrakar.relay.nativenet"
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    if (providers.gradleProperty("ios").isPresent) for ((target, library) in listOf(iosArm64() to "ios-arm64", iosSimulatorArm64() to "ios-simulator-arm64")) {
        val folder = nativeDir.dir(library).asFile
        target.compilations.getByName("main").cinterops.create("relaynet") {
            definitionFile.set(layout.projectDirectory.file("src/nativeInterop/cinterop/relaynet.def"))
            includeDirs(folder)
            extraOpts("-libraryPath", folder.path)
        }
    }

    sourceSets {
        commonMain {
            resources.srcDir(stageLicenses)
            dependencies { api(libs.coroutines.core) }
        }
        jvmMain { resources.srcDir(stageDesktopLibs) }
        getByName("androidDeviceTest") {
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.junit)
            }
        }
    }
}
