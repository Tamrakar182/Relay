package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import np.com.manjultamrakar.relay.direct.DirectBuilder
import np.com.manjultamrakar.relay.direct.TailscaleStatus

class EmbeddedTailnet {
    private val _status = MutableStateFlow<TailnetStatus>(TailnetStatus.Off)
    val status: StateFlow<TailnetStatus> = _status.asStateFlow()

    fun joinIfWanted(builder: DirectBuilder, settings: Settings, deviceName: String) {
        if (!settings.tailscale) return
        _status.value = TailnetStatus.Joining
        builder.tailscale {
            hostname = hostnameFor(deviceName)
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
