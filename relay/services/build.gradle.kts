plugins { id("relay.published") }

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":relay:messaging"))
            api(project(":relay:rpc"))
            api(project(":relay:streaming"))
        }
        jvmTest.dependencies { implementation(project(":relay:testing")) }
    }
}
