package np.com.manjultamrakar.relay.direct

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import np.com.manjultamrakar.relay.RelayConfig
import kotlin.time.Duration.Companion.seconds

/** Uses direct connections. */
public fun RelayConfig.Builder.direct(block: DirectBuilder.() -> Unit) {
    transport = DirectTransport(DirectBuilder().apply(block), DesktopNetwork)
}

private object DesktopNetwork : PlatformNetwork {
    override val addressCheck = 5.seconds

    override fun acquire(): AutoCloseable? = null

    override fun discover(id: String, port: Int, found: (String, String) -> Unit): AutoCloseable {
        val type = "$SERVICE_TYPE.local."
        val name = newServiceName(id)
        val hosts = NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && it.supportsMulticast() }
            .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<Inet4Address>().toList<InetAddress>()
        val running = hosts.mapNotNull { host ->
            runCatching {
                JmDNS.create(host).apply {
                    addServiceListener(
                        type,
                        object : ServiceListener {
                            override fun serviceAdded(e: ServiceEvent) = requestServiceInfo(e.type, e.name)
                            override fun serviceRemoved(e: ServiceEvent) = Unit
                            override fun serviceResolved(e: ServiceEvent) {
                                val peer = e.info.getPropertyString("id") ?: return
                                e.info.inet4Addresses.forEach { found(peer, "${it.hostAddress}:${e.info.port}") }
                            }
                        },
                    )
                    registerService(ServiceInfo.create(type, name, port, 0, 0, mapOf("id" to id)))
                }
            }.getOrNull()
        }
        return AutoCloseable { running.forEach { it.close() } }
    }
}
