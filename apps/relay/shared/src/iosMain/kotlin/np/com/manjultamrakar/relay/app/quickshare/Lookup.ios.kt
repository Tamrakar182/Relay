package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.app.net.Ip
import np.com.manjultamrakar.relay.app.net.Local
import platform.Foundation.NSData
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.darwin.NSObject
import platform.posix.AF_INET
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import kotlin.time.Duration.Companion.seconds

private val TYPE = ServiceName.TYPE.removeSuffix("local.")
private val SCAN_EVERY = 4.seconds

internal actual suspend fun lookUp(network: Local, hurry: StateFlow<Boolean>, found: (Ip, List<Announcement>) -> Unit): Unit {
    hurry.collectLatest { fast ->
        while (true) {
            val browsing = withContext(Dispatchers.Main) { Browsing(network, found).apply { start() } }
            try {
                delay(if (fast) SCAN_EVERY else SEARCH_EVERY)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { browsing.stop() }
            }
        }
    }
}

@OptIn(BetaInteropApi::class)
internal actual suspend fun announce(network: Local, name: String, port: Int, texts: Map<String, String>, heardHere: Boolean): Unit = withContext(Dispatchers.Main) {
    val service = NSNetService("local.", TYPE, name, port)
    service.setTXTRecordData(NSNetService.dataFromTXTRecordDictionary(texts.mapValues { (_, v) -> NSString.create(string = v).dataUsingEncoding(NSUTF8StringEncoding) }.toMap<Any?, Any?>()))
    service.scheduleInRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
    service.publish()
    try {
        awaitCancellation()
    } finally {
        service.stop()
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class Browsing(private val network: Local, private val found: (Ip, List<Announcement>) -> Unit) : NSObject(), NSNetServiceBrowserDelegateProtocol, NSNetServiceDelegateProtocol {
    private val browser = NSNetServiceBrowser()
    private val resolving = ArrayList<NSNetService>()

    fun start() {
        browser.delegate = this
        browser.scheduleInRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
        browser.searchForServicesOfType(TYPE, "local.")
    }

    fun stop() {
        browser.delegate = null
        browser.stop()
        for (service in resolving) {
            service.delegate = null
            service.stop()
        }
        resolving.clear()
    }

    override fun netServiceBrowser(browser: NSNetServiceBrowser, didFindService: NSNetService, moreComing: Boolean) {
        resolving += didFindService
        didFindService.delegate = this
        didFindService.scheduleInRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
        didFindService.resolveWithTimeout(5.0)
    }

    override fun netServiceDidResolveAddress(sender: NSNetService) {
        val record = sender.TXTRecordData()?.let { NSNetService.dictionaryFromTXTRecordData(it) } ?: return
        val texts = record.entries.mapNotNull { (k, v) -> (v as? NSData)?.let { NSString.create(it, NSUTF8StringEncoding)?.toString() }?.let { k.toString() to it } }.toMap()
        val address = sender.addresses.orEmpty().firstNotNullOfOrNull { data -> ip(data as NSData)?.takeIf(network::reaches) } ?: return
        found(address, listOf(Announcement(sender.name, sender.port.toInt(), texts)))
    }

    private fun ip(data: NSData): Ip? {
        val address = data.bytes?.reinterpret<sockaddr>() ?: return null
        if (address.pointed.sa_family.toInt() != AF_INET) return null
        val bytes = address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr.reinterpret<ByteVar>()
        return Ip.of(ByteArray(4) { bytes[it] })
    }
}
