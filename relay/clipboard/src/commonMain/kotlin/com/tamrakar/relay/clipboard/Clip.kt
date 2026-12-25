package com.tamrakar.relay.clipboard

import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.sha256
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

/** What was copied. It may hold the same thing in several forms. */
public class ClipContent(
    public val text: String? = null,
    /** Formatted text. Give [text] too, for applications that can't use it. */
    public val html: String? = null,
    /** An encoded image, such as a PNG. */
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

    /** True if the text is one web address. */
    public val isUrl: Boolean get() = text?.trim()?.let { t -> URL.matches(t) } == true

    // Systems rewrite HTML and line endings, so text decides when there is any.
    internal val key: String by lazy {
        val b = text?.replace("\r\n", "\n")?.encodeToByteArray() ?: image ?: html!!.encodeToByteArray()
        sha256(b).toHexString()
    }

    /** Leaves out the contents, so that logging one is safe. */
    override fun toString(): String = "ClipContent($mimeType)"

    private companion object {
        val URL = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    }
}

/** An entry in the history. */
public class Clip internal constructor(
    public val id: String,
    /** The device it was copied on. */
    public val origin: DeviceId,
    /** Orders clips the same way on every device, whatever their clocks say. */
    public val sequence: Long,
    /** By the origin's clock. */
    public val copiedAtMillis: Long,
    /** When this device forgets it, by its own clock. Null if it's pinned. */
    public val expiresAtMillis: Long?,
    public val content: ClipContent,
    public val pinned: Boolean,
) {
    internal fun with(expiresAtMillis: Long? = this.expiresAtMillis, pinned: Boolean = this.pinned) =
        Clip(id, origin, sequence, copiedAtMillis, expiresAtMillis, content, pinned)

    override fun toString(): String = "Clip($id, $content)"
}

/** The system's clipboard, or a stand-in for it. */
public interface SystemClipboard {
    /**
     * Emits after something new is copied, but not for what was already there.
     * Never emits if this system can't tell when that happens, or can't tell
     * secrets apart.
     */
    public val changes: Flow<Unit>

    /**
     * How late [changes] may be. What was read could be a newer secret that
     * hasn't been reported yet, so nothing is sent until this has passed.
     */
    public val reportedWithin: Duration get() = Duration.ZERO

    /** Returns null if it's empty, unsupported, or may not be read now. */
    public suspend fun read(): ClipContent?
    public suspend fun write(content: ClipContent)
}
