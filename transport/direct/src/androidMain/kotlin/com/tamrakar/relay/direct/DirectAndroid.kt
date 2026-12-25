package com.tamrakar.relay.direct

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.tamrakar.relay.RelayConfig
import com.tamrakar.relay.nativenet.AndroidNetworks
import java.net.Inet6Address
import java.util.ArrayDeque

/** Uses direct connections. See [DirectBuilder] for ways to find devices. */
public fun RelayConfig.Builder.direct(context: Context, block: DirectBuilder.() -> Unit) {
    transport = DirectTransport(DirectBuilder().apply(block), AndroidNetwork(context.applicationContext))
}

private class AndroidNetwork(private val context: Context) : PlatformNetwork {
    override fun acquire(): AutoCloseable = AndroidNetworks(context)

    @Suppress("DEPRECATION") // the replacements need API 34
    override fun discover(id: String, port: Int, found: (String, String) -> Unit): AutoCloseable {
        val nsd = context.getSystemService(NsdManager::class.java)
        val announced = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        val info = NsdServiceInfo().apply {
            serviceName = "relay-${id.take(12)}"
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("id", id)
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, announced)

        // Older versions resolve only one service at a time.
        val waiting = ArrayDeque<NsdServiceInfo>()
        var busy = false
        fun next() {
            val s = synchronized(waiting) {
                if (busy) return
                (waiting.poll() ?: return).also { busy = true }
            }
            nsd.resolveService(
                s,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) = finished()
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        val peer = i.attributes["id"]?.decodeToString()
                        val address = i.host?.let { if (it is Inet6Address) "[${it.hostAddress}]" else it.hostAddress }
                        if (peer != null && address != null) found(peer, "$address:${i.port}")
                        finished()
                    }

                    private fun finished() {
                        synchronized(waiting) { busy = false }
                        next()
                    }
                },
            )
        }

        val looking = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) {
                synchronized(waiting) { waiting += s }
                next()
            }

            override fun onServiceLost(s: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, looking)
        return AutoCloseable {
            runCatching { nsd.stopServiceDiscovery(looking) }
            runCatching { nsd.unregisterService(announced) }
        }
    }
}
