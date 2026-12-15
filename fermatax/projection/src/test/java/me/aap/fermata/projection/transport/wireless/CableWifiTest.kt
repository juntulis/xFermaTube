package me.aap.fermata.projection.transport.wireless

import net.prototux.aare.aap.wireless.WifiCredentials
import net.prototux.aare.aap.wireless.WifiSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class CableWifiTest {
    private val results = LinkedBlockingQueue<Boolean>()
    private var asked = 0
    private var canAsk = true
    private val nets = ArrayList<FakeNet>()
    private var missing = emptyList<String>()
    private var joins = true
    /** Holds a join until released, to act while it runs. */
    private var gate: CountDownLatch? = null

    private inner class FakeNet : CableWifi.Net {
        @Volatile var released = 0
        @Volatile var joining = CountDownLatch(1)
        private val cancelled = CountDownLatch(1)

        override fun join(credentials: WifiCredentials): Boolean {
            joining.countDown()
            gate?.let { g ->
                // As the real one: a release ends the wait.
                while (!g.await(10, TimeUnit.MILLISECONDS)) if (cancelled.count == 0L) return false
            }
            return joins && cancelled.count != 0L
        }

        override fun release() {
            released++
            cancelled.countDown()
        }
    }

    private fun wifi() = CableWifi(
        askCar = { asked++; canAsk },
        newNetwork = { FakeNet().also { synchronized(nets) { nets += it } } },
        permitted = { missing },
    )

    private fun creds(
        ssid: String = "CarNet", password: String = "a passphrase", security: WifiSecurity = WifiSecurity.WPA2_PERSONAL,
    ) = WifiCredentials(ssid = ssid, password = password, bssid = "AA:BB:CC:DD:EE:FF", security = security, securityMode = 5, accessPointType = null)

    private fun result() = results.poll(5, TimeUnit.SECONDS) ?: error("no result")

    @Test
    fun theCarIsAskedAndItsNetworkJoinedThenLeft() {
        val w = wifi()
        assertTrue(w.join { results += it })
        assertEquals(1, asked)
        w.onCredentials(creds())
        assertTrue(result())
        assertEquals(1, nets.size)
        assertEquals(0, nets[0].released)

        assertTrue("joined already: no second question", w.join { results += it })
        assertTrue(result())
        assertEquals(1, asked)

        w.leave()
        assertEquals(1, nets[0].released)
        w.leave()
        assertEquals("left once", 1, nets[0].released)
    }

    @Test
    fun oneQuestionServesAllWhoWait() {
        val w = wifi()
        assertTrue(w.join { results += it })
        assertTrue(w.join { results += it })
        assertEquals(1, asked)
        w.onCredentials(creds())
        assertTrue(result())
        assertTrue(result())
        w.onCredentials(creds()) // an answer nobody asked for
        assertEquals(1, nets.size)
    }

    @Test
    fun withoutAnOpenChannelTheJoinFailsAtOnce() {
        canAsk = false
        val w = wifi()
        assertTrue(w.join { results += it })
        assertFalse(result())
        assertEquals(0, nets.size)
        canAsk = true
        assertTrue("the next one asks again", w.join { results += it })
        w.onCredentials(creds())
        assertTrue(result())
    }

    @Test
    fun missingPermissionsOrAClosedSessionSayNo() {
        missing = listOf("android.permission.NEARBY_WIFI_DEVICES")
        val w = wifi()
        assertFalse(w.join { results += it })
        assertEquals(0, asked)
        missing = emptyList()
        w.close()
        assertFalse(w.join { results += it })
        assertEquals(0, asked)
    }

    @Test
    fun whatTheCarSendsIsCheckedBeforeAnyJoin() {
        for (bad in listOf(
            creds(ssid = ""),
            creds(password = ""),
            creds(security = WifiSecurity.OPEN),
            creds(password = "", security = WifiSecurity.OPEN),
            creds(security = WifiSecurity.UNSUPPORTED),
        )) {
            val w = wifi()
            assertTrue(w.join { results += it })
            w.onCredentials(bad)
            assertFalse(result())
        }
        assertEquals("nothing was joined", 0, nets.size)
    }

    @Test
    fun aJoinThatFailsReleasesItsRequest() {
        joins = false
        val w = wifi()
        assertTrue(w.join { results += it })
        w.onCredentials(creds())
        assertFalse(result())
        assertEquals(1, nets[0].released)
        w.leave()
        assertEquals("nothing left to leave", 1, nets[0].released)
    }

    @Test
    fun aSessionThatEndsWhileJoiningEndsTheJoinAndKeepsNoNetwork() {
        gate = CountDownLatch(1)
        val w = wifi()
        assertTrue(w.join { results += it })
        w.onCredentials(creds())
        val net = run {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (synchronized(nets) { nets.isEmpty() } && System.nanoTime() < end) Thread.sleep(5)
            synchronized(nets) { nets[0] }
        }
        assertTrue(net.joining.await(5, TimeUnit.SECONDS))
        w.close()
        assertFalse("the one who waited hears it failed", result())
        assertTrue("the request is dropped", net.released >= 1)
        assertEquals("told once", null, results.poll(300, TimeUnit.MILLISECONDS))
        assertFalse(w.join { results += it })
    }

    @Test
    fun theCredentialsNeverShowInTheirText() {
        val c = creds(password = "very-secret-passphrase")
        assertFalse(c.toString().contains("very-secret-passphrase"))
    }
}
