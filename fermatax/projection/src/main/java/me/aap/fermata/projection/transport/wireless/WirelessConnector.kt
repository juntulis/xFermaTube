// Ported from AARE (GPL-3), app/src/main/java/net/prototux/aare/transport/wireless/WirelessConnector.kt.
// Dropped: coroutine API, Wi-Fi pre-approval (ShellWifi), head unit discovery helpers.
package me.aap.fermata.projection.transport.wireless

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.InetAddresses
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelUuid
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import me.aap.fermata.projection.ProjLog
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.SocketTransport
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.wireless.AA_WIRELESS_UUID
import net.prototux.aare.aap.wireless.JoinResult
import net.prototux.aare.aap.wireless.WifiCredentials
import net.prototux.aare.aap.wireless.WirelessBootstrap
import net.prototux.aare.aap.wireless.WirelessBootstrapException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Wireless connection setup failed; [message] says at which step. [quickTry]: it was an adapter's
 * quick first try (see [WirelessBootstrap.isDongle]), meant to be redialled at once.
 */
class WirelessException(message: String, cause: Throwable? = null, val quickTry: Boolean = false) : IOException(message, cause)

/** A VPN without bypass keeps the app from binding a socket to the car's Wi-Fi. */
class WirelessVpnBlockedException(cause: Throwable) : IOException(
    "the phone's VPN doesn't let the app use the car's Wi-Fi (${cause.message}): exclude the app in the VPN, or turn the VPN off", cause)

class WirelessPermissionException(val missing: List<String>) :
    SecurityException("wireless projection needs the permission(s): ${missing.joinToString { it.substringAfterLast('.') }}")

/**
 * Wireless Android Auto, phone side: Bluetooth RFCOMM to the head unit's Android Auto service,
 * the [WirelessBootstrap] exchange over it, joining the head unit's Wi-Fi, then TCP to its AAP
 * server. The head unit must be bonded. Use one connector per series of attempts (it remembers
 * what one attempt learnt for the next); [cancel] ends the whole series.
 */
@SuppressLint("MissingPermission") // connect() checks WirelessPermissions.required() first
class WirelessConnector(context: Context) {
    private val context = context.applicationContext
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    @Volatile private var cancelled = false
    @Volatile private var current: Attempt? = null

    /** A wireless adapter got its one quick first try (see [WirelessBootstrap.isDongle]). */
    private val dongleQuickTryUsed = AtomicBoolean(false)
    /** Head units that waited for the phone to send a WifiStartRequest: redials send one. */
    private val waitingForPhone: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private var retries = 0
    private var restartRedials = 0

