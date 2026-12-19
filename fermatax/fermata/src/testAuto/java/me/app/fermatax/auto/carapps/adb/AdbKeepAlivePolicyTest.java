package me.app.fermatax.auto.carapps.adb;

import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.DAY_MS;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.ADB_WIFI_OFF;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.BUSY;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.CONNECT;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.ENABLE_AND_CONNECT;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.NOT_ELIGIBLE;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.RECENT;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.Decision.WAIT_WIFI;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.days;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.decide;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.recent;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.remainingMs;
import static me.app.fermatax.auto.carapps.adb.AdbKeepAlivePolicy.warn;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AdbKeepAlivePolicyTest {
	private static final long NOW = 1_800_000_000_000L;
	private static final long HOUR = 60 * 60 * 1000L;
	private static final long WEEK = 7 * DAY_MS;

	// decide(eligible, now, lastOk, starting, wifi, adbWifiOn, canWriteSecure)

	@Test public void nothingWhenNotEligible() {
		assertEquals(NOT_ELIGIBLE, decide(false, NOW, 0, false, true, true, true));
		assertEquals("not eligible wins over a recent connection",
				NOT_ELIGIBLE, decide(false, NOW, NOW - HOUR, false, true, true, true));
	}

	@Test public void skipsWhenAConnectionSucceededInTheLastDay() {
		assertEquals(RECENT, decide(true, NOW, NOW - HOUR, false, true, true, true));
		assertEquals(RECENT, decide(true, NOW, NOW - DAY_MS + 1, false, false, false, false));
		assertEquals(RECENT, decide(true, NOW, NOW, false, true, true, true));
	}

	@Test public void runsOnceADayHasPassed() {
		assertEquals(CONNECT, decide(true, NOW, NOW - DAY_MS, false, true, true, true));
		assertEquals(CONNECT, decide(true, NOW, NOW - 6 * DAY_MS, false, true, true, true));
	}

	@Test public void runsWithoutAnyRecordedConnection() {
		assertEquals(CONNECT, decide(true, NOW, 0, false, true, true, false));
	}

	@Test public void aClockSetBackDoesNotCountAsRecent() {
		assertFalse(recent(NOW, NOW + HOUR));
		assertEquals(CONNECT, decide(true, NOW, NOW + HOUR, false, true, true, true));
	}

	@Test public void leavesItToAStartInFlight() {
		assertEquals(BUSY, decide(true, NOW, 0, true, true, true, true));
		assertEquals(BUSY, decide(true, NOW, 0, true, true, false, true));
	}

	@Test public void waitsForWifi() {
		assertEquals(WAIT_WIFI, decide(true, NOW, 0, false, false, true, true));
		assertEquals(WAIT_WIFI, decide(true, NOW, 0, false, false, false, true));
	}

	@Test public void connectsWhenWirelessDebuggingIsOn() {
		assertEquals(CONNECT, decide(true, NOW, 0, false, true, true, true));
		assertEquals("no permission needed when it is on", CONNECT, decide(true, NOW, 0, false, true, true, false));
	}

	@Test public void switchesItOnOnlyWithThePermission() {
		assertEquals(ENABLE_AND_CONNECT, decide(true, NOW, 0, false, true, false, true));
		assertEquals(ADB_WIFI_OFF, decide(true, NOW, 0, false, true, false, false));
	}

	@Test public void recentNeedsARecord() {
		assertFalse(recent(NOW, 0));
		assertFalse(recent(NOW, -5));
		assertTrue(recent(NOW, NOW - 23 * HOUR));
		assertFalse(recent(NOW, NOW - 24 * HOUR));
	}

	@Test public void remainingCountsFromTheLastConnection() {
		assertEquals(WEEK - DAY_MS, remainingMs(NOW, NOW - DAY_MS, WEEK));
		assertEquals(0, remainingMs(NOW, NOW - 8 * DAY_MS, WEEK));
		assertEquals("no record: unknown", -1, remainingMs(NOW, 0, WEEK));
		assertEquals("timeout disabled by the user", Long.MAX_VALUE, remainingMs(NOW, NOW - 30 * DAY_MS, 0));
	}

	@Test public void warnsOnlyUnderTwoKnownDays() {
		assertFalse(warn(-1));
		assertFalse(warn(Long.MAX_VALUE));
		assertFalse(warn(2 * DAY_MS));
		assertTrue(warn(2 * DAY_MS - 1));
		assertTrue(warn(0));
		assertTrue(warn(remainingMs(NOW, NOW - 5 * DAY_MS - HOUR, WEEK)));
		assertFalse(warn(remainingMs(NOW, NOW - 4 * DAY_MS, WEEK)));
	}

	@Test public void daysRoundDown() {
		assertEquals(0, days(DAY_MS - 1));
		assertEquals(1, days(DAY_MS));
		assertEquals(0, days(-1));
	}
}
