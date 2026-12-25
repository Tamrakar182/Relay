package com.tamrakar.relay.nativenet

import androidx.test.platform.app.InstrumentationRegistry

internal fun platformNetworks(): AutoCloseable? =
    AndroidNetworks(InstrumentationRegistry.getInstrumentation().targetContext)
