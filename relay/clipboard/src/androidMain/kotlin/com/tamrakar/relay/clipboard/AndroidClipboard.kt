package com.tamrakar.relay.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.PersistableBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Android's clipboard. Since Android 10 an app can read it, and hear about
 * changes, only while one of its windows has focus. Writing works at any time.
 *
 * To put images on the clipboard, [share] must save one and return a `content:`
 * address for it, for example from a FileProvider. Without it, writing an image
 * fails and it's only added to the history.
 */
public class AndroidClipboard(context: Context, private val share: (suspend (ClipContent) -> Uri)? = null) : SystemClipboard {
    private val resolver: ContentResolver = context.applicationContext.contentResolver
    private val manager = context.applicationContext.getSystemService(ClipboardManager::class.java)

    override val changes: Flow<Unit> = callbackFlow {
        val l = ClipboardManager.OnPrimaryClipChangedListener { trySend(Unit) }
        withContext(Dispatchers.Main) { manager.addPrimaryClipChangedListener(l) }
        awaitClose { manager.removePrimaryClipChangedListener(l) }
    }.conflate()

    override suspend fun read(): ClipContent? {
        val clip = withContext(Dispatchers.Main) { manager.primaryClip } ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        val sensitive = clip.description.extras?.getBoolean(SENSITIVE) == true
        val text = (item.text ?: item.intent?.dataString)?.toString()?.ifEmpty { null }
        if (text != null) return ClipContent(text, item.htmlText, sensitive = sensitive)
        val uri = item.uri ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val type = resolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: return@withContext null
                val bytes = resolver.openInputStream(uri)?.use { s -> s.readAtMost(Clipboard.MAX_SIZE) } ?: return@withContext null
                ClipContent(image = bytes, imageType = type, sensitive = sensitive)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null // the other app didn't share it
            }
        }
    }

    override suspend fun write(content: ClipContent) {
        val html = content.html
        val image = content.image
        val clip = when {
            image != null && content.text == null -> {
                val uri = (share ?: throw IOException("no way to share images"))(content)
                ClipData(ClipDescription(LABEL, arrayOf(content.imageType)), ClipData.Item(uri))
            }
            html != null -> ClipData.newHtmlText(LABEL, content.text ?: html, html)
            else -> ClipData.newPlainText(LABEL, content.text)
        }
        // Also keeps it out of the preview that Android shows.
        if (content.sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
        withContext(Dispatchers.Main) { manager.setPrimaryClip(clip) }
    }

    private fun java.io.InputStream.readAtMost(max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(65536)
        while (true) {
            val n = read(b)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) return null
            out.write(b, 0, n)
        }
    }

    private companion object {
        const val LABEL = "Relay"

        // ClipDescription.EXTRA_IS_SENSITIVE, which apps also set before API 33.
        const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
