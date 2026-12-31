plugins { id("relay.compose") }

kotlin {
    explicitApi = org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode.Disabled
    android {
        namespace = "np.com.manjultamrakar.relay.app.shared"
        compileSdk { version = release(libs.versions.appCompileSdk.get().toInt()) { minorApiLevel = libs.versions.appCompileSdkMinor.get().toInt() } }
        androidResources { enable = true }
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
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
        }
        named("jvmSharedMain") { dependencies {
            implementation(libs.zxing)
            implementation(project(":transport:direct"))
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
