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
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
 * what one attempt learnt for the next); [cancel] ends the whole series. [returning]: a car the phone was
 * with a moment ago ([WirelessReturn]), which may be dropping the old Bluetooth link just now: whatever
 * step fails, it is tried again.
 *
 * While a cable session runs ([cableTakesOver] to [cableOver]) the Bluetooth link of the Wi-Fi session it
 * replaced is kept as long as it lasts, asleep: nothing is asked over it, and what the car asks waits. The
 * next [connect] wakes it. The phone stays on the car's Wi-Fi meanwhile, link or not.
 */
@SuppressLint("MissingPermission") // connect() checks WirelessPermissions.required() first
class WirelessConnector(context: Context, private val returning: Boolean = false) {
    private val context = context.applicationContext
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    @Volatile private var cancelled = false
    @Volatile private var current: Attempt? = null

    /** A wireless adapter got its one quick first try (see [WirelessBootstrap.isDongle]). */
    private val dongleQuickTryUsed = AtomicBoolean(false)
    private var retries = 0
    private var restartRedials = 0
    /** [returning]: the first try, a short one, is over. */
    private var firstReturnTried = false
    private var returnRedialled = false
    /** The last attempt learnt that this car waits for the phone to ask it: the next one will, and need not wait. */
    @Volatile internal var willAsk = false
    /** Set while [pause] waits: counting it down ends the wait. */
    @Volatile private var pausing: CountDownLatch? = null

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
        // A session that dropped left its Bluetooth link (and network) for this one: start over it.
        parked.remove(device.address)?.let { p ->
            // This connector owns the link now: its cancel() must also stop the session it resumes.
            p.owner = this
            current = p
            try {
                return p.resume() // (a failed one has released itself, or sleeps on)
            } catch (e: Exception) {
                if (cancelled) throw e
                l.w("wireless: no new session over the kept Bluetooth link (${e.message}), connecting afresh")
            } finally {
                current = null
            }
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
        tryNow()
        current?.abort()
    }

    /**
     * [cancel] because a cable took over (after [cableTakesOver]): a kept Bluetooth link this series was about
     * to go on over goes back to sleep instead of closing.
     */
    fun standDown() {
        cancelled = true
        tryNow()
        current?.standDown()
    }

    /** For the caller's retry loop: waits [ms] on this thread, or until [tryNow], [cancel] or [standDown]. */
    fun pause(ms: Long) {
        val wait = CountDownLatch(1)
        pausing = wait
        try {
            // (cancelled is set before pausing is read there, and read here after pausing is set)
            if (!cancelled) wait.await(ms, TimeUnit.MILLISECONDS)
        } finally {
            if (pausing === wait) pausing = null
        }
    }

    /** Ends a [pause] of the series, if it is in one: the next try starts now. False when it isn't. */
    fun tryNow(): Boolean {
        val wait = pausing ?: return false
        wait.countDown()
        return true
    }

