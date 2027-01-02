plugins { id("relay.compose") }

kotlin {
    explicitApi = org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode.Disabled
    android {
        namespace = "np.com.manjultamrakar.relay.app.shared"
        compileSdk { version = release(libs.versions.appCompileSdk.get().toInt()) { minorApiLevel = libs.versions.appCompileSdkMinor.get().toInt() } }
        androidResources { enable = true }
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    }
    if (providers.gradleProperty("ios").isPresent) for (target in listOf(iosArm64(), iosSimulatorArm64())) {
        target.binaries.framework {
            baseName = "RelayApp"
            isStatic = true
        }
        target.compilations.getByName("main").cinterops.create("local") {
            definitionFile.set(layout.projectDirectory.file("src/nativeInterop/cinterop/local.def"))
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":relay:clipboard"))
            api(project(":relay:messaging"))
            api(project(":relay:transfer"))
            api(libs.compose.foundation)
            api(libs.compose.material3)
            api(libs.compose.ui)
            implementation(libs.compose.resources)
            implementation(libs.material.kolor)
            implementation(project(":transport:direct"))
        }
        named("jvmSharedMain") { dependencies {
            implementation(libs.zxing)
        } }
        getByName("androidDeviceTest").dependencies {
            implementation(kotlin("test"))
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.junit)
        }
        jvmTest.dependencies {
            implementation(project(":relay:testing"))
            implementation(libs.compose.ui)
            implementation(libs.jmdns)
        }
    }
}

compose.resources { packageOfResClass = "np.com.manjultamrakar.relay.app.resources" }
