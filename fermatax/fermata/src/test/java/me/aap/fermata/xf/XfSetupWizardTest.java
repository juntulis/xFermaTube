package me.aap.fermata.xf;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.xf.XfSetupWizard.Action;
import me.aap.fermata.xf.XfSetupWizard.Row;
import me.aap.fermata.xf.XfSetupWizard.Snapshot;
import me.aap.fermata.xf.XfSetupWizard.Status;

/** The car setup checklist: rows from live state, the guided mode's next step and skips, the start rule, the report. */
public class XfSetupWizardTest {

	/** Android Auto mode, everything in order, no car sound. */
	private static Snapshot aaGood() {
		Snapshot s = new Snapshot();
		s.projectionAvailable = true;
		s.projection = false;
		s.androidAutoOn = true;
		s.install = XfInstallFix.Verdict.GOOD;
		s.installFixAvailable = true;
		s.aaSourcesConfirmed = true;
		s.notificationsEnabled = true;
		s.microphone = true;
		return s;
	}

	/** Projection mode, everything in order, car sound paired over wireless debugging and running. */
	private static Snapshot projGood() {
		Snapshot s = new Snapshot();
		s.projectionAvailable = true;
		s.projection = true;
		s.androidAutoOn = false;
		s.phoneApps = PhoneAppsStatus.READY_ADB;
		s.adbKeyPresent = true;
		s.developerOptions = 1;
		s.usbDebugging = 1;
		s.writeSecureSettings = true;
		s.helperRunning = true;
		s.notificationsEnabled = true;
		s.notificationAccess = true;
		s.coarseLocation = true;
		s.weatherLocation = true;
		s.microphone = true;
		s.certificates = 1;
		return s;
	}

	private static List<String> keys(List<Row> rows) {
		List<String> k = new ArrayList<>();
		for (Row r : rows) k.add(r.key);
		return k;
	}

	private static Row row(List<Row> rows, String key) {
		for (Row r : rows) if (r.key.equals(key)) return r;
		return null;
	}

	@Test
	public void androidAutoModeRowsInSetupOrderAllGreen() {
		List<Row> rows = XfSetupWizard.rows(aaGood());
		assertEquals(List.of(XfSetupWizard.MODE, XfSetupWizard.AA_APP, XfSetupWizard.INSTALL, XfSetupWizard.AA_SOURCES,
				XfSetupWizard.MICROPHONE), keys(rows));
		for (Row r : rows) assertEquals(r.key, Status.OK, r.status);
		assertNull(XfSetupWizard.nextStep(rows, Collections.emptySet()));
		assertArrayEquals(new int[]{0, 0}, XfSetupWizard.counts(rows, Collections.emptySet()));
		assertTrue(XfSetupWizard.redRequired(rows).isEmpty());
	}

	@Test
	public void projectionModeRowsHaveNoInstallRecordButWeatherCallsAndCertificate() {
		List<Row> rows = XfSetupWizard.rows(projGood());
		assertEquals(List.of(XfSetupWizard.MODE, XfSetupWizard.AA_APP, XfSetupWizard.PAIRING, XfSetupWizard.DEV_OPTIONS,
				XfSetupWizard.WSS, XfSetupWizard.HELPER, XfSetupWizard.NOTIFICATIONS, XfSetupWizard.LOCATION,
				XfSetupWizard.CALLS, XfSetupWizard.MICROPHONE, XfSetupWizard.CERTIFICATE), keys(rows));
		for (Row r : rows) assertEquals(r.key, Status.OK, r.status);
		assertEquals("projection", row(rows, XfSetupWizard.MODE).token);
		assertEquals("by cable: no wireless row", null, row(rows, XfSetupWizard.WIRELESS));
	}

	@Test
	public void wirelessPermissionsOnlyWhenWirelessWasChosen() {
		Snapshot s = projGood();
		s.wireless = true;
		s.wirelessPermissions = false;
		List<Row> rows = XfSetupWizard.rows(s);
		assertEquals(XfSetupWizard.WIRELESS, rows.get(1).key);
		Row w = rows.get(1);
		assertEquals(Status.FAIL, w.status);
		assertTrue(w.required);
		assertEquals(Action.WIRELESS_PERMISSIONS, w.action);
		assertEquals("missing", w.token);
		assertEquals(w, XfSetupWizard.nextStep(rows, Collections.emptySet()));

		s.wirelessPermissions = true;
		Row ok = row(XfSetupWizard.rows(s), XfSetupWizard.WIRELESS);
		assertEquals(Status.OK, ok.status);
		assertEquals("granted", ok.token);

		// Android Auto mode never asks for them
		Snapshot aa = aaGood();
		aa.wireless = true;
		assertNull(row(XfSetupWizard.rows(aa), XfSetupWizard.WIRELESS));
	}