    /**
     * For the caller's retry loop after [connect] threw [e]: milliseconds to wait before the next
     * [connect] of this series (0 = at once), or null to give up. Mirrors AARE's policy: redial an
     * adapter's quick try and a restarted setup at once (2x), retry a car that wasn't ready yet
     * after 10 s, then 20 s. A car that only waits to be asked ([willAsk]) is asked a second later.
     */
    fun retryDelayMs(e: Throwable): Long? {
        if (cancelled) return null
        val ask = willAsk
        willAsk = false
        val causes = generateSequence(e) { it.cause }.toList()
        val notReady = causes.any { it is WirelessBootstrapException && it.whileNegotiating }
        if (notReady && e is WirelessException && e.quickTry) return 0
        if (causes.any { it is WirelessBootstrapException && it.setupRestarted } && restartRedials < RESTART_REDIALS) {
            restartRedials++
            return 0
        }
        // Whatever failed before it (Bluetooth out of reach, say): the short try is never followed by a long wait.
        if (notReady && returning && !returnRedialled) {
            returnRedialled = true
            return RETURN_REDIAL_MS
        }
        // (a car woken from its sleep, 2026-12-22: after 15 s of its silence came 10 s for nothing)
        if (notReady && ask) return RETURN_REDIAL_MS
        val again = notReady || returning && causes.none { it is WirelessPermissionException || it is WirelessVpnBlockedException }
        if (again && retries < RETRIES) {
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
        @Volatile private var transport: WirelessTransport? = null
        /** The head unit started its setup over while the TCP connect ran. */
        @Volatile private var setupRestart: WirelessBootstrapException? = null
        /** This attempt is an adapter's quick first try. */
        private var quickTry = false
        /** While [parked]: the head unit's AAP server for the next session ([WirelessBootstrap.Listener.onStartAgain]). */
        @Volatile private var again: CompletableFuture<Pair<String, Int>>? = null
        /** The connector whose [cancel] ends this attempt: the one that resumed it, after a [resume]. */
        @Volatile var owner: WirelessConnector = this@WirelessConnector
        /** Counts [sessionClosed] parkings, so a timer from an earlier one leaves a later one alone. */
        private val parkings = AtomicInteger()
        /** The bootstrap's RFCOMM link has ended: nothing to keep. */
        @Volatile private var linkEnded = false
        /** [parked] for as long as the cable session runs ([sleep]); guarded by [parked]. */
        private var asleep = false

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
                val t = WirelessTransport(SocketTransport(tcpSocket, "wifi"), ::sessionClosed)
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
            parked.remove(device.address, this)
            again?.completeExceptionally(WirelessException("cancelled"))
            if (aborted.compareAndSet(false, true)) releaseAll()
        }

        /**
         * The session's TCP connection closed. A car takes a closed RFCOMM link for a phone that left and
         * drops its Bluetooth, calls included (Taycan, 2026-12-10, 8dee48): keep the link and the network
         * [PARK_MS] for a new session over them ([resume]), unless the link is gone already.
         */
        private fun sessionClosed() {
            if (aborted.get()) return
            if (cableRuns) {
                if (sleep()) tcp?.let { runCatching { it.close() } } else letGo()
                return
            }
            val b = bootstrap
            if (owner.cancelled || linkEnded || b == null || b.state != WirelessBootstrap.State.READY) {
                abort()
                return
            }
            again = CompletableFuture()
            b.sessionEnded()
            val parking = parkings.incrementAndGet()
            parked.put(device.address, this)?.takeIf { it !== this }?.abort()
            // TCP last: a lost Wi-Fi closes the transport from its callback, and the session's end
            // reaches the service through this socket; by then the link must be parked (isKept).
            tcp?.let { runCatching { it.close() } }
            // The RFCOMM link ended while we parked it (see bootstrap()).
            if (linkEnded) {
                letGo()
                return
            }
            if (cableRuns && sleep()) return // (it took over while we parked)
            log.i("wireless: session over, keeping the Bluetooth link ${PARK_MS / 1000} s for the next one")
            thread(name = "xf-wireless-parked", isDaemon = true) {
                try { Thread.sleep(PARK_MS) } catch (_: InterruptedException) {}
                if (synchronized(parked) { parkings.get() == parking && parked.remove(device.address, this) }) {
                    log.i("wireless: no new session, releasing the kept Bluetooth link")
                    abort()
                }
            }
        }

        /**
         * A cable session runs instead of ours: the link is [parked] until it ends, with no time limit, and to
         * the head unit it looks as during a session (closed, it would drop its Bluetooth, calls included; asked,
         * it would start Wi-Fi again beside the cable). False when there is no link to keep, or no cable session
         * any more: the caller then has to [letGo], unless the attempt was [parked] before.
         */
        fun sleep(): Boolean {
            val b = bootstrap ?: return false
            val former = synchronized(parked) {
                if (!cableRuns || aborted.get() || linkEnded || b.state != WirelessBootstrap.State.READY || !b.sessionConnected()) return false
                if (asleep && parked[device.address] === this) return true
                asleep = true
                parkings.incrementAndGet() // the timer of a former parking is off
                parked.put(device.address, this)
            }
            if (former !== this) former?.abort()
            // The RFCOMM link ended while we parked it (see bootstrap()). Not abort(): linkEnded() may find nothing
            // parked any more, and the network would go with the link.
            if (linkEnded) {
                letGo()
                return false
            }
            log.i("wireless: the cable took over, keeping the Bluetooth link for the time after it")
            return true
        }

        /**
         * [abort], but while the cable runs the phone stays on the car's Wi-Fi ([held]): without one the helper
         * could not start again, should the change to the cable end it (Taycan, 2026-12-10: no sound over the cable).
         * Idempotent, any thread.
         */
        fun letGo() {
            // Taken in one step: the end of the link can bring two threads here, and only one may hand it over.
            val net = synchronized(parked) {
                network?.takeIf { cableRuns && it.network != null && !aborted.get() }?.also { network = null }
            }
            if (net != null) {
                net.onLost = null
                held.getAndSet(net)?.release()
                if (!cableRuns) releaseHeld() // (over while we did)
                else log.i("wireless: no Bluetooth link to keep, staying on the car's Wi-Fi during the cable session")
            }
            abort()
        }

        /** Whether the link slept ([sleep]); it is awake from here on: the next session may be asked for. */
        private fun wake(): Boolean {
            val b = bootstrap
            if (b == null || !synchronized(parked) { asleep.also { asleep = false } }) return false
            again = CompletableFuture()
            b.sessionEnded()
            // (linkEnded() before the new future was there)
            if (linkEnded) again?.completeExceptionally(WirelessException("the car closed the Bluetooth link"))
            return true
        }

        /** The connect this attempt is in ends: a [resume] goes back to [sleep], a first connect stops. */
        fun standDown() {
            if (transport == null) {
                abort()
                return
            }
            again?.completeExceptionally(WirelessException("the cable took over"))
            tcp?.let { runCatching { it.close() } }
        }

        /**
         * A new session over the link [sessionClosed] kept: the head unit's WifiStartRequest (one sent
         * during the last session, a new one, or its answer to ours), then TCP on the same network.
         */
        fun resume(): Transport = try {
            resumeSession()
        } catch (e: Throwable) {
            if (owner.cancelled) {
                // standDown() may have closed the former socket only: a new one nobody gets must not stay open
                // beside the cable, nor its onLost end a link that sleeps.
                network?.onLost = null
                tcp?.let { runCatching { it.close() } }
                if (sleep()) throw WirelessException("the cable took over", e)
            }
            letGo()
            // Like run(): whatever this try opened (a TCP socket an abort raced with) goes too.
            releaseAll()
            throw e
        }

        private fun resumeSession(): Transport {
            checkNotAborted()
            // After a cable session the car may have left this link alone for good: not waited for that long.
            val waitMs = if (wake()) WAKE_MS else PARK_MS
            val future = again ?: throw WirelessException("no kept Bluetooth link")
            val b = bootstrap ?: throw WirelessException("no kept Bluetooth link")
            // (a standDown() before the new future was there: the car must not be asked for Wi-Fi beside the cable)
            checkNotAborted()
            log.i("wireless: asking the car for a new session over the kept Bluetooth link")
            b.askAgain(ASK_AGAIN_DELAY_MS)
            val (ip, port) = try {
                future.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (e: ExecutionException) {
                throw (e.cause as? Exception) ?: e
            } catch (e: TimeoutException) {
                throw WirelessException("the car started no new session within ${waitMs / 1000} s", e)
            }
            val net = network ?: throw WirelessException("lost the head unit's network")
            var n = net.network
            val until = System.currentTimeMillis() + NETWORK_BACK_MS
            while (n == null && System.currentTimeMillis() < until) {
                checkNotAborted()
                Thread.sleep(250)
                n = net.network
            }
            if (n == null) throw WirelessException("the car's Wi-Fi did not come back")
            val tcpSocket = connectTcp(n, ip, port)
            if (!b.sessionConnected()) {
                runCatching { tcpSocket.close() }
                throw setupRestarted()
            }
            val t = WirelessTransport(SocketTransport(tcpSocket, "wifi"), ::sessionClosed)
            transport = t
            net.onLost = { t.close() }
            checkNotAborted()
            log.i("wireless: connected again over the kept Bluetooth link, ${ProjLog.p("$ip:$port")}")
            return t
        }

        /**
         * The car asks for a new session while ours runs. One it has given up is silent and would only be
         * noticed after 20 s (Taycan, 2026-12-23: asked 4 s into a stall, answered 15 s later), so it ends
         * here and the new one starts over the kept link. A live one is not silent: it goes on.
         */
        private fun askedDuringSession() {
            val t = transport ?: return
            if (cableRuns) return
            thread(name = "xf-wireless-asked", isDaemon = true) {
                for (waited in 0..ASKED_WATCH_MS step ASKED_CHECK_MS) {
                    if (transport !== t || t.isClosed || cableRuns) break
                    if (waited >= ASKED_GRACE_MS && t.input.silentTooLong()) {
                        log.w("wireless: the car asked for a new session and has been silent for ${t.input.silentMs()} ms: starting over")
                        t.close()
                        break
                    }
                    Thread.sleep(ASKED_CHECK_MS)
                }
            }
        }

        /**
         * The bootstrap's RFCOMM link ended (closed by either side, or failed): a session running on goes on,
         * but a link kept for the next one is no use any more. [sessionClosed] checks [linkEnded] after it
         * parks, so one of the two always sees the other.
         */
        private fun linkEnded() {
            linkEnded = true
            again?.completeExceptionally(WirelessException("the car closed the Bluetooth link"))
            if (parked.remove(device.address, this)) letGo()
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
                override fun onStartAgain(ip: String, port: Int) {
                    val f = again
                    if (f == null || !f.complete(ip to port)) log.w("wireless: a new session offered with none expected, ignored")
                }
                override fun onAskedDuringSession() = askedDuringSession()
            }, log, options)
            bootstrap = b
            checkNotAborted()
            thread(name = "xf-wireless-rfcomm", isDaemon = true) {
                try {
                    b.run()
                    // Some head units hang up once they have our answers; the session goes on.
                    log.i("wireless: Bluetooth bootstrap link ended")
                    linkEnded()
                } catch (e: Throwable) {
                    linkEnded()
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
                    willAsk = true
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
                    checkNotAborted() // (an abort before this socket was there closed the former one)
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
            if (aborted.get() || owner.cancelled) throw WirelessException("cancelled")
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
            if (returning) {
                result = returnOptions(result, first = !firstReturnTried)
                firstReturnTried = true
            } else if (device.address in waitingForPhone) {
                result = result.copy(phoneStartDelayMs = WirelessBootstrap.PHONE_START_DELAY_MS)
            }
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
        override val input = HeardInput(tcp.input)
        override val output: OutputStream get() = tcp.output
        private val closed = AtomicBoolean(false)
        val isClosed: Boolean get() = closed.get()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            // release() first: it keeps the Bluetooth link (or drops it) before the socket closes and the
            // session's end reaches the service. It closes the same socket itself.
            try { release() } finally { tcp.close() }
        }
    }

    /** The car's data, and how long the car has been silent, against how long it was before. */
    internal class HeardInput(
        input: InputStream,
        private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    ) : FilterInputStream(input) {
        // Written by the one thread that reads
        @Volatile private var lastMs = clock()
        @Volatile private var longestMs = 0L

        override fun read(): Int = super.read().also { if (it >= 0) heard() }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) heard() }

