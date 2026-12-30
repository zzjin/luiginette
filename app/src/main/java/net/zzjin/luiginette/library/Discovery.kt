// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.DiscoveryRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.InetAddress
import java.util.UUID
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val SERVICE_TYPE = "_rfb._tcp"
private const val MAX_SERVICES = 32
private const val MAX_SERVICE_RETRIES = 3
private const val SERVICE_RETRY_BASE_MS = 250L

/** NSD hostnames may already end in `.local` or in the trailing DNS root dot. */
internal fun normalizeMdnsHostname(raw: String?): String? {
    val trimmed = raw?.trim()?.trimEnd('.') ?: return null
    if (trimmed.isEmpty()) return null
    if (trimmed.endsWith(".local", ignoreCase = true)) return trimmed
    return "$trimmed.local"
}

internal fun Context.hasLocalAccess(): Boolean = Build.VERSION.SDK_INT < 37 ||
    checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

/** Two links can advertise the same instance. Neither a name nor a network is proof of identity. */
internal data class Instance(val name: String, val network: Network?) {
    val id: String = UUID.nameUUIDFromBytes("$network\u0000$name".toByteArray()).toString()
}

internal data class Service(
    val instance: Instance,
    val hostname: String?,
    val addresses: List<String>,
    val port: Int,
) {
    val computer = Computer(instance.id, instance.name, addresses.first(), port, network = instance.network)

    fun matches(target: Computer): Boolean = target.port == port &&
        (addresses.any { it.equals(target.host, ignoreCase = true) } ||
            hostname?.equals(target.host.removeSuffix("."), ignoreCase = true) == true)
}

internal enum class DiscoveryFailure { Denied, Unavailable }

internal data class NetworkState(
    val available: Boolean = false,
    val services: List<Service> = emptyList(),
    val failure: DiscoveryFailure? = null,
)

/** One foreground browse. All callbacks and teardown run on the main looper. */
internal class Discovery(
    private val context: Context,
    private val onChange: (NetworkState) -> Unit,
) : AutoCloseable {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networks = mutableSetOf<Network>()
    private val services = mutableMapOf<Instance, Service>()
    private val trackers = mutableMapOf<Instance, Tracker>()
    private val retryHandler = Handler(Looper.getMainLooper())
    private val pendingRetries = mutableMapOf<Instance, Runnable>()
    private val retryAttempts = mutableMapOf<Instance, Int>()
    private var combined: Tracker? = null
    private var failure: DiscoveryFailure? = null
    private var closed = false

    private val link = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networks.add(network)
            publish()
        }

        override fun onLost(network: Network) {
            networks.remove(network)
            services.keys.removeAll { it.network == network }
            pendingRetries.keys.filter { it.network == network }.forEach(::cancelRetry)
            publish()
        }
    }

    fun start() {
        try {
            val request = NetworkRequest.Builder().clearCapabilities()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_USB)
                .build()
            connectivity?.registerNetworkCallback(request, link, Handler(Looper.getMainLooper()))
            if (nsd == null) {
                fail()
            } else if (Build.VERSION.SDK_INT >= 37) {
                val flags = if (context.hasLocalAccess()) DiscoveryRequest.FLAG_NO_PICKER
                    else DiscoveryRequest.FLAG_USER_APPROVED_ONLY
                val browse = DiscoveryRequest.Builder(SERVICE_TYPE).setFlags(flags).build()
                val tracker = Tracker(null)
                combined = tracker
                nsd.registerServiceInfoCallback(browse, context.mainExecutor, tracker)
            } else {
                nsd.discoverServices(
                    SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, null as Network?, context.mainExecutor, listener,
                )
            }
        } catch (error: RuntimeException) {
            fail(error is SecurityException)
        }
    }

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = fail()
        override fun onStartDiscoveryFailed(type: String, code: Int) = fail()
        override fun onStopDiscoveryFailed(type: String, code: Int) = fail()

        override fun onServiceFound(info: NsdServiceInfo) {
            if (closed || trackers.size >= MAX_SERVICES) return
            val key = info.instance() ?: return
            if (key in trackers || key in pendingRetries) return
            registerService(info, key)
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            val key = info.instance() ?: return
            cancelRetry(key)
            trackers.remove(key)?.let { unregister(it) }
            services.remove(key)
            publish()
        }
    }

    private fun registerService(info: NsdServiceInfo, key: Instance) {
        if (closed || key in trackers) return
        if (trackers.size >= MAX_SERVICES) {
            retryAttempts.remove(key)
            return
        }
        val tracker = Tracker(key, info)
        trackers[key] = tracker
        try {
            nsd?.registerServiceInfoCallback(info, context.mainExecutor, tracker)
        } catch (error: RuntimeException) {
            trackers.remove(key)
            if (error is SecurityException) fail(true) else scheduleRetry(info, key)
        }
    }

    /** A single failing advertisement must not poison discovery for every other Mac on the link. */
    private fun scheduleRetry(info: NsdServiceInfo, key: Instance) {
        if (closed) return
        val attempt = (retryAttempts[key] ?: 0) + 1
        if (attempt > MAX_SERVICE_RETRIES) {
            retryAttempts.remove(key)
            return
        }
        retryAttempts[key] = attempt
        val runnable = Runnable {
            pendingRetries.remove(key)
            if (!closed) registerService(info, key)
        }
        pendingRetries.remove(key)?.let { retryHandler.removeCallbacks(it) }
        pendingRetries[key] = runnable
        retryHandler.postDelayed(runnable, SERVICE_RETRY_BASE_MS shl (attempt - 1))
    }

    private fun cancelRetry(key: Instance) {
        pendingRetries.remove(key)?.let { retryHandler.removeCallbacks(it) }
        retryAttempts.remove(key)
    }

    private inner class Tracker(val key: Instance?, private val info: NsdServiceInfo? = null) : NsdManager.ServiceInfoCallback {
        // A delayed update for an earlier advertisement must not resurrect a lost service.
        private fun active() = !closed && (if (key == null) combined === this else trackers[key] === this)

        override fun onServiceInfoCallbackRegistrationFailed(code: Int) {
            if (!active()) return
            if (key == null) {
                combined = null
                fail(Build.VERSION.SDK_INT >= 37 && code == NsdManager.FAILURE_PERMISSION_DENIED)
                return
            }
            trackers.remove(key)
            if (Build.VERSION.SDK_INT >= 37 && code == NsdManager.FAILURE_PERMISSION_DENIED) {
                cancelRetry(key)
                fail(true)
            } else {
                info?.let { scheduleRetry(it, key) }
            }
        }

        override fun onServiceInfoCallbackUnregistered() {
            // Unregistering one stale service is normal teardown; it must not fail all discovery.
        }

        override fun onServiceLost() {
            if (!active()) return
            services.remove(key)
            publish()
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            if (!active()) return
            services.remove(key ?: info.instance() ?: return)
            publish()
        }

        override fun onServiceUpdated(info: NsdServiceInfo) {
            if (!active()) return
            val instance = key ?: info.instance() ?: return
            retryAttempts.remove(instance)
            if (services.size >= MAX_SERVICES && instance !in services) return
            val addresses = info.hostAddresses.asSequence()
                .filterNot { it.isAnyLocalAddress || it.isLoopbackAddress || it.isMulticastAddress }
                .sortedBy { if (it is Inet4Address) 0 else if (it.isLinkLocalAddress) 2 else 1 }
                .mapNotNull { it.hostAddress }
                .distinct().toList()
            if (addresses.isEmpty() || info.port !in 1..65535) {
                services.remove(instance)
            } else {
                services[instance] = Service(instance, normalizeMdnsHostname(info.hostname), addresses, info.port)
            }
            publish()
        }
    }

    private fun fail(denied: Boolean = false) {
        failure = if (denied) DiscoveryFailure.Denied else DiscoveryFailure.Unavailable
        publish()
    }

    private fun publish() {
        if (!closed) onChange(NetworkState(networks.isNotEmpty() || services.isNotEmpty(),
            services.values.sortedBy { it.instance.name.lowercase() }, failure))
    }

    private fun unregister(tracker: Tracker) {
        runCatching { nsd?.unregisterServiceInfoCallback(tracker) }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { connectivity?.unregisterNetworkCallback(link) }
        if (Build.VERSION.SDK_INT < 37) runCatching { nsd?.stopServiceDiscovery(listener) }
        combined?.let { unregister(it) }
        trackers.values.forEach { unregister(it) }
        trackers.clear()
        pendingRetries.values.forEach { retryHandler.removeCallbacks(it) }
        pendingRetries.clear()
        retryAttempts.clear()
    }
}

