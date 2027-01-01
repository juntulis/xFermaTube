package me.aap.fermata.projection

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import me.aap.fermata.projection.ProjLog as Log
import me.aap.fermata.projection.audio.PcmSource
import me.aap.fermata.projection.calibration.TouchCalibrationStore
import me.aap.fermata.projection.cert.PhoneCertificates
import me.aap.fermata.projection.transport.AdbHeadUnitServer
import me.aap.fermata.projection.transport.UsbAccessoryTransport
import me.aap.fermata.projection.transport.wireless.WirelessConnector
import me.aap.fermata.projection.transport.wireless.WirelessPermissions
import me.aap.fermata.projection.transport.wireless.WirelessReceiver
import me.aap.fermata.projection.transport.wireless.WirelessReturn
import me.aap.fermata.projection.video.KeptScreen
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.cert.SelfSignedCertificate

/**
 * Keeps the Projection mode alive while a head unit is connected: a foreground service holding at
 * most one [ProjectionSession], fed by a USB accessory (the car), the car's Wi-Fi or the adb desk-test server.
 *
 * The car's cable plugged in during a Wi-Fi session takes the projection over, and pulled again gives it back to
 * Wi-Fi: the car screen ([kept]) and the car's Bluetooth link ([WirelessConnector.cableTakesOver]) outlive the
 * change, so what was open and playing goes on (2026-12-22). A car that does not look at the cable while it is on
 * Wi-Fi is made to: [handover].
 */
