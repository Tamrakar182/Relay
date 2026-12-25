plugins { id("relay.tool") }

application {
    mainClass = "com.tamrakar.relay.cli.MainKt"
    applicationName = "relay"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    implementation(project(":relay:core"))
    implementation(project(":relay:messaging"))
    implementation(project(":relay:transfer"))
    implementation(project(":transport:direct"))
}
