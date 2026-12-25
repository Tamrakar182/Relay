import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins { id("relay.desktop-app") }

dependencies {
    implementation(project(":apps:relay:shared"))
    implementation(project(":transport:direct"))
    implementation(compose.desktop.currentOs)
    implementation(libs.jna)
    testImplementation(kotlin("test-junit"))
}

compose.desktop.application {
    mainClass = "com.tamrakar.relay.app.MainKt"
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // Without a name, the Dock says "java" when run from Gradle. Other systems refuse the option.
    if (System.getProperty("os.name").startsWith("Mac")) jvmArgs("-Xdock:name=Relay", "-Dapple.awt.application.name=Relay")
    nativeDistributions {
        targetFormats(TargetFormat.Dmg)
        packageName = "Relay"
        // macOS refuses versions below 1.0.
        packageVersion = "1.0.0"
        macOS {
            bundleID = "com.tamrakar.relay.app"
            iconFile.set(file("icons/relay.icns"))
        }
    }
}
