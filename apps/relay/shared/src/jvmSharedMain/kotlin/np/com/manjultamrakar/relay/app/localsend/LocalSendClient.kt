package np.com.manjultamrakar.relay.app.localsend

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.app.LocalSendDevice
import np.com.manjultamrakar.relay.app.Progress
import np.com.manjultamrakar.relay.transfer.FileSource
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLConnection
import java.security.cert.X509Certificate
import java.time.Instant
import javax.net.ssl.SSLSocket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal fun Socket.closeQuietly() = try {
    close()
} catch (_: IOException) {
}

internal suspend fun <T> closingWhenCancelled(socket: Socket, block: suspend () -> T): T = coroutineScope {
    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            socket.closeQuietly()
        }
    }
    try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: IOException) {
        ensureActive()
        throw e
    } finally {
        closer.cancel()
    }
}

internal class LocalSendClient(private val identity: Identity, private val about: () -> About) {
    private val open = identity.context()

    private suspend fun <T> connected(address: InetAddress, port: Int, expected: String?, connect: Duration, read: Duration, block: suspend (HttpConnection, String) -> T): T {
        val raw = Socket()
        return closingWhenCancelled(raw) {
            raw.connect(InetSocketAddress(address, port), connect.inWholeMilliseconds.toInt())
            if (!isNear(raw.localAddress, address)) throw RelayException(RelayError.DisallowedPath)
            raw.tcpNoDelay = true
            raw.soTimeout = maxOf(connect, 3.seconds).inWholeMilliseconds.toInt()
            val context = if (expected == null) open else identity.context(expected)
            val socket = context.socketFactory.createSocket(raw, address.hostAddress, port, true) as SSLSocket
            socket.startHandshake()
            raw.soTimeout = read.inWholeMilliseconds.toInt()
            val certificate = socket.session.peerCertificates.first() as X509Certificate
            block(HttpConnection(socket), Identity.fingerprintOf(certificate))
        }
    }

    suspend fun register(address: InetAddress, port: Int, connect: Duration = 1500.milliseconds): Pair<About, String>? = try {
        connected(address, port, null, connect, 3.seconds) { http, fingerprint ->
            val r = http.post("$API/register", emptyMap(), host(address, port), json.encodeToString(about()))
            if (r.status != 200) null else json.decodeFromString<About>(r.body.all(SMALL).decodeToString()) to fingerprint
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: RelayException) {
        null
    }

    suspend fun send(
        to: LocalSendDevice, files: List<FileSource>, text: String?, progress: Progress,
        pin: suspend (wrong: Boolean) -> String?, session: (String?) -> Unit,
    ) {
        val address = withContext(Dispatchers.IO) { InetAddress.getByName(to.address) }
        val infos = files.mapIndexed { i, f ->
            val modified = f.modifiedMillis.takeIf { it > 0 }?.let { Metadata(Instant.ofEpochMilli(it).toString()) }
            FileInfo("$i", f.path, f.size, f.mimeType ?: URLConnection.guessContentTypeFromName(f.path) ?: "application/octet-stream", preview = text, metadata = modified)
        }
        val accepted = offer(to, address, infos, pin) ?: return
        session(accepted.sessionId)
        progress.start()
        try {
            connected(address, to.port, to.fingerprint, 5.seconds, 1.minutes) { http, _ ->
                for ((i, f) in files.withIndex()) {
                    val token = accepted.files["$i"] ?: continue
                    upload(http, to, accepted.sessionId, i, token, f, progress)
                }
            }
        } catch (e: Throwable) {
            withContext(kotlinx.coroutines.NonCancellable) { cancel(to, address, accepted.sessionId) }
            throw e
        } finally {
            session(null)
        }
    }

    private suspend fun offer(to: LocalSendDevice, address: InetAddress, infos: List<FileInfo>, pin: suspend (Boolean) -> String?): Accepted? {
        var code: String? = null
        while (true) {
            val (status, answer) = connected(address, to.port, to.fingerprint, 5.seconds, 10.minutes) { http, _ ->
                val r = http.post("$API/prepare-upload", mapOf("pin" to code), host(address, to.port), json.encodeToString(Offered(about(), infos.associateBy { it.id })))
                r.status to r.body.all(MAX_JSON).decodeToString()
            }
            when (status) {
                200 -> return try {
                    json.decodeFromString<Accepted>(answer)
                } catch (e: IllegalArgumentException) {
                    throw RelayException(RelayError.MalformedData, cause = e)
                }
                204 -> return null
                401 -> code = pin(code != null) ?: throw RelayException(RelayError.TransferCancelled)
                403 -> throw RelayException(RelayError.TransferRejected)
                409 -> throw RelayException(RelayError.TransferRejected, "busy")
                else -> throw RelayException(RelayError.Internal, "status $status")
            }
        }
    }

    private suspend fun upload(http: HttpConnection, to: LocalSendDevice, session: String, i: Int, token: String, f: FileSource, progress: Progress) {
        http.start("$API/upload", mapOf("sessionId" to session, "fileId" to "$i", "token" to token), host(to.address, to.port), f.size, "application/octet-stream")
        val buffer = ByteArray(128 * 1024)
        f.open(0).use { reader ->
            var left = f.size
            while (left > 0) {
                val n = reader.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) throw RelayException(RelayError.SourceChanged)
                http.write(buffer, n)
                left -= n
                progress.moved(n)
            }
        }
        val r = http.response()
        r.body.all(MAX_JSON)
        when (r.status) {
            200, 204 -> progress.fileDone()
            403 -> throw RelayException(RelayError.TransferCancelled)
            422 -> throw RelayException(RelayError.IntegrityFailure)
            else -> throw RelayException(RelayError.Internal, "status ${r.status}")
        }
    }

    private suspend fun cancel(to: LocalSendDevice, address: InetAddress, session: String) {
        try {
            connected(address, to.port, to.fingerprint, 1.seconds, 2.seconds) { http, _ -> http.start("$API/cancel", mapOf("sessionId" to session), host(address, to.port), 0, "application/json"); http.response() }
        } catch (_: IOException) {
        } catch (_: RelayException) {
        }
    }

    private fun host(address: InetAddress, port: Int) = host(address.hostAddress!!, port)
    private fun host(address: String, port: Int) = "$address:$port"

    private companion object {
        const val SMALL = 64 * 1024
        const val MAX_JSON = 4 * 1024 * 1024
    }
}
