package np.com.manjultamrakar.relay

import java.net.InetAddress

public actual val currentPlatform: Platform = System.getProperty("os.name").lowercase().let {
    when {
        "mac" in it -> Platform.MacOS
        "windows" in it -> Platform.Windows
        "linux" in it -> Platform.Linux
        else -> Platform.Unknown
    }
}

internal actual fun defaultDeviceName(): String =
    runCatching { InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrNull() ?: "Computer"
