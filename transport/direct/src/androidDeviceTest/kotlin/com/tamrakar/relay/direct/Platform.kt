package com.tamrakar.relay.direct

import androidx.test.platform.app.InstrumentationRegistry
import com.tamrakar.relay.RelayConfig

internal fun RelayConfig.Builder.directForTest(block: DirectBuilder.() -> Unit) =
    direct(InstrumentationRegistry.getInstrumentation().targetContext, block)

internal fun liveTests() = InstrumentationRegistry.getArguments().getString("live") != null
