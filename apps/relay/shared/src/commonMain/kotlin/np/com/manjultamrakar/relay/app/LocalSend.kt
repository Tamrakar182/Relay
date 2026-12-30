package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.flow.StateFlow
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.transfer.FileDestination
import np.com.manjultamrakar.relay.transfer.FileSource
import np.com.manjultamrakar.relay.transfer.OfferedFile

data class LocalSendDevice(
    val fingerprint: String,
    val name: String,
    val phone: Boolean,
    val address: String,
    val port: Int,
    val relay: DeviceId?,
)

interface LocalSendHost {
    val name: String
    val relay: DeviceId
    val store: RelayStore
    val destination: FileDestination
    suspend fun accept(sender: String, from: String, files: List<OfferedFile>): Boolean
    fun message(sender: String, from: String, text: String)
}

interface LocalSend {
    val devices: StateFlow<List<LocalSendDevice>>
    val parcels: StateFlow<List<Parcel>>

    suspend fun run(host: LocalSendHost)
    suspend fun search()
    suspend fun find(address: String): LocalSendDevice?
    fun send(to: LocalSendDevice, files: List<FileSource>, pin: suspend (wrong: Boolean) -> String?): Parcel
    suspend fun sendText(to: LocalSendDevice, text: String, pin: suspend (wrong: Boolean) -> String?)
}
