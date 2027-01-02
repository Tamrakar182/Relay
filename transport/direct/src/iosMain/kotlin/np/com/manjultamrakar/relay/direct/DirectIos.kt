@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package np.com.manjultamrakar.relay.direct

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import np.com.manjultamrakar.relay.RelayConfig
import platform.Foundation.NSData
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.darwin.inet_ntop
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_UP
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6
import kotlin.time.Duration.Companion.seconds

/** Uses direct connections. The application's Info.plist must list `_relay._tcp` in NSBonjourServices. */
public fun RelayConfig.Builder.direct(block: DirectBuilder.() -> Unit) {
    transport = DirectTransport(DirectBuilder().apply(block), IosNetwork)
}

internal actual val blockingDispatcher: CoroutineDispatcher = Dispatchers.IO

private object IosNetwork : PlatformNetwork {
    override val addressCheck = 5.seconds
    override val workDirectory: String get() = NSTemporaryDirectory()

    override val resumed: Flow<Unit> = callbackFlow {
        val center = NSNotificationCenter.defaultCenter
        val observer = center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, null) { trySend(Unit) }
        awaitClose { center.removeObserver(observer) }
    }.conflate()

    override fun acquire(): AutoCloseable? = null

    override fun localAddresses(): List<String> = memScoped {
        val first = allocPointerTo<ifaddrs>()
        if (getifaddrs(first.ptr) != 0) return emptyList()
        try {
            generateSequence(first.value) { it.pointed.ifa_next }.map { it.pointed }
                .filter { it.ifa_flags.toInt() and IFF_UP != 0 && it.ifa_flags.toInt() and IFF_LOOPBACK == 0 }
                .mapNotNull { it.ifa_addr?.let(::hostOf) }
                .distinct().toList()
        } finally {
            freeifaddrs(first.value)
        }
    }

    override fun discover(id: String, port: Int, found: (String, String) -> Unit): AutoCloseable {
        val discovery = Discovery(id, port, found)
        dispatch_async(dispatch_get_main_queue()) { discovery.start() }
        return AutoCloseable { dispatch_async(dispatch_get_main_queue()) { discovery.stop() } }
    }
}

private fun hostOf(address: CPointer<sockaddr>): String? = memScoped {
    val text = allocArray<ByteVar>(TEXT_SIZE)
    when (address.pointed.sa_family.toInt()) {
        AF_INET -> inet_ntop(AF_INET, address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr, text, TEXT_SIZE.convert())?.toKString()
            ?.takeUnless { it.startsWith("169.254.") }
        AF_INET6 -> inet_ntop(AF_INET6, address.reinterpret<sockaddr_in6>().pointed.sin6_addr.ptr, text, TEXT_SIZE.convert())?.toKString()
            ?.takeUnless { it.startsWith("fe80:") || it.startsWith("ff") }?.let { "[$it]" }
        else -> null
    }
}

private const val TEXT_SIZE = 64
private const val MAX_RESOLVES = 10

private class Discovery(private val id: String, port: Int, private val found: (String, String) -> Unit) :
    NSObject(), NSNetServiceBrowserDelegateProtocol, NSNetServiceDelegateProtocol {
    private val announced = NSNetService("local.", "$SERVICE_TYPE.", newServiceName(id), port)
    private val browser = NSNetServiceBrowser()
    private val resolving = HashMap<NSNetService, Int>()

    fun start() {
        announced.setTXTRecordData(NSNetService.dataFromTXTRecordDictionary(mapOf("id" to NSString.create(string = id).dataUsingEncoding(NSUTF8StringEncoding))))
        announced.scheduleInRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
        announced.publish()
        browser.delegate = this
        browser.scheduleInRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
        browser.searchForServicesOfType("$SERVICE_TYPE.", "local.")
    }

    fun stop() {
        announced.stop()
        browser.delegate = null
        browser.stop()
        for (service in resolving.keys) {
            service.delegate = null
            service.stop()
        }
        resolving.clear()
    }

    private fun resolve(service: NSNetService) {
        service.delegate = this
        service.scheduleInRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
        service.resolveWithTimeout(5.0)
    }

    override fun netServiceBrowser(browser: NSNetServiceBrowser, didFindService: NSNetService, moreComing: Boolean) {
        resolving[didFindService] = 1
        resolve(didFindService)
    }

    override fun netServiceDidResolveAddress(sender: NSNetService) {
        val record = sender.TXTRecordData()?.let { NSNetService.dictionaryFromTXTRecordData(it) }
        val peer = (record?.get("id") as? NSData)?.let { NSString.create(it, NSUTF8StringEncoding)?.toString() } ?: return
        for (address in sender.addresses.orEmpty()) {
            val host = (address as NSData).bytes?.let { hostOf(it.reinterpret()) } ?: continue
            found(peer, "$host:${sender.port}")
        }
    }

    override fun netService(sender: NSNetService, didNotResolve: Map<Any?, *>) {
        val tries = resolving[sender] ?: return
        if (tries >= MAX_RESOLVES) return
        resolving[sender] = tries + 1
        resolve(sender)
    }
}
