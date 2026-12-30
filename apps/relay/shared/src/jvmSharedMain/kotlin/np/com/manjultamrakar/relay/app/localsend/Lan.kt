package np.com.manjultamrakar.relay.app.localsend

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

internal class Local(val network: NetworkInterface, val address: Inet4Address, private val prefix: Int) {
    fun reaches(other: InetAddress): Boolean {
        if (other !is Inet4Address) return false
        val mask = if (prefix == 0) 0 else -1 shl (32 - prefix)
        return number(address) and mask == number(other) and mask
    }

    fun neighbours(): List<Inet4Address> {
        val base = number(address) and 0xffffff00.toInt()
        return (1..254).map { base or it }.filter { it != number(address) }.map(::address).filter(::reaches)
    }

    override fun equals(other: Any?) = other is Local && other.address == address && other.network.name == network.name && other.prefix == prefix
    override fun hashCode() = address.hashCode()

    private fun number(a: Inet4Address) = a.address.fold(0) { n, b -> (n shl 8) or (b.toInt() and 0xff) }
    private fun address(n: Int) = InetAddress.getByAddress(ByteArray(4) { (n ushr (24 - 8 * it)).toByte() }) as Inet4Address
}

private val virtual = listOf("tun", "tap", "wg", "ppp", "ipsec", "tailscale", "utun", "dummy", "zt", "feth", "docker", "veth", "br-", "virbr", "vmnet", "vboxnet", "rmnet", "ccmni")

internal fun localNetworks(): List<Local> = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { n -> n.isUp && !n.isLoopback && !n.isPointToPoint && n.supportsMulticast() && virtual.none(n.name::startsWith) }
        .flatMap { n -> n.interfaceAddresses.asSequence().mapNotNull { a -> (a.address as? Inet4Address)?.let { Local(n, it, a.networkPrefixLength.toInt()) } } }
        .toList()
}.getOrDefault(emptyList())

internal fun isNear(here: InetAddress, there: InetAddress): Boolean = localNetworks().any { it.address == here && it.reaches(there) }
