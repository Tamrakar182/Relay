package np.com.manjultamrakar.relay.direct

import np.com.manjultamrakar.relay.RelayConfig

internal actual fun RelayConfig.Builder.directForTest(block: DirectBuilder.() -> Unit) = direct(block)

internal actual fun liveTests() = System.getenv("RELAY_LIVE_TESTS") != null

internal actual fun tailscaleControl(): String? = System.getenv("RELAY_TAILSCALE_CONTROL")

internal actual fun directAllowed() = true
