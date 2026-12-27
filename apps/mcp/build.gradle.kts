plugins { id("relay.tool") }

application {
    mainClass = "np.com.manjultamrakar.relay.mcp.MainKt"
    applicationName = "relay-mcp"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Dapple.awt.UIElement=true")
}

val generateVersion = tasks.register("generateVersion") {
    val version = project.version.toString()
    val dir = layout.buildDirectory.dir("generated/version")
    inputs.property("version", version)
    outputs.dir(dir)
    doLast {
        dir.get().file("Version.kt").asFile.writeText("package np.com.manjultamrakar.relay.mcp\n\ninternal const val VERSION = \"$version\"\n")
    }
}

kotlin { sourceSets.main { kotlin.srcDir(generateVersion) } }

dependencies {
    implementation(project(":relay:clipboard"))
    implementation(project(":relay:core"))
    implementation(project(":relay:transfer"))
    implementation(project(":transport:direct"))
    implementation(libs.mcp.server)
    testImplementation(project(":relay:testing"))
    testImplementation(kotlin("test-junit"))
}
