package me.aap.fermata.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's change from Wi-Fi to the cable, on a clock of its own. */
class CableHandoverTest {
    private class Fake : CableHandover.Host {
        var clock = 100_000L
        val timers = mutableListOf<Pair<Long, Runnable>>()
        /** What was done, with the seconds since the start. */
        val did = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var why: String? = null
        var links = 0
        var power = true
        var onReplug: (Boolean) -> Unit = {}
        /** The helper's time for it; null: it never answers. */
        var replugTakes: Long? = 500L

        override fun now() = clock
        override fun post(r: Runnable, delayMs: Long) {
            timers += clock + delayMs to r
        }
        override fun cancel(r: Runnable) {
            timers.removeAll { it.second === r }
        }
        override fun whyNotYet() = why
        override fun leaveWifi() { did += "leave" }
        override fun plugged() = power
        override fun replug(reset: Boolean, done: () -> Unit) {
            did += if (reset) "reset" else "replug"
            onReplug(reset)
            replugTakes?.let { post(Runnable { done() }, it) }
        }
        override fun dropBluetoothLink(): Boolean = (links > 0).also { if (it) { links--; did += "drop link" } }
        override fun backToWifi() { did += "back" }
        override fun log(what: String) { logs += what }

        fun pass(ms: Long) {
            val end = clock + ms
            while (true) {
                val next = timers.filter { it.first <= end }.minByOrNull { it.first } ?: break
                timers.remove(next)
                clock = maxOf(clock, next.first)
                next.second.run()
            }
            clock = end
        }
    }

    private val host = Fake()
    private val handover = CableHandover(host)

    /** On Wi-Fi for long. */
    private fun onWifi() {
        handover.wifiUp()
        host.pass(60_000)
    }

    private fun plug() = handover.usb(connected = true, accessory = false)
    private fun pull() = handover.usb(connected = false, accessory = false)

    /** The phone vanishes from the cable and reappears a moment later. */
    private fun blink() {
        pull()
        host.pass(300)
        plug()
    }

    @Test fun `the car takes the phone once it left Wi-Fi and came anew`() {
        onWifi()
        plug()
        host.pass(2_900)
        assertTrue("a car that takes the cable by itself is given the time", host.did.isEmpty())
        host.pass(200)
        assertEquals(listOf("leave"), host.did)
        assertTrue(handover.busy)
        host.pass(1_500)
        blink()
        pull()
        host.pass(500)
        handover.usb(connected = true, accessory = true)
        host.pass(1_000)
        handover.cableUp()
        assertFalse(handover.busy)
        host.pass(120_000)
        assertEquals(listOf("leave", "replug"), host.did)
    }

    /** The Taycan once took 7 s to find the phone, and the wait for it was over right then. */
    @Test fun `a car that finds the phone late still gets it`() {
        host.links = 1
        host.onReplug = { pull(); plug() }
        onWifi()
        plug()
        host.pass(3_000 + 1_500 + 500 + 11_000)
        assertEquals(listOf("leave", "replug"), host.did)
        handover.usb(connected = true, accessory = true)
        host.pass(2_000)
        handover.cableUp()
        host.pass(60_000)
        assertEquals("and keeps its Bluetooth link", listOf("leave", "replug"), host.did)
    }

    @Test fun `a car that starts the cable by itself is not disturbed`() {
        onWifi()
        plug()
        host.pass(1_000)
        handover.usb(connected = true, accessory = true)
        handover.cableUp()
        host.pass(60_000)
        assertTrue(host.did.isEmpty())
    }

    @Test fun `the cable already in when Wi-Fi starts`() {
        plug()
        host.pass(20_000)
        handover.wifiUp()
        host.pass(7_900)
        assertTrue(host.did.isEmpty())
        host.pass(200)
        assertEquals(listOf("leave"), host.did)
    }

    @Test fun `nobody on the cable - back to Wi-Fi once, and that cable is left alone`() {
        onWifi()
        plug()
        host.pass(4_600)
        blink()
        host.pass(20_000)
        assertEquals(listOf("leave", "replug", "back"), host.did)
        assertFalse(handover.busy)
        handover.wifiUp()
        host.pass(600_000)
        assertEquals(3, host.did.size)
    }

    @Test fun `once more without the Bluetooth link before giving up`() {
        host.links = 1
        host.onReplug = { pull(); plug() }
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals(listOf("leave", "replug", "drop link", "replug", "back"), host.did)
    }

