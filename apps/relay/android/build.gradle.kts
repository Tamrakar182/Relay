import java.util.Properties

plugins { id("relay.android-app") }

// The signing key is named by keystore.properties, which isn't checked in, or by
// the environment on GitHub. See docs/RELEASING.md.
val local = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }
fun signing(property: String, variable: String): String? = local.getProperty(property) ?: providers.environmentVariable(variable).orNull
val keystore = signing("storeFile", "RELAY_KEYSTORE")

android {
    namespace = "com.tamrakar.relay.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.tamrakar.relay.app"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = 36
        // 1.2.3 becomes 10203.
        versionCode = version.toString().substringBefore('-').split('.').fold(0) { all, part -> all * 100 + part.toInt() }
        versionName = version.toString()
        // Those the engine is built for. Other libraries bring more, and the app would install there and crash.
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
            // Without a key, it can still be tried. The release workflow refuses to publish that.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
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
