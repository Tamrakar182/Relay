package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.RelayConfig
import java.text.Normalizer

fun RelayConfig.Builder.applyName(settings: Settings): String {
    var used = ""
    device {
        if (settings.deviceName.isNotBlank()) name = settings.deviceName
        used = name
    }
    return used
}

internal fun hostnameFor(deviceName: String): String =
    Normalizer.normalize(deviceName, Normalizer.Form.NFD).lowercase()
        .replace(Regex("[\\p{M}'\u2019]"), "")
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-').take(63).trimEnd('-')
        .ifEmpty { "relay" }
