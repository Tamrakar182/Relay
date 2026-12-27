package np.com.manjultamrakar.relay.clipboard

import kotlinx.coroutines.flow.Flow
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.sha256
import kotlin.time.Duration

/** What was copied, possibly in several forms. */
public class ClipContent(
    public val text: String? = null,
    /** Formatted text. Provide [text] too, for apps that can't use it. */
    public val html: String? = null,
    public val image: ByteArray? = null,
    public val imageType: String = "image/png",
    /** Marked as secret by its source, such as a password manager. Never recorded or sent automatically. */
    public val sensitive: Boolean = false,
) {
    init {
        require(text != null || html != null || image != null) { "empty clip" }
        require(imageType.startsWith("image/") && imageType.length <= 100) { "invalid image type" }
    }

    public val mimeType: String get() = if (image != null) imageType else if (html != null) "text/html" else "text/plain"

    public val isUrl: Boolean get() = text?.trim()?.let { t -> URL.matches(t) } == true

    internal val key: String by lazy {
        val b = text?.replace("\r\n", "\n")?.encodeToByteArray() ?: image ?: html!!.encodeToByteArray()
        sha256(b).toHexString()
    }

    override fun toString(): String = "ClipContent($mimeType)"

    private companion object {
        val URL = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    }
}

public class Clip internal constructor(
    public val id: String,
    public val origin: DeviceId,
    /** Orders clips the same way on every device, whatever their clocks say. */
    public val sequence: Long,
    public val copiedAtMillis: Long,
    /** When this device forgets it. Null if pinned. */
    public val expiresAtMillis: Long?,
    public val content: ClipContent,
    public val pinned: Boolean,
) {
    internal fun with(expiresAtMillis: Long? = this.expiresAtMillis, pinned: Boolean = this.pinned) =
        Clip(id, origin, sequence, copiedAtMillis, expiresAtMillis, content, pinned)

    override fun toString(): String = "Clip($id, $content)"
}

public interface SystemClipboard {
    /** Emits when something new is copied. Never emits if the system can't tell. */
    public val changes: Flow<Unit>

    /** How late [changes] may be. Nothing is sent until this has passed. */
    public val reportedWithin: Duration get() = Duration.ZERO

    /** Returns null if it's empty, unsupported, or may not be read now. */
    public suspend fun read(): ClipContent?
    public suspend fun write(content: ClipContent)
}
