import org.gradle.api.artifacts.VersionCatalogsExtension

// Common setup for SDK modules: JVM and Android targets, explicit API, tests.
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
        // JVM and Android share code that uses the Java standard library.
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

// These variables turn on tests that use a real device, network or window.
// Gradle must not answer them with an earlier result.
tasks.withType<Test>().configureEach {
    val switches = providers.environmentVariablesPrefixedBy("RELAY_")
    inputs.property("switches", switches)
    outputs.upToDateWhen { switches.get().isEmpty() }
    outputs.cacheIf { switches.get().isEmpty() }
}
