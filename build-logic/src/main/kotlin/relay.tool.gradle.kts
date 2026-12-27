plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin { jvmToolchain(catalogNumber("java")) }

distributions.main {
    contents { from(rootProject.file("LICENSE"), rootProject.file("apps/THIRD_PARTY_LICENSES.txt")) }
}
