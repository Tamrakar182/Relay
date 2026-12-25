package com.tamrakar.relay.services

import com.tamrakar.relay.DeviceId
import com.tamrakar.relay.Permission
import com.tamrakar.relay.Registration
import com.tamrakar.relay.Relay
import com.tamrakar.relay.RelayDsl
import com.tamrakar.relay.RelayError
import com.tamrakar.relay.RelayException
import com.tamrakar.relay.messaging.Message
import com.tamrakar.relay.messaging.Messaging
import com.tamrakar.relay.messaging.Receipt
import com.tamrakar.relay.messaging.messaging
import com.tamrakar.relay.rpc.Call
import com.tamrakar.relay.rpc.handle
import com.tamrakar.relay.rpc.request
import com.tamrakar.relay.streaming.DataStream
import com.tamrakar.relay.streaming.StreamOptions
import com.tamrakar.relay.streaming.onStream
import com.tamrakar.relay.streaming.stream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What a device needs to use the service [namespace], unless it names another permission. */
public fun servicePermission(namespace: String): Permission = Permission("service:$namespace")

/** Collects a service's handlers. Names are relative to the service, so two services can't clash. */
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

    /** Answers calls. */
    public inline fun <reified Req, reified Res> request(name: String, noinline handler: suspend Call.(Req) -> Res) {
        registrations += relay.handle(prefix + name, permission, handler)
    }

    /** Accepts streams. */
    public inline fun <reified In, reified Out> stream(
        name: String,
        options: StreamOptions = StreamOptions(),
        noinline handler: suspend DataStream<In, Out>.() -> Unit,
    ) {
        registrations += relay.onStream(prefix + name, permission, options, handler)
    }
}

/**
 * Offers a service to paired devices that hold [permission], and tells them
 * about it. To support several versions at once, register each. Cancelling the
 * result withdraws the service and ends its streams.
 */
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
        // Fails if this version is already registered.
        val claim = serve(marker(namespace, version), permission) {}
        builder.registrations += claim
        builder.block()
    } catch (e: Throwable) {
        cancel()
        throw e
    }
    return Registration(::cancel)
}

/** A service on another device, at a version both sides know. */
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
}

/** Versions of [namespace] that [device] offers. Empty while it has never been connected. */
public fun Relay.serviceVersions(device: DeviceId, namespace: String): Set<Int> {
    val start = marker(namespace, null)
    return devices.value.firstOrNull { it.id == device }?.services.orEmpty()
        .mapNotNullTo(mutableSetOf()) { if (it.startsWith(start)) it.removePrefix(start).toIntOrNull() else null }
}

/**
 * Connects if needed, and returns [namespace] on [device] at the highest of
 * [versions] that it offers. Fails with [RelayError.ServiceUnavailable] if it
 * doesn't offer the service, and [RelayError.ProtocolIncompatible] if it offers
 * only other versions.
 */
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
