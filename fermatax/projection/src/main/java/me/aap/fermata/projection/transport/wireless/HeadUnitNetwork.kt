// Ported from AARE (GPL-3), app/src/main/java/net/prototux/aare/transport/wireless/HeadUnitNetwork.kt.
// Dropped: the Android 8/9 path (WifiConfiguration), pre-approval (ShellWifi), DevLog.
package me.aap.fermata.projection.transport.wireless

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.SystemClock
import me.aap.fermata.projection.ProjLog
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.wireless.JoinResult
import net.prototux.aare.aap.wireless.WifiCredentials
import net.prototux.aare.aap.wireless.WifiSecurity
import net.prototux.aare.aap.wireless.WppStatus
import java.net.Inet4Address
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The head unit's Wi-Fi for one session: a [WifiNetworkSpecifier] request gives an app-private,
 * local-only network (no internet, never the default route) that lasts while the request is
 * registered. Sockets must be bound to [network]. Android may show a "connect to device" dialog
 * the first time (pinning the BSSID lets it skip the dialog later). Android 10+ only.
 */
@SuppressLint("MissingPermission") // checked by WirelessConnector before use
internal class HeadUnitNetwork(
    context: Context,
    private val log: AapLog,
    /** How long the request may take, user approval included. */
    private val timeoutMs: Long,
    private val matchBssid: Boolean = true,
) {
    private val context = context.applicationContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)

    /** The joined network; null until [join] succeeded. */
    @Volatile var network: Network? = null
        private set
    @Volatile var ssid: String? = null
        private set
    /** Called (on a ConnectivityManager thread) when the joined network goes away. */
    @Volatile var onLost: (() -> Unit)? = null

    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var pending: CompletableFuture<JoinResult>? = null
    @Volatile private var released = false
    private val prefs = context.getSharedPreferences("xf_car_wifi", Context.MODE_PRIVATE)

    /** Blocks until the phone has an IPv4 address on the head unit's network, or fails. */
    fun join(credentials: WifiCredentials): JoinResult {
        if (released) return JoinResult.Failed(WppStatus.WIFI_NETWORK_UNAVAILABLE, "cancelled")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return JoinResult.Failed(WppStatus.WIFI_NETWORK_UNAVAILABLE, "wireless projection needs Android 10 or newer")
        }
        if (wifi?.isWifiEnabled != true) {
            // Apps cannot turn Wi-Fi on since Android 10; the head unit shows its own hint for this status.
            return JoinResult.Failed(WppStatus.PHONE_WIFI_DISABLED, "Wi-Fi is turned off on the phone")
        }
        ssid = credentials.ssid
        findExisting(credentials)?.let { return it }
        return request(credentials)
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun request(credentials: WifiCredentials): JoinResult {
        val specifier = try {
            specifier(credentials)
        } catch (e: IllegalArgumentException) {
            return JoinResult.Failed(WppStatus.WIFI_INCORRECT_CREDENTIALS, "unusable credentials: ${e.message}")
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val result = CompletableFuture<JoinResult>()
        pending = result
        val hint = channelHint(credentials)
        val asked = SystemClock.elapsedRealtime()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                log.i("wireless: the car's Wi-Fi available as $n after ${SystemClock.elapsedRealtime() - asked} ms" +
                    if (hint > 0 && Build.VERSION.SDK_INT >= 35) " (looked on $hint MHz first)" else "")
                network = n
                connectivity.getLinkProperties(n)?.let { if (ipv4(it) != null) result.complete(joined(it)) }
            }

            // Where the car's Wi-Fi is, for the next join: Android then looks there first.
            override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
                val mhz = (caps.transportInfo as? WifiInfo)?.frequency ?: return
                if (n == network && mhz > 0 && mhz != hint) rememberChannel(credentials, mhz)
            }

            // onAvailable can come before DHCP results are visible; wait for an IPv4 address.
            override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) {
                if (n == network && ipv4(lp) != null) result.complete(joined(lp))
            }

            // Not found within the timeout, or the user declined the dialog.
            override fun onUnavailable() {
                result.complete(JoinResult.Failed(WppStatus.WIFI_NETWORK_UNAVAILABLE,
                    "network \"${credentials.ssid}\" not found, or the connection request was declined"))
            }

            override fun onLost(n: Network) {
                if (n != network) return
                log.w("wireless: lost the head unit's network")
                // Null either way: a link kept for the next session waits for onAvailable to bring it back.
                network = null
                if (result.isDone) onLost?.invoke()
            }
        }
        callback = cb
        log.i("wireless: requesting the car's Wi-Fi ${ProjLog.p(credentials.ssid)} (${credentials.security}); Android may ask to approve")
        connectivity.requestNetwork(request, cb, timeoutMs.toInt())
        if (released) { // raced with release()
            runCatching { connectivity.unregisterNetworkCallback(cb) }
            return JoinResult.Failed(WppStatus.WIFI_NETWORK_UNAVAILABLE, "cancelled")
        }
        return try {
            result.get(timeoutMs + 5_000, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            JoinResult.Failed(WppStatus.WIFI_NETWORK_UNAVAILABLE, "no address on \"${credentials.ssid}\" after ${timeoutMs / 1000} s")
        }
    }

    /** Drops the network request (Android then disconnects from the head unit). Idempotent. */
    fun release() {
        released = true
        pending?.complete(JoinResult.Failed(WppStatus.WIFI_NETWORK_UNAVAILABLE, "cancelled"))
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        network = null
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun specifier(c: WifiCredentials): WifiNetworkSpecifier {
        val builder = WifiNetworkSpecifier.Builder().setSsid(c.ssid)
        val bssid = c.bssid
        if (matchBssid && bssid != null) builder.setBssid(MacAddress.fromString(bssid))
        when (c.security) {
            WifiSecurity.OPEN -> {}
            // A transition-mode (WPA2/WPA3) access point accepts a WPA2 PSK, also from phones without SAE.
            WifiSecurity.WPA2_PERSONAL, WifiSecurity.WPA2_WPA3_PERSONAL -> builder.setWpa2Passphrase(c.password)
            WifiSecurity.WPA3_PERSONAL -> builder.setWpa3Passphrase(c.password)
            WifiSecurity.UNSUPPORTED -> throw IllegalArgumentException("security mode ${c.securityMode} is not supported")
        }
        // Without it Android scans every channel before it joins: 2..29 s in the 2026-12-10/11 logs.
        // Only a preference: a car that moved to another channel is still found by the full scan.
        val mhz = channelHint(c)
        if (mhz > 0 && Build.VERSION.SDK_INT >= 35) {
            runCatching { builder.setPreferredChannelsFrequenciesMhz(intArrayOf(mhz)) }
                .onFailure { log.w("wireless: channel hint $mhz MHz not taken: ${it.message}") }
        }
        return builder.build()
    }

    /** The frequency this car's Wi-Fi had at the last join, 0 if unknown. Keyed by a hash: no names stored. */
    private fun channelHint(c: WifiCredentials) = runCatching { prefs.getInt(channelKey(c), 0) }.getOrDefault(0)

    private fun rememberChannel(c: WifiCredentials, mhz: Int) {
        if (prefs.getInt(channelKey(c), 0) == mhz) return
        prefs.edit().putInt(channelKey(c), mhz).apply()
        log.i("wireless: the car's Wi-Fi is on $mhz MHz, remembered for the next join")
    }

    private fun channelKey(c: WifiCredentials) = "mhz." + Integer.toHexString((c.ssid + "/" + (c.bssid ?: "")).lowercase().hashCode())

    /**
     * If the phone already is on that SSID (and BSSID, when given), reuse that network: a specifier
     * request could tear it down and rebuild it. Reading SSIDs needs location; without it we just
     * make the request.
     */
    private fun findExisting(c: WifiCredentials): JoinResult? {
        val ssid = c.ssid
        val wantBssid = if (matchBssid) c.bssid else null
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val found = CompletableFuture<Network>()
        val listen = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Since Android 12 the SSID is only in the capabilities' WifiInfo, and only with this flag.
            object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
                    val info = caps.transportInfo as? WifiInfo ?: return
                    if (unquote(info.ssid) == ssid && bssidMatches(info.bssid, wantBssid)) onExistingFound(n, found, this)
                }
                override fun onLost(n: Network) = onExistingLost(n, found)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                @Suppress("DEPRECATION") // the only way to read the SSID on Android 10/11
                override fun onAvailable(n: Network) {
                    val info = wifi?.connectionInfo
                    if (unquote(info?.ssid) == ssid && bssidMatches(info?.bssid, wantBssid)) onExistingFound(n, found, this)
                }
                override fun onLost(n: Network) = onExistingLost(n, found)
            }
        }
        connectivity.registerNetworkCallback(listen, cb)
        // Callbacks for networks that are already up arrive right after registration.
        val n = runCatching { found.get(EXISTING_LOOKUP_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        val lp = n?.let { connectivity.getLinkProperties(it) }
        if (n == null || lp == null || ipv4(lp) == null || released) {
            runCatching { connectivity.unregisterNetworkCallback(cb) }
            return null
        }
        // Keep the listen callback for the session: it reports when that network goes away.
        log.i("wireless: already connected to the car's Wi-Fi, using that network")
        network = n
        callback = cb
        return joined(lp)
    }

    /** The first match ends the lookup; a later one (the car's Wi-Fi back after a loss) becomes [network]. */
    private fun onExistingFound(n: Network, found: CompletableFuture<Network>, cb: ConnectivityManager.NetworkCallback) {
        if (found.complete(n) || callback !== cb || released || n == network) return
        log.i("wireless: the car's Wi-Fi is back as $n")
        network = n
    }

    private fun onExistingLost(n: Network, found: CompletableFuture<Network>) {
        if (n != network || !found.isDone) return
        log.w("wireless: lost the head unit's network")
        // Null either way: a link kept for the next session waits for the network to come back.
        network = null
        onLost?.invoke()
    }

    private fun joined(lp: LinkProperties): JoinResult.Joined {
        val gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) lp.dhcpServerAddress else null
        return JoinResult.Joined(localAddress = ipv4(lp)?.hostAddress, gateway = gateway?.hostAddress)
    }

    private fun ipv4(lp: LinkProperties) = lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address }

    /** No BSSID wanted matches anything; otherwise the current one must be known and equal. */
    private fun bssidMatches(actual: String?, wanted: String?) = wanted == null || actual.equals(wanted, ignoreCase = true)

    private fun unquote(s: String?) = s?.removeSurrounding("\"")

    private companion object {
        const val EXISTING_LOOKUP_MS = 700L
    }
}
