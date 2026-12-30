package np.com.manjultamrakar.relay.app.localsend

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class About(
    val alias: String,
    val version: String = VERSION,
    val deviceModel: String? = null,
    val deviceType: String? = null,
    val fingerprint: String = "",
    val port: Int = PORT,
    val protocol: String = "https",
    val download: Boolean = false,
    val announce: Boolean? = null,
    val relay: String? = null,
)

@Serializable
internal data class Metadata(val modified: String? = null)

@Serializable
internal data class FileInfo(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String = "application/octet-stream",
    val sha256: String? = null,
    val preview: String? = null,
    val metadata: Metadata? = null,
)

@Serializable
internal data class Offered(val info: About, val files: Map<String, FileInfo>)

@Serializable
internal data class Accepted(val sessionId: String, val files: Map<String, String>)

internal const val VERSION = "2.1"
internal const val PORT = 53317
internal const val API = "/api/localsend/v2"

internal val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}
