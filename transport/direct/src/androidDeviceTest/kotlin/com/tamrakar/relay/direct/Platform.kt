package com.tamrakar.relay.direct

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.platform.app.InstrumentationRegistry
import com.tamrakar.relay.RelayConfig
import java.net.DatagramSocket
import java.net.InetAddress

private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

internal fun RelayConfig.Builder.directForTest(block: DirectBuilder.() -> Unit) = direct(context, block)

internal fun liveTests() = InstrumentationRegistry.getArguments().getString("live") != null

@Suppress("DEPRECATION")
private fun physical(m: ConnectivityManager) =
    m.allNetworks.filter { m.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true }

/** False if a VPN carries everything. Sends nothing. */
internal fun directAllowed(): Boolean {
    val m = context.getSystemService(ConnectivityManager::class.java)
    val from = DatagramSocket().use { it.connect(InetAddress.getByName("8.8.8.8"), 9); it.localAddress }
    return physical(m).any { n -> m.getLinkProperties(n)?.linkAddresses.orEmpty().any { it.address == from } }
}