    /**
     * Connects to the bonded car [address] and returns the AAP byte pipe. Blocking; throws on
     * failure ([WirelessException], [WirelessPermissionException], ...). Must run while the app has a
     * foreground service: Android refuses Wi-Fi requests from background apps. Closing the
     * returned transport also drops the RFCOMM link, its thread and the Wi-Fi network request.
     */
    fun connect(address: String, log: (String) -> Unit = {}): Transport {
        if (cancelled) throw WirelessException("cancelled")
        val l = WirelessLog(log)
        val missing = WirelessPermissions.missingRequired(context)
        if (missing.isNotEmpty()) throw WirelessPermissionException(missing)
        WirelessPermissions.optional(context).filter { !WirelessPermissions.granted(context, it) }.forEach {
            l.w("wireless: permission ${it.substringAfterLast('.')} not granted, trying anyway")
        }
        val adapter = adapter ?: throw WirelessException("this phone has no Bluetooth")
        if (!adapter.isEnabled) throw WirelessException("Bluetooth is turned off")
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw WirelessException("bad Bluetooth address $address", e)
        }
        val attempt = Attempt(adapter, device, l)
        current = attempt
        try {
            if (cancelled) attempt.abort()
            return attempt.run()
        } finally {
            current = null
        }
    }

    /**
     * Aborts a pending [connect] (from any thread) and makes later ones fail at once. Doesn't touch
     * a transport [connect] already returned: close that one yourself.
     */
    fun cancel() {
        cancelled = true
        current?.abort()
    }

    /**
     * For the caller's retry loop after [connect] threw [e]: milliseconds to wait before the next
     * [connect] of this series (0 = at once), or null to give up. Mirrors AARE's policy: redial an
     * adapter's quick try and a restarted setup at once (2x), retry a car that wasn't ready yet
     * after 10 s, then 20 s.
     */
    fun retryDelayMs(e: Throwable): Long? {
        if (cancelled) return null
        val causes = generateSequence(e) { it.cause }.toList()
        val notReady = causes.any { it is WirelessBootstrapException && it.whileNegotiating }
        if (notReady && e is WirelessException && e.quickTry) return 0
        if (causes.any { it is WirelessBootstrapException && it.setupRestarted } && restartRedials < RESTART_REDIALS) {
            restartRedials++
            return 0
        }
        if (notReady && retries < RETRIES) {
            retries++
            return RETRY_DELAY_MS * retries
        }
        return null
    }

    // ---- one connection attempt ----

    private inner class Attempt(
        private val adapter: BluetoothAdapter,
        private val device: BluetoothDevice,
        private val log: AapLog,
    ) {
        private val aborted = AtomicBoolean(false)
        @Volatile private var rfcomm: BluetoothSocket? = null
        @Volatile private var bootstrap: WirelessBootstrap? = null
        @Volatile private var network: HeadUnitNetwork? = null
        @Volatile private var tcp: Socket? = null
        @Volatile private var transport: Transport? = null
        /** The head unit started its setup over while the TCP connect ran. */
        @Volatile private var setupRestart: WirelessBootstrapException? = null
        /** This attempt is an adapter's quick first try. */
        private var quickTry = false

        fun run(): Transport {
            // A secure RFCOMM connect to an unbonded device would start pairing.
            if (device.bondState == BluetoothDevice.BOND_NONE) {
                throw WirelessException("${device.address} is not paired: pair the car in Bluetooth settings first")
            }
            try {
                checkNotAborted()
                val socket = openRfcomm()
                val net = HeadUnitNetwork(context, log, JOIN_TIMEOUT_MS).also { network = it }
                val (ip, port) = bootstrap(socket, net)
                val headUnitNetwork = net.network ?: throw WirelessException("lost the head unit's network")
                val tcpSocket = connectTcp(headUnitNetwork, ip, port)
                // From here a new setup request from the head unit is ignored, unless it came first.
                if (bootstrap?.sessionConnected() == false) {
                    runCatching { tcpSocket.close() }
                    throw setupRestarted()
                }
                val name = "wifi \"${net.ssid}\" $ip:$port (${deviceLabel(device)})"
                // The transport's name goes into the session's own log lines: nothing private in it
                val t = WirelessTransport(SocketTransport(tcpSocket, "wifi"), ::abort)
                transport = t
                // A dead Wi-Fi link otherwise only shows up as a TCP timeout much later.
                net.onLost = { t.close() }
                if (aborted.get()) throw WirelessException("cancelled")
                log.i("wireless: connected, ${ProjLog.p(name)}")
                return t
            } catch (e: Throwable) {
                // Only an outside abort turns socket errors into "cancelled": read it before marking.
                val wasAborted = aborted.getAndSet(true)
                releaseAll()
                if (wasAborted && e !is WirelessException) throw WirelessException("cancelled", e)
                if (quickTry && !wasAborted) throw WirelessException(e.message ?: "wireless quick first try failed", e, quickTry = true)
                throw e
            }
        }

        /** Stops the attempt (or the session) and releases everything it opened. Idempotent. */
        fun abort() {
            if (aborted.compareAndSet(false, true)) releaseAll()
        }

        /** TCP, RFCOMM, then the network request (last, so a blocked join wakes up). Every close is idempotent. */
        private fun releaseAll() {
            transport?.let { runCatching { it.close() } }
            tcp?.let { runCatching { it.close() } }
            bootstrap?.close()
            rfcomm?.let { runCatching { it.close() } }
            network?.release()
        }

        private fun openRfcomm(): BluetoothSocket {
            // An ongoing discovery slows connections down a lot. Needs BLUETOOTH_SCAN on 12+.
            try {
                adapter.cancelDiscovery()
            } catch (e: SecurityException) {
                log.d("wireless: cannot cancel discovery: $e")
            }
            var last: IOException? = null
            for (attempt in 1..RFCOMM_ATTEMPTS) {
                checkNotAborted()
                // Secure (authenticated, encrypted) like Gearhead; the channel is resolved over SDP.
                val socket = device.createRfcommSocketToServiceRecord(AA_UUID)
                rfcomm = socket
                try {
                    socket.connect()
                    log.i("wireless: RFCOMM connected to ${ProjLog.p(deviceLabel(device))}")
                    return socket
                } catch (e: IOException) {
                    last = e
                    runCatching { socket.close() }
                    checkNotAborted()
                    log.w("wireless: RFCOMM attempt $attempt/$RFCOMM_ATTEMPTS to ${ProjLog.p(device.address)} failed: ${e.message}")
                    if (attempt < RFCOMM_ATTEMPTS) Thread.sleep(1_000L * attempt)
                }
            }
            throw WirelessException("cannot reach the Android Auto service of ${device.address} over Bluetooth " +
                "(is wireless Android Auto enabled in the car? re-pairing can help)", last)
        }

        /** Runs the RFCOMM exchange on its own thread, which then keeps the link for the session. */
        private fun bootstrap(socket: BluetoothSocket, net: HeadUnitNetwork): Pair<String, Int> {
            val ready = CompletableFuture<Pair<String, Int>>()
            val options = bootstrapOptions()
            val b = WirelessBootstrap(socket.inputStream, socket.outputStream, object : WirelessBootstrap.Listener {
                override fun connectWifi(credentials: WifiCredentials): JoinResult = net.join(credentials)
                override fun onReady(ip: String, port: Int) {
                    ready.complete(ip to port)
                }
            }, log, options)
            bootstrap = b
            checkNotAborted()
            thread(name = "xf-wireless-rfcomm", isDaemon = true) {
                try {
                    b.run()
                    // Some head units hang up once they have our answers; the session goes on.
                    log.i("wireless: Bluetooth bootstrap link ended")
                } catch (e: Throwable) {
                    ready.completeExceptionally(e)
                    // The AAP server it announced is gone: don't let the TCP attempts run out on it.
                    if (e is WirelessBootstrapException && e.setupRestarted) {
                        setupRestart = e
                        tcp?.let { runCatching { it.close() } }
                    }
                }
                if (!ready.isDone) ready.completeExceptionally(WirelessException("bootstrap ended without result"))
            }
            return try {
                // The bootstrap bounds itself (message timeouts, join timeout); this is a backstop.
                ready.get(JOIN_TIMEOUT_MS + 3 * options.messageTimeoutMs + options.phoneStartRetryLimitMs, TimeUnit.MILLISECONDS)
            } catch (e: ExecutionException) {
                val cause = e.cause ?: e
                if (cause is WirelessBootstrapException && cause.noStartRequest && waitingForPhone.add(device.address)) {
                    log.i("wireless: the head unit waited for the phone to ask it to start; the next attempt will ask")
                }
                throw if (cause is IOException) cause else WirelessException(cause.message ?: "wireless bootstrap failed", cause)
            } catch (e: TimeoutException) {
                throw WirelessException("wireless bootstrap took too long", e)
            }
        }

        private fun connectTcp(network: Network, ip: String, port: Int): Socket {
            // Literal addresses need no DNS; resolve anything else on the head unit's network.
            val address = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) InetAddresses.parseNumericAddress(ip)
                else throw IllegalArgumentException(ip)
            }.getOrElse { network.getByName(ip) }
            var last: IOException? = null
            for (attempt in 1..TCP_ATTEMPTS) {
                checkNotAborted()
                checkSetupNotRestarted()
                // Bound to the head unit's network: it is not the default network (no internet).
                val socket = try {
                    network.socketFactory.createSocket()
                } catch (e: IOException) {
                    throw if (isNetworkBindRefused(e)) WirelessVpnBlockedException(e) else e
                }
                tcp = socket
                try {
                    checkSetupNotRestarted()
                    socket.connect(InetSocketAddress(address, port), TCP_CONNECT_TIMEOUT_MS)
                    return socket
                } catch (e: IOException) {
                    last = e
                    runCatching { socket.close() }
                    checkNotAborted()
                    checkSetupNotRestarted()
                    log.w("wireless: TCP attempt $attempt/$TCP_ATTEMPTS to ${ProjLog.p("$ip:$port")} failed: ${e.message}")
                    if (attempt < TCP_ATTEMPTS) Thread.sleep(1_000)
                }
            }
            throw WirelessException("cannot connect to the head unit's Android Auto server at $ip:$port", last)
        }

        private fun checkNotAborted() {
            if (aborted.get()) throw WirelessException("cancelled")
        }

        private fun checkSetupNotRestarted() {
            if (setupRestart != null) throw setupRestarted()
        }

        private fun setupRestarted() = WirelessException(WirelessBootstrap.SETUP_RESTARTED,
            setupRestart ?: WirelessBootstrapException(WirelessBootstrap.SETUP_RESTARTED, setupRestarted = true))

        /**
         * A wireless adapter gets a short wait for its first message on its first try only; a head
         * unit that waited for the phone last time is asked to start.
         */
        private fun bootstrapOptions(): WirelessBootstrap.Options {
            val id = instanceId(context)
            var result = WirelessBootstrap.Options(
                deviceSerial = id, instanceId = id,
                deviceName = runCatching { adapter.name }.getOrNull(),
                phoneWifiFrequencies = ::phoneWifiFrequencies,
            )
            val name = runCatching { device.name }.getOrNull()
            if (WirelessBootstrap.isDongle(name) && dongleQuickTryUsed.compareAndSet(false, true)) {
                log.i("wireless: ${ProjLog.p(name)} is a wireless adapter: ${WirelessBootstrap.DONGLE_FIRST_MESSAGE_TIMEOUT_MS} ms for its first message")
                result = result.copy(firstMessageTimeoutMs = WirelessBootstrap.DONGLE_FIRST_MESSAGE_TIMEOUT_MS)
                quickTry = true
            }
            if (device.address in waitingForPhone) result = result.copy(phoneStartDelayMs = WirelessBootstrap.PHONE_START_DELAY_MS)
            return result
        }
    }

    /** The phone's Wi-Fi bands, for the bootstrap's (logged only) channel check. */
    private fun phoneWifiFrequencies(): Set<Int>? {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return null
        return runCatching {
            WirelessBootstrap.bandFrequencies(
                band24GHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) wifi.is24GHzBandSupported() else true,
                band5GHz = wifi.is5GHzBandSupported(),
                band6GHz = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wifi.is6GHzBandSupported(),
            )
        }.getOrNull()
    }

    /** The TCP transport plus what keeps it alive: closing it also drops RFCOMM and the network request. */
    private class WirelessTransport(private val tcp: SocketTransport, private val release: () -> Unit) : Transport {
        override val name: String get() = tcp.name
        override val input: InputStream get() = tcp.input
        override val output: OutputStream get() = tcp.output
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            tcp.close()
            release()
        }
    }

    companion object {
        val AA_UUID: UUID = UUID.fromString(AA_WIRELESS_UUID)
        /** Some Android versions report 128-bit SDP UUIDs byte-reversed; Gearhead accepts both. */
        private val AA_UUID_REVERSED: UUID = UUID.fromString("669a0c20-0008-f4bd-e611-cb52007ae14d")

        private const val RFCOMM_ATTEMPTS = 3
        /** Joining the head unit's network, the user's approval included. */
        private const val JOIN_TIMEOUT_MS = 40_000L
        /** Gearhead: 10 s, 3 tries. The head unit's server may come up a bit after its Wi-Fi. */
        private const val TCP_CONNECT_TIMEOUT_MS = 10_000
        private const val TCP_ATTEMPTS = 3
        private const val RETRIES = 2
        private const val RETRY_DELAY_MS = 10_000L
        private const val RESTART_REDIALS = 2
        private const val PREFS = "xf_wireless"

        /**
         * A stable random id of this install, sent as device serial and phone_info.instance_id in the
         * bootstrap. Pass the same to PhoneDescription(instanceId = ...) for wireless sessions.
         */
        @Synchronized
        fun instanceId(context: Context): String {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return prefs.getString("instance_id", null)
                ?: UUID.randomUUID().toString().also { prefs.edit().putString("instance_id", it).apply() }
        }

        /** Whether [device]'s cached SDP services include Android Auto wireless. Needs BLUETOOTH_CONNECT. */
        @SuppressLint("MissingPermission")
        fun isHeadUnit(device: BluetoothDevice): Boolean = hasAaUuid(runCatching { device.uuids }.getOrNull())

        /** Whether [device] has an active ACL link (hidden API, false on failure). */
        fun isConnected(device: BluetoothDevice): Boolean = runCatching {
            BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as Boolean
        }.getOrDefault(false)

        internal fun hasAaUuid(uuids: Array<out ParcelUuid>?): Boolean =
            uuids.orEmpty().any { it.uuid == AA_UUID || it.uuid == AA_UUID_REVERSED }

        @SuppressLint("MissingPermission")
        internal fun deviceLabel(device: BluetoothDevice): String {
            val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "?"
            return "$name (${device.address})"
        }

        /** Android refusing to bind a socket to a network (EPERM), as for an app a VPN locks in. */
        internal fun isNetworkBindRefused(e: Throwable): Boolean = generateSequence(e) { it.cause }.any { t ->
            val bind = t.message?.startsWith("Binding socket to network") == true
            bind && ((t is ErrnoException && t.errno == OsConstants.EPERM) || t.message?.contains("EPERM") == true)
        }
    }
}

/** [AapLog] to logcat ("XfWireless"), info and up also to the caller's [sink]. */
internal class WirelessLog(private val sink: (String) -> Unit) : AapLog {
    override fun d(msg: String) {
        Log.d(TAG, msg)
    }

    override fun i(msg: String) {
        Log.i(TAG, msg)
        forward(msg)
    }

    override fun w(msg: String, t: Throwable?) {
        Log.w(TAG, msg, t)
        forward(if (t == null) msg else "$msg: ${t.message}")
    }

    override fun e(msg: String, t: Throwable?) {
        Log.e(TAG, msg, t)
        forward(if (t == null) msg else "$msg: ${t.message}")
    }

    private fun forward(msg: String) {
        runCatching { sink(msg) }
    }

    companion object {
        const val TAG = "XfWireless"
    }
}
