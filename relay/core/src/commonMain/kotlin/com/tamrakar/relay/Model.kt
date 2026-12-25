package com.tamrakar.relay

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/** Identifies a device by its public key, never by its network address. */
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

/**
 * Something a paired device may do to this one. SDK modules define their own,
 * and applications can add more.
 */
@JvmInline
@Serializable
public value class Permission(public val name: String)

public enum class ConnectionState {
    /** Not connected, and not trying to be. */
    Disconnected,

    /** Reaching the device and looking for a direct path. */
    Connecting,

    /** An authenticated, direct session is open. */
    Connected,

    /** The path stopped answering. Data waits on this device. */
    Paused,

    /** The last attempt failed; see [Device.lastError]. */
    Failed,
}

/** The verified route that data takes. It's absent unless a session is open. */
public data class DataPath(
    /** Network interface in use, such as `en0`. */
    val networkInterface: String,
    val kind: Kind,
    val roundTrip: Duration? = null,
    /** How the devices found each other, such as `lan` or `tailcat`. */
    val coordination: String? = null,
) {
    public enum class Kind { DirectLan, DirectInternet, Usb, Simulated }
}

/** A paired device and what's known about it now. */
public data class Device(
    val id: DeviceId,
    val name: String,
    val platform: Platform,
    /** What this device lets the other one do. */
    val permissions: Set<Permission>,
    val state: ConnectionState = ConnectionState.Disconnected,
    val path: DataPath? = null,
    /** Services the other device offers, kept up to date while connected. */
    val services: Set<String> = emptySet(),
    val lastError: RelayError? = null,
)

/** Stable reasons for failure. */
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
}

public class RelayException(
    public val error: RelayError,
    detail: String? = null,
    cause: Throwable? = null,
) : Exception(if (detail == null) error.message else "${error.message} ($detail)", cause)
