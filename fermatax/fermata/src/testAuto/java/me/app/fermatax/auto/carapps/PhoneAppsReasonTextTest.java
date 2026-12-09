package me.app.fermatax.auto.carapps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import me.aap.fermata.ui.carapps.PhoneAppsReasonText;
import me.aap.fermata.ui.carapps.PhoneAppsReasonText.Kind;

/** I7: one mapping from the helper's reason codes to the driver's words, for the car pane and the phone row. */
public class PhoneAppsReasonTextTest {
	/** Every code CarDisplayClient records as server_failed, plus none and null. */
	private static final String[] REASONS = {"no_channel", "adb_pairing_required", "no_wifi", "adb_wifi_refused",
			"adb_failed", "root_failed", "max_retries_exceeded", "startup_timeout", "null_context", "null_binder",
			"null_interface", "turned_off", "version_mismatch", "link_to_death_failed", "none", null};

	@Test
	public void eachReasonMapsToItsKind() {
		assertEquals(Kind.SETUP, PhoneAppsReasonText.kind(true, "no_channel", false));
		assertEquals(Kind.PAIR_AGAIN, PhoneAppsReasonText.kind(true, "adb_pairing_required", false));
		assertEquals(Kind.NO_WIFI, PhoneAppsReasonText.kind(true, "no_wifi", false));
		assertEquals(Kind.WAITING_FOR_WIFI, PhoneAppsReasonText.kind(true, "no_wifi", true));
		assertEquals(Kind.WIFI_REFUSED, PhoneAppsReasonText.kind(true, "adb_wifi_refused", false));
		assertEquals(Kind.WIFI_REFUSED, PhoneAppsReasonText.kind(true, "adb_wifi_refused", true));
		assertEquals(Kind.RETRY, PhoneAppsReasonText.kind(true, "adb_failed", false));
		assertEquals(Kind.RETRY, PhoneAppsReasonText.kind(true, "max_retries_exceeded", true));
		assertEquals(Kind.RETRY, PhoneAppsReasonText.kind(true, "startup_timeout", false));
		assertEquals(Kind.RETRY, PhoneAppsReasonText.kind(true, null, false));
		assertEquals(Kind.RETRY, PhoneAppsReasonText.kind(true, "something_new", false));
	}

	@Test
	public void notFailedIsWaitingWhileTheJobIsQueuedElseNothing() {
		assertEquals(Kind.WAITING_FOR_WIFI, PhoneAppsReasonText.kind(false, null, true));
		assertEquals(Kind.WAITING_FOR_WIFI, PhoneAppsReasonText.kind(false, "adb_failed", true));
		assertNull(PhoneAppsReasonText.kind(false, null, false));
		assertNull(PhoneAppsReasonText.kind(false, "no_wifi", false));
	}

	/** F4: Fix (pair again) only where a new pairing is the cure. */
	@Test
	public void onlyPairingFailuresNeedPairing() {
		assertTrue(PhoneAppsReasonText.needsPairing("adb_pairing_required"));
		assertTrue(PhoneAppsReasonText.needsPairing("no_channel"));
		for (String r : REASONS) {
			if ("adb_pairing_required".equals(r) || "no_channel".equals(r)) continue;
			assertFalse(String.valueOf(r), PhoneAppsReasonText.needsPairing(r));
		}
	}

	/** F5: no code reaches the driver, in any text, for any kind. */
	@Test
	public void noTextShowsACode() {
		for (String r : REASONS) {
			for (boolean pending : new boolean[]{false, true}) {
				Kind k = PhoneAppsReasonText.kind(true, r, pending);
				for (String text : new String[]{PhoneAppsReasonText.carHeadline(k), PhoneAppsReasonText.carLine(k),
						PhoneAppsReasonText.phoneText(k)}) {
					assertFalse(r + ": " + text, text.contains("_"));
					if (r != null) assertFalse(r + ": " + text, text.contains(r));
				}
				assertFalse(PhoneAppsReasonText.carHeadline(k).isEmpty());
				assertFalse(PhoneAppsReasonText.phoneText(k).isEmpty());
			}
		}
	}

	@Test
	public void theTextsSayWhatTheReviewAsked() {
		assertEquals("Waiting for Wi‑Fi: starts by itself", PhoneAppsReasonText.phoneText(Kind.WAITING_FOR_WIFI));
		assertEquals("Car sound and Waze start by themselves when the phone is next on Wi‑Fi.",
				PhoneAppsReasonText.carLine(Kind.WAITING_FOR_WIFI));
		assertEquals("Could not start. Tap to try again.", PhoneAppsReasonText.phoneText(Kind.RETRY));
		assertTrue(PhoneAppsReasonText.phoneText(Kind.PAIR_AGAIN).startsWith("Pair once more"));
		assertTrue(PhoneAppsReasonText.carHeadline(Kind.PAIR_AGAIN).startsWith("Pair once more"));
		assertTrue(PhoneAppsReasonText.carLine(Kind.WIFI_REFUSED).contains("allow wireless debugging for this Wi‑Fi"));
	}

	/** Without the tick Android refuses wireless debugging on this Wi-Fi again: both texts say to tick it. */
	@Test
	public void aRefusedWifiSaysToTurnOnWirelessDebuggingAndAlwaysAllowThisNetwork() {
		assertEquals("Always allow on this network", PhoneAppsReasonText.ALWAYS_ALLOW);
		assertTrue(PhoneAppsReasonText.carLine(Kind.WIFI_REFUSED).contains(PhoneAppsReasonText.ALWAYS_ALLOW));
		String phone = PhoneAppsReasonText.phoneText(Kind.WIFI_REFUSED);
		assertTrue(phone, phone.startsWith("Turn on Wireless debugging"));
		assertTrue(phone, phone.contains(PhoneAppsReasonText.ALWAYS_ALLOW));
	}

	/** F18: the car points to the page by the label the phone really shows. */
	@Test
	public void theCarPointsToTheRealSettingsPage() {
		assertEquals("Settings › Car sound and Waze", PhoneAppsReasonText.SETTINGS);
		assertTrue(PhoneAppsReasonText.carLine(Kind.SETUP).contains(PhoneAppsReasonText.SETTINGS));
		assertTrue(PhoneAppsReasonText.carLine(Kind.PAIR_AGAIN).contains(PhoneAppsReasonText.SETTINGS));
		for (Kind k : Kind.values()) {
			String all = PhoneAppsReasonText.carHeadline(k) + PhoneAppsReasonText.carLine(k) + PhoneAppsReasonText.phoneText(k);
			assertFalse(k.name(), all.contains("Addons") || all.contains("FermataX") || all.contains("Diagnostics"));
		}
	}

	/** F18: the English Phone Apps strings name pages and the app as xFermaTube shows them. */
	@Test
	public void phoneAppsStringsUseTheRealLabels() throws Exception {
		java.io.File f = new java.io.File("src/main/res/values/car_apps_strings.xml");
		if (!f.isFile()) f = new java.io.File("fermata/src/main/res/values/car_apps_strings.xml");
		String xml = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
		assertFalse(xml.contains("Addons &gt;"));
		assertFalse(xml.contains("in Addons"));
		assertFalse(xml.contains("open Addons"));
		assertFalse(xml.contains("FermataX"));
		assertFalse(xml.contains("Settings &gt; Diagnostics"));
		assertFalse("contradicts Start now", xml.contains("needed only once"));
		assertTrue(xml.contains("Settings &gt; Car sound and Waze"));
	}
}
