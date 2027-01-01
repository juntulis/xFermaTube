package me.aap.fermata.projection.transport.wireless

import android.content.ContextWrapper
import net.prototux.aare.aap.wireless.WirelessBootstrap
import net.prototux.aare.aap.wireless.WirelessBootstrapException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class WirelessConnectorTest {
    /** The Android stubs answer null to everything: enough for what needs no Bluetooth. */
    private fun connector(returning: Boolean) = WirelessConnector(ContextWrapper(null), returning)

    private val unreachable = WirelessException("cannot reach the Android Auto service")
    private val silent = WirelessException("timed out", WirelessBootstrapException("timed out", whileNegotiating = true))

    @Test
    fun theFirstTryBackToACarIsShortFromItsFirstMessageOn() {
        val o = WirelessConnector.returnOptions(WirelessBootstrap.Options(), first = true)
        assertEquals(7_000L, o.firstMessageTimeoutMs)
        assertEquals(7_000L, o.messageTimeoutMs)
        assertEquals(1_500L, o.phoneStartDelayMs)
    }

    @Test
    fun anAdapterKeepsItsShorterWait() {
        val adapter = WirelessBootstrap.Options(firstMessageTimeoutMs = WirelessBootstrap.DONGLE_FIRST_MESSAGE_TIMEOUT_MS)
        assertEquals(WirelessBootstrap.DONGLE_FIRST_MESSAGE_TIMEOUT_MS, WirelessConnector.returnOptions(adapter, first = true).firstMessageTimeoutMs)
    }

    @Test
    fun theRedialHasTheFullWaitsButAsksAsSoon() {
        val usual = WirelessBootstrap.Options()
        assertEquals(usual.copy(phoneStartDelayMs = 1_500L), WirelessConnector.returnOptions(usual, first = false))
    }

    @Test
    fun aSilentCarIsRedialledSoonOnceThenAfterTheUsualWaits() {
        val c = connector(returning = true)
        assertEquals(1_000L, c.retryDelayMs(silent))
        assertEquals(10_000L, c.retryDelayMs(silent))
        assertEquals(20_000L, c.retryDelayMs(silent))
        assertNull(c.retryDelayMs(silent))
    }

    @Test
    fun theShortTryIsRedialledSoonAlsoWhenTheCarWasOutOfReachBefore() {
        val c = connector(returning = true)
        assertEquals(10_000L, c.retryDelayMs(unreachable))
        assertEquals(1_000L, c.retryDelayMs(silent))
        assertEquals(20_000L, c.retryDelayMs(silent))
        assertNull(c.retryDelayMs(silent))
    }

    @Test
    fun aCarNotReturnedToIsRedialledOnlyWhenItWasNotReady() {
        assertNull(connector(returning = false).retryDelayMs(unreachable))
        assertEquals(10_000L, connector(returning = false).retryDelayMs(silent))
    }

    @Test
    fun aCarThatWaitsToBeAskedIsAskedSoonOnce() {
        val c = connector(returning = false)
        c.willAsk = true
        assertEquals(1_000L, c.retryDelayMs(silent))
        assertEquals(10_000L, c.retryDelayMs(silent))
        assertEquals(20_000L, c.retryDelayMs(silent))
        assertNull(c.retryDelayMs(silent))
    }

    @Test
    fun theRedialOnTheWayBackToACarIsTheOneThatAsks() {
        val c = connector(returning = true)
        c.willAsk = true
        assertEquals(1_000L, c.retryDelayMs(silent))
        assertEquals(10_000L, c.retryDelayMs(silent))
    }

    /** The Taycan's stall of 2026-12-23: silent after pings every second; asked 4 s into it. */
    @Test
    fun aCarThatAnsweredPingsIsGoneAfterSixSilentSeconds() {
        var now = 1_000L
        val input = WirelessConnector.HeardInput(ByteArrayInputStream(ByteArray(100)), clock = { now })
        repeat(20) { now += 1_000; assertEquals(1, input.read(ByteArray(8), 0, 1)) }
        assertFalse(input.silentTooLong())
        now += 5_900
        assertFalse(input.silentTooLong())
        now += 100
        assertEquals(6_000L, input.silentMs())
        assertTrue(input.silentTooLong())
        // It comes back after all, and has shown that it can be silent that long
        assertEquals(0, input.read())
        now += 11_900
        assertFalse(input.silentTooLong())
        now += 100
        assertTrue(input.silentTooLong())
    }

    @Test
    fun aCarThatIsAlwaysQuietIsNotTakenForGone() {
        var now = 0L
        val input = WirelessConnector.HeardInput(ByteArrayInputStream(ByteArray(2)), clock = { now })
        now += 30_000
        input.read()
        now += 45_000
        assertFalse(input.silentTooLong())
        // The end of the stream is no word from the car
        input.read()
        now += 45_000
        assertEquals(-1, input.read())
        assertEquals(-1, input.read(ByteArray(4), 0, 4))
        assertEquals(45_000L, input.silentMs())
    }

    @Test
    fun aCancelledSeriesIsOver() {
        val c = connector(returning = true)
        c.standDown()
        assertNull(c.retryDelayMs(silent))
    }
}
