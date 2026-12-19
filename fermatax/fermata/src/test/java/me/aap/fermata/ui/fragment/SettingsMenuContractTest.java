package me.aap.fermata.ui.fragment;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.Test;

public class SettingsMenuContractTest {
	@Test
	public void interfaceDoesNotExposeLegacyBarOptions() throws Exception {
		String source = source("InterfacePrefsBuilder.java");

		assertFalse(source.contains("R.string.hide_bars"));
		assertFalse(source.contains("R.string.fullscreen_mode"));
		assertFalse(source.contains("R.string.nav_bar_size"));
		assertFalse(source.contains("R.string.tool_bar_size"));
		assertFalse(source.contains("R.string.control_panel_size"));
		assertFalse(source.contains("R.string.text_icon_size"));
		assertFalse(source.contains("R.string.show_pg_up_down"));
		assertFalse(source.contains("R.string.use_dpad_cursor"));
		assertFalse(source.contains("R.string.theme_dark"));
		assertFalse(source.contains("R.string.theme_light"));
		assertFalse(source.contains("R.string.theme_system"));
		assertFalse(source.contains("R.string.theme_black"));
		assertFalse(source.contains("R.string.theme_star_wars"));
		assertFalse(source.contains("R.string.theme_purple"));
		assertTrue(source.contains("R.string.theme_classic"));
		assertTrue(source.contains("R.string.theme_material_you"));
	}

	@Test
	public void interfaceMapsLanguageOrdinalsToValuesMap() throws Exception {
		String source = source("InterfacePrefsBuilder.java");
		assertTrue(source.contains("MainActivityPrefs.LOCALE"));
		assertTrue(source.contains("o.valuesMap = langs.stream().mapToInt(Enum::ordinal).toArray();"));
	}

