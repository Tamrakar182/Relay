package np.com.manjultamrakar.relay.app.net

import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.UniformTypeIdentifiers.UTType

@OptIn(kotlinx.cinterop.BetaInteropApi::class)
private fun objc(text: String) = NSString.create(string = text)

internal actual fun composed(text: String): String = objc(text).precomposedStringWithCanonicalMapping

internal actual fun decomposed(text: String): String = objc(text).decomposedStringWithCanonicalMapping

internal actual fun mimeTypeOf(path: String): String? =
    UTType.typeWithFilenameExtension(path.substringAfterLast('/').substringAfterLast('.', ""))?.preferredMIMEType