private fun NsdServiceInfo.instance() = serviceName?.takeIf { it.isNotBlank() }?.let { Instance(it, network) }

/** A picker ends on either selection or cancellation. Cancellation never starts a permission request. */
internal class ServicePicker(
    private val context: Context,
    private val done: (Instance?, Boolean) -> Unit,
) : NsdManager.DiscoveryListener {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var finished = false

    fun show() {
        if (Build.VERSION.SDK_INT < 37 || nsd == null) return finish(failed = true)
        try {
            val request = DiscoveryRequest.Builder(SERVICE_TYPE).setFlags(DiscoveryRequest.FLAG_SHOW_PICKER).build()
            nsd.discoverServices(request, context.mainExecutor, this)
        } catch (_: RuntimeException) {
            finish(failed = true)
        }
    }

    fun cancel() {
        finished = true
        runCatching { nsd?.stopServiceDiscovery(this) }
    }

    private fun finish(instance: Instance? = null, failed: Boolean = false) {
        if (finished) return
        finished = true
        done(instance, failed)
    }

    override fun onServiceFound(info: NsdServiceInfo) = finish(info.instance())
    override fun onServiceLost(info: NsdServiceInfo) = Unit
    override fun onDiscoveryStarted(type: String) = Unit
    override fun onDiscoveryStopped(type: String) = finish()
    override fun onStartDiscoveryFailed(type: String, code: Int) = finish(failed = true)
    override fun onStopDiscoveryFailed(type: String, code: Int) = finish(failed = true)
}

internal suspend fun Context.mayResolve(instance: String): Boolean {
    if (Build.VERSION.SDK_INT < 37 || hasLocalAccess()) return true
    val manager = getSystemService(NsdManager::class.java) ?: return false
    return suspendCancellableCoroutine { continuation ->
        manager.checkPermissionForService(instance, SERVICE_TYPE, mainExecutor) { result ->
            continuation.resume(result == NsdManager.SERVICE_PERMISSION_GRANTED)
        }
    }
}

/** Called off the main thread, before requesting broad access for a manually entered host. */
internal fun isLocalHost(host: String): Boolean {
    if (host.removeSuffix(".").endsWith(".local", ignoreCase = true)) return true
    return InetAddress.getAllByName(host).any {
        it.isSiteLocalAddress || it.isLinkLocalAddress ||
            (it.address.size == 16 && it.address[0].toInt() and 0xfe == 0xfc)
    }
}
