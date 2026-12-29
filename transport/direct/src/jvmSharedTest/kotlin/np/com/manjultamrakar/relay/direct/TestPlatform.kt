package np.com.manjultamrakar.relay.direct

import np.com.manjultamrakar.relay.RelayConfig

internal expect fun RelayConfig.Builder.directForTest(block: DirectBuilder.() -> Unit)

internal expect fun liveTests(): Boolean

internal expect fun tailscaleControl(): String?

internal expect fun directAllowed(): Boolean
