package np.com.manjultamrakar.relay.direct

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.net.Inet6Address
import java.net.NetworkInterface

internal actual val blockingDispatcher: CoroutineDispatcher = Dispatchers.IO

internal abstract class JvmNetwork : PlatformNetwork {
    override val workDirectory: String get() = System.getProperty("java.io.tmpdir").orEmpty()

    override fun localAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filter { !it.isLinkLocalAddress && !it.isMulticastAddress }
            .map { if (it is Inet6Address) "[${it.hostAddress!!.substringBefore('%')}]" else it.hostAddress!! }
            .distinct().toList()
    }.getOrDefault(emptyList())
}
