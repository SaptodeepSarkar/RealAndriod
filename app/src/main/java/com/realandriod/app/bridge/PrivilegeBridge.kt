package com.realandriod.app.bridge

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class BridgeState {
    IDLE,
    DISCOVERING,
    NEEDS_PAIRING,
    PAIRING,
    CONNECTING,
    READY,
    ERROR,
}

data class BridgeStatus(
    val state: BridgeState = BridgeState.IDLE,
    val message: String = "Not connected",
    val endpoint: AdbEndpoint? = null,
) {
    val isBusy: Boolean
        get() = state == BridgeState.DISCOVERING ||
            state == BridgeState.PAIRING ||
            state == BridgeState.CONNECTING
}

/**
 * RealAndriod's built-in shell bridge.
 *
 * This is the piece that used to be delegated to the separate Shizuku app. Instead of binding
 * to Shizuku's user service, RealAndriod speaks the ADB wire protocol to *this same phone's*
 * adbd over the Android 11+ Wireless debugging transport (using the Kadb library). We own the
 * whole lifecycle: discover, pair, connect, execute, disconnect.
 *
 * Wireless debugging has to be switched on once in Developer options. That is the same
 * one-time user action Shizuku required, but there is no second APK to install, start or keep
 * alive.
 */
object PrivilegeBridge {

    private const val TAG = "RealAndriodBridge"
    private const val PREFS = "realandriod_bridge"
    private const val KEY_CERT = "adb_certificate"
    private const val KEY_PRIVATE = "adb_private_key"
    private const val KEY_HOST = "last_host"
    private const val KEY_PORT = "last_port"
    private const val KEY_KEEP_ALIVE = "keep_alive"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(BridgeStatus())
    val status: StateFlow<BridgeStatus> = _status.asStateFlow()

