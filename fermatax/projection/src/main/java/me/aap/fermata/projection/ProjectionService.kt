package me.aap.fermata.projection

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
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
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.cert.SelfSignedCertificate

/**
 * Keeps the Projection mode alive while a head unit is connected: a foreground service holding at
 * most one [ProjectionSession], fed by a USB accessory (the car) or the adb desk-test server.
 */
class ProjectionService : Service(), ProjectionSession.Listener {
    private val main = Handler(Looper.getMainLooper())
    private var adbServer: AdbHeadUnitServer? = null
    private var session: ProjectionSession? = null
    /** The current session came through the adb desk server (not a car over USB or Wi-Fi). */
    private var sessionFromAdb = false
    /** The phone certificate the current session offered. */
    private var offeredCert: PhoneCertificates.Entry? = null
    /** A wireless connect in progress (main thread; the connecting thread compares against it). */
    @Volatile private var wireless: WirelessConnector? = null
    /** The car of the last wireless start, for a reconnect over its kept Bluetooth link. */
    private var wirelessAddress: String? = null
    /** When the wireless connect in progress began, and whether its thread still works on it. */
    private var wirelessSince = 0L
    @Volatile private var wirelessOver: WirelessConnector? = null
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
                if (address != null) startWireless(address) else Log.w(TAG, "wireless start without an address")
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
            }
        }
        if (adbServer == null && session == null && wireless == null) stopEverything()
        return START_NOT_STICKY
    }

    /**
     * Connects to the bonded car at [address] on a background thread: Bluetooth bootstrap, the car's
     * Wi-Fi, then TCP, retried as the connector advises. A running session (USB) is left alone.
     */
    private fun startWireless(address: String) {
        if (session != null) {
            Log.i(TAG, "wireless start ignored: a head unit is connected already")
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
            Log.i(TAG, "wireless start ignored: already connecting to this car")
            return
        }
        wireless?.cancel()
        val c = WirelessConnector(this)
        wireless = c
        wirelessAddress = address
        wirelessSince = now
        setStatus("Connecting to the car over Wi-Fi")
        Thread({
            var attempt = 0
            while (wireless === c) {
                attempt++
                try {
                    val t = c.connect(address) { Log.i(TAG, "wireless: $it") }
                    main.post {
                        if (wireless !== c) { t.close(); return@post }
                        wireless = null
                        startSession(t, true)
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
                            if (session != null) return@post
                            if (CarLinkState.carJustLeft(SystemClock.elapsedRealtime())) carGone()
                            else projectionEnded("Wireless connection failed: ${e.message}")
                        }
                        return@Thread
                    }
                    try { Thread.sleep(delay) } catch (_: InterruptedException) { return@Thread }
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

    private fun startUsb(accessory: UsbAccessory) {
        val transport = try {
            UsbAccessoryTransport(getSystemService(UsbManager::class.java), accessory)
        } catch (e: Exception) {
            Log.e(TAG, "can't open the USB accessory", e)
            return
        }
        startSession(transport)
    }

    /** Main thread. A new head unit replaces the current one. */
    private fun startSession(transport: Transport, wireless: Boolean = false, adb: Boolean = false) {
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
        // A cable beats a wireless connect still in progress.
        this.wireless?.cancel(); this.wireless = null
        session?.stop()
        val cls = if (testPattern) null else uiClass()
        val cert = try {
            PhoneCertificates(this).current()
        } catch (e: Exception) {
            Log.e(TAG, "phone certificates unavailable, using a fresh self-signed one", e)
            null
        }
        offeredCert = cert
        Log.i(TAG, "offering the phone certificate: " + (cert?.let { "imported " + Log.p("${it.name} (${it.subject})") } ?: PhoneCertificates.GENERATED))
        val s = ProjectionSession(this, transport, cert?.identity ?: identity(this), { ctx, info -> TestPatternView(ctx, info) }, this,
            cls?.let { c -> { newUi(c) } }, audioSource = audioSource(), wireless = wireless,
            instanceId = WirelessConnector.instanceId(this), maxFps = ProjectionPrefs.fps(this))
        // The car is back: the "disconnected" note of the last drive is stale.
        getSystemService(NotificationManager::class.java).cancel(GONE_NOTIFICATION_ID)
        micRelease() // a new session gets its own microphone tries
        wifiLocks(wireless)
        session = s
        sessionFromAdb = adb
        // The adb desk test runs over the cable too.
        CarLinkState.connected(s, if (wireless) CarLinkState.WIFI else CarLinkState.USB)
        s.start()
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
        if (session !== this.session) {
            // Stopped on purpose (or replaced): its Bluetooth link is not kept for another session.
            WirelessConnector.releaseKept()
            return
        }
        this.session = null
        wifiLocks(false)
        CarLinkState.disconnected(session)
        // The car answered in this session: a connect that fails soon after it is the car leaving ([carGone]).
        if (!sessionFromAdb && session.headUnitName.isNotEmpty()) CarLinkState.lastSessionEnd = SystemClock.elapsedRealtime()
        // A Wi-Fi session that dropped (not a bye-bye): a new one over the Bluetooth link it kept, as
        // Android Auto does. Closing that link made the Taycan drop the phone's Bluetooth, calls included.
        val address = wirelessAddress
        if (session.failed && address != null && WirelessConnector.isKept(address)) {
            Log.i(TAG, "wireless session dropped ($reason): reconnecting over the kept Bluetooth link")
            startWireless(address)
            return
        }
        WirelessConnector.releaseKept()
        var why = reason
        val refusal = session.certificateRefusal
        val cert = offeredCert
        if (refusal != null && cert != null) {
            // The next connection offers the next certificate (imported ones first, then self-signed).
            val next = try { PhoneCertificates(this).advance(cert) } catch (e: Exception) { null }
            why = "The car refused the phone certificate \"${cert.name}\" ($refusal)" +
                (next?.takeIf { it.name != cert.name }?.let { "; next time: \"${it.name}\"" } ?: "") +
                ". Settings > Car connection > Phone certificate."
            Log.w(TAG, why)
        }
        if (adbServer != null && sessionFromAdb) {
            micRelease()
            setStatus("Head unit gone ($why); waiting on adb")
        } else {
            // A car (USB or Wi-Fi) went away: everything stops, a desk test's adb server left running too.
            // Leaving the car is no news: a notification only when the car refused the phone.
            Log.i(TAG, "projection ended, car gone")
            projectionEnded(why, session.headUnitName, notify = refusal != null)
        }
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
     * Wi-Fi awake the same way while it projects. Low latency counts only while our car UI is in the foreground,
     * high performance (no power save) covers the rest.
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

    private fun stopEverything() {
        wifiLocks(false)
        wireless?.cancel(); wireless = null
        session?.let { CarLinkState.disconnected(it) }
        session?.stop(); session = null
        WirelessConnector.releaseKept()
        adbServer?.stop(); adbServer = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        wifiLocks(false)
        wireless?.cancel(); wireless = null
        session?.let { CarLinkState.disconnected(it) }
        session?.stop(); session = null
        WirelessConnector.releaseKept()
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
        private const val CHANNEL = "xf_projection"
        private const val NOTIFICATION_ID = 0x5850
        /** Microphone foreground tries a session, one every [MIC_RETRY_MS] (~2 min: a locked phone gets unlocked). */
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
        fun startWireless(context: Context, address: String) {
            context.startForegroundService(Intent(context, ProjectionService::class.java)
                .setAction(ACTION_WIRELESS).putExtra(EXTRA_ADDRESS, address))
        }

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
