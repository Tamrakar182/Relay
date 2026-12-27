plugins {
    id("relay.library")
    id("com.vanniktech.maven.publish")
}

kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
}

val library = "relay-" + project.name

mavenPublishing {
    publishToMavenCentral()
    if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
    coordinates(artifactId = library)
    pom {
        name = library
        description = "Direct communication between a person's own devices."
        inceptionYear = "2026"
        url = "https://github.com/Tamrakar182/Relay"
        scm {
            url = "https://github.com/Tamrakar182/Relay"
            connection = "scm:git:https://github.com/Tamrakar182/Relay.git"
        }
        developers {
            developer {
                id = "Tamrakar182"
                name = "Manjul Tamrakar"
                url = "https://manjultamrakar.com.np"
            }
        }
        licenses {
            license {
                name = "Apache-2.0"
                url = "https://www.apache.org/licenses/LICENSE-2.0"
            }
        }
    }
}

publishing {
    repositories.maven {
        name = "local"
        url = uri(rootProject.layout.buildDirectory.dir("repo"))
    }
}
