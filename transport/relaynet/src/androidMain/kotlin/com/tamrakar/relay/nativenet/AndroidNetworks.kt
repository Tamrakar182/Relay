package com.tamrakar.relay.nativenet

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
 * Tells the network engine which physical networks exist, because Android apps
 * can't list interfaces themselves. VPNs are left out, and sockets are bound to
 * one of these networks. If a VPN with lockdown forbids that, connecting fails.
 *
 * Create one before connecting and keep it for as long as sessions are used.
 */
public class AndroidNetworks(context: Context) : AutoCloseable {
    private class Entry(var physical: Boolean = false, var links: LinkProperties? = null)

    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val networks = LinkedHashMap<Network, Entry>()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
            update { networks.getOrPut(network, ::Entry).physical = caps.isPhysical() }

        override fun onLinkPropertiesChanged(network: Network, links: LinkProperties) =
            update { networks.getOrPut(network, ::Entry).links = links }

        override fun onLost(network: Network) = update { networks.remove(network) }
    }

    init {
        @Suppress("DEPRECATION") // the replacement callback reports networks too late for the first connection
        for (n in manager.allNetworks) {
            networks[n] = Entry(manager.getNetworkCapabilities(n)?.isPhysical() == true, manager.getLinkProperties(n))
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
            if (!e.physical) return@mapNotNull null
            val index = runCatching { NetworkInterface.getByName(name)?.index }.getOrNull() ?: 0
            val addrs = links.linkAddresses.joinToString(",") {
                "\"${it.address.hostAddress!!.substringBefore('%')}/${it.prefixLength}\""
            }
            """{"name":"$name","index":$index,"mtu":1500,"handle":${network.networkHandle},"addrs":[$addrs]}"""
        }
        Native.setInterfaces(json.joinToString(",", "[", "]").encodeToByteArray())
    }

    override fun close() {
        manager.unregisterNetworkCallback(callback)
    }
}

// The engine relies on this: on Android it can't tell a VPN by its name.
private fun NetworkCapabilities.isPhysical() =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
        !hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        (
            hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            )
