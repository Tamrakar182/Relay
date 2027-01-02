package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.app.net.decomposed

fun RelayConfig.Builder.applyName(settings: Settings): String {
    var used = ""
    device {
        if (settings.deviceName.isNotBlank()) name = settings.deviceName
        used = name
    }
    return used
}

internal fun hostnameFor(deviceName: String): String =
    decomposed(deviceName).lowercase()
        .replace(Regex("[\\p{M}'\u2019]"), "")
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-').take(63).trimEnd('-')
        .ifEmpty { "relay" }
