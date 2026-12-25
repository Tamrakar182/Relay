plugins { id("relay.android-app") }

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
    // A release is signed with the key named by these variables. See docs/RELEASING.md.
    val key = providers.environmentVariable("ANDROID_KEYSTORE").orNull
    if (key != null) {
        fun secret(name: String) = providers.environmentVariable("ANDROID_$name").get()
        buildTypes.getByName("release").signingConfig = signingConfigs.create("release") {
            storeFile = file(key)
            storePassword = secret("KEYSTORE_PASSWORD")
            keyAlias = secret("KEY_ALIAS")
            keyPassword = secret("KEY_PASSWORD")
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