        private fun heard() {
            val now = clock()
            longestMs = maxOf(longestMs, now - lastMs)
            lastMs = now
        }

        fun silentMs(): Long = clock() - lastMs

        /**
         * Longer than a live car is: it answers our pings, at most 5 s apart. One that doesn't may say nothing
         * for long, so the silences it came back from count too.
         */
        fun silentTooLong(): Boolean = silentMs() >= maxOf(SILENT_MS, 2 * longestMs)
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
        /** How long a dropped session's Bluetooth link waits for the next session (our start requests run 50 s). */
        private const val PARK_MS = 60_000L
        /** The head unit's own WifiStartRequest gets this long before we send ours. */
        private const val ASK_AGAIN_DELAY_MS = 2_000L
        /** The same after a cable session, whose end the car may see a few seconds later than the phone. */
        private const val WAKE_MS = 25_000L
        /** [returning]: the car is asked to start this long after its version request (its own start comes with that). */
        private const val RETURN_START_DELAY_MS = 1_500L
        /** [returning], first try: a car silent for this long is given up, and redialled after that. */
        private const val RETURN_MESSAGE_TIMEOUT_MS = 7_000L
        private const val RETURN_REDIAL_MS = 1_000L
        /** A car Wi-Fi that dropped gets this long to come back before a kept link is given up. */
        private const val NETWORK_BACK_MS = 10_000L
        /** A session is over when the car asked for a new one and was silent for this long ([HeardInput])... */
        private const val SILENT_MS = 6_000L
        /** ...looked at from this long after its request until that long after it, this often. */
        private const val ASKED_GRACE_MS = 2_000L
        private const val ASKED_WATCH_MS = 12_000L
        private const val ASKED_CHECK_MS = 250L

