package np.com.manjultamrakar.relay.app

import kotlinx.coroutines.flow.StateFlow
import np.com.manjultamrakar.relay.transfer.FileSource

data class QuickShareDevice(val id: String, val name: String, val phone: Boolean, val address: String, val port: Int) {
    val key get() = "quickshare:$id"
}

interface QuickShare {
    val devices: StateFlow<List<QuickShareDevice>>
    val parcels: StateFlow<List<Parcel>>

    suspend fun run(host: NearbyHost)
    suspend fun awaitScan(show: (link: String) -> Unit): QuickShareDevice
    fun send(to: QuickShareDevice, files: List<FileSource>): Parcel
    suspend fun sendText(to: QuickShareDevice, text: String)
}
