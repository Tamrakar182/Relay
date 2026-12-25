// Common setup for desktop command-line programs.
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin { jvmToolchain(21) }

// The license, and those of the libraries inside.
distributions.main {
    contents { from(rootProject.file("LICENSE"), rootProject.file("apps/THIRD_PARTY_LICENSES.txt")) }
}
