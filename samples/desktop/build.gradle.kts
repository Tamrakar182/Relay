plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
}

dependencies {
    implementation("com.tamrakar.relay:relay-direct:0.1.0")
    implementation("com.tamrakar.relay:relay-messaging:0.1.0")
    implementation("com.tamrakar.relay:relay-rpc:0.1.0")
    implementation("com.tamrakar.relay:relay-transfer:0.1.0")
}

kotlin { jvmToolchain(21) }
application { mainClass = "MainKt" }
