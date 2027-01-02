import org.gradle.api.artifacts.VersionCatalogsExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
}

val libs = the<VersionCatalogsExtension>().named("libs")

kotlin {
    explicitApi()
    jvmToolchain(catalogNumber("java"))
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    jvm()
    val ios = providers.gradleProperty("ios").isPresent
    if (ios) {
        iosArm64()
        iosSimulatorArm64()
    }
    android {
        namespace = "np.com.manjultamrakar.relay." + project.path.removePrefix(":").replace(':', '.').replace('-', '_')
        compileSdk = catalogNumber("compileSdk")
        minSdk = catalogNumber("minSdk")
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
        if (ios) iosTest.dependencies { implementation(kotlin("test")) }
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
