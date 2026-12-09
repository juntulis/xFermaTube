package me.aap.fermata.projection

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class CarLinkStateTest {
    private var runs = 0
    private val listener = Runnable { runs++ }
    private val saved = CarLinkState.post

    @Before
    fun setUp() {
        CarLinkState.post = { it.run() }
        CarLinkState.disconnected(null)
        CarLinkState.addListener(listener)
        runs = 0
    }

    @After
    fun tearDown() {
        CarLinkState.removeListener(listener)
        CarLinkState.disconnected(null)
        CarLinkState.post = saved
    }

    @Test
    fun transportFollowsTheSession() {
        val s = Any()
        assertNull(CarLinkState.transport())
        CarLinkState.connected(s, CarLinkState.WIFI)
        assertEquals("wifi", CarLinkState.transport())
        assertEquals(1, runs)
        CarLinkState.disconnected(s)
        assertNull(CarLinkState.transport())
        assertEquals(2, runs)
    }

    @Test
    fun nightModeIsUnknownUntilTheCarSays() {
        val s = Any()
        CarLinkState.connected(s, CarLinkState.USB)
        assertNull(CarLinkState.nightMode())
        CarLinkState.nightMode(s, true)
        assertEquals(true, CarLinkState.nightMode())
        assertEquals(2, runs)
        // The same again: no news.
        CarLinkState.nightMode(s, true)
        assertEquals(2, runs)
        CarLinkState.nightMode(s, false)
        assertEquals(false, CarLinkState.nightMode())
        assertEquals(3, runs)
        CarLinkState.disconnected(s)
        assertNull(CarLinkState.nightMode())
    }

    @Test
    fun anOldSessionCantChangeTheNewOnesState() {
        val old = Any()
        val new = Any()
        CarLinkState.connected(old, CarLinkState.WIFI)
        CarLinkState.connected(new, CarLinkState.USB)
        CarLinkState.nightMode(old, true)
        assertNull(CarLinkState.nightMode())
        CarLinkState.disconnected(old)
        assertEquals("usb", CarLinkState.transport())
        // A new session starts without the last one's night mode.
        CarLinkState.nightMode(new, true)
        CarLinkState.connected(old, CarLinkState.USB)
        assertNull(CarLinkState.nightMode())
    }

    @Test
    fun listenersCanBeRemoved() {
        CarLinkState.removeListener(listener)
        CarLinkState.connected(Any(), CarLinkState.USB)
        assertEquals(0, runs)
    }
}