        /**
         * Head units that waited for the phone to send a WifiStartRequest: redials send one. Kept for the
         * process, not per connector: the next series (a new Bluetooth connection) must not wait in vain again.
         */
        private val waitingForPhone: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /**
         * [options] for a car the phone was with a moment ago. It said nothing for the whole first try and answered
         * the second at once (Taycan after an app update, 2026-12-22: 31 s), so it is asked soon, and the [first]
         * try is short: before the car's first message and after it (an adapter's own wait is shorter still).
         */
        internal fun returnOptions(options: WirelessBootstrap.Options, first: Boolean): WirelessBootstrap.Options {
            val asking = options.copy(phoneStartDelayMs = RETURN_START_DELAY_MS)
            return if (!first) asking else asking.copy(
                firstMessageTimeoutMs = minOf(options.firstMessageTimeoutMs, RETURN_MESSAGE_TIMEOUT_MS),
                messageTimeoutMs = RETURN_MESSAGE_TIMEOUT_MS,
            )
        }

        /** Links of dropped sessions kept for the next one, by car address (see Attempt.sessionClosed). */
        private val parked = ConcurrentHashMap<String, Attempt>()

        /** A cable session runs: links are kept asleep (Attempt.sleep). Written under [parked]. */
        @Volatile private var cableRuns = false

