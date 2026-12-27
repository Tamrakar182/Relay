plugins { id("relay.published") }

kotlin {
    android {
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":relay:core"))
            implementation(project(":transport:relaynet"))
        }
        jvmMain.dependencies { implementation(libs.jmdns) }
        named("jvmSharedTest").get().dependencies {
            implementation(project(":relay:messaging"))
            implementation(project(":relay:services"))
            implementation(project(":relay:transfer"))
        }
        getByName("androidDeviceTest") {
            dependencies {
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.junit)
            }
        }
    }
}
