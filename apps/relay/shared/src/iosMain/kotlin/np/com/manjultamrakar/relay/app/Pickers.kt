package np.com.manjultamrakar.relay.app

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import np.com.manjultamrakar.relay.transfer.FileSource
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCurrent
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.UniformTypeIdentifiers.UTTypeMovie
import platform.UniformTypeIdentifiers.conformsToType
import platform.darwin.NSObject
import kotlin.coroutines.resume

internal fun present(controller: UIViewController) {
    val scene = UIApplication.sharedApplication.connectedScenes.firstNotNullOfOrNull { it as? UIWindowScene }
    var top = scene?.windows?.firstNotNullOfOrNull { (it as? UIWindow)?.takeIf { w -> w.isKeyWindow() }?.rootViewController } ?: return
    while (true) top = top.presentedViewController ?: break
    controller.popoverPresentationController?.sourceView = top.view
    top.presentViewController(controller, true, null)
}

@OptIn(ExperimentalForeignApi::class)
internal object Pickers {
    private val copies = NSURL.fileURLWithPath(NSTemporaryDirectory() + "picked", true)
    private var delegate: NSObject? = null

    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtURL(copies, null)
    }

    fun files(picked: (suspend () -> List<FileSource>) -> Unit) = documents(UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true).apply { allowsMultipleSelection = true }, picked)

    fun folder(picked: (suspend () -> List<FileSource>) -> Unit) = documents(UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder), asCopy = false), picked)

    private fun documents(picker: UIDocumentPickerViewController, picked: (suspend () -> List<FileSource>) -> Unit) {
        val taking = object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                val urls = didPickDocumentsAtURLs.filterIsInstance<NSURL>()
                for (url in urls) url.startAccessingSecurityScopedResource()
                picked { urls.flatMap { it.asLocalSources() } }
            }
        }
        delegate = taking
        present(picker.apply { delegate = taking })
    }

    fun photos(picked: (suspend () -> List<FileSource>) -> Unit) {
        val taking = object : NSObject(), PHPickerViewControllerDelegateProtocol {
            override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
                picker.dismissViewControllerAnimated(true, null)
                val results = didFinishPicking.filterIsInstance<PHPickerResult>()
                if (results.isNotEmpty()) picked { results.mapNotNull { copyOf(it) }.flatMap { it.asLocalSources() } }
            }
        }
        delegate = taking
        val wanted = PHPickerConfiguration().apply {
            selectionLimit = 0
            preferredAssetRepresentationMode = PHPickerConfigurationAssetRepresentationModeCurrent
        }
        present(PHPickerViewController(wanted).apply { delegate = taking })
    }

    private suspend fun copyOf(result: PHPickerResult): NSURL? {
        val types = result.itemProvider.registeredTypeIdentifiers.filterIsInstance<String>()
        val type = types.firstOrNull { name -> UTType.typeWithIdentifier(name)?.let { it.conformsToType(UTTypeMovie) || it.conformsToType(UTTypeImage) } == true } ?: return null
        return suspendCancellableCoroutine { waiting ->
            result.itemProvider.loadFileRepresentationForTypeIdentifier(type) { lent, _ -> waiting.resume(lent?.let(::keep)) }
        }
    }

    private fun keep(lent: NSURL): NSURL? {
        val folder = copies.URLByAppendingPathComponent(NSUUID().UUIDString, true)!!
        val files = NSFileManager.defaultManager
        files.createDirectoryAtURL(folder, true, null, null)
        val kept = folder.URLByAppendingPathComponent(lent.lastPathComponent!!)!!
        return kept.takeIf { files.moveItemAtURL(lent, it, null) || files.copyItemAtURL(lent, it, null) }
    }
}
