package np.com.manjultamrakar.relay

import np.com.manjultamrakar.relay.transport.RelayTransport

@DslMarker
public annotation class RelayDsl

public class RelayConfig internal constructor(builder: Builder) {
    /** Only instances with the same namespace can pair. Use your application ID. */
    public val namespace: String = builder.namespace
    public val deviceName: String = builder.name
    public val platform: Platform = builder.platform
    public val store: RelayStore = builder.store
    public val transport: RelayTransport = requireNotNull(builder.transport) { "choose a transport, for example direct { lan() }" }
    public val autoConnect: Boolean = builder.autoConnect
    public val defaultPermissions: Set<Permission> = builder.defaultPermissions.toSet()
    public val guestPermissions: Set<Permission> = builder.guestPermissions.toSet()
    public val approvePairing: suspend (PairingRequest) -> Boolean = builder.approvePairing
    public val diagnosticsCapacity: Int = builder.diagnosticsCapacity

    init {
        require(namespace.isNotBlank() && namespace.length <= 200) { "set a namespace" }
        require(deviceName.isNotBlank() && deviceName.length <= MAX_NAME) { "invalid device name" }
        require(diagnosticsCapacity in 1..100_000) { "invalid diagnosticsCapacity" }
    }

    @RelayDsl
    public class Builder internal constructor() {
        public var namespace: String = ""

        /** Where the identity and paired devices are kept. In memory by default. */
        public var store: RelayStore = InMemoryStore()
        public var transport: RelayTransport? = null

        /** Keeps trying to reach paired devices while Relay runs. */
        public var autoConnect: Boolean = true

        /** What newly paired devices may do here. Nothing unless set. */
        public var defaultPermissions: Set<Permission> = emptySet()

        /** What unpaired devices on the same network may do here while this device is visible. Nothing unless set. */
        public var guestPermissions: Set<Permission> = emptySet()

        /** Asked when a device presents a valid invitation. Show [PairingRequest.verificationCode]. */
        public var approvePairing: suspend (PairingRequest) -> Boolean = { true }

        /** How many trace events to keep. */
        public var diagnosticsCapacity: Int = 1000

        internal var name: String = defaultDeviceName().take(MAX_NAME)
        internal var platform: Platform = currentPlatform

        public fun device(block: DeviceBuilder.() -> Unit) {
            DeviceBuilder(this).block()
        }
    }

    @RelayDsl
    public class DeviceBuilder internal constructor(private val builder: Builder) {
        /** The name other devices see. */
        public var name: String by builder::name
        public var platform: Platform by builder::platform
    }

    internal companion object {
        const val MAX_NAME = 100
    }
}
