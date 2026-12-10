package com.realandriod.app.bridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** One wireless-debugging endpoint advertised by this phone's adbd. */
data class AdbEndpoint(val host: String, val port: Int) {
    override fun toString(): String = "$host:$port"
}

/**
 * Discovers this phone's own Android 11+ Wireless debugging endpoints with NsdManager.
 *
 * Wireless debugging starts two mDNS services:
 *  - `_adb-tls-pairing._tcp` while the "Pair device with pairing code" dialog is open,
 *  - `_adb-tls-connect._tcp` for the actual adbd transport.
 *
 * Because RealAndriod runs on the same phone, resolving either service gives us a loopback/LAN
 * address that adbd is already listening on, so no PC or second app is involved.
 */
object AdbMdns {

    private const val TAG = "RealAndriodMdns"

    const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
    const val CONNECT_SERVICE = "_adb-tls-connect._tcp"

    /**
     * Find the first advertised endpoint of [serviceType], or null after [timeoutMs].
     * Safe to call repeatedly; every call tears its discovery session down again.
     */
    suspend fun discover(
        context: Context,
        serviceType: String,
        timeoutMs: Long = 6_000L,
    ): AdbEndpoint? = withTimeoutOrNull(timeoutMs) {
        discoverInternal(context, serviceType)
    }

    private suspend fun discoverInternal(
        context: Context,
        serviceType: String,
    ): AdbEndpoint? = suspendCancellableCoroutine { continuation ->
        val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
        if (nsd == null) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }

        val finished = AtomicBoolean(false)
        var listenerRef: NsdManager.DiscoveryListener? = null
        fun finishDiscovery() {
            runCatching { listenerRef?.let(nsd::stopServiceDiscovery) }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                Log.d(TAG, "discovery started: $serviceType")
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (finished.get()) return
                runCatching {
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            Log.d(TAG, "resolve failed for ${info.serviceName}: $errorCode")
                        }

                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host?.hostAddress ?: return
                            if (!finished.compareAndSet(false, true)) return
                            finishDiscovery()
                            continuation.resume(AdbEndpoint(host, info.port))
                        }
                    })
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "start discovery failed: $errorCode")
                if (finished.compareAndSet(false, true)) {
                    continuation.resume(null)
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        listenerRef = discoveryListener

        try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (error: Throwable) {
            Log.w(TAG, "discoverServices threw", error)
            if (finished.compareAndSet(false, true)) continuation.resume(null)
            return@suspendCancellableCoroutine
        }

        continuation.invokeOnCancellation { finishDiscovery() }
    }
}
