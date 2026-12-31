@file:OptIn(ExperimentalSerializationApi::class)

package np.com.manjultamrakar.relay.app.quickshare

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

internal const val V1 = 1

@Serializable
internal class OfflineFrame(@ProtoNumber(1) val version: Int? = null, @ProtoNumber(2) val v1: Offline? = null)

@Serializable
internal class Offline(
    @ProtoNumber(1) val type: Int? = null,
    @ProtoNumber(2) val connectionRequest: ConnectionRequest? = null,
    @ProtoNumber(3) val connectionResponse: ConnectionResponse? = null,
    @ProtoNumber(4) val payload: PayloadTransfer? = null,
    @ProtoNumber(6) val keepAlive: KeepAlive? = null,
    @ProtoNumber(7) val disconnection: Disconnection? = null,
) {
    companion object {
        const val CONNECTION_REQUEST = 1
        const val CONNECTION_RESPONSE = 2
        const val PAYLOAD = 3
        const val KEEP_ALIVE = 5
        const val DISCONNECTION = 6
    }
}

@Serializable
internal class ConnectionRequest(
    @ProtoNumber(1) val endpointId: String? = null,
    @ProtoNumber(2) val endpointName: String? = null,
    @ProtoNumber(5) val mediums: List<Int> = emptyList(),
    @ProtoNumber(6) val endpointInfo: ByteArray? = null,
    @ProtoNumber(8) val keepAliveIntervalMillis: Int? = null,
    @ProtoNumber(9) val keepAliveTimeoutMillis: Int? = null,
) {
    companion object {
        const val WIFI_LAN = 5
    }
}

@Serializable
internal class ConnectionResponse(
    @ProtoNumber(1) val status: Int? = null,
    @ProtoNumber(3) val response: Int? = null,
    @ProtoNumber(4) val system: SystemInfo? = null,
) {
    companion object {
        const val ACCEPT = 1
    }
}

@Serializable
internal class SystemInfo(@ProtoNumber(1) val type: Int? = null)

@Serializable
internal class KeepAlive(@ProtoNumber(1) val ack: Boolean? = null)

@Serializable
internal class Disconnection

@Serializable
internal class PayloadTransfer(
    @ProtoNumber(1) val packet: Int? = null,
    @ProtoNumber(2) val header: PayloadHeader? = null,
    @ProtoNumber(3) val chunk: PayloadChunk? = null,
    @ProtoNumber(4) val control: PayloadControl? = null,
) {
    companion object {
        const val DATA = 1
        const val CONTROL = 2
    }
}

@Serializable
internal class PayloadHeader(
    @ProtoNumber(1) val id: Long? = null,
    @ProtoNumber(2) val type: Int? = null,
    @ProtoNumber(3) val totalSize: Long? = null,
    @ProtoNumber(4) val sensitive: Boolean? = null,
) {
    companion object {
        const val BYTES = 1
        const val FILE = 2
    }
}

@Serializable
internal class PayloadChunk(
    @ProtoNumber(1) val flags: Int? = null,
    @ProtoNumber(2) val offset: Long? = null,
    @ProtoNumber(3) val body: ByteArray? = null,
) {
    companion object {
        const val LAST = 1
    }
}

@Serializable
internal class PayloadControl(@ProtoNumber(1) val event: Int? = null)

@Serializable
internal class UkeyMessage(@ProtoNumber(1) val type: Int? = null, @ProtoNumber(2) val data: ByteArray? = null) {
    companion object {
        const val CLIENT_INIT = 2
        const val SERVER_INIT = 3
        const val CLIENT_FINISH = 4
    }
}

@Serializable
internal class CipherCommitment(@ProtoNumber(1) val cipher: Int? = null, @ProtoNumber(2) val commitment: ByteArray? = null)

@Serializable
internal class ClientInit(
    @ProtoNumber(1) val version: Int? = null,
    @ProtoNumber(2) val random: ByteArray? = null,
    @ProtoNumber(3) val commitments: List<CipherCommitment> = emptyList(),
    @ProtoNumber(4) val nextProtocol: String? = null,
)

@Serializable
internal class ServerInit(
    @ProtoNumber(1) val version: Int? = null,
    @ProtoNumber(2) val random: ByteArray? = null,
    @ProtoNumber(3) val cipher: Int? = null,
    @ProtoNumber(4) val publicKey: ByteArray? = null,
)

