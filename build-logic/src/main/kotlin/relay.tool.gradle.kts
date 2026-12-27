plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin { jvmToolchain(21) }

distributions.main {
    contents { from(rootProject.file("LICENSE"), rootProject.file("apps/THIRD_PARTY_LICENSES.txt")) }
}
