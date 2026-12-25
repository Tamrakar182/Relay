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
    ":apps:mcp",
    ":apps:relay:android",
    ":apps:relay:desktop",
    ":apps:relay:shared",
    ":relay:clipboard",
    ":relay:core",
    ":relay:messaging",
    ":relay:rpc",
    ":relay:services",
    ":relay:streaming",
    ":relay:testing",
    ":relay:transfer",
    ":transport:direct",
    ":transport:relaynet",
)
