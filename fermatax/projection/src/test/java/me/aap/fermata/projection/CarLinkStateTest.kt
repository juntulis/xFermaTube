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
    fun aCableTakesOverAtNightWithoutAFlashOfDay() {
        val wifi = Any()
        val cable = Any()
        CarLinkState.connected(wifi, CarLinkState.WIFI)
        CarLinkState.nightMode(wifi, true)
        runs = 0
        CarLinkState.connected(cable, CarLinkState.USB, goesOn = true)
        assertEquals("usb", CarLinkState.transport())
        assertEquals(true, CarLinkState.nightMode())
        assertEquals(1, runs)
        // The replaced session ends later: the car is still there.
        CarLinkState.disconnected(wifi)
        assertEquals("usb", CarLinkState.transport())
        assertEquals(1, runs)
        CarLinkState.nightMode(cable, false)
        assertEquals(false, CarLinkState.nightMode())
    }

    @Test
    fun drivingIsWhatTheCarOfThisSessionSays() {
        val wifi = Any()
        val cable = Any()
        CarLinkState.connected(wifi, CarLinkState.WIFI)
        assertNull(CarLinkState.driving())
        runs = 0
        assertEquals(true, CarLinkState.driving(wifi, true))
        // The same again: no news.
        assertEquals(false, CarLinkState.driving(wifi, true))
        assertEquals(1, runs)
        // The cable plugged in on the way: still driving until the new session hears from the car.
        CarLinkState.connected(cable, CarLinkState.USB, goesOn = true)
        assertEquals(true, CarLinkState.driving())
        assertEquals(false, CarLinkState.driving(wifi, false))
        assertEquals(true, CarLinkState.driving())
        assertEquals(true, CarLinkState.driving(cable, false))
        assertEquals(false, CarLinkState.driving())
        CarLinkState.disconnected(cable)
        assertNull(CarLinkState.driving())
        // Another car: not known yet.
        CarLinkState.connected(wifi, CarLinkState.WIFI)
        assertNull(CarLinkState.driving())
    }

    @Test
    fun aFailedConnectSoonAfterASessionIsTheCarLeaving() {
        // No session yet: a failed connect is a real failure.
        assertEquals(false, CarLinkState.carJustLeft(5_000, CarLinkState.NO_SESSION))
        assertEquals(true, CarLinkState.carJustLeft(1_000 + 37_000, 1_000))
        assertEquals(true, CarLinkState.carJustLeft(1_000 + CarLinkState.LEFT_MS - 1, 1_000))
        // Long after the drive the car is expected to answer again.
        assertEquals(false, CarLinkState.carJustLeft(1_000 + CarLinkState.LEFT_MS, 1_000))
        val saved = CarLinkState.lastSessionEnd
        try {
            CarLinkState.lastSessionEnd = 2_000
            assertEquals(true, CarLinkState.carJustLeft(3_000))
        } finally {
            CarLinkState.lastSessionEnd = saved
        }
    }

    @Test
    fun listenersCanBeRemoved() {
        CarLinkState.removeListener(listener)
        CarLinkState.connected(Any(), CarLinkState.USB)
        assertEquals(0, runs)
    }
}
