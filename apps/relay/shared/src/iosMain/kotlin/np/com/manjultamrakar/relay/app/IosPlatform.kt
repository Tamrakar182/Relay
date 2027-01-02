package np.com.manjultamrakar.relay.app

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import np.com.manjultamrakar.relay.IosStore
import np.com.manjultamrakar.relay.RelayConfig
import np.com.manjultamrakar.relay.app.localsend.LocalSendLan
import np.com.manjultamrakar.relay.app.quickshare.QuickShareLan
import np.com.manjultamrakar.relay.clipboard.IosClipboard
import np.com.manjultamrakar.relay.direct.direct
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.FolderDestination
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIDevice

@OptIn(ExperimentalForeignApi::class)
private fun folder(of: NSSearchPathDirectory): NSURL = NSFileManager.defaultManager.URLForDirectory(of, NSUserDomainMask, null, true, null)!!

internal class IosPlatform : AppPlatform {
    private val documents = folder(NSDocumentDirectory)
    private val store = IosStore(folder(NSApplicationSupportDirectory).URLByAppendingPathComponent("Relay", true)!!)
    private val embedded = EmbeddedTailnet()
    override val clipboard = IosClipboard()
    override val clipboardLimit = "iOS doesn't tell Relay when you copy something, so use Send clipboard. iOS may ask you to allow it."
    override val destination = FolderDestination(documents)
    override fun nameOfPlace(place: String) = "On My ${UIDevice.currentDevice.model}, in the Relay folder of the Files app"
    override val tailnet get() = embedded.status
    override val localSend = LocalSendLan(phone = true)
    override val quickShare = QuickShareLan(phone = true)
    override val awake = MutableStateFlow(true)

    override fun configure(builder: RelayConfig.Builder) {
        builder.store = store
        val settings = runBlocking { AppModel.savedSettings(store) }
        val name = builder.applyName(settings)
        builder.direct { lan(); tailcat(); embedded.joinIfWanted(this, settings, name) }
    }

    private fun insideDocuments(location: String) = location.substringAfter("/Documents/", "")

    override suspend fun folderOf(location: String): String = listOf("Relay", insideDocuments(location).substringBeforeLast('/', "")).filter { it.isNotEmpty() }.joinToString("/")

    override fun open(location: String) {
        val url = documents.URLByAppendingPathComponent(insideDocuments(location))!!
        check(NSFileManager.defaultManager.fileExistsAtPath(url.path!!)) { "the file is gone" }
        QuickLook.show(url)
    }

    override suspend fun preview(file: FileSource, side: Int) = (file as? OnDisk)?.let { thumbnail(it.url, side) }
}
