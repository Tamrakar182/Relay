package np.com.manjultamrakar.relay.nativenet

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.NetworkInterface

internal actual fun loadNativeLibrary() {
    System.loadLibrary("relaynet")
}

/**
 * Provides physical networks to the engine on Android. Create it before connecting and keep it while sessions are
 * used.
 */
public class AndroidNetworks(context: Context) : AutoCloseable {
    private class Entry(var capabilities: NetworkCapabilities? = null, var links: LinkProperties? = null)

    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val networks = LinkedHashMap<Network, Entry>()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            update { networks.getOrPut(network, ::Entry).capabilities = caps }

        override fun onLinkPropertiesChanged(network: Network, links: LinkProperties) =
            update { networks.getOrPut(network, ::Entry).links = links }

        override fun onLost(network: Network) = update { networks.remove(network) }
    }

    init {
        @Suppress("DEPRECATION")
        for (n in manager.allNetworks) {
            networks[n] = Entry(manager.getNetworkCapabilities(n), manager.getLinkProperties(n))
        }
        update {}
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        manager.registerNetworkCallback(request, callback)
    }

    @Synchronized
    private fun update(change: () -> Unit) {
        change()
        val json = networks.entries.mapNotNull { (network, e) ->
            val links = e.links ?: return@mapNotNull null
            val name = links.interfaceName ?: return@mapNotNull null
            val capabilities = e.capabilities?.takeIf { it.isPhysical() } ?: return@mapNotNull null
            val index = runCatching { NetworkInterface.getByName(name)?.index }.getOrNull() ?: 0
            val addrs = links.linkAddresses.joinToString(",") {
                "\"${it.address.hostAddress!!.substringBefore('%')}/${it.prefixLength}\""
            }
            """{"name":"$name","index":$index,"mtu":1500,"handle":${network.networkHandle},"medium":"${capabilities.medium()}","addrs":[$addrs]}"""
        }
        Native.setInterfaces(json.joinToString(",", "[", "]").encodeToByteArray())
    }

    override fun close() {
        manager.unregisterNetworkCallback(callback)
    }
}

private fun NetworkCapabilities.medium() = when {
    hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
    hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "cable"
    else -> ""
}

private fun NetworkCapabilities.isPhysical() =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
        !hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        (
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            )
