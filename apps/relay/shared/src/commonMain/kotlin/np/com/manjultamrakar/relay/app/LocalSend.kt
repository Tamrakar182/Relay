package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.flow.StateFlow
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.transfer.FileSource

data class LocalSendDevice(
    val fingerprint: String,
    val name: String,
    val phone: Boolean,
    val address: String,
    val port: Int,
    val relay: DeviceId?,
) {
    val key get() = "localsend:$fingerprint"
}

interface LocalSend {
    val devices: StateFlow<List<LocalSendDevice>>
    val parcels: StateFlow<List<Parcel>>

    suspend fun run(host: NearbyHost)
    suspend fun search()
    suspend fun find(address: String): LocalSendDevice?
    fun send(to: LocalSendDevice, files: List<FileSource>, pin: suspend (wrong: Boolean) -> String?): Parcel
    suspend fun sendText(to: LocalSendDevice, text: String, pin: suspend (wrong: Boolean) -> String?)
}
