import java.util.Properties

plugins { id("relay.android-app") }

val local = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }
fun signing(property: String, variable: String): String? = local.getProperty(property) ?: providers.environmentVariable(variable).orNull
val keystore = signing("storeFile", "RELAY_KEYSTORE")

android {
    namespace = "np.com.manjultamrakar.relay.app"
    compileSdk { version = release(libs.versions.appCompileSdk.get().toInt()) { minorApiLevel = libs.versions.appCompileSdkMinor.get().toInt() } }
    defaultConfig {
        applicationId = "np.com.manjultamrakar.relay.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.appTargetSdk.get().toInt()
        versionCode = version.toString().substringBefore('-').split('.').fold(0) { all, part -> all * 100 + part.toInt() }
        versionName = version.toString()
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = rootProject.file(keystore)
            storePassword = signing("storePassword", "RELAY_KEYSTORE_PASSWORD")
            keyAlias = signing("keyAlias", "RELAY_KEY_ALIAS")
            keyPassword = signing("keyPassword", "RELAY_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.java.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.java.get())
    }
}

dependencies {
    implementation(project(":apps:relay:shared"))
    implementation(project(":transport:direct"))
    implementation(libs.activity.compose)
    implementation(libs.camera.camera2)
    implementation(libs.camera.view)
    implementation(libs.coroutines.android)
}
