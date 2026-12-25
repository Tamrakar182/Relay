plugins { `kotlin-dsl` }

dependencies {
    val v = libs.versions
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:${v.kotlin.get()}")
    implementation("org.jetbrains.kotlin:kotlin-serialization:${v.kotlin.get()}")
    implementation("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${v.kotlin.get()}")
    implementation("org.jetbrains.compose:compose-gradle-plugin:${v.compose.get()}")
    implementation("com.android.tools.build:gradle:${v.agp.get()}")
}
