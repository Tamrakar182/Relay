package com.tamrakar.relay

import com.tamrakar.relay.protocol.Wire
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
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

/** A device that presented a valid invitation, or that asks to pair from nearby. */
public data class PairingRequest(
    val id: DeviceId,
    val name: String,
    val platform: Platform,
    /** Both devices show the same six digits. */
    val verificationCode: String,
)

/** A device on this network that takes pairing requests now. Its name is its own claim. */
public data class NearbyDevice(val id: DeviceId, val name: String, val platform: Platform)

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
    private val approver = MutableStateFlow<(suspend (PairingRequest) -> Boolean)?>(null)
    private val asking = Mutex()

    internal val isVisible: Boolean get() = approver.value != null
    private val _strangers = MutableStateFlow(false)

    /** Whether unknown devices may connect. Set at once, since one may dial as soon as it has an invitation. */
    internal val strangers: StateFlow<Boolean> = _strangers.asStateFlow()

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
        approver.value = null
        open.value = emptyList()
        refresh()
    }

    private fun refresh() {
        // Loop so that the newest state wins when changes race.
        do {
            val invited = open.value.isNotEmpty()
            val visible = isVisible
            _isOpen.value = invited
            _strangers.value = invited || visible
        } while (invited != open.value.isNotEmpty() || visible != isVisible)
    }

    /** Uses up the invitation that [secret] belongs to. */
    internal fun redeem(secret: ByteArray): Boolean {
        fun matches(o: Open) = constantTimeEquals(o.invitation.secret, secret)
        val before = open.getAndUpdate { list -> list.filterNot(::matches) }
        refresh()
        return before.any { matches(it) && !it.deadline.hasPassedNow() }
    }

    /**
     * Lets devices on this network see this one's name and ask to pair, until
     * cancelled. There's no invitation to prove who asks, so [approve] must
     * have a person compare the code on both devices. A later call takes over.
     */
    public suspend fun beVisible(approve: suspend (PairingRequest) -> Boolean) {
        relay.running()
        approver.value = approve
        refresh()
        try {
            awaitCancellation()
        } finally {
            approver.compareAndSet(approve, null)
            refresh()
        }
    }

    /** Runs [block] with the way to ask a person, unless one is being asked already. */
    internal suspend fun <T> asking(block: suspend (approve: suspend (PairingRequest) -> Boolean) -> T): T? {
        val approve = approver.value ?: return null
        if (!asking.tryLock()) return null
        return try {
            block(approve)
        } finally {
            asking.unlock()
        }
    }

    /**
     * Unpaired devices on this network that are visible. Looks for as long as
     * it's collected.
     */
    public fun nearby(): Flow<List<NearbyDevice>> = channelFlow {
        val found = MutableStateFlow<Map<DeviceId, NearbyDevice>>(emptyMap())
        launch { found.collect { m -> send(m.values.sortedWith(compareBy({ it.name.lowercase() }, { it.id.value }))) } }
        val asked = HashSet<DeviceId>()
        relay.running().active.nearby.collect { ids ->
            for (id in ids) if (asked.size < MAX_NEARBY && asked.add(id)) launch {
                while (true) {
                    val d = relay.look(id)
                    found.update { if (d == null) it - id else it + (id to d) }
                    delay(if (d == null) 3.seconds else 8.seconds)
                }
            }
        }
    }.distinctUntilChanged()

    /**
     * Pairs with a device from [nearby]. Both people must compare the code:
     * [confirm] asks the one here, and nothing is saved unless both agree.
     */
    public suspend fun pairNearby(device: DeviceId, confirm: suspend (PairingRequest) -> Boolean): PairingResult =
        relay.pairWithNearby(device, confirm)

    /** Pairs with the device that made the invitation. */
    public suspend fun accept(invitation: Invitation): PairingResult = accept(invitation.code)

    /**
     * Pairs using an invitation's code. The other device may ask a person to
     * compare digits first, so show what [onWaiting] gets: that device's name
     * and the verification code.
     */
    public suspend fun accept(code: String, onWaiting: (name: String, verificationCode: String) -> Unit = { _, _ -> }): PairingResult {
        val body = parse(code)
        if (Clock.System.now().epochSeconds > body.expiresAt + CLOCK_SLACK.inWholeSeconds) {
            throw RelayException(RelayError.InvitationInvalid, "expired")
        }
        return relay.pairWith(DeviceId(body.device), body.secret, body.hints, onWaiting)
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
        private const val MAX_NEARBY = 32
        const val PREFIX = "relay://pair/"
        val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

        // The inviter enforces expiry with its own clock. This only avoids a
        // pointless attempt, so allow for clocks that disagree.
        val CLOCK_SLACK = 5.minutes

        /**
         * Binds the dialer to its nonce before it sees the other one. Without
         * this, someone in between could try nonces until both codes match.
         */
        fun commitment(dialer: DeviceId, other: DeviceId, nonce: ByteArray): ByteArray =
            sha256("relay-nearby-v1\n${dialer.value}\n${other.value}\n".encodeToByteArray(), nonce)

        fun verificationCode(a: DeviceId, b: DeviceId, secret: ByteArray): String {
            val (x, y) = listOf(a.value, b.value).sorted()
            val h = sha256("relay-pair-v1\n$x\n$y\n".encodeToByteArray(), secret)
            var n = 0L
            for (i in 0 until 7) n = (n shl 8) or (h[i].toLong() and 0xff)
            return (n % 1_000_000).toString().padStart(6, '0')
        }
    }
}
