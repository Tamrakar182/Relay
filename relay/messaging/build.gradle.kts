plugins { id("relay.library") }

kotlin {
    sourceSets {
        commonMain.dependencies { api(project(":relay:core")) }
        jvmTest.dependencies { implementation(project(":relay:testing")) }
    }
}
