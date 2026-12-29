package np.com.manjultamrakar.relay.services

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import np.com.manjultamrakar.relay.DeviceId
import np.com.manjultamrakar.relay.Permission
import np.com.manjultamrakar.relay.Registration
import np.com.manjultamrakar.relay.Relay
import np.com.manjultamrakar.relay.RelayDsl
import np.com.manjultamrakar.relay.RelayError
import np.com.manjultamrakar.relay.RelayException
import np.com.manjultamrakar.relay.messaging.Message
import np.com.manjultamrakar.relay.messaging.Messaging
import np.com.manjultamrakar.relay.messaging.Receipt
import np.com.manjultamrakar.relay.messaging.messaging
import np.com.manjultamrakar.relay.rpc.Call
import np.com.manjultamrakar.relay.rpc.handle
import np.com.manjultamrakar.relay.rpc.request
import np.com.manjultamrakar.relay.streaming.DataStream
import np.com.manjultamrakar.relay.streaming.DatagramChannel
import np.com.manjultamrakar.relay.streaming.StreamOptions
import np.com.manjultamrakar.relay.streaming.datagrams
import np.com.manjultamrakar.relay.streaming.onDatagrams
import np.com.manjultamrakar.relay.streaming.onStream
import np.com.manjultamrakar.relay.streaming.stream

/** The default permission for the service [namespace]. */
public fun servicePermission(namespace: String): Permission = Permission("service:$namespace")

@RelayDsl
public class ServiceBuilder @PublishedApi internal constructor(
    @PublishedApi internal val relay: Relay,
    @PublishedApi internal val prefix: String,
    @PublishedApi internal val permission: Permission,
) {
    @PublishedApi
    internal val registrations: MutableList<Registration> = mutableListOf()

    /** Handles messages. Senders also need [Messaging.SEND]. */
    public inline fun <reified T> event(name: String, noinline handler: suspend (Message<T>) -> Unit) {
        registrations += relay.messaging.on(prefix + name, permission, handler)
    }

    public inline fun <reified Req, reified Res> request(name: String, noinline handler: suspend Call.(Req) -> Res) {
        registrations += relay.handle(prefix + name, permission, handler)
    }

    public inline fun <reified In, reified Out> stream(
        name: String,
        options: StreamOptions = StreamOptions(),
        noinline handler: suspend DataStream<In, Out>.() -> Unit,
    ) {
        registrations += relay.onStream(prefix + name, permission, options, handler)
    }

    public fun datagrams(name: String, handler: suspend DatagramChannel.() -> Unit) {
        registrations += relay.onDatagrams(prefix + name, permission, handler)
    }
}

/** Offers a service to paired devices. Register each supported version. Cancelling withdraws it. */
public fun Relay.registerService(
    namespace: String,
    version: Int = 1,
    permission: Permission = servicePermission(namespace),
    block: ServiceBuilder.() -> Unit,
): Registration {
    require(namespace.length in 1..100 && '/' !in namespace) { "invalid namespace" }
    require(version > 0) { "invalid version" }
    val builder = ServiceBuilder(this, prefix(namespace, version), permission)
    fun cancel() = builder.registrations.asReversed().forEach { it.cancel() }
    try {
        val claim = serve(marker(namespace, version), permission) {}
        builder.registrations += claim
        builder.block()
    } catch (e: Throwable) {
        cancel()
        throw e
    }
    return Registration(::cancel)
}

public class RemoteService @PublishedApi internal constructor(
    public val relay: Relay,
    public val device: DeviceId,
    public val namespace: String,
    public val version: Int,
) {
    @PublishedApi
    internal val prefix: String = prefix(namespace, version)

    public suspend inline fun <reified T> send(event: String, payload: T): Receipt = relay.messaging.send(device, prefix + event, payload)

    public suspend inline fun <reified Req, reified Res> request(
        name: String,
        body: Req,
        timeout: Duration = 15.seconds,
        idempotent: Boolean = false,
    ): Res = relay.request(device, prefix + name, body, timeout, idempotent)

    /** Calls a method that takes no argument. */
    public suspend inline fun <reified Res> request(name: String, timeout: Duration = 15.seconds): Res = relay.request(device, prefix + name, timeout)

    public suspend inline fun <reified In, reified Out, T> stream(
        name: String,
        options: StreamOptions = StreamOptions(),
        noinline block: suspend DataStream<In, Out>.() -> T,
    ): T = relay.stream(device, prefix + name, options, block)

    public suspend fun <T> datagrams(name: String, block: suspend DatagramChannel.() -> T): T = relay.datagrams(device, prefix + name, block)
}

/** Versions of [namespace] that [device] offers. Empty if never connected. */
public fun Relay.serviceVersions(device: DeviceId, namespace: String): Set<Int> {
    val start = marker(namespace, null)
    return devices.value.firstOrNull { it.id == device }?.services.orEmpty()
        .mapNotNullTo(mutableSetOf()) { if (it.startsWith(start)) it.removePrefix(start).toIntOrNull() else null }
}

/** Connects if needed and returns the highest of [versions] that [device] offers. */
public suspend fun Relay.service(device: DeviceId, namespace: String, versions: Set<Int> = setOf(1)): RemoteService {
    connect(device)
    val offered = serviceVersions(device, namespace)
    if (offered.isEmpty()) throw RelayException(RelayError.ServiceUnavailable)
    val version = offered.intersect(versions).maxOrNull()
        ?: throw RelayException(RelayError.ProtocolIncompatible, "the service has other versions")
    return RemoteService(this, device, namespace, version)
}

private fun prefix(namespace: String, version: Int) = "$namespace/$version/"

private fun marker(namespace: String, version: Int?) = "service:$namespace/${version ?: ""}"
