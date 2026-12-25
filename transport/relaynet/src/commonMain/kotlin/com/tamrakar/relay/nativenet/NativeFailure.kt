package com.tamrakar.relay.nativenet

/** Why a native networking call failed. [value] matches `fail.Code` in the Go engine. */
public enum class NativeError(public val value: Int) {
    Internal(1),
    InvalidArgument(2),
    Cancelled(3),
    Timeout(4),
    CoordinationFailed(5),
    AuthenticationFailed(6),
    IceFailed(7),
    DirectPathUnavailable(8),
    DisallowedPath(9),
    QuicHandshakeFailed(10),
    ProtocolIncompatible(11),
    Closed(12),
    NoPhysicalInterface(13),
    ;

    public companion object {
        public fun of(value: Int): NativeError = entries.firstOrNull { it.value == value } ?: Internal
    }
}

public class NativeException(public val error: NativeError) : Exception("native networking failed: $error")

/** Progress of a session. [value] matches `stateCodes` in the bindings. */
public enum class NativeSessionState(public val value: Int) {
    Coordinating(1),
    Gathering(2),
    Checking(3),
    Establishing(4),
    Connected(5),
    Paused(6),
    Closed(7),
}