        /** A cable session starts: a kept link, also one still to come from the session it replaces, sleeps meanwhile. */
        fun cableTakesOver() {
            synchronized(parked) { cableRuns = true }
            parked.values.toList().forEach { it.sleep() }
        }

        /** The cable session ended. A sleeping link sleeps on until the next [connect] or [releaseKept]. */
        fun cableOver() {
            synchronized(parked) { cableRuns = false }
            releaseHeld()
        }

        /** The car's Wi-Fi of a session whose Bluetooth link was gone, for as long as the cable runs (Attempt.letGo). */
        private val held = AtomicReference<HeadUnitNetwork?>()

        private fun releaseHeld() {
            held.getAndSet(null)?.release()
        }

        /** The kept Bluetooth link of the car at [address] closes, its Wi-Fi stays while the cable runs. False: none. */
        fun dropLinkOf(address: String): Boolean {
            val p = parked[address] ?: return false
            p.letGo()
            return true
        }

        /** Whether the car at [address] has a Bluetooth link kept for a new session. */
        fun isKept(address: String): Boolean = parked.containsKey(address)

        /** Releases every kept link (projection stopped, or a session that ended on purpose), but [except]'s. */
        fun releaseKept(except: String? = null) {
            parked.filterKeys { it != except }.values.forEach { it.abort() }
        }

        /** Releases the link kept for the car at [address], if any. */
        fun releaseKeptOf(address: String) {
            parked[address]?.abort()
        }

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