    @Test fun `a phone that does not leave the cable is taken off it the other way`() {
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals(listOf("leave", "replug", "reset", "back"), host.did)
    }

    @Test fun `the other way is kept for the second try`() {
        host.links = 1
        host.onReplug = { reset -> if (reset) { pull(); plug() } }
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals(listOf("leave", "replug", "reset", "drop link", "reset", "back"), host.did)
    }

    @Test fun `a car that asked for the phone gets more time, and its Bluetooth link stays`() {
        host.links = 1
        onWifi()
        plug()
        host.pass(4_600)
        blink()
        host.pass(6_000)
        handover.usb(connected = true, accessory = true)
        host.pass(5_900)
        assertTrue(handover.busy)
        host.pass(200)
        assertEquals(listOf("leave", "replug", "back"), host.did)
    }

    @Test fun `pulled on the way - back to Wi-Fi`() {
        onWifi()
        plug()
        host.pass(3_100)
        pull()
        host.pass(4_100)
        assertEquals("nobody to be taken off a cable that is out", listOf("leave", "back"), host.did)
        assertFalse(handover.busy)
        host.pass(60_000)
        assertEquals(2, host.did.size)
    }

    @Test fun `pulled while the car is waited for - its Bluetooth link stays`() {
        host.links = 1
        host.onReplug = { pull(); plug() }
        onWifi()
        plug()
        host.pass(3_000 + 1_500 + 500 + 6_000)
        pull()
        host.pass(4_100)
        assertEquals(listOf("leave", "replug", "back"), host.did)
        assertFalse(handover.busy)
    }

    @Test fun `out for a moment just as Wi-Fi was left - the car is waited for as after a replug`() {
        onWifi()
        plug()
        host.pass(3_500)
        pull()
        host.pass(2_000)
        plug()
        assertEquals(listOf("leave"), host.did)
        assertTrue(handover.busy)
        host.pass(20_000)
        assertEquals(listOf("leave", "back"), host.did)
    }

    @Test fun `a helper that never answers does not hold it up for good`() {
        host.replugTakes = null
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals(listOf("leave", "replug", "reset", "back"), host.did)
        assertFalse(handover.busy)
    }

    @Test fun `an answer that comes after the car asked changes nothing`() {
        host.replugTakes = 3_000
        onWifi()
        plug()
        host.pass(4_600)
        handover.usb(connected = true, accessory = true)
        host.pass(5_800)
        assertTrue(handover.busy)
        handover.cableUp()
        host.pass(60_000)
        assertEquals(listOf("leave", "replug"), host.did)
    }

    @Test fun `the USB mode turned off meanwhile`() {
        onWifi()
        plug()
        host.pass(2_000)
        pull() // (as ProjectionService tells it)
        host.pass(60_000)
        assertTrue(host.did.isEmpty())
    }

    @Test fun `pulled before anything began - nothing happens`() {
        onWifi()
        plug()
        host.pass(2_000)
        pull()
        host.pass(60_000)
        assertTrue(host.did.isEmpty())
    }

    @Test fun `the next cable is tried again, but not for ever`() {
        repeat(2) {
            onWifi()
            plug()
            host.pass(60_000)
            assertEquals("back", host.did.last())
            pull()
            host.pass(10_000)
        }
        val n = host.did.size
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals(n, host.did.size)
        assertTrue(host.logs.last().contains("left alone too"))
    }

    @Test fun `a call holds it up, and is said once`() {
        host.why = "a call is on"
        onWifi()
        plug()
        host.pass(60_000)
        assertTrue(host.did.isEmpty())
        assertEquals(1, host.logs.size)
        host.why = null
        host.pass(5_000)
        assertEquals(listOf("leave", "replug"), host.did.take(2))
    }

    @Test fun `a cable session that breaks at once is not asked for again on that cable`() {
        onWifi()
        plug()
        host.pass(1_000)
        handover.cableUp()
        host.pass(5_000)
        handover.cableDown()
        handover.wifiUp()
        host.pass(600_000)
        assertTrue(host.did.isEmpty())
    }

    @Test fun `short cable sessions ended by pulling it are no failures`() {
        repeat(3) {
            onWifi()
            host.power = true
            plug()
            host.pass(1_000)
            handover.cableUp()
            host.pass(5_000)
            host.power = false
            pull()
            host.pass(200)
            handover.cableDown()
            host.pass(10_000)
        }
        onWifi()
        plug()
        host.pass(3_100)
        assertEquals(listOf("leave"), host.did)
    }

