plugins { id("relay.published") }

kotlin {
    android {
        withDeviceTest { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    }
    sourceSets {
        commonMain.dependencies { api(project(":relay:streaming")) }
        androidMain.dependencies { implementation(libs.coroutines.android) }
        jvmTest.dependencies { implementation(project(":relay:testing")) }
        getByName("androidDeviceTest").dependencies {
            implementation(kotlin("test-junit"))
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.junit)
        }
    }
}
