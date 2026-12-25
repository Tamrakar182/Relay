plugins { id("relay.tool") }

application {
    mainClass = "com.tamrakar.relay.cli.MainKt"
    applicationName = "relay"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Dapple.awt.UIElement=true")
}

dependencies {
    implementation(project(":relay:clipboard"))
    implementation(project(":relay:core"))
    implementation(project(":relay:messaging"))
    implementation(project(":relay:transfer"))
    implementation(project(":transport:direct"))
}
