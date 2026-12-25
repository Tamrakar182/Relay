// A project of its own, using Relay as any other project would.
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        // Filled by `./gradlew publishAllPublicationsToLocalRepository` in Relay's own folder.
        maven(url = "../../build/repo") { content { includeGroup("com.tamrakar.relay") } }
        google()
        mavenCentral()
    }
}
rootProject.name = "relay-sample"
