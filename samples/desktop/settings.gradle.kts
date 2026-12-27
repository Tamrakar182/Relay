pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
    repositories {
        maven(url = "../../build/repo") { content { includeGroup("np.com.manjultamrakar.relay") } }
        google()
        mavenCentral()
    }
}
rootProject.name = "relay-sample"
