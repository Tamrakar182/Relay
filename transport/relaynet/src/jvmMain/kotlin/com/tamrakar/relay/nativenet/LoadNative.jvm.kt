package com.tamrakar.relay.nativenet

import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal actual fun loadNativeLibrary() {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val (target, file) = when {
        "mac" in os && arch == "aarch64" -> "macos-arm64" to "librelaynet.dylib"
        "linux" in os && arch == "amd64" -> "linux-x86_64" to "librelaynet.so"
        "windows" in os && arch == "amd64" -> "windows-x86_64" to "relaynet.dll"
        else -> throw UnsatisfiedLinkError("Relay has no native library for $os $arch")
    }
    val resource = "/relaynet/$target/$file"
    val source = Native::class.java.getResourceAsStream(resource)
        ?: throw UnsatisfiedLinkError("$resource isn't packaged; run scripts/build-native.sh $target")
    // A fresh private directory, so no other user can swap the file.
    val dir = Files.createTempDirectory("relaynet")
    val lib = dir.resolve(file)
    source.use { Files.copy(it, lib, StandardCopyOption.REPLACE_EXISTING) }
    try {
        System.load(lib.toString())
    } finally {
        // Unix keeps the mapping after deletion; Windows needs the file until exit.
        if (!runCatching { Files.delete(lib) }.isSuccess) lib.toFile().deleteOnExit()
        if (!runCatching { Files.delete(dir) }.isSuccess) dir.toFile().deleteOnExit()
    }
}
