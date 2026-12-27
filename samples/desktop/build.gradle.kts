plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
}

dependencies {
    implementation("np.com.manjultamrakar.relay:relay-direct:0.1.0")
    implementation("np.com.manjultamrakar.relay:relay-messaging:0.1.0")
    implementation("np.com.manjultamrakar.relay:relay-rpc:0.1.0")
    implementation("np.com.manjultamrakar.relay:relay-transfer:0.1.0")
}

kotlin { jvmToolchain(21) }
application { mainClass = "MainKt" }
