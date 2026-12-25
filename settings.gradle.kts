pluginManagement {
    includeBuild("build-logic")
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Relay"
include(
    ":apps:cli",
    ":relay:core",
    ":relay:messaging",
    ":relay:rpc",
    ":relay:testing",
    ":relay:transfer",
    ":transport:direct",
    ":transport:relaynet",
)
