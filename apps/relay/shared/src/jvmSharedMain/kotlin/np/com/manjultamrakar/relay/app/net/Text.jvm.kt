package np.com.manjultamrakar.relay.app.net

import java.net.URLConnection
import java.text.Normalizer

internal actual fun composed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

internal actual fun decomposed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

internal actual fun mimeTypeOf(path: String): String? = URLConnection.guessContentTypeFromName(path)
