package com.tamrakar.relay.direct

import com.tamrakar.relay.RelayConfig

internal fun RelayConfig.Builder.directForTest(block: DirectBuilder.() -> Unit) = direct(block)

internal fun liveTests() = System.getenv("RELAY_LIVE_TESTS") != null

internal fun directAllowed() = true
