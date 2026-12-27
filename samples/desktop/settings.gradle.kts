pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        maven(url = "../../build/repo") { content { includeGroup("com.tamrakar.relay") } }
        google()
        mavenCentral()
    }
}
rootProject.name = "relay-sample"
