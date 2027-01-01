package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import me.aap.fermata.xf.XfCarCert.Info;

public class XfCertNoticeTest {
	private static final long DAY = 24 * 3600_000L, NOW = 1_800_000_000_000L;

	private static Info ends(String name, long days) {
		return new Info(name, NOW + days * DAY);
	}

	@Test
	public void nothingToTellWithoutAnImportedCertificateOrWhileItLasts() {
		assertNull(XfCertNotice.ending(List.of(), NOW));
		assertNull(XfCertNotice.ending(List.of(ends("a", 15)), NOW));
		assertNull(XfCertNotice.ending(List.of(new Info("unreadable", 0)), NOW));
	}

	@Test
	public void tellsInTheLastTwoWeeksAndAfterTheEnd() {
		assertEquals("a", XfCertNotice.ending(List.of(ends("a", 14)), NOW).name());
		assertEquals("a", XfCertNotice.ending(List.of(ends("a", 0)), NOW).name());
		assertEquals("a", XfCertNotice.ending(List.of(ends("a", -30)), NOW).name());
		assertTrue(ends("a", 0).expired(NOW));
		assertFalse(ends("a", 1).expired(NOW));
	}

	@Test
	public void theOneThatLastsLongestCounts() {
		assertNull(XfCertNotice.ending(List.of(ends("old", -5), ends("new", 90)), NOW));
		assertEquals("b", XfCertNotice.ending(List.of(ends("a", -5), ends("b", 3), new Info("c", 0)), NOW).name());
	}

	@Test
	public void closedForADayOnly() {
		assertFalse(XfCertNotice.closed(0, NOW));
		assertTrue(XfCertNotice.closed(NOW, NOW));
		assertTrue(XfCertNotice.closed(NOW - 19 * 3600_000L, NOW));
		assertFalse(XfCertNotice.closed(NOW - 20 * 3600_000L, NOW));
		// The phone's clock was set back: not hidden for longer than a day because of it
		assertFalse(XfCertNotice.closed(NOW + DAY, NOW));
	}
}
