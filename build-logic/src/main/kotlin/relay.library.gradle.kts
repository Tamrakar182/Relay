import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
}

val libs = the<VersionCatalogsExtension>().named("libs")
fun version(name: String) = libs.findVersion(name).get().requiredVersion.toInt()

kotlin {
    explicitApi()
    jvmToolchain(21)
    jvm()
    android {
        namespace = "com.tamrakar.relay." + project.path.removePrefix(":").replace(':', '.').replace('-', '_')
        compileSdk = version("android-compileSdk")
        minSdk = version("android-minSdk")
    }
    sourceSets {
        val jvmSharedMain = create("jvmSharedMain") { dependsOn(commonMain.get()) }
        jvmMain { dependsOn(jvmSharedMain) }
        androidMain { dependsOn(jvmSharedMain) }
        jvmTest.dependencies {
            implementation(kotlin("test-junit"))
            implementation(libs.findLibrary("coroutines-test").get())
        }
    }
}

tasks.named<Test>("jvmTest") {
    maxParallelForks = 2
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.withType<Test>().configureEach {
    val switches = providers.environmentVariablesPrefixedBy("RELAY_")
    inputs.property("switches", switches)
    outputs.upToDateWhen { switches.get().isEmpty() }
    outputs.cacheIf { switches.get().isEmpty() }
}
