package me.aap.fermata.projection.transport.wireless

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import me.aap.fermata.projection.CarLinkState
import me.aap.fermata.projection.ProjLog as Log
import me.aap.fermata.projection.ProjectionService

/**
 * Goes back to a car that is here already. Android tells of the car's Bluetooth only at the moment it
 * connects ([WirelessReceiver]), so whoever missed that moment waited for the driver to turn Bluetooth
 * off and on (Taycan, 2026-12-22): an app update closes the app in the middle of a drive, and a cable
 * that is pulled leaves the Bluetooth connected as it was. The Taycan also drops its Bluetooth some
 * seconds after the app is gone and does not connect it again (2026-12-10), so a session an update
 * ended is remembered ([sessionWith]) and its car is called even when it is not connected.
 */
object WirelessReturn {
    private const val TAG = WirelessLog.TAG
    private const val PREFS = "xf_wireless_session"
    private const val KEY_CAR = "car"
    private const val KEY_SINCE = "since"
    /** The phone app is opened more often than a car that did not answer is worth calling. */
    private const val AGAIN_MS = 60_000L

    /** When the last try began ([SystemClock.elapsedRealtime]); 0: none yet. */
    @Volatile internal var lastTry = 0L

    /** When the car ended a session itself ([SystemClock.elapsedRealtime]); 0: not since the last session. */
    @Volatile internal var saidBye = 0L

    /**
     * The car ended the session on purpose (its ignition off, "disconnect" on its screen): opening the phone
     * app soon after does not bring the projection back to it. Its Bluetooth connecting again does, as ever.
     */
    fun carSaidBye() {
        saidBye = SystemClock.elapsedRealtime()
    }

    /** A wireless session with the car at [address] runs from now on. */
    fun sessionWith(context: Context, address: String) {
        prefs(context).edit().putString(KEY_CAR, address).putLong(KEY_SINCE, System.currentTimeMillis()).apply()
    }

    /** It ended, or the projection stopped, and the app was there to see it: nothing to go back to. */
    fun sessionOver(context: Context) {
        val p = prefs(context)
        if (p.contains(KEY_CAR)) p.edit().clear().apply()
    }

    /** The car of a session that ended with the app itself; null when none did, or the phone restarted since. */
    fun interrupted(context: Context): String? {
        val p = prefs(context)
        val car = p.getString(KEY_CAR, null) ?: return null
        val booted = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return car.takeIf { p.getLong(KEY_SINCE, 0L) >= booted }
    }

    /**
     * The car to connect to now: a paired one with wireless Android Auto whose Bluetooth is connected
     * ([first] before others), else [first] itself when it is still paired: a car that had a session, whatever
     * Android knows of its services just now. Null: none, or wireless projection is off, not permitted, or
     * Bluetooth is off.
     */
    @SuppressLint("MissingPermission") // checked first
    fun car(context: Context, first: String? = null): String? {
        if (!WirelessReceiver.isEnabled(context) || WirelessPermissions.missingRequired(context).isNotEmpty()) return null
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        val paired: List<BluetoothDevice> = runCatching {
            if (adapter.isEnabled) adapter.bondedDevices.toList() else emptyList()
        }.getOrDefault(emptyList())
        val last = paired.firstOrNull { it.address.equals(first, ignoreCase = true) }
        val cars = paired.filter { WirelessConnector.isHeadUnit(it) }
        if (last != null && WirelessConnector.isConnected(last)) return last.address
        return (cars.firstOrNull { WirelessConnector.isConnected(it) } ?: last)?.address
    }

    /**
     * Connects to the car that is here, if any; [why] is for the log. [often]: called at every opening of
     * the phone app, so not again right after the last try. False when there is nothing to connect to.
     */
    fun connect(context: Context, why: String, often: Boolean = false): Boolean {
        if (ProjectionService.isBusy()) return false
        val now = SystemClock.elapsedRealtime()
        if (often && !worthCalling(now, lastTry, saidBye)) return false
        val interrupted = interrupted(context)
        val car = car(context, interrupted)
        if (car == null) {
            if (!often) Log.i(TAG, "$why: no car to go back to")
            return false
        }
        lastTry = now
        Log.i(TAG, "$why: going back to the car ${Log.p(car)}" + if (interrupted != null) ", the app was closed during a session" else "")
        return try {
            ProjectionService.startWireless(context, car, returning = true)
            sessionOver(context) // one try: a car that is not here any more is not called for ever
            true
        } catch (e: Exception) {
            // (the drive stays remembered: opening the phone app, which Android lets start the service, tries again)
            Log.w(TAG, "can't go back to the car", e)
            false
        }
    }

    /** Whether opening the phone app at [now] may call the car: see [AGAIN_MS] and [carSaidBye]. */
    internal fun worthCalling(now: Long, tried: Long, bye: Long): Boolean =
        (tried == 0L || now - tried >= AGAIN_MS) && (bye == 0L || now - bye >= CarLinkState.LEFT_MS)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