	@Test
	public void noModeRowWithoutProjection() {
		Snapshot s = aaGood();
		s.projectionAvailable = false;
		assertNull(row(XfSetupWizard.rows(s), XfSetupWizard.MODE));
	}

	@Test
	public void androidAutoAppMustMatchTheMode() {
		Snapshot aa = aaGood();
		aa.androidAutoOn = false;
		Row off = row(XfSetupWizard.rows(aa), XfSetupWizard.AA_APP);
		assertEquals(Status.FAIL, off.status);
		assertTrue(off.required);
		assertEquals(Action.ANDROID_AUTO_APP, off.action);

		aa.androidAutoOn = null;
		Row missing = row(XfSetupWizard.rows(aa), XfSetupWizard.AA_APP);
		assertEquals(Status.FAIL, missing.status);
		assertEquals(Action.GET_ANDROID_AUTO, missing.action);

		Snapshot proj = projGood();
		proj.androidAutoOn = true;
		Row on = row(XfSetupWizard.rows(proj), XfSetupWizard.AA_APP);
		assertEquals(Status.FAIL, on.status);
		assertTrue(on.required);
		assertEquals(Action.ANDROID_AUTO_APP, on.action);

		proj.androidAutoOn = null;
		assertEquals(Status.OK, row(XfSetupWizard.rows(proj), XfSetupWizard.AA_APP).status);
	}

	@Test
	public void installRecordVerdicts() {
		Snapshot s = aaGood();
		s.install = XfInstallFix.Verdict.BAD;
		Row bad = row(XfSetupWizard.rows(s), XfSetupWizard.INSTALL);
		assertEquals(Status.FAIL, bad.status);
		assertTrue(bad.required);
		assertEquals(Action.INSTALL_FIX, bad.action);

		s.installFixAvailable = false;
		bad = row(XfSetupWizard.rows(s), XfSetupWizard.INSTALL);
		assertEquals("no fix here: nothing to tap", Action.NONE, bad.action);
		assertFalse(bad.actionable());

		s.install = null;
		assertEquals(Status.WARN, row(XfSetupWizard.rows(s), XfSetupWizard.INSTALL).status);
	}

	@Test
	public void unknownSourcesIsTheDriversWord() {
		Snapshot s = aaGood();
		s.aaSourcesConfirmed = false;
		Row r = row(XfSetupWizard.rows(s), XfSetupWizard.AA_SOURCES);
		assertEquals(Status.WARN, r.status);
		assertEquals(Action.AA_SOURCES_DONE, r.action);
	}

	@Test
	public void pairingAndHelperStates() {
		Snapshot s = projGood();
		s.adbKeyPresent = false;
		Row noKey = row(XfSetupWizard.rows(s), XfSetupWizard.PAIRING);
		assertEquals(Status.FAIL, noKey.status);
		assertTrue(noKey.required);
		assertEquals(Action.PHONE_APPS_SETUP_AGAIN, noKey.action);

		s = projGood();
		s.phoneApps = PhoneAppsStatus.FAILED; // only a failure a new pairing cures
		s.helperRunning = false;
		s.helperFailure = "adb_pairing_required";
		List<Row> rows = XfSetupWizard.rows(s);
		assertEquals(Status.FAIL, row(rows, XfSetupWizard.PAIRING).status);
		assertEquals(Action.PHONE_APPS_SETUP_AGAIN, row(rows, XfSetupWizard.HELPER).action);

		// No Wi-Fi is not a pairing problem: the pairing stays green, the helper waits
		s.phoneApps = PhoneAppsStatus.READY_ADB;
		s.helperFailure = "no_wifi";
		s.recoveryPending = true;
		rows = XfSetupWizard.rows(s);
		assertEquals(Status.OK, row(rows, XfSetupWizard.PAIRING).status);
		Row helper = row(rows, XfSetupWizard.HELPER);
		assertEquals(Status.WARN, helper.status);
		assertEquals("waiting_for_wifi", helper.token);
		assertNotNull(helper.literal);

		s.recoveryPending = false;
		s.phoneApps = PhoneAppsStatus.READY_ADB;
		s.helperFailure = null;
		assertEquals(Action.START_HELPER, row(XfSetupWizard.rows(s), XfSetupWizard.HELPER).action);

		s.helperStarting = true;
		assertEquals(Status.INFO, row(XfSetupWizard.rows(s), XfSetupWizard.HELPER).status);
	}

