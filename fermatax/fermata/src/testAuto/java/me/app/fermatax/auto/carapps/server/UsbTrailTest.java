package me.app.fermatax.auto.carapps.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class UsbTrailTest {
	private static final long NOW = 1_797_946_737_000L;

	private static String line(long ms, String text) {
		return new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(new Date(ms)) + " " + text;
	}

	@Test public void asksForThatTimeAndItsTagsOnly() {
		String cmd = String.join(" ", UsbTrail.command(NOW));
		assertTrue(cmd, cmd.startsWith("logcat -d "));
		assertTrue(cmd, cmd.contains("-T " + line(NOW, "-s UsbDeviceManager:V")));
	}

	@Test public void keepsTheLinesUpToTheEnd() {
		String before = line(NOW - 1_000, "D/UsbDeviceManager( 1): Setting USB config to accessory,adb");
		String at = line(NOW, "I/adbd ( 2): exiting");
		String out = "--------- beginning of main\n" + before + "\r\n" + at + "\n"
				+ line(NOW + 5_000, "I/adbd ( 3): later") + "\n";
		assertEquals(before + "\n" + at, UsbTrail.pick(out, NOW + 3_000));
	}

	@Test public void whatNamesANetworkOrAKeyStaysOut() {
		String out = line(NOW, "D/AdbDebuggingManager( 1): network bssid=x ssid=Home") + "\n"
				+ line(NOW, "D/AdbDebuggingManager( 1): Received public key abc") + "\n"
				+ line(NOW, "D/UsbDeviceManager( 1): serial 123") + "\n"
				+ line(NOW, "D/AdbDebuggingManager( 1): publicKey=abc") + "\n"
				+ line(NOW, "I/adbd ( 2): client 0a:1b:2c:3d:4e:5f") + "\n"
				+ line(NOW, "I/adbd ( 2): cert 00112233445566778899aabb") + "\n";
		assertEquals("", UsbTrail.pick(out, NOW));
	}

	@Test public void itIsShortAndKeepsTheLastLines() {
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < 100; i++) out.append(line(NOW + i, "I/adbd ( 2): no " + i + " " + "x".repeat(500))).append('\n');
		String[] lines = UsbTrail.pick(out.toString(), NOW + 1_000).split("\n");
		assertEquals(UsbTrail.MAX_LINES, lines.length);
		assertTrue(lines[lines.length - 1].contains(": no 99 "));
		for (String l : lines) assertTrue(l.length() <= UsbTrail.MAX_CHARS);
	}
}
