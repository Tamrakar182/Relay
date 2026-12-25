plugins { id("relay.tool") }

application {
    mainClass = "com.tamrakar.relay.mcp.MainKt"
    applicationName = "relay-mcp"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Dapple.awt.UIElement=true")
}

dependencies {
    implementation(project(":relay:clipboard"))
    implementation(project(":relay:core"))
    implementation(project(":relay:transfer"))
    implementation(project(":transport:direct"))
    implementation(libs.mcp.server)
    testImplementation(project(":relay:testing"))
    testImplementation(kotlin("test-junit"))
}
