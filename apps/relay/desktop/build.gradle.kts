import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins { id("relay.desktop-app") }

dependencies {
    implementation(project(":apps:relay:shared"))
    implementation(project(":transport:direct"))
    implementation(libs.compose.ui)
    implementation(libs.compose.resources)
    implementation(libs.jna)
    testImplementation(kotlin("test-junit"))
}

compose.resources { packageOfResClass = "np.com.manjultamrakar.relay.app.desktop.resources" }

compose.desktop.application {
    mainClass = "np.com.manjultamrakar.relay.app.MainKt"
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    if (System.getProperty("os.name").startsWith("Mac")) jvmArgs("-Xdock:name=Relay", "-Dapple.awt.application.name=Relay")
    nativeDistributions {
        targetFormats(TargetFormat.Dmg)
        packageName = "Relay"
        packageVersion = providers.gradleProperty("macVersion").get()
        macOS {
            bundleID = "np.com.manjultamrakar.relay.app"
            iconFile.set(file("icons/relay.icns"))
        }
    }
}