@Serializable
internal class ClientFinished(@ProtoNumber(1) val publicKey: ByteArray? = null)

@Serializable
internal class GenericPublicKey(@ProtoNumber(1) val type: Int? = null, @ProtoNumber(2) val point: EcPoint? = null)

@Serializable
internal class EcPoint(@ProtoNumber(1) val x: ByteArray? = null, @ProtoNumber(2) val y: ByteArray? = null)

@Serializable
internal class SecureMessage(@ProtoNumber(1) val headerAndBody: ByteArray? = null, @ProtoNumber(2) val signature: ByteArray? = null)

@Serializable
internal class HeaderAndBody(@ProtoNumber(1) val header: SecureHeader? = null, @ProtoNumber(2) val body: ByteArray? = null)

@Serializable
internal class SecureHeader(
    @ProtoNumber(1) val signatureScheme: Int? = null,
    @ProtoNumber(2) val encryptionScheme: Int? = null,
    @ProtoNumber(5) val iv: ByteArray? = null,
    @ProtoNumber(6) val metadata: ByteArray? = null,
)

@Serializable
internal class SecureMetadata(@ProtoNumber(1) val type: Int? = null, @ProtoNumber(2) val version: Int? = null)

@Serializable
internal class NumberedMessage(@ProtoNumber(1) val message: ByteArray? = null, @ProtoNumber(2) val number: Int? = null)

@Serializable
internal class SharingFrame(@ProtoNumber(1) val version: Int? = null, @ProtoNumber(2) val v1: Sharing? = null)

@Serializable
internal class Sharing(
    @ProtoNumber(1) val type: Int? = null,
    @ProtoNumber(2) val introduction: Introduction? = null,
    @ProtoNumber(3) val answer: SharingAnswer? = null,
    @ProtoNumber(4) val pairedKey: PairedKey? = null,
    @ProtoNumber(5) val pairedKeyResult: PairedKeyResult? = null,
) {
    companion object {
        const val INTRODUCTION = 1
        const val RESPONSE = 2
        const val PAIRED_KEY = 3
        const val PAIRED_KEY_RESULT = 4
        const val CANCEL = 6
    }
}

@Serializable
internal class Introduction(@ProtoNumber(1) val files: List<SharedFile> = emptyList(), @ProtoNumber(2) val texts: List<SharedText> = emptyList())

@Serializable
internal class SharedFile(
    @ProtoNumber(1) val name: String? = null,
    @ProtoNumber(2) val type: Int? = null,
    @ProtoNumber(3) val payload: Long? = null,
    @ProtoNumber(4) val size: Long? = null,
    @ProtoNumber(5) val mimeType: String? = null,
    @ProtoNumber(6) val id: Long? = null,
    @ProtoNumber(7) val folder: String? = null,
) {
    companion object {
        const val UNKNOWN = 0
        const val IMAGE = 1
        const val VIDEO = 2
        const val ANDROID_APP = 3
        const val AUDIO = 4
        const val DOCUMENT = 5
    }
}

@Serializable
internal class SharedText(
    @ProtoNumber(2) val title: String? = null,
    @ProtoNumber(3) val type: Int? = null,
    @ProtoNumber(4) val payload: Long? = null,
    @ProtoNumber(5) val size: Long? = null,
    @ProtoNumber(6) val id: Long? = null,
) {
    companion object {
        const val TEXT = 1
        const val URL = 2
    }
}

@Serializable
internal class SharingAnswer(@ProtoNumber(1) val status: Int? = null) {
    companion object {
        const val ACCEPT = 1
        const val REJECT = 2
        const val NOT_ENOUGH_SPACE = 3
        const val UNSUPPORTED = 4
    }
}

@Serializable
internal class PairedKey(
    @ProtoNumber(1) val signedData: ByteArray? = null,
    @ProtoNumber(2) val secretIdHash: ByteArray? = null,
    @ProtoNumber(4) val scanProof: ByteArray? = null,
)

@Serializable
internal class PairedKeyResult(@ProtoNumber(1) val status: Int? = null) {
    companion object {
        const val UNABLE = 3
    }
}
