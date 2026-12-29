package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.direct.DirectBuilder
import np.com.manjultamrakar.relay.direct.TailscaleStatus

class EmbeddedTailnet(private val store: RelayStore) {
    private val _status = MutableStateFlow<TailnetStatus>(TailnetStatus.Off)
    val status: StateFlow<TailnetStatus> = _status.asStateFlow()

    fun joinIfWanted(builder: DirectBuilder) {
        val settings = runBlocking { AppModel.savedSettings(store) }
        if (!settings.tailscale) return
        _status.value = TailnetStatus.Joining
        builder.tailscale {
            controlUrl = settings.tailscaleServer.ifEmpty { null }
            onStatus {
                _status.value = when (it) {
                    is TailscaleStatus.NeedsLogin -> TailnetStatus.NeedsLogin(it.url)
                    TailscaleStatus.NeedsApproval -> TailnetStatus.NeedsApproval
                    TailscaleStatus.Connected -> TailnetStatus.Connected
                    TailscaleStatus.Failed -> TailnetStatus.Failed
                }
            }
        }
    }
}
