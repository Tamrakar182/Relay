package np.com.manjultamrakar.relay.direct

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.Inet6Address
import java.util.ArrayDeque
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.nativenet.AndroidNetworks

/** Uses direct connections. */
public fun RelayConfig.Builder.direct(context: Context, block: DirectBuilder.() -> Unit) {
    transport = DirectTransport(DirectBuilder().apply(block), AndroidNetwork(context.applicationContext))
}

private const val MAX_RESOLVES = 10

private class AndroidNetwork(private val context: Context) : PlatformNetwork {
    override val addressCheck = 30.seconds

    @OptIn(FlowPreview::class)
    override val changes: Flow<Unit> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, links: LinkProperties) {
                trySend(Unit)
            }

            override fun onLost(network: Network) {
                trySend(Unit)
            }
        }
        manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.conflate().debounce(300.milliseconds)

    override fun acquire(): AutoCloseable = AndroidNetworks(context)

    @Suppress("DEPRECATION")
    override fun discover(id: String, port: Int, found: (String, String) -> Unit): AutoCloseable {
        val nsd = context.getSystemService(NsdManager::class.java)
        val announced = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        val info = NsdServiceInfo().apply {
            serviceName = newServiceName(id)
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("id", id)
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, announced)

        val waiting = ArrayDeque<NsdServiceInfo>()
        val attempts = HashMap<String, Int>()
        val retries = Handler(Looper.getMainLooper())
        var busy = false
        lateinit var add: (NsdServiceInfo) -> Unit
        fun next() {
            val s = synchronized(waiting) {
                if (busy) return
                (waiting.poll() ?: return).also { busy = true }
            }
            nsd.resolveService(
                s,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                        val n = synchronized(waiting) { ((attempts[s.serviceName] ?: 0) + 1).also { attempts[s.serviceName] = it } }
                        if (n < MAX_RESOLVES) retries.postDelayed({ add(s) }, Random.nextLong(100, 500) * n)
                        finished()
                    }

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

        add = { s ->
            synchronized(waiting) { waiting += s }
            next()
        }

        val looking = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) {
                synchronized(waiting) { attempts.remove(s.serviceName) }
                add(s)
            }

            override fun onServiceLost(s: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, looking)
        return AutoCloseable {
            retries.removeCallbacksAndMessages(null)
            val _ = runCatching { nsd.stopServiceDiscovery(looking) }
            val _ = runCatching { nsd.unregisterService(announced) }
        }
    }
}
