package np.com.manjultamrakar.relay.app

import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.RelayStore
import np.com.manjultamrakar.relay.transfer.FileDestination
import np.com.manjultamrakar.relay.transfer.OfferedFile

interface NearbyHost {
    val name: String
    val relay: DeviceId
    val store: RelayStore
    val destination: FileDestination
    suspend fun accept(sender: String, from: String, files: List<OfferedFile>, code: String? = null): Boolean
    fun message(sender: String, from: String, text: String)
}
