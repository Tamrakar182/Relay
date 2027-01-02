plugins { id("relay.published") }

kotlin {
    android {
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    sourceSets {
        if (providers.gradleProperty("ios").isPresent) iosTest.dependencies {
            implementation(project(":relay:messaging"))
            implementation(project(":relay:transfer"))
        }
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
