package me.aap.fermata.ui.fragment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Test;

import me.aap.fermata.R;
import me.aap.fermata.ui.carapps.CarAppsChecks;
import me.aap.fermata.ui.carapps.PhoneAppsGuide.Page;
import me.aap.fermata.ui.carapps.PhoneAppsStatus;
import me.aap.fermata.ui.carapps.RootState;
import me.aap.fermata.ui.policy.RuntimeHostMode;

public class PhoneAppsPrefsBuilderTest {

	@Test
	public void thePageIsInPhoneSettingsOnAutoWhereSupported() {
		assertTrue(PhoneAppsPrefsBuilder.shouldAdd(true, true, RuntimeHostMode.PHONE));
		assertFalse("Mobile flavor", PhoneAppsPrefsBuilder.shouldAdd(false, true, RuntimeHostMode.PHONE));
		assertFalse("unsupported", PhoneAppsPrefsBuilder.shouldAdd(true, false, RuntimeHostMode.PHONE));
		assertFalse("car screen settings", PhoneAppsPrefsBuilder.shouldAdd(true, true, RuntimeHostMode.AA_PROJECTION));
		assertFalse(PhoneAppsPrefsBuilder.shouldAdd(true, true, RuntimeHostMode.MIRROR));
	}

	@Test
	public void theReportButtonNeedsTheAutoBackend() {
		assertTrue(PhoneAppsPrefsBuilder.shouldAddReport(true, true, true, RuntimeHostMode.PHONE));
		assertFalse("Mobile flavor", PhoneAppsPrefsBuilder.shouldAddReport(false, true, true, RuntimeHostMode.PHONE));
		assertFalse("no backend", PhoneAppsPrefsBuilder.shouldAddReport(true, true, false, RuntimeHostMode.PHONE));
		assertFalse("unsupported", PhoneAppsPrefsBuilder.shouldAddReport(true, false, true, RuntimeHostMode.PHONE));
		assertFalse("car screen", PhoneAppsPrefsBuilder.shouldAddReport(true, true, true, RuntimeHostMode.AA_PROJECTION));
	}

	@Test
	public void setUpOrFixOnlyWhenSomethingIsMissing() {
		assertEquals(R.string.car_apps_settings_setup, PhoneAppsPrefsBuilder.primaryAction(PhoneAppsStatus.NEEDS_SETUP));
		assertEquals(R.string.car_apps_settings_setup, PhoneAppsPrefsBuilder.primaryAction(PhoneAppsStatus.NEEDS_ROOT_GRANT));
		assertEquals(R.string.car_apps_settings_fix, PhoneAppsPrefsBuilder.primaryAction(PhoneAppsStatus.FAILED));
		for (PhoneAppsStatus s : new PhoneAppsStatus[]{PhoneAppsStatus.READY_ROOT, PhoneAppsStatus.READY_ADB,
				PhoneAppsStatus.OFF, PhoneAppsStatus.NOT_SUPPORTED}) {
			assertEquals(s.name(), 0, PhoneAppsPrefsBuilder.primaryAction(s));
		}
		assertEquals("Fix pairs again, as Set up again did", Page.SETUP_AGAIN,
				PhoneAppsPrefsBuilder.setupPage(PhoneAppsStatus.FAILED));
		assertEquals(Page.SETUP, PhoneAppsPrefsBuilder.setupPage(PhoneAppsStatus.NEEDS_SETUP));
	}

	/** A failed status says why in the shared words, never the code; other statuses keep their own text. */
	@Test
	public void failedStatusTextComesFromTheSharedMapping() {
		assertEquals("Pair once more (2 min, needs Wi‑Fi).",
				PhoneAppsPrefsBuilder.failedText(PhoneAppsStatus.FAILED, "adb_pairing_required"));
		assertEquals(null, PhoneAppsPrefsBuilder.failedText(PhoneAppsStatus.FAILED, null));
		assertEquals(null, PhoneAppsPrefsBuilder.failedText(PhoneAppsStatus.READY_ADB, "adb_failed"));
		// a revoked pairing clears the paired flag first: the phone still says what the car says
		assertEquals("Pair once more (2 min, needs Wi‑Fi).",
				PhoneAppsPrefsBuilder.failedText(PhoneAppsStatus.NEEDS_SETUP, "adb_pairing_required"));
		assertEquals(null, PhoneAppsPrefsBuilder.failedText(PhoneAppsStatus.NEEDS_SETUP, "no_wifi"));
	}