    /** As a hand pulls it: no power, and a moment later no USB. */
    private fun pullOut() {
        host.power = false
        host.pass(300)
        pull()
    }

    private fun putIn() {
        host.power = true
        host.pass(300)
        plug()
    }

    /** The Taycan, 2026-12-22 16:43: a session of 12 s, pulled, in again 3 s later; and after that four more times. */
    @Test fun `pulled for a moment only - it is a new cable`() {
        onWifi()
        plug()
        host.pass(4_600)
        blink()
        handover.cableUp()
        host.pass(12_000)
        handover.cableDown()
        assertTrue("the power's end is not known yet", handover.retake())
        host.power = false
        host.pass(300)
        assertEquals(listOf("leave", "replug", "back"), host.did)
        host.pass(2_000)
        host.power = true
        handover.wifiUp()
        host.pass(100)
        pull() // (the phone tells it late, 3 s after a car session)
        host.pass(700)
        plug()
        host.pass(8_000)
        assertEquals("asked for again", listOf("leave", "replug", "back", "leave"), host.did)
    }

    @Test fun `left alone, then pulled for a moment - it is tried again`() {
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals("back", host.did.last())
        handover.wifiUp()
        host.pass(60_000)
        val n = host.did.size
        pullOut()
        host.pass(1_500)
        putIn()
        host.pass(3_100)
        assertEquals(n + 1, host.did.size)
        assertEquals("leave", host.did.last())
    }

    @Test fun `the phone's USB mode changed by hand does not make it a new cable`() {
        onWifi()
        plug()
        host.pass(60_000)
        handover.wifiUp()
        host.pass(60_000)
        val n = host.did.size
        val logs = host.logs.size
        repeat(3) {
            blink()
            host.pass(5_000)
        }
        assertEquals(n, host.did.size)
        assertEquals("said once", logs, host.logs.size)
    }

