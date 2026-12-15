package me.aap.fermata.projection

import me.aap.fermata.projection.transport.wireless.CableWifi
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/**
 * The car's own Wi-Fi for the rest of the app while the phone is on the cable: wireless debugging,
 * which starts the helper that brings the phone's sound to the car, works only with some Wi-Fi
 * connected, and in a car there is usually none. The running cable session asks the car for its
 * network (as Android Auto does on every head unit that offers wireless) and joins it; nothing of
 * it is stored. Without such a session (no car, a wireless one, a head unit without Wi-Fi) [join]
 * just says no.
 */
object CarWifiAccess {
    private val current = AtomicReference<CableWifi?>()

    /**
     * Joins the car's Wi-Fi; [onResult] runs once, on any thread, with whether it is joined. False
     * and no callback when there is no car on a cable to ask.
     */
    @JvmStatic
    fun join(onResult: Consumer<Boolean>): Boolean = current.get()?.join { onResult.accept(it) } ?: false

    /**
     * Leaves the network [join] brought (the cable session goes on). A session that ended has left
     * its network by itself, so this only ever concerns the running one.
     */
    @JvmStatic
    fun leave() {
        current.get()?.leave()
    }

    internal fun attach(wifi: CableWifi) {
        current.set(wifi)
    }

    internal fun detach(wifi: CableWifi) {
        current.compareAndSet(wifi, null)
    }
}
