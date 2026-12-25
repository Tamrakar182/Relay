plugins { id("relay.published") }

kotlin {
    android {
        withDeviceTest { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":relay:core"))
            implementation(project(":transport:relaynet"))
        }
        jvmMain.dependencies { implementation(libs.jmdns) }
        jvmTest {
            kotlin.srcDir("src/jvmSharedTest/kotlin")
            dependencies {
                implementation(project(":relay:messaging"))
                implementation(project(":relay:services"))
                implementation(project(":relay:transfer"))
            }
        }
        getByName("androidDeviceTest") {
            kotlin.srcDir("src/jvmSharedTest/kotlin")
            dependencies {
                implementation(project(":relay:messaging"))
                implementation(project(":relay:services"))
                implementation(project(":relay:transfer"))
                implementation(kotlin("test-junit"))
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.junit)
            }
        }
    }
}