    @Test fun `a session that broke off early is said to be the reason`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(5_000)
        handover.wifiUp()
        assertTrue(host.logs.last().contains("left alone until it is out"))
        host.pass(60_000)
        assertEquals(1, host.logs.count { it.contains("left alone until it is out") })
    }

    /** A bad plug, or a port that drops its power by itself: not from Wi-Fi to the cable and back without end. */
    @Test fun `a cable that comes and goes by itself is given up until it is out for longer`() {
        fun left() = host.did.count { it == "leave" }
        onWifi()
        plug()
        repeat(CableHandover.MAX_QUICK_PULLS + 1) {
            handover.wifiUp()
            host.pass(9_000)
            assertEquals(it + 1, left())
            handover.cableUp()
            host.pass(5_000)
            host.power = false
            handover.cableDown()
            assertFalse(handover.retake())
            host.pass(300)
            pull()
            host.pass(1_500)
            putIn()
        }
        handover.wifiUp()
        host.pass(60_000)
        assertEquals(CableHandover.MAX_QUICK_PULLS + 1, left())
        assertTrue(host.logs.last().contains("left alone until it is out"))
        pullOut()
        host.pass(5_000)
        putIn()
        host.pass(3_100)
        assertEquals(CableHandover.MAX_QUICK_PULLS + 2, left())
    }

    /** The wait for the car to open it is the old cable's: it is not to end up as the new one's failure. */
    @Test fun `pulled for a moment after the car asked again - it is a new cable`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(12_000)
        assertTrue(handover.retake())
        host.pass(1_000)
        blink()
        handover.usb(connected = true, accessory = true)
        host.pass(1_000)
        host.power = false
        host.pass(300)
        assertEquals(listOf("back"), host.did)
        assertFalse(handover.busy)
        host.pass(1_700)
        putIn()
        handover.wifiUp()
        host.pass(8_100)
        assertEquals("asked for again", listOf("back", "leave"), host.did)
    }

    /** No more waits for the car on it: the power is looked at all the same, as USB tells of the pull too late. */
    @Test fun `broke off too often, then pulled for a moment - it is a new cable`() {
        onWifi()
        plug()
        host.pass(1_000)
        repeat(CableHandover.MAX_RETAKES) {
            cableSession(5_000)
            assertTrue(handover.retake())
        }
        cableSession(5_000)
        assertFalse(handover.retake())
        host.pass(1_000)
        host.power = false
        host.pass(1_000)
        host.power = true
        host.pass(1_000)
        pull()
        host.pass(300)
        plug()
        cableSession(5_000)
        assertTrue("its breaks are counted anew", handover.retake())
    }

    @Test fun `a broken session's cable pulled much later - the break was a failure`() {
        repeat(2) {
            onWifi()
            host.power = true
            plug()
            host.pass(1_000)
            cableSession(5_000)
            assertTrue(handover.retake())
            pull()
            host.pass(5_000)
            host.power = false
            host.pass(10_000)
        }
        onWifi()
        host.power = true
        plug()
        host.pass(60_000)
        assertEquals("given up", listOf("back", "back"), host.did)
    }

    /** A cable session that breaks off after [ms]. */
    private fun cableSession(ms: Long) {
        handover.cableUp()
        host.pass(ms)
        handover.cableDown()
    }

    @Test fun `a session that broke off with the cable in - the car takes the phone again`() {
        onWifi()
        plug()
        host.pass(4_600)
        blink()
        cableSession(12_000)
        assertTrue(handover.retake())
        assertTrue(handover.busy)
        host.pass(1_000)
        blink()
        host.pass(1_000)
        handover.usb(connected = true, accessory = true)
        handover.cableUp()
        assertFalse(handover.busy)
        host.pass(600_000)
        assertEquals("no Wi-Fi in between", listOf("leave", "replug"), host.did)
    }

    @Test fun `the car does not take it again - back to Wi-Fi, and that cable is left alone`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(5_000)
        assertTrue(handover.retake())
        host.pass(6_800)
        assertTrue(host.did.isEmpty())
        host.pass(600)
        assertEquals(listOf("back"), host.did)
        assertFalse(handover.busy)
        handover.wifiUp()
        host.pass(600_000)
        assertEquals(1, host.did.size)
    }

    @Test fun `a car that asks for it again gets the time to open it`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(5_000)
        assertTrue(handover.retake())
        host.pass(6_000)
        handover.usb(connected = true, accessory = true)
        host.pass(5_900)
        assertTrue(handover.busy)
        host.pass(200)
        assertEquals(listOf("back"), host.did)
    }

    @Test fun `the cable was pulled - back to Wi-Fi as soon as that is known`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(60_000)
        assertTrue("not known yet", handover.retake())
        host.pass(200)
        host.power = false
        host.pass(200)
        assertEquals(listOf("back"), host.did)
        pull()
        host.pass(60_000)
        assertEquals(1, host.did.size)

        host.power = true
        cableSession(60_000)
        host.power = false
        assertFalse("known at once", handover.retake())
        assertFalse(handover.busy)
    }

    @Test fun `a cable that breaks off again and again is given up`() {
        onWifi()
        plug()
        host.pass(1_000)
        repeat(CableHandover.MAX_RETAKES) {
            cableSession(5_000)
            assertTrue(handover.retake())
        }
        cableSession(5_000)
        assertFalse(handover.retake())
        cableSession(60_000)
        assertTrue("that one lasted", handover.retake())
    }

    @Test fun `USB away for longer than a pulled cable, but the cable still gives power`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(12_000)
        assertTrue(handover.retake())
        pull()
        host.pass(5_500)
        assertTrue(host.did.isEmpty())
        plug()
        handover.usb(connected = true, accessory = true)
        handover.cableUp()
        host.pass(600_000)
        assertTrue(host.did.isEmpty())
    }

    @Test fun `a USB that stays away under power counts as failures, not as pulled cables`() {
        repeat(4) {
            onWifi()
            plug()
            host.pass(1_000)
            cableSession(5_000)
            assertTrue(handover.retake())
            pull()
            host.pass(20_000)
            assertEquals(List(it + 1) { "back" }, host.did)
        }
        onWifi()
        plug()
        host.pass(60_000)
        assertEquals("given up", 4, host.did.size)
    }

    @Test fun `waiting for the car on the cable counts as one failure`() {
        onWifi()
        plug()
        host.pass(1_000)
        cableSession(5_000)
        assertTrue(handover.retake())
        host.pass(10_000)
        pull()
        host.pass(10_000)
        onWifi()
        plug()
        host.pass(3_100)
        assertEquals("the next cable is tried", listOf("back", "leave"), host.did)
    }

    @Test fun `the Wi-Fi session ends by itself meanwhile`() {
        onWifi()
        plug()
        host.pass(1_000)
        handover.wifiDown()
        host.pass(60_000)
        assertTrue(host.did.isEmpty())
    }

    @Test fun `stopped on the way - nothing more happens`() {
        onWifi()
        plug()
        host.pass(3_100)
        handover.stop()
        assertFalse(handover.busy)
        host.pass(60_000)
        assertEquals(listOf("leave"), host.did)
    }
}
