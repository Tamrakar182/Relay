package np.com.manjultamrakar.relay.mcp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import np.com.manjultamrakar.relay.direct.DirectBuilder
import np.com.manjultamrakar.relay.direct.TailscaleStatus
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal class Tailnet(private val name: String, private val server: String?) {
    private val _status = MutableStateFlow<TailscaleStatus?>(null)
    val status: StateFlow<TailscaleStatus?> = _status.asStateFlow()

    fun join(builder: DirectBuilder) = builder.tailscale {
        hostname = name
        authKey = System.getenv(KEY)?.ifBlank { null }
        controlUrl = server
        onStatus { _status.value = it }
    }

    suspend fun awaitConnected(): Boolean {
        System.err.println("Joining the Tailscale network…")
        if (withTimeoutOrNull(30.seconds) { status.first { it != null } } == null) return false.also { warn("Tailscale can't be reached") }
        val end = withTimeoutOrNull(5.minutes) {
            status.onEach {
                when (it) {
                    is TailscaleStatus.NeedsLogin -> System.err.println("Open this link to add this device to your network:\n${it.url}")
                    TailscaleStatus.NeedsApproval -> System.err.println("Waiting for the network's administrator to approve this device.")
                    else -> {}
                }
            }.first { it == TailscaleStatus.Connected || it == TailscaleStatus.Failed }
        }
        when (end) {
            TailscaleStatus.Connected -> System.err.println("Connected to the Tailscale network.")
            null -> warn("nobody logged in to Tailscale in time")
            else -> warn("Tailscale refused the key or couldn't start")
        }
        return end == TailscaleStatus.Connected
    }

    private fun warn(problem: String) = System.err.println("relay-mcp: $problem")

    companion object {
        const val KEY = "RELAY_TAILSCALE_KEY"
    }
}