	@Test
	public void notSetUpIsAmberButARevokedPairingIsRedAndRequired() {
		Snapshot s = projGood();
		s.phoneApps = PhoneAppsStatus.NEEDS_SETUP;
		s.helperRunning = false;
		List<Row> rows = XfSetupWizard.rows(s);
		Row pairing = row(rows, XfSetupWizard.PAIRING);
		assertEquals(Status.WARN, pairing.status);
		assertEquals(Action.PHONE_APPS_SETUP, pairing.action);
		assertNull("not set up: the wireless debugging rows wait for the setup", row(rows, XfSetupWizard.DEV_OPTIONS));
		assertNotNull(row(rows, XfSetupWizard.NOTIFICATIONS));

		s.helperFailure = "adb_pairing_required";
		pairing = row(XfSetupWizard.rows(s), XfSetupWizard.PAIRING);
		assertEquals(Status.FAIL, pairing.status);
		assertTrue(pairing.required);
		assertEquals(Action.PHONE_APPS_SETUP_AGAIN, pairing.action);
	}

	@Test
	public void carSoundOffShowsNoCarSoundRows() {
		Snapshot s = projGood();
		s.phoneApps = PhoneAppsStatus.OFF;
		List<Row> rows = XfSetupWizard.rows(s);
		assertNull(row(rows, XfSetupWizard.PAIRING));
		assertNull(row(rows, XfSetupWizard.HELPER));
		assertNull(row(rows, XfSetupWizard.NOTIFICATIONS));
	}

	@Test
	public void rootNeedsNoDeveloperOptions() {
		Snapshot s = projGood();
		s.phoneApps = PhoneAppsStatus.READY_ROOT;
		s.developerOptions = 0;
		List<Row> rows = XfSetupWizard.rows(s);
		assertEquals("root", row(rows, XfSetupWizard.PAIRING).token);
		assertNull(row(rows, XfSetupWizard.DEV_OPTIONS));
		assertNull(row(rows, XfSetupWizard.WSS));
	}

	@Test
	public void developerOptions() {
		Snapshot s = projGood();
		s.developerOptions = 0;
		Row r = row(XfSetupWizard.rows(s), XfSetupWizard.DEV_OPTIONS);
		assertEquals(Status.FAIL, r.status);
		assertFalse("the helper can still be set up again later", r.required);
		assertEquals(Action.BUILD_NUMBER, r.action);

		s.developerOptions = 1;
		s.usbDebugging = 0;
		assertEquals(Status.WARN, row(XfSetupWizard.rows(s), XfSetupWizard.DEV_OPTIONS).status);

		s.usbDebugging = -1;
		assertEquals(Status.INFO, row(XfSetupWizard.rows(s), XfSetupWizard.DEV_OPTIONS).status);

		// Known off, USB debugging unreadable: still red, with the fix
		s.developerOptions = 0;
		r = row(XfSetupWizard.rows(s), XfSetupWizard.DEV_OPTIONS);
		assertEquals(Status.FAIL, r.status);
		assertEquals(Action.BUILD_NUMBER, r.action);

		s = projGood();
		s.writeSecureSettings = false;
		assertEquals(Status.WARN, row(XfSetupWizard.rows(s), XfSetupWizard.WSS).status);
	}

	@Test
	public void weatherCallsMicrophoneAndCertificate() {
		Snapshot s = projGood();
		s.weatherLocation = false;
		Row w = row(XfSetupWizard.rows(s), XfSetupWizard.LOCATION);
		assertEquals(Status.WARN, w.status);
		assertEquals("while_in_use", w.token);
		s.coarseLocation = false;
		assertEquals("off", row(XfSetupWizard.rows(s), XfSetupWizard.LOCATION).token);
		// A typed city needs no location at all
		s.weatherCity = true;
		Row city = row(XfSetupWizard.rows(s), XfSetupWizard.LOCATION);
		assertEquals(Status.OK, city.status);
		assertEquals("city", city.token);
		assertEquals(Action.WEATHER, city.action);

		s.notificationAccess = false;
		assertEquals(Action.NOTIFICATION_ACCESS, row(XfSetupWizard.rows(s), XfSetupWizard.CALLS).action);
		s.restrictedHint = true;
		assertEquals(Action.RESTRICTED_SETTINGS, row(XfSetupWizard.rows(s), XfSetupWizard.CALLS).action);

		s.microphone = false;
		assertEquals(Action.MICROPHONE, row(XfSetupWizard.rows(s), XfSetupWizard.MICROPHONE).action);

		s.certificates = 0;
		Row c = row(XfSetupWizard.rows(s), XfSetupWizard.CERTIFICATE);
		assertEquals("optional: grey, not amber", Status.INFO, c.status);
		assertFalse(c.actionable());
	}

