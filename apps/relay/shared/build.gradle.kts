plugins { id("relay.compose") }

kotlin {
    explicitApi = org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode.Disabled
    android {
        namespace = "np.com.manjultamrakar.relay.app.shared"
        compileSdk { version = release(libs.versions.appCompileSdk.get().toInt()) { minorApiLevel = libs.versions.appCompileSdkMinor.get().toInt() } }
        androidResources { enable = true }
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
        jvmMain.dependencies { implementation(libs.jmdns) }
        jvmTest.dependencies {
            implementation(project(":relay:testing"))
            implementation(libs.compose.ui)
        }
    }
}

compose.resources { packageOfResClass = "np.com.manjultamrakar.relay.app.resources" }