	@Test
	public void supportedLanguagesMapToExpectedLegacyOrdinals() {
		var values = me.aap.fermata.ui.activity.MainActivityPrefs.Lang.getValues();
		org.junit.Assert.assertEquals(9, values.size());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.TR, values.get(6));
		org.junit.Assert.assertEquals(3, values.get(6).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.DE, values.get(7));
		org.junit.Assert.assertEquals(4, values.get(7).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.IT, values.get(8));
		org.junit.Assert.assertEquals(2, values.get(8).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.EN, values.get(0));
		org.junit.Assert.assertEquals(0, values.get(0).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.VI, values.get(1));
		org.junit.Assert.assertEquals(6, values.get(1).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.RU, values.get(2));
		org.junit.Assert.assertEquals(1, values.get(2).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.ES, values.get(3));
		org.junit.Assert.assertEquals(15, values.get(3).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.PT, values.get(4));
		org.junit.Assert.assertEquals(5, values.get(4).ordinal());
		org.junit.Assert.assertEquals(me.aap.fermata.ui.activity.MainActivityPrefs.Lang.ZH_TW, values.get(5));
		org.junit.Assert.assertEquals(10, values.get(5).ordinal());
	}

	@Test
	public void playbackSettingsDoesNotExposeSubtitleSubmenu() throws Exception {
		String source = source("PlaybackPrefsBuilder.java");
		assertFalse(source.contains("R.string.subtitles"));
		assertFalse(source.contains("addSubtitlePrefs"));
	}

	@Test
	public void diagnosticsReplacesLegacyRawLogAction() throws Exception {
		String settings = source("SettingsFragment.java");
		String backup = source("SettingsBackupManager.java");
		String stateStore = mainSource("me/aap/fermata/backup/AndroidBackupStateStore.java");

		// xFermaTube: Help & diagnostics has the app log, the reports and detailed diagnostics
		assertTrue(settings.contains("R.string.detailed_diagnostics"));
		assertTrue(settings.contains("XfLog.show(a)"));
		assertTrue(settings.contains("XfSetupPage.copyReport(ctx)"));
		assertTrue(settings.contains("phoneAppsPrefsBuilder.addHelpRows(help)"));
		assertFalse(settings.contains("VoicePrefsBuilder.add"));
		assertFalse(settings.contains("DashboardPrefsBuilder.add"));
		assertFalse(settings.contains("R.string.other"));
		assertFalse(settings.contains("R.string.open_log"));
		assertFalse(backup.contains("static void openLog"));
		assertFalse(backup.contains("PrefUtils.exportSharedPreferences"));
		assertTrue(stateStore.contains("\"diagnostics\""));
	}

	/** docs/design/phone-settings.html: one row a section, in this order, App last; each row says what is inside. */
	@Test
	public void phoneSettingsGroupsInDemoOrder() throws Exception {
		String settings = source("SettingsFragment.java");
		String[] groups = {"XfSettingsMarks.TEAL, R.string.xf_set_sec_connect,",
				"XfSettingsMarks.ORANGE, R.string.xf_set_sec_sound,", "XfSettingsMarks.RED, R.string.xf_set_sec_youtube,",
				"XfSettingsMarks.BLUE, R.string.xf_set_sec_car_screen,", "XfSettingsMarks.VIOLET, R.string.xf_set_sec_voice,",
				"XfSettingsMarks.GRAY, R.string.xf_set_sec_app,"};
		int phone = settings.indexOf("private void addXfPhoneSettings(");
		int car = settings.indexOf("private void addXfCarSettings(");
		int last = phone;
		for (String g : groups) {
			int at = settings.indexOf("xfSection(set, ctx, " + g, last);
			assertTrue(g, (at > last) && (at < car));
			assertTrue(g + " comes once", settings.indexOf("xfSection(set, ctx, " + g, at + 1) < 0);
			last = at;
		}
		int section = settings.indexOf("private PreferenceSet xfSection(", phone);
		assertTrue(section > last && section < car);
		// No group headers on the main page any more: only the sections' rows, each with its summary
		assertFalse(settings.substring(phone, section).contains("addSectionHeader(set, ctx,"));
		assertTrue(settings.substring(section, car).contains("o.subtitle = summary;"));
		// The status card comes before every section (shown there only while something needs attention) and is a
		// row of Connect to the car; the old flat Fermata sections are gone
		int setup = settings.indexOf("if (xfSetupOffered(a)) addXfSetup(a, set, ctx, true, carScreen);", phone);
		assertTrue(setup > phone && setup < settings.indexOf("xfSection(set, ctx, ", phone));
		assertTrue(settings.contains("sub = set.subSet(hideWhenOk ? o -> xfTopCard(page, o) : page::statusCard);"));
		int connect = settings.indexOf("xfSection(set, ctx, XfSettingsMarks.TEAL, R.string.xf_set_sec_connect,");
		int sound = settings.indexOf("xfSection(set, ctx, XfSettingsMarks.ORANGE, R.string.xf_set_sec_sound,");
		String connectPart = settings.substring(connect, sound);
		assertTrue(connectPart.contains("setup.statusCard(o);"));
		assertTrue(connectPart.contains("addConnectionPage(a, p);"));
	}

	/** Regrouping moved the rows, it did not drop or double any: each is built once in the phone's part. */
	@Test
	public void everyPhoneRowIsStillBuiltOnce() throws Exception {
		String settings = source("SettingsFragment.java");
		String phone = settings.substring(settings.indexOf("private void addXfPhoneSettings("),
				settings.indexOf("private void addXfCarSettings("));
		String[] titles = {"xf_set_sync", "xf_set_measure", "xf_set_account", "xf_set_quality", "xf_set_yt_page",
				"xf_set_dash", "xf_set_rail", "xf_set_look", "xf_set_voice", "xf_set_calls", "xf_set_weather",
				"xf_set_helper", "xf_car_mode_use_aa", "xf_car_mode_use_proj", "xf_setup_wireless_title",
				"xf_car_mode_aa_app", "xf_set_advanced", "xf_touch_cal", "xf_fix_title", "xf_updates", "xf_update_check",
				"xf_update_check_now", "xf_set_help", "xf_set_about"};
		for (String t : titles) assertEquals(t, 1, count(phone, "o.title = R.string." + t + ";"));
		String[] calls = {"addDelayPage(a, p, sync, carScreen);", "addAccountPage(a, p)", "addYoutubeAddonPage(s);",
				"sync.xfContributeQualitySettings(ctx, p);", "sync.xfContributePageSettings(ctx, p)",
				"addDashPage(a, p, store)", "addRailPage(ctx, p, store)", "InterfacePrefsBuilder.addXfLook(a, p, store)",
				"addVoicePage(ctx, p, store)", "phoneAppsSet.configure(b::configure);", "addConnectionPage(a, p);",
				"addAdvancedPage(a, p)", "InterfacePrefsBuilder.addLanguage(a, s);", "addHelpPage(a, p)",
				"addAbout(p, ctx)", "o.title = xfCarModeText(ctx);"};
		for (String c : calls) assertEquals(c, 1, count(phone, c));
		// The delay rows are on the Sound & picture page itself, the connection rows on Connect to the car
		assertFalse(phone.contains("R.string.xf_set_delay;"));
		// The conditions the rows had are the ones they have
		assertTrue(phone.contains("if ((xfSetupSet == null) && me.aap.fermata.xf.XfInstallFix.offered(ctx) &&"));
		assertTrue(phone.contains("if (carScreen || helper) {"));
		assertTrue(phone.contains("!me.aap.fermata.xf.XfCarMode.missingWirelessPermissions(ctx).isEmpty()) {"));
	}

	private static int count(String text, String what) {
		int n = 0;
		for (int i = text.indexOf(what); i >= 0; i = text.indexOf(what, i + 1)) n++;
		return n;
	}

	@Test
	public void phoneSettingsDropTheOldFlatSections() throws Exception {
		String settings = source("SettingsFragment.java");
		assertFalse(settings.contains("R.string.interface_prefs"));
		assertFalse(settings.contains("R.string.playback_settings"));
		assertFalse(settings.contains("ReadinessPrefsBuilder"));
		// One side setting: the car menu's edge, mirrored to the phone's nav bar in Android Auto
		assertFalse(settings.contains("R.string.nav_bar_pos"));
		assertTrue(settings.contains("MainActivityPrefs.NAV_BAR_POS_AA"));
	}

	@Test
	public void vehicleKeyTestIsTranslatedInEverySupportedLocale() throws Exception {
		Path root = Path.of(System.getProperty("user.dir"));
		Path resources = root.resolve("src/main/res");
		if (!Files.isDirectory(resources)) resources = root.resolve("fermata/src/main/res");
		try (Stream<Path> directories = Files.list(resources)) {
			directories.filter(Files::isDirectory)
					.filter(path -> path.getFileName().toString().startsWith("values"))
					.map(path -> path.resolve("strings.xml"))
					.filter(Files::isRegularFile)
					.forEach(path -> {
						try {
							String strings = new String(Files.readAllBytes(path), UTF_8);
							assertTrue(path.toString(), strings.contains("name=\"vehicle_key_test\""));
						} catch (Exception error) {
							throw new AssertionError(path.toString(), error);
						}
					});
		}
	}

	private static String source(String name) throws Exception {
		Path root = Path.of(System.getProperty("user.dir"));
		Path file = root.resolve("src/main/java/me/aap/fermata/ui/fragment").resolve(name);
		if (!Files.isRegularFile(file)) {
			file = root.resolve("fermata/src/main/java/me/aap/fermata/ui/fragment").resolve(name);
		}
		return new String(Files.readAllBytes(file), UTF_8);
	}

	private static String mainSource(String path) throws Exception {
		Path root = Path.of(System.getProperty("user.dir"));
		Path file = root.resolve("src/main/java").resolve(path);
		if (!Files.isRegularFile(file)) file = root.resolve("fermata/src/main/java").resolve(path);
		return new String(Files.readAllBytes(file), UTF_8);
	}
}
