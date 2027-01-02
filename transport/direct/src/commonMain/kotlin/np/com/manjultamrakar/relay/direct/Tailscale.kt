package np.com.manjultamrakar.relay.direct

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import np.com.manjultamrakar.relay.RelayDsl
import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.nativenet.NativeException
import np.com.manjultamrakar.relay.nativenet.NativeIdentity
import np.com.manjultamrakar.relay.nativenet.SignalingChannel
import np.com.manjultamrakar.relay.nativenet.TailscaleNode
import kotlin.time.Duration.Companion.seconds

public sealed interface TailscaleStatus {
    /** Somebody has to open [url] and add this device to their tailnet. */
    public data class NeedsLogin(val url: String) : TailscaleStatus {
        override fun toString(): String = "NeedsLogin"
    }

    /** An administrator of the tailnet has to approve this device. */
    public data object NeedsApproval : TailscaleStatus
    public data object Connected : TailscaleStatus

    /** The key was refused, or Tailscale couldn't start. */
    public data object Failed : TailscaleStatus
}

@RelayDsl
public class TailscaleBuilder internal constructor() {
    /** A key from the tailnet's administrator, needed only until this device has joined. */
    public var authKey: String? = null

    /** What the tailnet calls this device. */
    public var hostname: String = "relay"

    /** A control server of your own, such as Headscale. */
    public var controlUrl: String? = null

    internal var listener: (suspend (TailscaleStatus) -> Unit)? = null

    /** Without an [authKey], this is how the application learns the link to log in with. */
    public fun onStatus(block: suspend (TailscaleStatus) -> Unit) {
        listener = block
    }
}

@Serializable
private class NodeConfig(val authKey: String, val hostname: String, val controlUrl: String, val workDir: String, val saved: String)

@Serializable
private data class NodeStatus(val state: String = "", val loginUrl: String = "", val addresses: List<String> = emptyList()) {
    val settled get() = state != "starting" && state.isNotEmpty()

    fun toPublic(): TailscaleStatus? = when (state) {
        "needs_login" -> TailscaleStatus.NeedsLogin(loginUrl)
        "needs_approval" -> TailscaleStatus.NeedsApproval
        "connected" -> TailscaleStatus.Connected
        "failed" -> TailscaleStatus.Failed
        else -> null
    }
}

internal class EmbeddedTailscale(private val options: TailscaleBuilder, private val identity: NativeIdentity, private val store: RelayStore, private val workDirectory: String) {
    private val status = MutableStateFlow(NodeStatus())
    private val node = MutableStateFlow<TailscaleNode?>(null)

    val addressChanges = status.map { it.addresses }.distinctUntilChanged().map { }

    suspend fun run(onStarted: (TailscaleNode) -> Unit) {
        val saved = store.get(KEY)?.decodeToString().orEmpty()
        val n = try {
            TailscaleNode.start(
                Json.encodeToString(
                    NodeConfig(options.authKey.orEmpty(), options.hostname, options.controlUrl.orEmpty(), workDirectory, saved),
                ),
            )
        } catch (_: NativeException) {
            currentCoroutineContext().ensureActive()
            status.value = NodeStatus("failed")
            options.listener?.invoke(TailscaleStatus.Failed)
            return
        }
        node.value = n
        onStarted(n)
        try {
            var version = -1L
            var written = saved
            while (true) {
                version = n.awaitChange(version)
                val state = n.save()
                if (state != written) {
                    store.put(KEY, state.encodeToByteArray())
                    written = state
                }
                val now = json.decodeFromString<NodeStatus>(n.status())
                val before = status.value
                status.value = now
                if (now.toPublic() != before.toPublic()) now.toPublic()?.let { options.listener?.invoke(it) }
            }
        } catch (_: NativeException) {
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun addresses(): List<String> = withTimeoutOrNull(10.seconds) { status.first { it.settled } }?.addresses.orEmpty()

    suspend fun dial(address: String, peer: String): SignalingChannel? = try {
        node.value?.takeIf { status.value.state == "connected" }?.dial(identity, address, peer)
    } catch (_: NativeException) {
        null
    }

    companion object {
        private const val KEY = "tailscale"
        private val json = Json { ignoreUnknownKeys = true }

        fun reaches(address: String): Boolean {
            val host = address.substringBeforeLast(':').trim('[', ']')
            if (':' in host) return host.startsWith("fd7a:115c:a1e0:", ignoreCase = true)
            val parts = host.split('.').map { it.toIntOrNull() ?: return false }
            return parts.size == 4 && parts[0] == 100 && parts[1] in 64..127
        }
    }
}
