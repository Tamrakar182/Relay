plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { jvmToolchain(catalogNumber("java")) }

tasks.withType<Test>().configureEach {
    val switches = providers.environmentVariablesPrefixedBy("RELAY_")
    inputs.property("switches", switches)
    outputs.upToDateWhen { switches.get().isEmpty() }
    outputs.cacheIf { switches.get().isEmpty() }
}