    private lateinit var prefs: SharedPreferences
    @Volatile private var client: Kadb? = null
    @Volatile private var initialized = false
    @Volatile private var identityReady = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            BridgeContext.context = app
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            initialized = true
        }
    }

    fun isReady(): Boolean = runCatching { client?.connectionCheck() == true }.getOrDefault(false)

    /**
     * Whether the bridge should stay connected once the app is closed. Enabled automatically on
     * the first successful connection; the keep-alive service owns reconnection from then on.
     */
    fun isKeepAliveEnabled(): Boolean =
        initialized && prefs.getBoolean(KEY_KEEP_ALIVE, false)

    fun setKeepAlive(enabled: Boolean) {
        if (!initialized) return
        prefs.edit().putBoolean(KEY_KEEP_ALIVE, enabled).apply()
    }

    /** Start (or resume) the bridge. Safe to call on every screen resume. */
    fun start() {
        if (!initialized) return
        if (_status.value.state == BridgeState.READY && client != null) {
            // Already connected from a previous session: adopt it into the persistent service.
            setKeepAlive(true)
            BridgeKeepAliveService.start(appContext())
            return
        }
        if (isKeepAliveEnabled()) BridgeKeepAliveService.start(appContext())
        if (_status.value.isBusy) return
        scope.launch { connectInternal() }
    }

    /**
     * Ensures a live transport, rediscovering the Wireless debugging port if needed. Called by
     * [BridgeKeepAliveService]; returns true when the shell is usable.
     */
    suspend fun ensureConnected(): Boolean {
        if (!initialized) return false
        if (isReady()) return true
        connectInternal()
        return isReady()
    }

    fun stop() {
        runCatching { client?.close() }
        client = null
        _status.value = BridgeStatus(BridgeState.IDLE, "Disconnected")
    }

    /**
     * Explicit user disconnect: stops the transport *and* disables keep-alive, so the background
     * service does not immediately undo it.
     */
    fun disconnect(context: Context) {
        setKeepAlive(false)
        BridgeKeepAliveService.stop(context)
        stop()
    }

    /**
     * Pair with the phone's Wireless debugging pairing service and then open the transport.
     * If [pairingEndpoint] is null we discover `_adb-tls-pairing._tcp` over mDNS.
     */
    fun pair(pairingCode: String, pairingEndpoint: AdbEndpoint? = null) {
        if (!initialized) return
        scope.launch { pairInternal(pairingCode.trim(), pairingEndpoint) }
    }

    /** Reconnect using the saved key, discovering the current connect port over mDNS. */
    fun reconnect() {
        if (!initialized) return
        scope.launch { connectInternal() }
    }

    private suspend fun pairInternal(code: String, endpoint: AdbEndpoint?) {
        ensureIdentity()
        _status.value = BridgeStatus(BridgeState.PAIRING, "Pairing…", endpoint)
        val pairing = endpoint ?: AdbMdns.discover(
            context = appContext(),
            serviceType = AdbMdns.PAIRING_SERVICE,
            timeoutMs = 10_000L,
        )
        if (pairing == null) {
            _status.value = BridgeStatus(
                BridgeState.ERROR,
                "No pairing service found. Open Settings → Wireless debugging → Pair device with pairing code and try again.",
            )
            return
        }
        if (code.isBlank()) {
            _status.value = BridgeStatus(
                BridgeState.ERROR,
                "Enter the 6-digit pairing code shown on the Wireless debugging screen.",
                pairing,
            )
            return
        }
        val paired = runCatching {
            withTimeoutOrNull(20_000L) {
                Kadb.pair(pairing.host, pairing.port, code)
            }
        }.getOrElse { error ->
            _status.value = BridgeStatus(BridgeState.ERROR, "Pairing failed: ${error.message}")
            return
        }
        if (paired == null) {
            _status.value = BridgeStatus(BridgeState.ERROR, "Pairing timed out.")
            return
        }
        Log.i(TAG, "paired with $pairing")
        connectInternal()
    }

    private suspend fun connectInternal() {
        if (!initialized) return
        ensureIdentity()
        client?.let { existing ->
            if (existing.connectionCheck()) {
                markReady(_status.value.endpoint)
                return
            }
        }

        _status.value = BridgeStatus(BridgeState.DISCOVERING, "Finding Wireless debugging…")
        val discovered = AdbMdns.discover(
            context = appContext(),
            serviceType = AdbMdns.CONNECT_SERVICE,
            timeoutMs = 8_000L,
        )
        val endpoint = discovered ?: savedEndpoint()

        if (endpoint == null) {
            _status.value = BridgeStatus(
                BridgeState.NEEDS_PAIRING,
                "Wireless debugging is off, or this phone has not been paired yet.",
            )
            return
        }

        _status.value = BridgeStatus(BridgeState.CONNECTING, "Connecting to $endpoint…", endpoint)
        val connected = runCatching {
            withTimeoutOrNull(15_000L) {
                val candidate = Kadb.create(
                    endpoint.host,
                    endpoint.port,
                    connectTimeout = 5_000,
                    socketTimeout = 15_000,
                )
                val response = withContext(Dispatchers.IO) { candidate.shell("id -u") }
                if (response.exitCode == 0 && response.allOutput.trim().isNotEmpty()) {
                    candidate
                } else {
                    candidate.close()
                    null
                }
            }
        }.getOrNull()

        if (connected == null) {
            _status.value = BridgeStatus(
                BridgeState.NEEDS_PAIRING,
                "Could not open the ADB transport. Pair again, or toggle Wireless debugging.",
                endpoint,
            )
            return
        }

        runCatching { client?.close() }
        client = connected
        persistEndpoint(endpoint)
        markReady(endpoint)
    }

    /**
     * Publishes READY, persists the keep-alive opt-in and makes sure the foreground service that
     * owns reconnection is running. Paired once → stays connected across app exits and reboots.
     */
    private fun markReady(endpoint: AdbEndpoint?) {
        _status.value = BridgeStatus(BridgeState.READY, "Connected as shell", endpoint)
        setKeepAlive(true)
        BridgeKeepAliveService.start(appContext())
    }

    /** Run one shell command and return stdout+stderr. Fails on a non-zero exit code. */
    suspend fun shell(command: String): Result<String> = withContext(Dispatchers.IO) {
        val active = client
            ?: return@withContext Result.failure(
                IllegalStateException("Shell bridge is not connected."),
            )
        runCatching {
            val response = active.shell(command)
            if (response.exitCode != 0) {
                throw IllegalStateException(
                    "`$command` failed (exit ${response.exitCode}): " +
                        response.allOutput.trim().ifBlank { "no output" },
                )
            }
            response.allOutput
        }.onFailure { error ->
            if (!active.connectionCheck()) {
                client = null
                _status.value = BridgeStatus(BridgeState.NEEDS_PAIRING, "Transport closed.")
            }
            Log.w(TAG, "shell failed: $command", error)
        }
    }

    suspend fun launchOnDisplay(displayId: Int, flattenedComponent: String): Result<Unit> =
        shell("am start --display $displayId -n $flattenedComponent").map { }

    suspend fun tapOnDisplay(displayId: Int, x: Int, y: Int): Result<Unit> =
        shell("input -d $displayId tap $x $y").map { }

    fun savedEndpoint(): AdbEndpoint? {
        if (!initialized) return null
        val host = prefs.getString(KEY_HOST, null) ?: return null
        val port = prefs.getInt(KEY_PORT, 0)
        return if (port > 0) AdbEndpoint(host, port) else null
    }

    private fun persistEndpoint(endpoint: AdbEndpoint) {
        prefs.edit()
            .putString(KEY_HOST, endpoint.host)
            .putInt(KEY_PORT, endpoint.port)
            .apply()
    }

    private fun appContext(): Context = BridgeContext.context
        ?: throw IllegalStateException("PrivilegeBridge.init() was not called")

    /**
     * The ADB host identity is what makes pairing survive app restarts. Persist the RSA
     * certificate + private key in SharedPreferences (the same way adb keeps ~/.android/adbkey).
     */
    private fun ensureIdentity() {
        if (identityReady) return
        synchronized(this) {
            if (identityReady) return
            val savedCert = prefs.getString(KEY_CERT, null)
                ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
            val savedKey = prefs.getString(KEY_PRIVATE, null)
                ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
            if (savedCert != null && savedKey != null &&
                savedCert.isNotEmpty() && savedKey.isNotEmpty()
            ) {
                val restored = runCatching { KadbCert.set(savedCert, savedKey) }.isSuccess
                if (restored) {
                    identityReady = true
                    return
                }
            }
            val (cert, key) = KadbCert.get()
            prefs.edit()
                .putString(KEY_CERT, Base64.encodeToString(cert, Base64.NO_WRAP))
                .putString(KEY_PRIVATE, Base64.encodeToString(key, Base64.NO_WRAP))
                .commit()
            identityReady = true
        }
    }
}

/** Keeps the application context without leaking an Activity. */
internal object BridgeContext {
    @Volatile var context: Context? = null
}