	/** The helper still runs on a key the phone refuses: all green, and gone at the next restart or cable. */
	@Test
	public void aRefusedKeyHasItsOwnRowWhileTheHelperRuns() {
		assertTrue(PhoneAppsPrefsBuilder.pairOnceMore(0, true, true));
		assertFalse("the key is good", PhoneAppsPrefsBuilder.pairOnceMore(0, true, false));
		assertFalse("Set up or Fix is there already", PhoneAppsPrefsBuilder.pairOnceMore(
				PhoneAppsPrefsBuilder.primaryAction(PhoneAppsStatus.FAILED), true, true));
		assertFalse("turned off", PhoneAppsPrefsBuilder.pairOnceMore(0, false, true));
	}

	@Test
	public void detailsListTheChecksThatSayAnythingOnlyOnceTheServerCanRun() {
		List<CarAppsChecks.Check> checks = CarAppsChecks.from(RootState.GRANTED,
				CarAppsChecks.CAP_VD | CarAppsChecks.CAP_IME, 30);
		List<CarAppsChecks.Check> shown = PhoneAppsPrefsBuilder.detailChecks(true, checks);
		assertTrue(checks.stream().anyMatch(c -> c.status == CarAppsChecks.Status.NA));
		assertTrue(shown.stream().noneMatch(c -> c.status == CarAppsChecks.Status.NA));
		assertEquals(checks.stream().filter(c -> c.status != CarAppsChecks.Status.NA).count(), shown.size());
		assertTrue("empty state when it cannot run", PhoneAppsPrefsBuilder.detailChecks(false, checks).isEmpty());
		assertEquals(R.string.car_apps_settings_details_empty, PhoneAppsPrefsBuilder.detailsEmptyText(true));
		assertEquals("turned off, not 'open it on the car'", R.string.car_apps_turned_off,
				PhoneAppsPrefsBuilder.detailsEmptyText(false));
	}

	/** The enable switch is the car catalog's pref; the report and the checks are in Help &amp; diagnostics. */
	@Test
	public void settingsWiring() throws Exception {
		String settings = source("SettingsFragment.java");
		String page = source("PhoneAppsPrefsBuilder.java");
		assertTrue(page.contains("CarAppsFeature.PREF_ENABLED"));
		assertTrue(page.contains("CarAppsFeature.syncEnabled"));
		int rows = page.indexOf("void addHelpRows(PreferenceSet help)");
		assertTrue("the report is a Help row", rows > 0 && page.indexOf("sharePhoneAppsReport", rows) > rows);
		int help = settings.indexOf("private void addHelpPage(");
		assertTrue(help > 0 && settings.indexOf("phoneAppsPrefsBuilder.addHelpRows(help)", help) > help);
		// The helper page itself has no report rows any more
		int configure = page.indexOf("void configure(PreferenceSet target)");
		assertTrue(configure > 0 && page.lastIndexOf("sharePhoneAppsReport") > rows);
		assertTrue(page.substring(configure, rows).indexOf("sharePhoneAppsReport") < 0);
	}

	private static String source(String name) throws Exception {
		Path root = Path.of(System.getProperty("user.dir"));
		Path file = root.resolve("src/main/java/me/aap/fermata/ui/fragment").resolve(name);
		if (!Files.isRegularFile(file)) file = root.resolve("fermata/src/main/java/me/aap/fermata/ui/fragment").resolve(name);
		return new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8);
	}
}