	@Test
	public void nextStepTakesRedRequiredFirstAndPassesSkips() {
		Snapshot s = aaGood();
		s.microphone = false;          // amber, earlier rows fine
		s.aaSourcesConfirmed = false;  // amber, before the microphone
		s.androidAutoOn = false;       // red required
		List<Row> rows = XfSetupWizard.rows(s);
		assertEquals(XfSetupWizard.AA_APP, XfSetupWizard.nextStep(rows, Collections.emptySet()).key);
		assertEquals(XfSetupWizard.AA_SOURCES, XfSetupWizard.nextStep(rows, Set.of(XfSetupWizard.AA_APP)).key);
		assertEquals(XfSetupWizard.MICROPHONE,
				XfSetupWizard.nextStep(rows, Set.of(XfSetupWizard.AA_APP, XfSetupWizard.AA_SOURCES)).key);
		assertNull(XfSetupWizard.nextStep(rows,
				Set.of(XfSetupWizard.AA_APP, XfSetupWizard.AA_SOURCES, XfSetupWizard.MICROPHONE)));
		// A skipped row stays in the list
		assertTrue(XfSetupWizard.report(rows, Set.of(XfSetupWizard.MICROPHONE)).contains("microphone: warn skipped"));
		assertArrayEquals(new int[]{1, 1}, XfSetupWizard.counts(rows, Set.of(XfSetupWizard.MICROPHONE)));
	}

	@Test
	public void aSkipLastsUntilTheRowTurnsGreen() {
		Snapshot s = aaGood();
		s.microphone = false;
		Set<String> kept = XfSetupWizard.keepSkips(XfSetupWizard.rows(s), Set.of(XfSetupWizard.MICROPHONE));
		assertEquals(Set.of(XfSetupWizard.MICROPHONE), kept);
		s.microphone = true;
		assertTrue(XfSetupWizard.keepSkips(XfSetupWizard.rows(s), kept).isEmpty());
	}

	@Test
	public void guidedSetupOpensAtFirstStartAndWhenARequiredRowNewlyTurnsRed() {
		assertTrue(XfSetupWizard.dueAtStart(false, Set.of(), Set.of()));
		assertFalse(XfSetupWizard.dueAtStart(true, Set.of(), Set.of()));
		assertFalse("still red as when shown", XfSetupWizard.dueAtStart(true, Set.of("a"), Set.of("a")));
		assertTrue(XfSetupWizard.dueAtStart(true, Set.of("a", "b"), Set.of("a")));
		// A row that turned green is forgotten, so breaking again opens the setup again
		Set<String> remembered = XfSetupWizard.stillRed(Set.of(), Set.of("a"));
		assertTrue(remembered.isEmpty());
		assertTrue(XfSetupWizard.dueAtStart(true, Set.of("a"), remembered));
	}

	@Test
	public void redRequiredIgnoresRedOptionalRows() {
		Snapshot s = projGood();
		s.developerOptions = 0;           // red, not required
		s.androidAutoOn = true;           // red, required
		assertEquals(Set.of(XfSetupWizard.AA_APP), XfSetupWizard.redRequired(XfSetupWizard.rows(s)));
	}

	@Test
	public void reportHasOnlyKeysStatusesAndTokens() {
		Snapshot s = projGood();
		s.helperRunning = false;
		s.helperFailure = "adb_wifi_refused";
		String r = XfSetupWizard.report(XfSetupWizard.rows(s), Collections.emptySet());
		for (String line : r.split("\n")) {
			assertTrue(line, line.matches("[a-z_]+: (ok|warn|fail|info)( required)?( skipped)? \\([a-z_0-9 =\\-]+\\)"));
		}
		assertTrue(r, r.contains("car_sound_pairing: ok (paired key=true)"));
		assertTrue(r, r.contains("car_sound_helper: warn (wifi_refused)"));
		s.phoneApps = PhoneAppsStatus.FAILED;
		r = XfSetupWizard.report(XfSetupWizard.rows(s), Collections.emptySet());
		assertTrue(r, r.contains("car_sound_pairing: fail required (paired key=true failed)"));
		assertTrue(r, r.contains("phone_certificate: ok (stored)"));
	}
}
