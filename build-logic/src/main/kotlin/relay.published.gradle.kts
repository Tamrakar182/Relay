// For SDK modules that other projects use: packaging and API checks.
plugins {
    id("relay.library")
    id("maven-publish")
}

kotlin {
    // `checkKotlinAbi` fails if the public API no longer matches api/. After an
    // intended change, run `updateKotlinAbi` and look at the difference.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
}

// Published as relay-core, relay-messaging and so on, not just "core".
val library = "relay-" + project.name
publishing {
    // `publishAllPublicationsToLocalRepository` writes here, for trying the
    // library out before a release. There is no public repository yet.
    repositories.maven {
        name = "local"
        url = uri(rootProject.layout.buildDirectory.dir("repo"))
    }
    publications.withType<MavenPublication>().configureEach {
        afterEvaluate { artifactId = artifactId.replaceFirst(project.name, library) }
        pom {
            name = library
            description = "Direct communication between a person's own devices."
            url = "https://github.com/Tamrakar182/Relay"
            scm {
                url = "https://github.com/Tamrakar182/Relay"
                connection = "scm:git:https://github.com/Tamrakar182/Relay.git"
            }
            developers { developer { id = "Tamrakar182" } }
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0"
                }
            }
        }
    }
}
