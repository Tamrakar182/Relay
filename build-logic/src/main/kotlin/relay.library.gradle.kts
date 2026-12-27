import org.gradle.api.artifacts.VersionCatalogsExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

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
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    jvm()
    android {
        namespace = "np.com.manjultamrakar.relay." + project.path.removePrefix(":").replace(':', '.').replace('-', '_')
        compileSdk = version("android-compileSdk")
        minSdk = version("android-minSdk")
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("jvmShared") {
                withJvm()
                withCompilations { it.target.platformType == KotlinPlatformType.androidJvm }
            }
        }
    }
    sourceSets {
        named("jvmSharedTest").get().dependencies {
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
