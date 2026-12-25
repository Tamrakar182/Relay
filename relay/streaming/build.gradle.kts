plugins { id("relay.published") }

kotlin {
    sourceSets {
        commonMain.dependencies { api(project(":relay:core")) }
        jvmTest.dependencies { implementation(project(":relay:testing")) }
    }
}
