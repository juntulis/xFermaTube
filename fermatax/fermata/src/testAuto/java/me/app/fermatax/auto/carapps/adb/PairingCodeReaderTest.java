package me.app.fermatax.auto.carapps.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import me.app.fermatax.auto.carapps.adb.PairingCodeReader.Node;

public class PairingCodeReaderTest {
	private static final String S = "com.android.settings:id/";

	@Test
	public void englishDialogTexts() {
		assertEquals("482913", PairingCodeReader.findInTexts(Arrays.asList(
				"Pair with device", "Wi‑Fi pairing code", "482913", "IP address & Port", "192.168.1.23:37451",
				"Cancel")));
	}

	@Test
	public void localizedDialogTextsAndSpaces() {
		assertEquals("004211", PairingCodeReader.findInTexts(Arrays.asList(
				"Susieti su įrenginiu", "„Wi-Fi“ susiejimo kodas", " 004211 ", "IP adresas ir prievadas",
				"10.0.0.7:41005", "Atšaukti")));
	}

	@Test
	public void aospViewIds() {
		assertEquals("123456", PairingCodeReader.find(Arrays.asList(
				new Node("android:id/alertTitle", "Pair with device"),
				new Node(S + "pairing_code_title", "Wi-Fi pairing code"),
				new Node(S + "pairing_code", "123456"),
				new Node(S + "ip_addr_title", "IP address & Port"),
				new Node(S + "ip_addr", "192.168.0.5:38211"),
				new Node("android:id/button2", "Cancel"))));
	}

	@Test
	public void samsungLikeLayout() {
		// One UI: the dialog content in nested containers with view ids, the title in a separate node, upper-case button
		assertEquals("907314", PairingCodeReader.find(Arrays.asList(
				new Node("android:id/parentPanel", null),
				new Node("android:id/alertTitle", "Pair with device"),
				new Node(S + "l_pairing_six_digit", null),
				new Node(null, "Wi-Fi pairing code"),
				new Node(S + "pairing_code", "907314"),
				new Node(null, "IP address & Port"),
				new Node(null, "IP address & Port 192.168.43.110:44673"),
				new Node("android:id/button2", "CANCEL"))));
	}

	@Test
	public void codeByViewIdWithoutIpText() {
		assertEquals("555012", PairingCodeReader.find(Collections.singletonList(new Node(S + "pairing_code", "555012"))));
	}

	@Test
	public void ipViewIdAloneMarksTheDialog() {
		assertEquals("700001", PairingCodeReader.find(Arrays.asList(
				new Node(null, "700001"), new Node(S + "ip_addr", "")))); // the address not filled in yet
	}

	@Test
	public void ipv6Address() {
		assertEquals("246810", PairingCodeReader.findInTexts(Arrays.asList("246810", "[fe80::1c2:3ff:fe4a:5b6c%wlan0]:40001")));
		assertEquals("246810", PairingCodeReader.findInTexts(Arrays.asList("246810", "fe80::1c2:3ff:fe4a:5b6c:40001")));
	}

	@Test
	public void noIpPortNoCode() {
		assertNull(PairingCodeReader.findInTexts(Arrays.asList("Wi-Fi pairing code", "482913", "Cancel")));
		assertNull(PairingCodeReader.findInTexts(Arrays.asList("Battery", "123456", "12:34", "12:34:56")));
	}

	@Test
	public void twoDifferentSixDigitNumbersYieldNothing() {
		assertNull(PairingCodeReader.findInTexts(Arrays.asList("482913", "IP address & Port", "192.168.1.23:37451",
				"100200")));
	}

	@Test
	public void sameCodeTwiceIsFine() {
		// the text and the content description of one node
		assertEquals("482913", PairingCodeReader.findInTexts(Arrays.asList("482913", "482913", "192.168.1.23:37451")));
	}

	@Test
	public void otherNumbersIgnored() {
		assertEquals("482913", PairingCodeReader.findInTexts(Arrays.asList(
				"Device name: Galaxy Z Fold8", "Build 2026120", "12345", "1234567", "Code 654321 expires", "48 29 13",
				"482913", "192.168.1.23:37451", "4829130")));
		// a port of 6 digits is not a port, and the address alone holds no code
		assertNull(PairingCodeReader.findInTexts(Arrays.asList("192.168.1.23:374512", "Wireless debugging")));
		assertNull(PairingCodeReader.findInTexts(Arrays.asList("IP address & Port", "192.168.1.23:37451")));
		// non-ASCII digits are not a code
		assertNull(PairingCodeReader.findInTexts(Arrays.asList("٤٨٢٩١٣","192.168.1.23:37451")));
	}

	@Test
	public void viewIdCodeWinsOverOtherNumbers() {
		assertEquals("111222", PairingCodeReader.find(Arrays.asList(
				new Node(null, "999888"), new Node(S + "pairing_code", "111222"), new Node(null, "10.1.1.1:5555"))));
	}

	@Test
	public void bigWindowYieldsNothing() {
		List<Node> nodes = new ArrayList<>();
		for (int i = 0; i <= PairingCodeReader.MAX_NODES; i++) nodes.add(new Node(null, "row " + i));
		nodes.add(new Node(null, "482913"));
		nodes.add(new Node(null, "192.168.1.23:37451"));
		assertNull(PairingCodeReader.find(nodes));
	}

	@Test
	public void emptyAndNullNodes() {
		assertNull(PairingCodeReader.find(Collections.emptyList()));
		assertNull(PairingCodeReader.find(null));
		assertNull(PairingCodeReader.find(Arrays.asList(null, new Node(null, null), new Node("x", null))));
	}

	@Test
	public void settingsPackages() {
		assertTrue(PairingCodeReader.isSettingsPackage("com.android.settings"));
		assertTrue(PairingCodeReader.isSettingsPackage("com.samsung.android.settings"));
		// exact names only: any app may name itself com.samsung.android.settings.<anything>
		assertFalse(PairingCodeReader.isSettingsPackage("com.samsung.android.settings.intelligence"));
		assertFalse(PairingCodeReader.isSettingsPackage("com.samsung.android.settings.fake"));
		assertFalse(PairingCodeReader.isSettingsPackage("com.samsung.android.settingsx"));
		assertFalse(PairingCodeReader.isSettingsPackage("com.android.settings.intelligence"));
		assertFalse(PairingCodeReader.isSettingsPackage("com.android.settingsx"));
		assertFalse(PairingCodeReader.isSettingsPackage("com.whatsapp"));
		assertFalse(PairingCodeReader.isSettingsPackage(null));
	}

	@Test
	public void settingsPackageMustBeASystemApp() {
		List<String> asked = new ArrayList<>();
		java.util.function.Predicate<String> systemApps = p -> {
			asked.add(p);
			return p.equals("com.android.settings");
		};
		assertTrue(PairingCodeReader.isSystemSettingsPackage("com.android.settings", systemApps));
		// a sideloaded app under Samsung's name on a phone without it
		assertFalse(PairingCodeReader.isSystemSettingsPackage("com.samsung.android.settings", systemApps));
		assertFalse(PairingCodeReader.isSystemSettingsPackage("com.whatsapp", systemApps));
		assertFalse(PairingCodeReader.isSystemSettingsPackage(null, systemApps));
		assertEquals("only the two names are looked up",
				Arrays.asList("com.android.settings", "com.samsung.android.settings"), asked);
	}
}
