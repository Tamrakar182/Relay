package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.Progress
import np.com.manjultamrakar.relay.app.net.mimeTypeOf
import np.com.manjultamrakar.relay.secureRandomBytes
import np.com.manjultamrakar.relay.secureRandomBytes as randomBytes
import np.com.manjultamrakar.relay.transfer.FileSource

internal suspend fun ReceiveChannel<Event>.nextFrame(vararg types: Int): Sharing {
    for (e in this) when (e) {
        is Event.Data -> {
            if (e.sharing.type == Sharing.CANCEL) throw RelayException(RelayError.TransferCancelled)
            if (types.any { it == e.sharing.type }) return e.sharing
        }
        is Event.Chunk -> broken("unexpected file")
        Event.Cancelled -> throw RelayException(RelayError.TransferCancelled)
        Event.Goodbye -> break
    }
    throw RelayException(RelayError.ConnectionLost)
}

internal suspend fun Link.exchangePairedKeys(events: ReceiveChannel<Event>, scan: ScanCode?) {
    send(Sharing(Sharing.PAIRED_KEY, pairedKey = PairedKey(randomBytes(72), randomBytes(6), scan?.prove(authentication))))
    events.nextFrame(Sharing.PAIRED_KEY)
    send(Sharing(Sharing.PAIRED_KEY_RESULT, pairedKeyResult = PairedKeyResult(PairedKeyResult.UNABLE)))
    events.nextFrame(Sharing.PAIRED_KEY_RESULT)
}

internal fun newPayloadId() = secureRandomBytes(8).fold(0L) { n, b -> (n shl 8) or (b.toLong() and 0xff) }.ushr(1).coerceAtLeast(1)

private suspend fun Link.offer(events: ReceiveChannel<Event>, scan: ScanCode?, introduction: Introduction) {
    exchangePairedKeys(events, scan)
    send(Sharing(Sharing.INTRODUCTION, introduction))
    when (events.nextFrame(Sharing.RESPONSE).answer?.status) {
        SharingAnswer.ACCEPT -> Unit
        SharingAnswer.NOT_ENOUGH_SPACE -> throw RelayException(RelayError.InsufficientStorage)
        else -> throw RelayException(RelayError.TransferRejected)
    }
}

internal suspend fun Link.sendFiles(files: List<FileSource>, scan: ScanCode?, progress: Progress) = talk { events ->
    val shared = files.map { f ->
        val name = f.path.substringAfterLast('/')
        val mime = f.mimeType ?: mimeTypeOf(name) ?: "application/octet-stream"
        SharedFile(name, kindOf(name, mime), newPayloadId(), f.size, mime, newPayloadId(), f.path.substringBeforeLast('/', "").ifEmpty { null })
    }
    offer(events, scan, Introduction(files = shared))
    progress.start()
    val ending = MutableStateFlow(false)
    val watching = launch(start = CoroutineStart.UNDISPATCHED) { events.watchForStop(ending) }
    for ((i, file) in files.withIndex()) {
        sendFile(file, shared[i].payload!!, progress) { if (i == files.lastIndex) ending.value = true }
        progress.fileDone()
    }
    watching.cancelAndJoin()
    if (!finish(events)) throw RelayException(RelayError.ConnectionLost)
}

internal suspend fun Link.sendText(text: String, scan: ScanCode?) = talk { events ->
    val bytes = text.encodeToByteArray()
    val id = newPayloadId()
    val url = text.startsWith("http://") || text.startsWith("https://")
    val kind = if (url && text.none { it.isWhitespace() }) SharedText.URL else SharedText.TEXT
    offer(events, scan, Introduction(texts = listOf(SharedText(text.trim().lineSequence().first().take(80), kind, id, bytes.size.toLong(), newPayloadId()))))
    sendBytes(id, bytes)
    if (!finish(events)) throw RelayException(RelayError.ConnectionLost)
}

private suspend fun ReceiveChannel<Event>.watchForStop(ending: StateFlow<Boolean>) {
    try {
        nextFrame()
    } catch (e: RelayException) {
        if (e.error != RelayError.ConnectionLost || !ending.value) throw e
    }
}

private suspend fun Link.sendFile(file: FileSource, id: Long, progress: Progress, ending: () -> Unit) {
    val buffer = ByteArray(CHUNK)
    file.open(0).use { reader ->
        var at = 0L
        while (at < file.size) {
            currentCoroutineContext().ensureActive()
            val n = reader.read(buffer, 0, minOf(file.size - at, buffer.size.toLong()).toInt())
            if (n < 0) throw RelayException(RelayError.SourceChanged)
            sendChunk(id, PayloadHeader.FILE, file.size, at, buffer.copyOf(n), last = false)
            at += n
            progress.moved(n)
        }
        ending()
        sendChunk(id, PayloadHeader.FILE, file.size, at, null, last = true)
    }
}

private fun kindOf(name: String, mime: String) = when {
    mime.startsWith("image/") -> SharedFile.IMAGE
    mime.startsWith("video/") -> SharedFile.VIDEO
    mime.startsWith("audio/") -> SharedFile.AUDIO
    name.endsWith(".apk", ignoreCase = true) -> SharedFile.ANDROID_APP
    mime.startsWith("text/") || mime == "application/pdf" -> SharedFile.DOCUMENT
    else -> SharedFile.UNKNOWN
}

private const val CHUNK = 512 * 1024
