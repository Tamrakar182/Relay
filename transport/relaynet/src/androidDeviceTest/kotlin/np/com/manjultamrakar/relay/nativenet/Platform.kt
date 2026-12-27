package np.com.manjultamrakar.relay.nativenet

import androidx.test.platform.app.InstrumentationRegistry

internal actual fun platformNetworks(): AutoCloseable? =
    AndroidNetworks(InstrumentationRegistry.getInstrumentation().targetContext)
