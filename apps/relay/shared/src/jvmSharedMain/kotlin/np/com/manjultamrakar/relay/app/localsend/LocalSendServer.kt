package np.com.manjultamrakar.relay.app.localsend

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.LocalSendHost
import np.com.manjultamrakar.relay.app.Parcel
import np.com.manjultamrakar.relay.app.Progress
import np.com.manjultamrakar.relay.transfer.OfferedFile
import np.com.manjultamrakar.relay.transfer.TransferStatus.Phase
import np.com.manjultamrakar.relay.transfer.Transfers
import np.com.manjultamrakar.relay.transfer.safePath
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.text.Normalizer
import java.util.UUID
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal class LocalSendServer(
    private val identity: Identity,
    private val host: LocalSendHost,
    private val about: () -> About,
    private val scope: CoroutineScope,
    private val registered: (About, InetAddress) -> Unit,
    private val cancelled: (InetAddress, String) -> Unit,
    private val added: (Parcel) -> Unit,
) {
    private class Slot(val index: Int, val info: FileInfo, val path: String, val token: String) {
        var state = State.Pending
    }

    private enum class State { Pending, Running, Done }

    private class Session(override val id: String, val sender: InetAddress, name: String, val slots: Map<String, Slot>) : Parcel {
        val progress = Progress(slots.values.sumOf { it.info.size })
        val saved = MutableStateFlow<List<String>>(emptyList())
        var failed: RelayError? = null
        var lastActive = TimeSource.Monotonic.markNow()
        val sockets = MutableStateFlow<Set<Socket>>(emptySet())
        override val device = name
        override val outgoing = false
        override val files = slots.values.sortedBy { it.index }.map { OfferedFile(it.path, it.info.size, it.info.fileType) }
        override val status = progress.status
        override val savedTo = saved.asStateFlow()

        override fun cancel() {
            progress.end(Phase.Cancelled)
            sockets.value.forEach { it.closeQuietly() }
        }
    }

    private class Waiting(val sender: InetAddress, val stop: () -> Unit)

    private val context = identity.context()
    private val sessions = MutableStateFlow<List<Session>>(emptyList())
    private val waiting = MutableStateFlow<List<Waiting>>(emptyList())
    private val connections = Semaphore(MAX_CONNECTIONS)

    suspend fun serve(server: ServerSocket) = coroutineScope {
        launch { dropStalled() }
        while (true) {
            val raw = withContext(Dispatchers.IO) { server.accept() }
            if (!isNear(raw.localAddress, raw.inetAddress) || !connections.tryAcquire()) {
                withContext(Dispatchers.IO) { raw.closeQuietly() }
                continue
            }
            launch {
                try {
                    closingWhenCancelled(raw) { talk(raw) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { raw.closeQuietly() }
                    connections.release()
                }
            }
        }
    }

    private suspend fun dropStalled() {
        while (true) {
            delay(5.seconds)
            for (s in sessions.value) if (s.status.value.phase.isFinal || synchronized(s) { s.slots.values.none { it.state == State.Running } && s.lastActive.elapsedNow() > STALLED }) {
                s.progress.end(Phase.Failed, RelayError.ConnectionLost)
                sessions.update { it - s }
            }
        }
    }

    private suspend fun talk(raw: Socket) {
        raw.tcpNoDelay = true
        raw.soTimeout = 10_000
        val socket = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        socket.useClientMode = false
        socket.wantClientAuth = true
        socket.startHandshake()
        raw.soTimeout = 30_000
        val proven = try {
            Identity.fingerprintOf(socket.session.peerCertificates.first() as X509Certificate)
        } catch (_: SSLPeerUnverifiedException) {
            null
        }
        val http = HttpConnection(socket)
        while (true) {
            val request = http.request() ?: return
            val answer = try {
                answer(raw, http, request, proven) ?: return
            } catch (_: BadMessage) {
                Answer(400)
            } catch (_: IllegalArgumentException) {
                Answer(400)
            }
            http.respond(answer.status, answer.json, keep = request.body.finished)
            if (!request.body.finished) return
        }
    }

    private class Answer(val status: Int, val json: String? = null)

    private suspend fun answer(socket: Socket, http: HttpConnection, r: Request, proven: String?): Answer? {
        val from = socket.inetAddress
        return when (r.method to r.path) {
            "GET" to "$API/info" -> Answer(200, json.encodeToString(about()))
            "POST" to "$API/register" -> {
                val info = json.decodeFromString<About>(r.body.all(SMALL).decodeToString())
                if (proven != null && info.fingerprint.equals(proven, ignoreCase = true)) registered(info, from)
                Answer(200, json.encodeToString(about()))
            }
            "POST" to "$API/prepare-upload" -> prepare(http, from, json.decodeFromString(r.body.all(MAX_OFFER).decodeToString()), proven)
            "POST" to "$API/upload" -> upload(socket, from, r)
            "POST" to "$API/cancel" -> {
                r.body.all(SMALL)
                cancel(from, r.query["sessionId"])
                Answer(200)
            }
            else -> Answer(404)
        }
    }

    private suspend fun prepare(http: HttpConnection, from: InetAddress, offer: Offered, proven: String?): Answer? {
        if (offer.files.isEmpty() || offer.files.size > Transfers.MAX_FILES || offer.files.any { (id, f) -> f.size < 0 || id.length > 200 }) return Answer(400)
        if (proven != null && !offer.info.fingerprint.equals(proven, ignoreCase = true)) return Answer(403)
        val name = offer.info.alias.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }.trim().take(100).ifEmpty { "Unknown device" }
        val sender = from.hostAddress!!
        val only = offer.files.values.singleOrNull()
        if (only?.preview != null && (only.fileType == "text" || only.fileType.startsWith("text/")) && only.size <= only.preview.encodeToByteArray().size && only.size <= MAX_MESSAGE) {
            host.message(sender, name, only.preview)
            return Answer(204)
        }
        val slots = try {
            offer.files.entries.withIndex().associate { (i, e) -> e.key to Slot(i, e.value, safePath(Normalizer.normalize(e.value.fileName, Normalizer.Form.NFC)), UUID.randomUUID().toString()) }
        } catch (_: RelayException) {
            return Answer(400)
        }
        if (sessions.value.count { it.sender == from && !it.status.value.phase.isFinal } >= MAX_SESSIONS) return Answer(409)
        val session = Session(UUID.randomUUID().toString(), from, name, slots)
        val accepted = decide(http, from) { host.accept(sender, name, session.files) } ?: return null
        if (!accepted) return Answer(403)
        val free = host.destination.freeSpace()
        if (free != null && free < session.status.value.bytesTotal) return Answer(500)
        session.lastActive = TimeSource.Monotonic.markNow()
        sessions.update { it + session }
        added(session)
        session.progress.start()
        return Answer(200, json.encodeToString(Accepted(session.id, slots.mapValues { it.value.token })))
    }

    private suspend fun decide(http: HttpConnection, from: InetAddress, ask: suspend () -> Boolean): Boolean? = coroutineScope {
        val decision = async { ask() }
        var left = false
        val w = Waiting(from) { left = true; decision.cancel() }
        waiting.update { it + w }
        try {
            while (!decision.isCompleted) if (http.hungUp(200.milliseconds)) {
                decision.cancel()
                return@coroutineScope null
            }
            if (left) false else decision.await()
        } finally {
            waiting.update { it - w }
        }
    }

    private suspend fun upload(socket: Socket, from: InetAddress, r: Request): Answer {
        val session = sessions.value.firstOrNull { it.id == r.query["sessionId"] && it.sender == from } ?: return Answer(403)
        val slot = session.slots[r.query["fileId"]] ?: return Answer(403)
        if (r.query["token"] != slot.token) return Answer(403)
        synchronized(session) {
            if (slot.state != State.Pending || session.status.value.phase.isFinal) return Answer(403)
            slot.state = State.Running
        }
        session.sockets.update { it + socket }
        val error = try {
            save(session, slot, r.body)
        } catch (e: Throwable) {
            finish(session, slot, socket, RelayError.ConnectionLost)
            throw e
        }
        finish(session, slot, socket, error)
        return Answer(if (error == null) 200 else if (error == RelayError.IntegrityFailure) 422 else 500)
    }

    private fun finish(session: Session, slot: Slot, socket: Socket, error: RelayError?) {
        session.sockets.update { it - socket }
        if (error == null) session.progress.fileDone()
        val over = synchronized(session) {
            slot.state = State.Done
            session.failed = session.failed ?: error
            session.lastActive = TimeSource.Monotonic.markNow()
            session.slots.values.all { it.state == State.Done }
        }
        if (over) {
            sessions.update { it - session }
            session.failed.let { if (it == null) session.progress.end(Phase.Completed) else session.progress.end(Phase.Failed, it) }
        }
    }

    private suspend fun save(session: Session, slot: Slot, body: Body): RelayError? {
        val size = slot.info.size
        host.destination.open("localsend-${session.id}-${slot.index}", slot.path, size).use { out ->
            var kept = false
            try {
                val digest = slot.info.sha256?.let { MessageDigest.getInstance("SHA-256") }
                val buffer = ByteArray(128 * 1024)
                var at = 0L
                while (true) {
                    val n = body.read(buffer)
                    if (n < 0) break
                    if (at + n > size) return RelayError.MalformedData
                    out.write(at, buffer, 0, n)
                    digest?.update(buffer, 0, n)
                    at += n
                    session.progress.moved(n)
                }
                if (at != size) return RelayError.MalformedData
                if (digest != null && !digest.digest().joinToString("") { "%02x".format(it) }.equals(slot.info.sha256, ignoreCase = true)) return RelayError.IntegrityFailure
                if (session.status.value.phase == Phase.Cancelled) return RelayError.TransferCancelled
                out.flush()
                withContext(NonCancellable) {
                    val location = out.commit()
                    session.saved.update { it + location }
                    kept = true
                }
                return null
            } finally {
                if (!kept) withContext(NonCancellable) { out.discard() }
            }
        }
    }

    private fun cancel(from: InetAddress, session: String?) {
        if (session == null) return waiting.value.filter { it.sender == from }.forEach { it.stop() }
        val mine = sessions.value.firstOrNull { it.id == session && it.sender == from }
        if (mine != null) mine.cancel() else cancelled(from, session)
    }

    private companion object {
        const val MAX_CONNECTIONS = 48
        const val MAX_SESSIONS = 3
        const val SMALL = 64 * 1024
        const val MAX_OFFER = 8 * 1024 * 1024
        const val MAX_MESSAGE = 64 * 1024
        val STALLED = 1.minutes
    }
}
