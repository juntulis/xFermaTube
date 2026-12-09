// Based on AARE (GPL-3), app/src/main/java/net/prototux/aare/transport/TcpServer.kt (the adb part only).
package me.aap.fermata.projection.transport

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import me.aap.fermata.projection.ProjLog as Log
import net.prototux.aare.aap.Transport

/**
 * The developer head-unit server for desk tests: a head unit on the computer reaches it through
 * `adb forward tcp:5277 localabstract:xf_hu`. Only adb (uid shell, or root) may connect, so other
 * apps on the phone can't drive our projection.
 */
class AdbHeadUnitServer(private val onConnection: (Transport) -> Unit) {
    @Volatile private var local: LocalServerSocket? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var stopped = false

    fun start() {
        val l = LocalServerSocket(LOCAL_NAME)
        local = l
        thread = Thread({
            Log.i(TAG, "listening on @$LOCAL_NAME")
            while (!stopped) {
                try {
                    val socket = l.accept()
                    if (stopped) { runCatching { socket.close() }; break }
                    if (!allowed(socket)) continue
                    Log.i(TAG, "head unit connected through adb")
                    onConnection(LocalSocketTransport(socket))
                } catch (e: Exception) {
                    if (stopped) break
                    Log.w(TAG, "accept failed", e)
                    if (e is java.io.IOException) Thread.sleep(500)
                }
            }
        }, "xf-hu-local-server").apply { isDaemon = true; start() }
    }

    private fun allowed(socket: LocalSocket): Boolean {
        val uid = runCatching { socket.peerCredentials.uid }.getOrDefault(-1)
        if (uid == SHELL_UID || uid == ROOT_UID) return true
        Log.w(TAG, "refused a local connection from uid $uid")
        runCatching { socket.close() }
        return false
    }

    fun stop() {
        stopped = true
        runCatching { local?.close() }
        // close() doesn't always wake a blocked accept(): connect once so the thread sees [stopped].
        runCatching { LocalSocket().use { it.connect(LocalSocketAddress(LOCAL_NAME)) } }
        thread?.join(1000)
        thread = null
        local = null
    }

    companion object {
        /** Abstract unix socket name: `adb forward tcp:5277 localabstract:xf_hu`. */
        const val LOCAL_NAME = "xf_hu"
        private const val SHELL_UID = 2000
        private const val ROOT_UID = 0
        private const val TAG = "XfHeadUnitServer"
    }
}
