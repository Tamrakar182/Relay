package np.com.manjultamrakar.relay

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/** A device's identity, derived from its public key. */
@JvmInline
@Serializable
public value class DeviceId(public val value: String) {
    init {
        require(value.isNotEmpty() && value.length <= 128) { "invalid device ID" }
    }

    override fun toString(): String = value

    /** A shorter form for display and logs. */
    public val short: String get() = value.take(8)
}

public enum class Platform { Android, MacOS, Windows, Linux, Ios, Unknown }

/** Something a paired device may do to this one. */
@JvmInline
@Serializable
public value class Permission(public val name: String)

public enum class ConnectionState {
    Disconnected,

    /** Reaching the device and looking for a direct path. */
    Connecting,

    /** An authenticated, direct session is open. */
    Connected,

    Paused,

    /** The last attempt failed; see [Device.lastError]. */
    Failed,
}

/** The route data takes. Null unless a session is open. */
public data class DataPath(
    val networkInterface: String,
    val kind: Kind,
    val roundTrip: Duration? = null,
    /** How the devices found each other, such as `lan` or `tailcat`. */
    val coordination: String? = null,
    /** What this device uses. The other one may use something else. */
    val medium: Medium? = null,
    /** Whether data goes over IPv6 rather than IPv4. */
    val ipv6: Boolean? = null,
) {
    public enum class Kind { DirectLan, DirectInternet, Usb, Simulated }
    public enum class Medium { WiFi, Mobile, Cable }
}

/** Totals for one connection, counted since it was set up. */
public data class ConnectionStatistics(
    val bytesSent: Long,
    val bytesReceived: Long,
    val packetsSent: Long,
    /** Of [packetsSent]. The other device counts its own, and lost packets are sent again. */
    val packetsLost: Long,
    val roundTrip: Duration? = null,
    /** Time spent agreeing with the other device on how to connect. */
    val negotiation: Duration? = null,
    /** Time spent finding a direct path. */
    val pathSearch: Duration? = null,
    /** Time spent on the encrypted handshake. */
    val handshake: Duration? = null,
)

/** A paired device and its current state. */
public data class Device(
    val id: DeviceId,
    val name: String,
    val platform: Platform,
    /** What this device lets the other one do. */
    val permissions: Set<Permission>,
    val state: ConnectionState = ConnectionState.Disconnected,
    val path: DataPath? = null,
    /** Services the other device offers. */
    val services: Set<String> = emptySet(),
    val lastError: RelayError? = null,
)

public enum class RelayError(public val message: String) {
    DeviceOffline("The device can't be reached."),
    CoordinationUnavailable("No way to reach the device worked."),
    AuthenticationFailed("The other device couldn't prove its identity."),
    IceNegotiationFailed("The devices couldn't negotiate a connection."),
    DirectPathUnavailable("The devices can't connect directly. Data stays on this device."),
    DisallowedPath("Only a relayed or VPN route was available, so nothing was sent."),
    NoPhysicalNetwork("This device has no Wi-Fi, mobile or wired network."),
    QuicHandshakeFailed("The secure connection couldn't be set up."),
    ProtocolIncompatible("The devices use incompatible versions of Relay."),
    Timeout("It took too long."),
    PermissionDenied("The other device doesn't allow this."),
    ServiceUnavailable("The other device doesn't offer this service."),
    NotPaired("The devices aren't paired."),
    InvitationInvalid("The invitation is invalid, used or expired."),
    PairingRejected("Pairing was declined on the other device."),
    ConnectionLost("The connection ended."),
    MalformedData("The other device sent invalid data."),
    NotRunning("Relay isn't running."),
    HandlerFailed("The other device failed to handle this."),
    Expired("It wasn't delivered in time."),
    TransferRejected("The other device declined the files."),
    TransferCancelled("The transfer was cancelled."),
    SourceChanged("A file changed or disappeared while it was being sent."),
    InsufficientStorage("There isn't enough free space on the receiving device."),
    IntegrityFailure("The received data didn't match what was sent."),
    Internal("Something went wrong inside Relay."),
    Unsupported("The other device's version of Relay doesn't support this."),
}

public class RelayException(
    public val error: RelayError,
    detail: String? = null,
    cause: Throwable? = null,
) : Exception(if (detail == null) error.message else "${error.message} ($detail)", cause)
