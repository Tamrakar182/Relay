package com.tamrakar.relay

import com.tamrakar.relay.protocol.Wire
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Lets one device pair, once. Show [code] as a QR code or send it privately. */
public class Invitation internal constructor(
    /** Secret until used or expired. */
    public val code: String,
    public val expiresAt: Instant,
    internal val secret: ByteArray,
) {
    override fun toString(): String = "Invitation(expiresAt=$expiresAt)" // never the code
}

/** A device that presented a valid invitation. */
public data class PairingRequest(
    val id: DeviceId,
    val name: String,
    val platform: Platform,
    /** Both devices show the same six digits. */
    val verificationCode: String,
)

public class PairingResult(public val device: DeviceId, public val name: String, public val verificationCode: String)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class InvitationBody(
    @ProtoNumber(1) val version: Int = 0,
    @ProtoNumber(2) val device: String = "",
    @ProtoNumber(3) val name: String = "",
    @ProtoNumber(4) val secret: ByteArray = ByteArray(0),
    @ProtoNumber(5) val expiresAt: Long = 0,
    @ProtoNumber(6) val hints: List<String> = emptyList(),
)

public class Pairing internal constructor(private val relay: Relay) {
    private class Open(val invitation: Invitation, val deadline: TimeMark)

    private val open = MutableStateFlow<List<Open>>(emptyList())
    private val _isOpen = MutableStateFlow(false)

    /** True while unknown devices can present an invitation. */
    public val isOpen: StateFlow<Boolean> = _isOpen.asStateFlow()

    public suspend fun createInvite(expiresIn: Duration = 5.minutes): Invitation {
        require(expiresIn >= 1.seconds && expiresIn <= 24.hours) { "expiresIn must be between a second and a day" }
        val running = relay.running()
        val expires = Clock.System.now() + expiresIn
        val secret = secureRandomBytes(16)
        val body = InvitationBody(1, running.active.deviceId.value, relay.config.deviceName, secret, expires.epochSeconds, running.active.hints())
        val invitation = Invitation(PREFIX + base64.encode(Wire.encode(body)), expires, secret)
        val entry = Open(invitation, TimeSource.Monotonic.markNow() + expiresIn)
        open.update { it + entry }
        refresh()
        running.scope.launch {
            delay(expiresIn)
            revoke(invitation)
        }
        return invitation
    }

    public fun revoke(invitation: Invitation) {
        open.update { list -> list.filter { it.invitation !== invitation } }
        refresh()
    }

    internal fun revokeAll() {
        open.value = emptyList()
        refresh()
    }

    private fun refresh() {
        _isOpen.value = open.value.isNotEmpty()
    }

    /** Uses up the invitation that [secret] belongs to. */
    internal fun redeem(secret: ByteArray): Boolean {
        fun matches(o: Open) = constantTimeEquals(o.invitation.secret, secret)
        val before = open.getAndUpdate { list -> list.filterNot(::matches) }
        refresh()
        return before.any { matches(it) && !it.deadline.hasPassedNow() }
    }

    /** Pairs with the device that made the invitation. */
    public suspend fun accept(invitation: Invitation): PairingResult = accept(invitation.code)

    public suspend fun accept(code: String): PairingResult {
        val body = parse(code)
        if (Clock.System.now().epochSeconds > body.expiresAt + CLOCK_SLACK.inWholeSeconds) {
            throw RelayException(RelayError.InvitationInvalid, "expired")
        }
        return relay.pairWith(DeviceId(body.device), body.secret, body.hints)
    }

    private fun parse(code: String): InvitationBody = try {
        val text = code.trim()
        require(text.startsWith(PREFIX) && text.length < 8192)
        Wire.decode<InvitationBody>(base64.decode(text.removePrefix(PREFIX))).also {
            require(it.version == 1 && it.secret.size == 16 && it.device.isNotEmpty())
        }
    } catch (e: IllegalArgumentException) {
        throw RelayException(RelayError.InvitationInvalid, cause = e)
    } catch (e: RelayException) {
        throw RelayException(RelayError.InvitationInvalid, cause = e)
    }

    internal companion object {
        const val PREFIX = "relay://pair/"
        val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

        // The inviter enforces expiry with its own clock. This only avoids a
        // pointless attempt, so allow for clocks that disagree.
        val CLOCK_SLACK = 5.minutes

        fun verificationCode(a: DeviceId, b: DeviceId, secret: ByteArray): String {
            val (x, y) = listOf(a.value, b.value).sorted()
            val h = sha256("relay-pair-v1\n$x\n$y\n".encodeToByteArray(), secret)
            var n = 0L
            for (i in 0 until 7) n = (n shl 8) or (h[i].toLong() and 0xff)
            return (n % 1_000_000).toString().padStart(6, '0')
        }
    }
}
