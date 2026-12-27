plugins { id("relay.tool") }

application {
    mainClass = "np.com.manjultamrakar.relay.cli.MainKt"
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
