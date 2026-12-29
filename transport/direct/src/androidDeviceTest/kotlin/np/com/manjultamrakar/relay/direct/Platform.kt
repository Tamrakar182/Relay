package np.com.manjultamrakar.relay.direct

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.platform.app.InstrumentationRegistry
import java.net.DatagramSocket
import java.net.InetAddress
import np.com.manjultamrakar.relay.RelayConfig

private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

internal actual fun RelayConfig.Builder.directForTest(block: DirectBuilder.() -> Unit) = direct(context, block)

internal actual fun liveTests() = InstrumentationRegistry.getArguments().getString("live") != null

internal actual fun tailscaleControl(): String? = InstrumentationRegistry.getArguments().getString("tailscale")

@Suppress("DEPRECATION")
private fun physical(m: ConnectivityManager) =
    m.allNetworks.filter { m.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true }

internal actual fun directAllowed(): Boolean {
    val m = context.getSystemService(ConnectivityManager::class.java)
    val from = DatagramSocket().use { it.connect(InetAddress.getByName("8.8.8.8"), 9); it.localAddress }
    return physical(m).any { n -> m.getLinkProperties(n)?.linkAddresses.orEmpty().any { it.address == from } }
}
