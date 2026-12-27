import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

val relay = Properties().apply { file("../../gradle.properties").inputStream().use(::load) }.getProperty("versionName")

dependencies {
    implementation("np.com.manjultamrakar.relay:relay-direct:$relay")
    implementation("np.com.manjultamrakar.relay:relay-messaging:$relay")
    implementation("np.com.manjultamrakar.relay:relay-rpc:$relay")
    implementation("np.com.manjultamrakar.relay:relay-transfer:$relay")
}

kotlin { jvmToolchain(libs.versions.java.get().toInt()) }
application { mainClass = "MainKt" }
