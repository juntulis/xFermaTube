// Ported from AARE (GPL-3): service/WirelessReceiver.kt and the SDP helpers of
// transport/wireless/WirelessAutoStarter.kt. Dropped: settings, DiagLog, companion-device start.
package me.aap.fermata.projection.transport.wireless

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Parcelable
import android.os.ParcelUuid
import me.aap.fermata.projection.ProjLog as Log
import me.aap.fermata.projection.ProjectionService
import net.prototux.aare.aap.wireless.SdpThrottle

/**
 * A paired car offering wireless Android Auto connected over Bluetooth (ACL_CONNECTED), or its
 * services were refreshed (ACTION_UUID): start [ProjectionService], which runs the connector.
 * Non-AA devices (the car's plain HFP/A2DP, headphones) get at most one SDP query per day, whose
 * answer comes back as ACTION_UUID. After an app update or a phone restart the car's Bluetooth may have
 * connected unseen: [WirelessReturn]. Disabled in the manifest; see [setEnabled].
 */
class WirelessReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> { WirelessReturn.connect(context, "the app was updated"); return }
            Intent.ACTION_BOOT_COMPLETED -> { WirelessReturn.connect(context, "the phone restarted"); return }
        }
        val device = deviceOf(intent) ?: return
        if (WirelessPermissions.missingRequired(context).isNotEmpty()) {
            Log.i(TAG, "${intent.action} ${Log.p(device.address)}: wireless permissions missing, ignored")
            return
        }
        val label = Log.p(WirelessConnector.deviceLabel(device))
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                if (bondState(device) != BluetoothDevice.BOND_BONDED) return
                if (WirelessConnector.isHeadUnit(device)) {
                    Log.i(TAG, "ACL_CONNECTED $label offers Android Auto wireless, connecting")
                    start(context, device.address)
                } else {
                    querySdpIfNeeded(context, device, "ACL_CONNECTED")
                }
            }
            BluetoothDevice.ACTION_UUID -> {
                val uuids = uuidsOf(intent)
                val pending = isSdpPending(context, device.address)
                clearSdpPending(context, device.address)
                val connected = WirelessConnector.isConnected(device)
                // Any app's SDP query broadcasts this. BONDING too: on first pairing the UUIDs arrive
                // before Android reports the bond.
                val headUnit = bondState(device) != BluetoothDevice.BOND_NONE &&
                    (WirelessConnector.hasAaUuid(uuids) || WirelessConnector.isHeadUnit(device))
                if (headUnit && (connected || pending)) {
                    Log.i(TAG, "ACTION_UUID $label acl=$connected pendingSdp=$pending offers Android Auto wireless, connecting")
                    start(context, device.address)
                } else if (pending || connected) {
                    Log.i(TAG, "ACTION_UUID $label acl=$connected pendingSdp=$pending: no Android Auto wireless")
                }
            }
        }
    }

    /** Android may refuse a foreground service start from the background: then a notification starts it. */
    private fun start(context: Context, address: String) {
        try {
            ProjectionService.startWireless(context, address)
        } catch (e: Exception) {
            Log.w(TAG, "can't start the service from the background, posting a notification", e)
            notifyCarNearby(context, address)
        }
    }

    private fun notifyCarNearby(context: Context, address: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Wireless projection", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val intent = Intent(context, ProjectionService::class.java)
            .setAction(ProjectionService.ACTION_WIRELESS).putExtra(ProjectionService.EXTRA_ADDRESS, address)
        val pi = PendingIntent.getForegroundService(context, NOTIFICATION_ID, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Car nearby")
            .setContentText("Tap to start xFermaTube wireless projection")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }.onFailure { Log.w(TAG, "can't post the notification", it) }
    }

    companion object {
        private const val TAG = WirelessLog.TAG
        private const val CHANNEL = "xf_wireless"
        private const val NOTIFICATION_ID = 0x5852
        private const val SDP_PREFS = "xf_wireless_sdp"
        private const val KEY_TS = "ts:"
        private const val KEY_PENDING = "pending:"

        /** Turns the manifest receiver on or off (wireless projection mode). */
        fun setEnabled(context: Context, on: Boolean) {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, WirelessReceiver::class.java),
                if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP)
        }

        fun isEnabled(context: Context): Boolean = context.packageManager.getComponentEnabledSetting(
            ComponentName(context, WirelessReceiver::class.java)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        /**
         * `fetchUuidsWithSdp()` only when [SdpThrottle] allows it (no cached UUIDs, or not queried
         * for ~24 h), so the car's own HFP/A2DP isn't queried on every start. True if it was started.
         */
        @SuppressLint("MissingPermission")
        internal fun querySdpIfNeeded(context: Context, device: BluetoothDevice, trigger: String): Boolean {
            val now = System.currentTimeMillis()
            val cached = runCatching { device.uuids }.getOrNull()
            if (!SdpThrottle().shouldQuery(
                    bonded = bondState(device) == BluetoothDevice.BOND_BONDED,
                    hasAaUuid = WirelessConnector.hasAaUuid(cached),
                    cachedUuidsEmpty = cached.isNullOrEmpty(),
                    lastQueriedAtMs = lastSdpQueryMs(context, device.address),
                    nowMs = now,
                )
            ) return false
            recordSdpQuery(context, device.address, now)
            val started = runCatching { device.fetchUuidsWithSdp() }.getOrDefault(false)
            if (!started) clearSdpPending(context, device.address)
            Log.i(TAG, "$trigger ${Log.p(WirelessConnector.deviceLabel(device))} sdp=${if (started) "requested" else "refused"}")
            return started
        }

        private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(SDP_PREFS, Context.MODE_PRIVATE)

        private fun lastSdpQueryMs(context: Context, address: String): Long? {
            val key = KEY_TS + address.uppercase()
            val p = prefs(context)
            return if (p.contains(key)) p.getLong(key, 0L) else null
        }

        private fun recordSdpQuery(context: Context, address: String, now: Long) {
            val a = address.uppercase()
            prefs(context).edit().putLong(KEY_TS + a, now).putBoolean(KEY_PENDING + a, true).apply()
        }

        private fun isSdpPending(context: Context, address: String) =
            prefs(context).getBoolean(KEY_PENDING + address.uppercase(), false)

        private fun clearSdpPending(context: Context, address: String) {
            prefs(context).edit().putBoolean(KEY_PENDING + address.uppercase(), false).apply()
        }

        @SuppressLint("MissingPermission")
        private fun bondState(device: BluetoothDevice) =
            runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)

        private fun deviceOf(intent: Intent): BluetoothDevice? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) { // typed getters are buggy on 13, like IntentCompat
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

        private fun uuidsOf(intent: Intent): Array<ParcelUuid>? {
            val raw: Array<out Parcelable>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) { // typed getters are buggy on 13, like IntentCompat
                intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID, ParcelUuid::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
            }
            return raw?.filterIsInstance<ParcelUuid>()?.toTypedArray()
        }
    }
}
