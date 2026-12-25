plugins { id("relay.published") }

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            api(libs.serialization.protobuf)
            api(libs.serialization.json)
        }
        jvmTest.dependencies { implementation(project(":relay:testing")) }
    }
}
