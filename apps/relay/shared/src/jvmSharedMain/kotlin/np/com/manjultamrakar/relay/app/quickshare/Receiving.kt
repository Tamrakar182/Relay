package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.NearbyHost
import np.com.manjultamrakar.relay.transfer.FileDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.safePath
import java.text.Normalizer

internal class Receiving(private val link: Link, private val host: NearbyHost, private val sender: String, private val begun: (String, List<OfferedFile>) -> QuickShareParcel) {
    private class Slot(val index: Int, val file: OfferedFile) {
        var at = 0L
        var partial: FileDestination.PartialFile? = null
        var done = false
    }

    private val name = link.peer.name.orEmpty().ifEmpty { "Unknown device" }

    suspend fun run() = link.talk { events ->
        link.exchangePairedKeys(events, null)
        val offer = events.nextFrame(Sharing.INTRODUCTION).introduction ?: broken("introduction")
        val slots = slotsFor(offer.files)
        val texts = offer.texts.mapNotNull { it.payload }.toSet()
        when {
            offer.files.isEmpty() && (texts.isEmpty() || texts.size > MAX_TEXTS || offer.texts.any { (it.size ?: 0) > MAX_TEXT }) -> refuse(events, SharingAnswer.UNSUPPORTED)
            slots.isEmpty() -> {
                answer(SharingAnswer.ACCEPT)
                receive(events, slots, texts, null)
            }
            else -> receiveFiles(events, slots, texts)
        }
    }

    private fun slotsFor(files: List<SharedFile>): Map<Long, Slot> {
        if (files.size > Transfers.MAX_FILES) broken("too many files")
        val slots = files.withIndex().associate { (i, f) ->
            val path = safePath(Normalizer.normalize(listOfNotNull(f.folder, f.name ?: broken("file name")).joinToString("/"), Normalizer.Form.NFC))
            val size = f.size?.takeIf { it >= 0 } ?: broken("file size")
            (f.payload ?: broken("payload")) to Slot(i, OfferedFile(path, size, f.mimeType))
        }
        if (slots.size != files.size) broken("payload used twice")
        return slots
    }

    private fun answer(status: Int) = link.send(Sharing(Sharing.RESPONSE, answer = SharingAnswer(status)))

    private suspend fun refuse(events: ReceiveChannel<Event>, status: Int) {
        answer(status)
        link.finish(events)
    }

    private suspend fun CoroutineScope.receiveFiles(events: ReceiveChannel<Event>, slots: Map<Long, Slot>, texts: Set<Long>) {
        val files = slots.values.map { it.file }
        val decision = async { host.accept(sender, name, files, link.code) }
        val leaving = launch { events.nextFrame() }
        val accepted = decision.await()
        leaving.cancelAndJoin()
        if (!accepted) return refuse(events, SharingAnswer.REJECT)
        val free = host.destination.freeSpace()
        if (free != null && free < files.sumOf { it.size }) return refuse(events, SharingAnswer.NOT_ENOUGH_SPACE)
        val parcel = begun(name, files)
        try {
            answer(SharingAnswer.ACCEPT)
            parcel.progress.start()
            receive(events, slots, texts, parcel)
            parcel.progress.end(Phase.Completed)
        } catch (e: Throwable) {
            parcel.failed(e)
            throw e
        } finally {
            withContext(NonCancellable) {
                for (s in slots.values) s.partial?.let { it.discard(); it.close() }
            }
        }
    }

    private suspend fun receive(events: ReceiveChannel<Event>, slots: Map<Long, Slot>, texts: Set<Long>, parcel: QuickShareParcel?) {
        val waiting = texts.toMutableSet()
        while (waiting.isNotEmpty() || slots.values.any { !it.done }) {
            when (val e = events.receiveCatching().also { r -> r.exceptionOrNull()?.let { throw it } }.getOrNull()) {
                is Event.Data -> if (waiting.remove(e.payload)) {
                    if (e.bytes.size <= MAX_TEXT) host.message(sender, name, e.bytes.decodeToString())
                } else if (e.sharing.type == Sharing.CANCEL) throw RelayException(RelayError.TransferCancelled)
                is Event.Chunk -> slots[e.payload]?.let { save(it, e, parcel!!) }
                Event.Cancelled -> throw RelayException(RelayError.TransferCancelled)
                Event.Goodbye, null -> throw RelayException(RelayError.ConnectionLost)
            }
        }
        link.finish(events)
    }

    private suspend fun save(slot: Slot, e: Event.Chunk, parcel: QuickShareParcel) {
        if (slot.done || e.offset != slot.at || slot.at + e.body.size > slot.file.size) broken("chunk")
        val out = slot.partial ?: host.destination.open("quickshare-${parcel.id}-${slot.index}", slot.file.path, slot.file.size).also { slot.partial = it }
        if (e.body.isNotEmpty()) {
            out.write(slot.at, e.body, 0, e.body.size)
            slot.at += e.body.size
            parcel.progress.moved(e.body.size)
        }
        if (!e.last) return
        if (slot.at != slot.file.size) broken("file ended early")
        out.flush()
        withContext(NonCancellable) {
            parcel.saved(out.commit())
            slot.partial = null
            slot.done = true
            out.close()
        }
        parcel.progress.fileDone()
    }

    private companion object {
        const val MAX_TEXT = 64 * 1024
        const val MAX_TEXTS = 4
    }
}