class ProjectionService : Service(), ProjectionSession.Listener {
    private val main = Handler(Looper.getMainLooper())
    private var adbServer: AdbHeadUnitServer? = null
    private var session: ProjectionSession? = null
    /** The current session came through the adb desk server (not a car over USB or Wi-Fi). */
    private var sessionFromAdb = false
    /** The phone certificate the current session offered. */
    private var offeredCert: PhoneCertificates.Entry? = null
    /** The last session ended with the car hanging up in the TLS handshake, taken for a dropped link. */
    private var hungUpInHandshake = false
    /** A wireless connect in progress (main thread; the connecting thread compares against it). */
    @Volatile private var wireless: WirelessConnector? = null
    /** The car of the last wireless start, for a reconnect over its kept Bluetooth link. */
    private var wirelessAddress: String? = null
    /** When the wireless connect in progress began, and whether its thread still works on it. */
    private var wirelessSince = 0L
    @Volatile private var wirelessOver: WirelessConnector? = null
    /** The connect in progress is the app's own idea ([WirelessReturn]): when it fails, nobody is told. */
    private var wirelessReturning = false
    /** A cable whose accessory could not be opened yet, about to be tried once more (main thread). */
    private var usbRetry: Runnable? = null
    /** The car screen of a session whose link is gone, while the next one is on its way (main thread). */
    private var kept: KeptScreen? = null
    private val keptTooLong = Runnable {
        Log.i(TAG, "no car took the kept car screen: closing it")
        dropKept()
    }
    /** The car whose Wi-Fi session the cable took over (or came after): gone back to when the cable is pulled. */
    private var cableReplaced: String? = null
    /** The car left Wi-Fi with a cable in the phone: ends the projection unless the cable's session comes. */
    private var farewell: Runnable? = null
    /** Leaves Wi-Fi for a cable the car does not take by itself. */
    private val handover = CableHandover(object : CableHandover.Host {
        override fun now() = SystemClock.elapsedRealtime()
        override fun post(r: Runnable, delayMs: Long) {
            main.postDelayed(r, delayMs)
        }
        override fun cancel(r: Runnable) = main.removeCallbacks(r)
        override fun whyNotYet(): String? {
            val s = session
            // A phone call or Gemini's talk would break off.
            val quiet = runCatching { getSystemService(AudioManager::class.java).mode == AudioManager.MODE_NORMAL }.getOrDefault(true)
            return when {
                s == null || !s.wireless || s.headUnitName.isEmpty() -> "the Wi-Fi session is still starting"
                !quiet -> "a call or the voice assistant is on"
                !CableReplug.ready() -> "the helper that can offer the phone to the car anew does not run"
                else -> null
            }
        }
        override fun leaveWifi() = leaveWifiForCable()
        override fun plugged() = powered()
        override fun replug(reset: Boolean, done: () -> Unit) {
            Thread({
                Log.i(TAG, "cable: the phone leaves it and comes back: " + CableReplug.run(reset))
                main.post(done)
            }, "xf-cable-replug").start()
        }
        override fun dropBluetoothLink() = cableReplaced?.let { WirelessConnector.dropLinkOf(it) } ?: false
        override fun backToWifi() = wifiAfterNoCable()
        override fun log(what: String) {
            Log.i(TAG, "cable: $what")
        }
    })
    private val usbState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = cableState(intent)
    }

    /** [ACTION_USB_STATE]. A charger has no data: never "connected"; and without the USB mode the car's cable is not ours. */
    private fun cableState(intent: Intent) {
        fun has(extra: String) = intent.getBooleanExtra(extra, false)
        // (nor is one the phone shares its internet over)
        val on = has("connected") && has("configured") && !has("rndis") && !has("ncm") && UsbAccessoryActivity.isEnabled(this)
        handover.usb(on, on && has("accessory"))
    }
    private var status = "Waiting for a head unit"
    /** Show the test pattern instead of the app (extra "test" on any start command). */
    private var testPattern = false
    /** When recent sessions started (main thread), against head units that keep reconnecting. */
    private val sessionStarts = ArrayDeque<Long>()
    private var churnPauseUntil = 0L
    private var churnStrikes = 0
    /** The microphone type was asked for (once per service; see micForeground()). */
    private var micFgs = false
    private var micTries = 0
    /** The pending microphone retry of the current session, if any (main thread only). */
    private var micRetry: Runnable? = null

    /** A class named in this service's manifest entry (meta-data [key]: [META_UI], [META_AUDIO]). */
    private fun metaClass(key: String): String? = try {
        val info = packageManager.getServiceInfo(android.content.ComponentName(this, javaClass), PackageManager.GET_META_DATA)
        info.metaData?.getString(key)
    } catch (e: Exception) {
        Log.w(TAG, "no $key", e)
        null
    }

    private fun uiClass(): String? = metaClass(META_UI)

    /** The app's phone-sound capture for the car (meta-data [META_AUDIO]); none leaves the sound on the phone. */
    private fun audioSource(): PcmSource.Factory? = metaClass(META_AUDIO)?.let { cls ->
        try {
            Class.forName(cls).getDeclaredConstructor().newInstance() as PcmSource.Factory
        } catch (e: Throwable) {
            Log.e(TAG, "can't create the sound source $cls", e)
            null
        }
    }

    private fun newUi(cls: String): ProjectionUi? = try {
        Class.forName(cls).getDeclaredConstructor().newInstance() as ProjectionUi
    } catch (e: Throwable) {
        Log.e(TAG, "can't create the car UI $cls", e)
        null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        runCatching {
            val f = IntentFilter(ACTION_USB_STATE) // sticky: how it is now comes at once
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbState, f, RECEIVER_NOT_EXPORTED) else registerReceiver(usbState, f)
        }.onFailure { Log.w(TAG, "can't follow the cable", it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (intent?.hasExtra("test") == true) testPattern = intent.getBooleanExtra("test", false)
        when (intent?.action) {
            ACTION_ADB_SERVER -> startAdbServer()
            ACTION_USB -> {
                val a = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
                if (a != null) startUsb(a) else Log.w(TAG, "USB start without an accessory")
            }
            ACTION_WIRELESS -> {
                val address = intent.getStringExtra(EXTRA_ADDRESS)
                if (address != null) startWireless(address, intent.getBooleanExtra(EXTRA_RETURNING, false))
                else Log.w(TAG, "wireless start without an address")
            }
            // Wireless projection on/off: the receiver starts it when the bonded car's Bluetooth connects.
            ACTION_WIRELESS_MODE -> {
                val on = intent.getBooleanExtra("on", true)
                WirelessReceiver.setEnabled(this, on)
                val missing = WirelessPermissions.missing(this)
                Log.i(TAG, "wireless projection mode ${if (on) "on" else "off"}" +
                    if (on && missing.isNotEmpty()) "; permissions still missing: $missing" else "")
            }
            ACTION_STOP -> { stopEverything(); return START_NOT_STICKY }
            // Projection mode on/off for wired cars (adb or, later, the settings switch): extra "on".
            ACTION_USB_MODE -> {
                val on = intent.getBooleanExtra("on", true)
                UsbAccessoryActivity.setEnabled(this, on)
                Log.i(TAG, "USB projection mode ${if (on) "on" else "off"}")
                runCatching { registerReceiver(null, IntentFilter(ACTION_USB_STATE)) }.getOrNull()?.let { cableState(it) }
            }
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun stopIfIdle() {
        if (adbServer == null && session == null && wireless == null && usbRetry == null && farewell == null && !handover.busy) stopEverything()
    }

    /**
     * Connects to the bonded car at [address] on a background thread: Bluetooth bootstrap, the car's
     * Wi-Fi, then TCP, retried as the connector advises. A running session (USB) is left alone.
     * [returning]: no news of the car's Bluetooth, the app goes back to it by itself; [delayMs] before the
     * first try.
     */
    private fun startWireless(address: String, returning: Boolean = false, delayMs: Long = 0) {
        if (session != null) {
            Log.i(TAG, "wireless start ignored: a head unit is connected already")
            return
        }
        if (handover.busy) {
            Log.i(TAG, "wireless start ignored: the cable is being tried")
            return
        }
        // Our own RFCOMM connect brings the car's Bluetooth link up, which arrives here as a new start: it must
        // not cancel the very attempt that caused it (Taycan, 2026-12-10: every second try was cancelled this way,
        // also the one that would have asked the car to start).
        // Not for good: a connect that gave up a moment ago, or one that hangs, gives way to the new start.
        val running = wireless
        val now = SystemClock.elapsedRealtime()
        if (running != null && wirelessOver !== running && now - wirelessSince < WIRELESS_SERIES_MAX_MS &&
            wirelessAddress.equals(address, ignoreCase = true)) {
            if (!returning) wirelessReturning = false // the car's Bluetooth is here: a failure from here on is told
            // One that only waits for its next try has it now: the car's Bluetooth is back (2026-12-22: 18 s waited
            // for nothing). The same series, so its tries still end.
            Log.i(TAG, if (running.tryNow()) "the car's Bluetooth is here: the next wireless attempt starts now"
                else "wireless start ignored: already connecting to this car")
            return
        }
        cancelFarewell()
        wireless?.cancel()
        // Another car's link, which may sleep since a cable session with no time limit, is of no more use.
        WirelessConnector.releaseKept(except = address)
        val c = WirelessConnector(this, returning)
        wireless = c
        wirelessReturning = returning
        wirelessAddress = address
        wirelessSince = now
        setStatus("Connecting to the car over Wi-Fi")
        Thread({
            var attempt = 0
            if (delayMs > 0) c.pause(delayMs)
            while (wireless === c) {
                attempt++
                try {
                    val t = c.connect(address) { Log.i(TAG, "wireless: $it") }
                    main.post {
                        if (wireless !== c) { t.close(); return@post }
                        wireless = null
                        startSession(t, address)
                    }
                    return@Thread
                } catch (e: Exception) {
                    val delay = if (wireless === c) c.retryDelayMs(e) else null
                    Log.w(TAG, "wireless attempt $attempt failed" + (delay?.let { ", again in $it ms" } ?: ", giving up"), e)
                    if (delay == null) {
                        wirelessOver = c // from here on a new start for this car is taken, not ignored
                        main.post {
                            if (wireless !== c) return@post
                            wireless = null
                            if (session != null || usbRetry != null) return@post // the cable's try decides
                            when {
                                wirelessReturning -> {
                                    Log.i(TAG, "the car did not take the phone back: no error shown")
                                    stopEverything()
                                }
                                CarLinkState.carJustLeft(SystemClock.elapsedRealtime()) -> carGone()
                                else -> projectionEnded("Wireless connection failed: ${e.message}")
                            }
                        }
                        return@Thread
                    }
                    if (delay > 0) c.pause(delay)
                }
            }
        }, "xf-wireless-connect").start()
    }

    private fun startAdbServer() {
        if (adbServer != null) return
        adbServer = AdbHeadUnitServer { transport -> main.post { startSession(transport, adb = true) } }.also {
            try {
                it.start()
                setStatus("Desk test: waiting for a head unit on adb (localabstract:${AdbHeadUnitServer.LOCAL_NAME})")
            } catch (e: Exception) {
                Log.e(TAG, "can't start the adb head-unit server", e)
                adbServer = null
            }
        }
    }

    /** Main thread. The phone may still be switching its USB mode when the accessory arrives: one more try. */
    private fun startUsb(accessory: UsbAccessory, lastTry: Boolean = false) {
        cancelUsbRetry()
        cancelFarewell() // (this decides now)
        val usb = getSystemService(UsbManager::class.java)
        val transport = try {
            UsbAccessoryTransport(usb, accessory)
        } catch (e: Exception) {
            val allowed = runCatching { usb.hasPermission(accessory) }.getOrDefault(false)
            Log.e(TAG, "can't open the USB accessory (permission: $allowed)" + if (lastTry) ", giving up" else ", trying once more", e)
            if (!lastTry) {
                val r = Runnable {
                    usbRetry = null
                    startUsb(accessory, true)
                    stopIfIdle()
                }
                usbRetry = r
                main.postDelayed(r, USB_RETRY_MS)
            }
            return
        }
        startSession(transport)
    }

    /** Main thread. A new head unit replaces the current one. [car]: the address of the one on Wi-Fi, else a cable. */
    private fun startSession(transport: Transport, car: String? = null, adb: Boolean = false) {
        // Desk head units taking turns (two windows on one adb socket) would build a new encoder,
        // display and car UI every few seconds until the phone runs out of memory: pause them.
        // Only adb: a real car reconnecting must never be locked out.
        val now = SystemClock.elapsedRealtime()
        if (adb && now < churnPauseUntil) {
            Log.i(TAG, "head unit refused: too many reconnects, pausing")
            runCatching { transport.close() }
            return
        }
        if (adb) sessionStarts.addLast(now)
        while (sessionStarts.isNotEmpty() && now - sessionStarts.first() > CHURN_WINDOW_MS) sessionStarts.removeFirst()
        if (adb && sessionStarts.size > CHURN_MAX_STARTS) {
            sessionStarts.clear()
            // Longer each time it comes back soon after the last pause, up to a few minutes.
            churnStrikes = if (churnPauseUntil != 0L && now - churnPauseUntil < CHURN_FORGET_MS) churnStrikes + 1 else 0
            val pause = minOf(CHURN_PAUSE_MS shl minOf(churnStrikes, 4), CHURN_PAUSE_MAX_MS)
            churnPauseUntil = now + pause
            Log.w(TAG, "head units reconnect too often (more than $CHURN_MAX_STARTS in ${CHURN_WINDOW_MS / 1000} s): " +
                "pausing ${pause / 1000} s. Is a second head unit connected?")
            runCatching { transport.close() }
            return
        }
        cancelFarewell()
        CableReplug.link(when {
            car != null -> CableReplug.Link.WIFI_UP
            adb -> CableReplug.Link.NO_CABLE
            else -> CableReplug.Link.CABLE_UP
        })
        when {
            car != null -> handover.wifiUp()
            adb -> handover.stop()
            else -> handover.cableUp()
        }
        val old = session
        val connecting = wireless
        wireless = null
        // A cable beats a wireless session, and a wireless connect still in progress.
        if (car == null && !adb) {
            cableReplaced = when {
                old != null -> if (sessionFromAdb) null else old.car ?: cableReplaced
                connecting != null -> wirelessAddress
                else -> cableReplaced
            }
            WirelessConnector.cableTakesOver()
            connecting?.standDown()
        } else {
            WirelessConnector.cableOver()
            connecting?.cancel()
        }
        if (old != null) {
            if (!adb && !sessionFromAdb) {
                Log.i(TAG, "a cable takes over from " + if (old.wireless) "Wi-Fi" else "the last cable session")
                keepScreen(old)
                old.linkStays = old.wireless
            }
            old.stop()
        }
        if (adb) dropKept()
        val cls = if (testPattern) null else uiClass()
        val cert = try {
            PhoneCertificates(this).current()
        } catch (e: Exception) {
            Log.e(TAG, "phone certificates unavailable, using a fresh self-signed one: " + e.javaClass.simpleName)
            null
        }
        offeredCert = cert
        // Never its name or subject: the log is shared, and they can say whose it is.
        Log.i(TAG, "offering the phone certificate: " + kind(cert))
        val s = ProjectionSession(this, transport, cert?.identity ?: identity(this), { ctx, info -> TestPatternView(ctx, info) }, this,
            cls?.let { c -> { newUi(c) } }, audioSource = audioSource(), car = car,
            instanceId = WirelessConnector.instanceId(this), maxFps = ProjectionPrefs.fps(this), kept = ::takeKept)
        // The car is back: the "disconnected" note of the last drive is stale.
        getSystemService(NotificationManager::class.java).cancel(GONE_NOTIFICATION_ID)
        // A new session gets its own microphone tries; one that goes on with the last one's screen keeps what it has.
        if (kept == null || !micFgs) micRelease()
        wifiLocks(car != null)
        session = s
        sessionFromAdb = adb
        // An app update in the middle of the drive ends the app, not the drive: the car to go back to
        if (car != null) WirelessReturn.sessionWith(this, car) else WirelessReturn.sessionOver(this)
        // The adb desk test runs over the cable too.
        CarLinkState.connected(s, if (car != null) CarLinkState.WIFI else CarLinkState.USB, goesOn = kept != null)
        s.start()
    }

    /** Main thread, from [handover]: the running Wi-Fi session ends, and all that a cable session goes on with stays. */
    private fun leaveWifiForCable() {
        val old = session ?: return
        CableReplug.link(CableReplug.Link.LEAVING_FOR_CABLE)
        cableReplaced = old.car
        keepScreen(old)
        WirelessConnector.cableTakesOver()
        old.linkStays = true
        session = null
        CarLinkState.lastSessionEnd = SystemClock.elapsedRealtime()
        wifiLocks(false)
        linkGone(old)
        old.stop()
        setStatus("Changing to the cable")
    }

    /** Main thread, from [handover]: no cable session came. */
    private fun wifiAfterNoCable() {
        val back = WirelessReturn.car(this, cableReplaced)
        cableReplaced = null
        CableReplug.link(CableReplug.Link.NO_CABLE)
        WirelessConnector.cableOver()
        if (session != null || wireless != null) return
        if (back != null) startWireless(back, returning = true, delayMs = if (WirelessConnector.isKept(back)) 0 else CABLE_GONE_MS)
        else projectionEnded("The car is gone", notify = false)
    }

    /**
     * Main thread. The link of [session] is gone and another one to the car is on its way: its car screen waits
     * for that ([takeKept]). Until it is taken or dropped, [CarLinkState] keeps saying what the last session said:
     * to the app (Waze on the car screen, the status icons) the car is still there.
     */
    private fun keepScreen(session: ProjectionSession) {
        val screen = session.giveScreen() ?: return // (one kept already stays: this session never took it)
        kept?.display?.releaseNow()
        kept = screen
        main.removeCallbacks(keptTooLong)
        main.postDelayed(keptTooLong, KEEP_SCREEN_MS)
    }

    /** For the running session's video start. */
    private fun takeKept(): KeptScreen? {
        main.removeCallbacks(keptTooLong)
        return kept.also { kept = null }
    }

    /** Main thread. */
    private fun dropKept() {
        val screen = takeKept() ?: return
        screen.display.releaseNow()
        if (session == null) CarLinkState.disconnected(null)
    }

    /** Main thread. After [keepScreen], when [session] is over. */
    private fun linkGone(session: ProjectionSession) {
        if (kept == null) CarLinkState.disconnected(session)
    }

    private fun cancelFarewell() {
        farewell?.let { main.removeCallbacks(it) }
        farewell = null
    }

    /**
     * A cable from a USB port (or a charger) is in the phone. The car's own cable session may be about to start.
     */
    private fun cableIn(): Boolean = runCatching {
        // Both are sticky: their last value is there at once.
        powered() || registerReceiver(null, IntentFilter(ACTION_USB_STATE))?.getBooleanExtra("connected", false) == true
    }.getOrDefault(false)

    /** Something on the cable gives the phone power (not the wireless charger). */
    private fun powered(): Boolean = runCatching {
        val plugged = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        plugged == BatteryManager.BATTERY_PLUGGED_USB || plugged == BatteryManager.BATTERY_PLUGGED_AC
    }.getOrDefault(false)

    /**
     * A cable session broke off at [at] ([System.currentTimeMillis]) with the cable in: what the phone's own USB code
     * wrote around it goes to the app's log, once the helper that may read it runs again.
     */
    private fun logUsbTrail(at: Long, tries: Int = 4) {
        main.postDelayed({
            Thread({
                val lines = CableReplug.trail(at - 15_000, at + 3_000)
                if (lines != null) lines.forEach { Log.i(TAG, "usb: $it") }
                else if (tries > 1) logUsbTrail(at, tries - 1)
            }, "xf-usb-trail").start()
        }, USB_TRAIL_MS)
    }

    override fun onStatus(session: ProjectionSession, status: String) {
        if (session !== this.session) return
        setStatus(status)
        // By now the car UI is (being) shown: the app has a visible window again.
        micForeground()
    }

    /**
     * Auto sync listens with the microphone (YouTube / Web on the car screen). With the car UI on the
     * projection's display and no activity on the phone, Android counts the app as in the background
     * and silences its recordings (all zeros) unless a foreground service of type microphone runs.
     * Android 14+ may refuse the type from the background: then the sync is set by hand, as before.
     */
    private fun micForeground() {
        // One retry chain at a time: each status used to start its own, and ~6 statuses burned all the tries
        // in 10 s while the phone was still locked (2026-12-09 21:31, auto sync deaf the whole drive).
        if (micFgs || micRetry != null || micTries >= MIC_TRIES || Build.VERSION.SDK_INT < 30) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        micTries++
        try {
            startForeground(NOTIFICATION_ID, notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            micFgs = true
            Log.i(TAG, "microphone kept for auto sync" + if (micTries > 1) " (try $micTries)" else "")
        } catch (e: Exception) {
            // The statuses come before the car UI is up (2026-12-09, right after a phone restart all of them
            // failed and auto sync heard silence the whole drive): try again a few times after that too.
            val s = session
            if (micTries < MIC_TRIES) {
                val r = object : Runnable {
                    override fun run() {
                        // A stale chain (an older session) must not touch the current one's retry.
                        if (micRetry !== this) return
                        micRetry = null
                        if (s != null && s === session) micForeground()
                    }
                }
                micRetry = r
                main.postDelayed(r, MIC_RETRY_MS)
            }
            else Log.w(TAG, "microphone not allowed in the background (${e.javaClass.simpleName}): auto sync can't listen")
        }
    }

    /** The session ended but the service waits for the next one: give the microphone back. */
    private fun micRelease() {
        micTries = 0
        micRetry?.let { main.removeCallbacks(it) }
        micRetry = null
        if (!micFgs) return
        micFgs = false
        goForeground()
    }

    override fun onEnded(session: ProjectionSession, reason: String) {
        val address = session.car
        if (session !== this.session) {
            // Stopped on purpose (or replaced): its Bluetooth link is not kept for another session, unless a cable
            // took over. (Its own only: a newer session may have kept another.)
            if (address != null && !session.linkStays) WirelessConnector.releaseKeptOf(address)
            return
        }
        this.session = null
        wifiLocks(false)
        val cable = address == null && !sessionFromAdb
        if (address != null) handover.wifiDown()
        if (cable) handover.cableDown()
        // The car answered in this session: a connect that fails soon after it is the car leaving ([carGone]).
        if (!sessionFromAdb && session.headUnitName.isNotEmpty()) CarLinkState.lastSessionEnd = SystemClock.elapsedRealtime()
        // A Wi-Fi session that dropped (not a bye-bye): a new one over the Bluetooth link it kept, as
        // Android Auto does. Closing that link made the Taycan drop the phone's Bluetooth, calls included.
        // Not when the car refused the certificate: the same one would be offered and refused again without end,
        // and nothing would say why.
        val refusal = session.certificateRefusal
        val refused = PhoneCertificates.refused(refusal?.explicit, hungUpInHandshake)
        hungUpInHandshake = refusal != null && !refused
        // Not a bye-bye: the cable was pulled, or it is in and the phone's USB restarted.
        val back = if (cable && session.failed && refusal == null) WirelessReturn.car(this, cableReplaced) else null
        if (cable && session.failed && powered()) logUsbTrail(System.currentTimeMillis())
        if (back != null && handover.retake()) {
            Log.i(TAG, "the cable session broke off ($reason) with the cable in: the car gets a moment to take the phone over it again")
            cableReplaced = back
            CableReplug.link(CableReplug.Link.CABLE_COMING)
            keepScreen(session)
            linkGone(session)
            setStatus("Waiting for the car on the cable")
            return
        }
        if (cable) {
            CableReplug.link(CableReplug.Link.NO_CABLE)
            WirelessConnector.cableOver()
        }
        if (session.failed && !refused && address != null && WirelessConnector.isKept(address)) {
            Log.i(TAG, "wireless session dropped ($reason): reconnecting over the kept Bluetooth link")
            keepScreen(session)
            linkGone(session)
            startWireless(address)
            return
        }
        // The cable was pulled (not a bye-bye): no news of the car's Bluetooth will come, so nothing would start
        // Wi-Fi. The car of a Wi-Fi session the cable replaced is called over its kept Bluetooth link, and even
        // when its Bluetooth is gone.
        if (back != null) {
            val linked = WirelessConnector.isKept(back)
            Log.i(TAG, "the cable session is over ($reason): going on over Wi-Fi" + if (linked) ", its Bluetooth link was kept" else "")
            cableReplaced = null
            keepScreen(session)
            linkGone(session)
            WirelessConnector.releaseKept(except = back)
            startWireless(back, returning = true, delayMs = if (linked) 0 else CABLE_GONE_MS)
            return
        }
        // A cable went in and the car ended Wi-Fi for it, before its accessory reached us.
        if (address != null && refusal == null && farewell == null && cableIn()) {
            keepScreen(session)
            if (kept != null) {
                Log.i(TAG, "Wi-Fi session over ($reason) with a cable in the phone: waiting for its session")
                cableReplaced = address
                CableReplug.link(CableReplug.Link.CABLE_COMING)
                val r = Runnable {
                    farewell = null
                    Log.i(TAG, "no cable session came")
                    if (!session.failed) WirelessReturn.carSaidBye()
                    projectionEnded(reason, session.headUnitName, notify = false)
                }
                farewell = r
                main.postDelayed(r, CABLE_COMING_MS)
                return
            }
        }
        CarLinkState.disconnected(session)
        WirelessConnector.releaseKept()
        if (!session.failed && !sessionFromAdb) WirelessReturn.carSaidBye()
        var why = reason
        val cert = offeredCert
        if (refusal != null && cert != null) {
            // The next connection offers the next certificate (imported ones first, then self-signed).
            val next = try { PhoneCertificates(this).advance(cert) } catch (e: Exception) { null }
            why = "The car refused the phone certificate \"${cert.name}\" ($refusal)" +
                (next?.takeIf { it.name != cert.name }?.let { "; next time: \"${it.name}\"" } ?: "") +
                ". Settings > Car connection > Phone certificate."
            // Its end date is told by the phone app's own notice (XfCertNotice), not by this notification.
            Log.w(TAG, "the car refused the phone certificate: ${kind(cert)}, $refusal" +
                (if (refusal.expired && !cert.expired) "; it has not expired here: is the car's date right?" else "") +
                (next?.takeIf { it.name != cert.name }?.let { "; next time: " + kind(it) } ?: ""))
        }
        if (adbServer != null && sessionFromAdb) {
            micRelease()
            setStatus("Head unit gone ($reason); waiting on adb")
        } else {
            // A car (USB or Wi-Fi) went away: everything stops, a desk test's adb server left running too.
            // Leaving the car is no news: a notification only when the car refused the phone.
            Log.i(TAG, "projection ended, car gone")
            projectionEnded(why, session.headUnitName, notify = refusal != null)
        }
    }

    /** What the log says of a certificate: whose it is stays out. */
    private fun kind(cert: PhoneCertificates.Entry?) = when {
        cert == null || cert.name == PhoneCertificates.GENERATED -> "the app's own"
        cert.expired -> "imported, expired"
        else -> "imported"
    }

    /** Stops, leaving the reason on the phone: in the car there is no computer to read the log. */
    private fun projectionEnded(reason: String, headUnit: String = "", notify: Boolean = true) {
        stopEverything()
        if (!notify) return
        getSystemService(NotificationManager::class.java).notify(RESULT_NOTIFICATION_ID,
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_slideshow)
                .setContentTitle("Projection ended")
                .setContentText(reason)
                .setStyle(Notification.BigTextStyle().bigText(if (headUnit.isEmpty()) reason else "$headUnit: $reason"))
                .setAutoCancel(true)
                .build())
    }

    /**
     * A connect right after a session found the car gone (its ignition off, the phone carried away): that is
     * leaving the car, not a failure, and is said so. Before (2026-12-12) a drive the car ended without a bye-bye
     * left "Projection ended: Wireless connection failed: cannot reach the Android Auto service…" on the phone.
     * The reason is in the log; the note is quiet and goes away by itself.
     */
    private fun carGone() {
        Log.i(TAG, "the car is gone after its session: no error shown")
        stopEverything()
        getSystemService(NotificationManager::class.java).notify(GONE_NOTIFICATION_ID,
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_slideshow)
                .setContentTitle("Disconnected from the car")
                .setAutoCancel(true)
                .setTimeoutAfter(GONE_NOTE_MS)
                .build())
    }

    /**
     * Wi-Fi projection: the phone's Wi-Fi power save (and its low-latency mode off) held frames back for a moment
     * every few seconds, a short freeze of the whole car picture, map included (2026-12-10). Android Auto keeps
     * Wi-Fi awake the same way while it projects. Low latency counts only while the phone's screen is on and our app
     * is in the foreground. High performance (no power save) covered the rest, but since Android 14 the system may
     * turn it into low latency too: with the phone's screen off neither may count then. Only a system app
     * (the automotive projection permission) is let off that, so nothing more can be asked for here.
     */
    private var wifiLocks: List<android.net.wifi.WifiManager.WifiLock> = emptyList()

    @Suppress("DEPRECATION")
    private fun wifiLocks(on: Boolean) {
        if (on == wifiLocks.isNotEmpty()) return
        if (!on) {
            wifiLocks.forEach { runCatching { if (it.isHeld) it.release() } }
            wifiLocks = emptyList()
            Log.i(TAG, "Wi-Fi kept awake: off")
            return
        }
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return
        val modes = buildList {
            add(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF)
            if (Build.VERSION.SDK_INT >= 29) add(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
        }
        wifiLocks = modes.mapNotNull { mode ->
            runCatching { wm.createWifiLock(mode, "xf:projection").apply { setReferenceCounted(false); acquire() } }
                .onFailure { Log.w(TAG, "Wi-Fi lock $mode failed: ${it.javaClass.simpleName}") }.getOrNull()
        }
        Log.i(TAG, "Wi-Fi kept awake: ${wifiLocks.size} of ${modes.size} locks")
    }

    private fun cancelUsbRetry() {
        usbRetry?.let { main.removeCallbacks(it) }
        usbRetry = null
    }

    /** Every link and what waits for one. */
    private fun stopLinks() {
        cancelUsbRetry()
        cancelFarewell()
        handover.stop()
        CableReplug.link(CableReplug.Link.NO_CABLE)
        cableReplaced = null
        wifiLocks(false)
        WirelessConnector.cableOver() // first: what is cancelled below must not be put aside for after a cable
        wireless?.cancel(); wireless = null
        session?.let { CarLinkState.disconnected(it) }
        session?.stop(); session = null
        dropKept()
        WirelessConnector.releaseKept()
    }

    private fun stopEverything() {
        stopLinks()
        WirelessReturn.sessionOver(this)
        adbServer?.stop(); adbServer = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        runCatching { unregisterReceiver(usbState) }
        stopLinks()
        adbServer?.stop(); adbServer = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notification

    private fun setStatus(s: String) {
        status = s
        Log.i(TAG, s)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Projection", NotificationManager.IMPORTANCE_LOW))
        }
        if (Build.VERSION.SDK_INT >= 30 && micFgs) {
            // A repeated start command keeps the microphone the running session already holds.
            startForeground(NOTIFICATION_ID, notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
    }

    private fun notification(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_menu_slideshow)
        .setContentTitle("xFermaTube Projection")
        .setContentText(status)
        .setOngoing(true)
        .build()

    companion object {
        const val ACTION_ADB_SERVER = "me.aap.fermata.projection.ADB_SERVER"
        const val ACTION_USB = "me.aap.fermata.projection.USB"
        const val ACTION_STOP = "me.aap.fermata.projection.STOP"
        const val ACTION_USB_MODE = "me.aap.fermata.projection.USB_MODE"
        const val META_UI = "me.aap.fermata.projection.UI"
        /** The app's [PcmSource.Factory] class: the phone's sound goes to the car. */
        const val META_AUDIO = "me.aap.fermata.projection.AUDIO"
        /** Wireless: connect to the bonded car [EXTRA_ADDRESS] (Bluetooth bootstrap, its Wi-Fi, TCP). */
        const val ACTION_WIRELESS = "me.aap.fermata.projection.WIRELESS"
        /** Wireless projection on/off (extra "on"): the receiver that starts it when the car's Bluetooth connects. */
        const val ACTION_WIRELESS_MODE = "me.aap.fermata.projection.WIRELESS_MODE"
        const val EXTRA_ADDRESS = "address"
        /** With [ACTION_WIRELESS]: the app goes back to the car by itself ([WirelessReturn]). */
        const val EXTRA_RETURNING = "returning"
        private const val CHANNEL = "xf_projection"
        private const val NOTIFICATION_ID = 0x5850
        /** Microphone foreground tries a session, one every [MIC_RETRY_MS] (~2 min: a locked phone gets unlocked). */
        private const val USB_RETRY_MS = 500L
        private const val MIC_TRIES = 24
        private const val MIC_RETRY_MS = 5_000L
        private const val RESULT_NOTIFICATION_ID = 0x5851
        /** "Disconnected from the car" ([carGone]): its own id, a new session takes it away. */
        private const val GONE_NOTIFICATION_ID = 0x5852
        private const val GONE_NOTE_MS = 10 * 60_000L
        private const val TAG = "XfProjectionService"
        /** More than this many sessions within [CHURN_WINDOW_MS] pause new ones for [CHURN_PAUSE_MS]. */
        private const val CHURN_MAX_STARTS = 5
        private const val CHURN_WINDOW_MS = 30_000L
        /** A wireless connect with all its retries ends well within this; one that has not is taken to hang. */
        private const val WIRELESS_SERIES_MAX_MS = 240_000L
        /** The car needs a moment to see that the cable is gone before it takes the phone over Wi-Fi. */
        private const val CABLE_GONE_MS = 2_000L
        /** After a cable session broke off, the helper needs about this long to run again. */
        private const val USB_TRAIL_MS = 20_000L
        /** The car's cable session starts within this of the car ending Wi-Fi for it. */
        private const val CABLE_COMING_MS = 10_000L
        /** A car screen without a car: a link that takes longer to come back starts with a new one. */
        private const val KEEP_SCREEN_MS = 120_000L
        /** UsbManager's hidden sticky broadcast: "connected" says a USB host is on the cable. */
        private const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
        private const val CHURN_PAUSE_MS = 20_000L
        private const val CHURN_PAUSE_MAX_MS = 300_000L
        private const val CHURN_FORGET_MS = 120_000L

        @Volatile private var phoneIdentity: PhoneIdentity? = null

        /** Fallback when [PhoneCertificates] fails: a fresh self-signed certificate per process. */
        @Synchronized
        fun identity(context: Context): PhoneIdentity = phoneIdentity ?: run {
            val g = SelfSignedCertificate.generate("xFermaTube ${Build.MODEL}")
            PhoneIdentity(g.certificate, g.keyPair.private).also { phoneIdentity = it }
        }

        /** Throws when Android refuses a foreground service start from the background. */
        fun startWireless(context: Context, address: String, returning: Boolean = false) {
            context.startForegroundService(Intent(context, ProjectionService::class.java)
                .setAction(ACTION_WIRELESS).putExtra(EXTRA_ADDRESS, address).putExtra(EXTRA_RETURNING, returning))
        }

        /** A head unit is connected, or being connected to. */
        internal fun isBusy(): Boolean = instance?.let { it.session != null || it.wireless != null || it.usbRetry != null || it.farewell != null || it.handover.busy } == true

        /** The phone app was opened: connects to a car that is here but not connected ([WirelessReturn]). */
        @JvmStatic
        fun returnToCar(context: Context): Boolean = WirelessReturn.connect(context, "the app was opened", often = true)

        fun startUsb(context: Context, accessory: UsbAccessory) {
            context.startForegroundService(Intent(context, ProjectionService::class.java)
                .setAction(ACTION_USB).putExtra(UsbManager.EXTRA_ACCESSORY, accessory))
        }

        // ---- For the phone app's settings (the same process; its main thread, like the service's).

        /** The running service, for the calls below. */
        @Volatile private var instance: ProjectionService? = null

        /** Shows the calibration screen on the car display. False when no projection is running. */
        @JvmStatic
        fun calibrateTouch(context: Context): Boolean = instance?.session?.calibrateTouch() ?: false

        /** Takes the calibration screen away without saving (it also closes by itself when nobody taps). */
        @JvmStatic
        fun cancelTouchCalibration() {
            instance?.session?.cancelTouchCalibration()
        }

        /** Forgets the calibration of the connected (or last connected) head unit; the built-in mapping is used again at once. */
        @JvmStatic
        fun clearTouchCalibration(context: Context) {
            try {
                val store = TouchCalibrationStore(context)
                store.lastKey?.let { store.set(it, null) }
            } catch (e: Exception) {
                Log.w(TAG, "can't clear the touch calibration", e)
            }
            instance?.session?.clearTouchCalibration()
        }

        /** True when the connected (or last connected) head unit has a saved calibration. */
        @JvmStatic
        fun hasTouchCalibration(context: Context): Boolean = try {
            val store = TouchCalibrationStore(context)
            store.lastKey?.let { store.get(it) } != null
        } catch (e: Exception) {
            false
        }

        /** True while a projection session shows video in the car. */
        @JvmStatic
        fun isProjecting(): Boolean = instance?.session?.projecting == true
    }
}
