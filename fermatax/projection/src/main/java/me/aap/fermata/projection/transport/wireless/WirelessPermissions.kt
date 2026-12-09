// Permission lists ported from AARE (GPL-3), transport/wireless/WirelessConnector.kt.
package me.aap.fermata.projection.transport.wireless

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Runtime permissions wireless projection needs. */
object WirelessPermissions {
    /** Android 17: without it traffic to local addresses (the car's AAP server) is silently dropped. */
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val SDK_ANDROID_17 = 37

    /** Without these [WirelessConnector.connect] refuses to start. */
    fun required(): List<String> = buildList {
        // Before Android 12 the Bluetooth permissions are install-time ones.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
        // Wi-Fi network requests involve scans: location before Android 13, "nearby devices" since.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        else add(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /** Not strictly needed, but asked for together with [required]. */
    fun optional(context: Context): List<String> = buildList {
        // cancelDiscovery() before the RFCOMM connect; same "nearby devices" dialog as BLUETOOTH_CONNECT.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_SCAN)
        // Only where the platform defines it (Android 17+).
        if (Build.VERSION.SDK_INT >= SDK_ANDROID_17 && defined(context, ACCESS_LOCAL_NETWORK)) add(ACCESS_LOCAL_NETWORK)
    }

    /** Runtime permissions still not granted: request these (one dialog) before enabling wireless. */
    fun missing(context: Context): List<String> = (required() + optional(context)).filter { !granted(context, it) }

    internal fun missingRequired(context: Context): List<String> = required().filter { !granted(context, it) }

    internal fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun defined(context: Context, permission: String) =
        runCatching { context.packageManager.getPermissionInfo(permission, 0) }.isSuccess
}
