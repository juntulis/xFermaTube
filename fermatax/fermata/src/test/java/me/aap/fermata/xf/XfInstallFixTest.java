package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Build;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import me.aap.fermata.ui.carapps.RootProbe;
import me.aap.fermata.xf.XfInstallFix.Verdict;
import me.aap.utils.app.App;

@RunWith(RobolectricTestRunner.class)
// A registered App: Log picks its Android logger once per test JVM (whether an App existed then) and that logger
// reads App.get() on every warning; with a plain Application the failed-delete warning crashed when an earlier
// test class had made Log pick it (order-dependent, ~1 in 4 full runs)
@Config(sdk = 35, application = XfInstallFixTest.TestApp.class)
public class XfInstallFixTest {
	public static final class TestApp extends App {
		@Override
		public String getLogTag() {
			return "XfInstallFixTest";
		}
	}

	private Context ctx;
	private File key;

	@Before
	public void setUp() throws IOException {
		ctx = RuntimeEnvironment.getApplication();
		key = new File(new File(ctx.getFilesDir(), "adb"), "identity");
		assertTrue(key.getParentFile().isDirectory() || key.getParentFile().mkdirs());
		try (FileOutputStream out = new FileOutputStream(key)) {
			out.write(1);
		}
		helperPaired(false);
	}

	@After
	public void tearDown() {
		//noinspection ResultOfMethodCallIgnored
		new File(key, "x").delete();
		//noinspection ResultOfMethodCallIgnored
		key.delete();
		ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE).edit().clear().commit();
		ctx.getSharedPreferences("xf_install_fix", Context.MODE_PRIVATE).edit().clear().commit();
	}

	private void helperPaired(boolean paired) {
		ctx.getSharedPreferences("fermata", Context.MODE_PRIVATE).edit()
				.putBoolean(RootProbe.PREF_ADB_PAIRED, paired).commit();
	}

	@Test
	public void goodRecordOnAnOrdinaryStartKeepsTheKey() {
		// No reinstall was started (way 0): the old code deleted the key here on every start.
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, 0, false));
		assertTrue(key.isFile());
	}

	@Test
	public void shellReinstallKeepsTheKeyWhileCarSoundIsPaired() {
		helperPaired(true);
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, XfInstallFix.WAY_SHELL, true));
		assertTrue(key.isFile());
	}

	@Test
	public void shellReinstallDropsTheKeyNobodyElseUses() {
		assertTrue(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, XfInstallFix.WAY_SHELL, true));
		assertFalse(key.isFile());
	}

	@Test
	public void aFailedDeleteIsTriedAgainOnTheNextStart() throws IOException {
		// A directory in place of the key file cannot be deleted while it has content
		assertTrue(key.delete());
		assertTrue(new File(key, "x").getParentFile().mkdirs());
		assertTrue(new File(key, "x").createNewFile());
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, XfInstallFix.WAY_SHELL, true));
		assertTrue(new File(key, "x").delete());
		assertTrue(key.delete());
		try (FileOutputStream out = new FileOutputStream(key)) {
			out.write(1);
		}
		// An ordinary start (no reinstall) finishes the pending delete
		assertTrue(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, 0, false));
		assertFalse(key.isFile());
		// and nothing is pending any more
		try (FileOutputStream out = new FileOutputStream(key)) {
			out.write(1);
		}
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, 0, false));
		assertTrue(key.isFile());
	}

	@Test
	public void aPendingDeleteIsDroppedOnceCarSoundIsPaired() throws IOException {
		assertTrue(key.delete());
		assertTrue(new File(key, "x").getParentFile().mkdirs());
		assertTrue(new File(key, "x").createNewFile());
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, XfInstallFix.WAY_SHELL, true));
		assertTrue(new File(key, "x").delete());
		assertTrue(key.delete());
		try (FileOutputStream out = new FileOutputStream(key)) {
			out.write(1);
		}
		helperPaired(true);
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, 0, false));
		helperPaired(false);
		assertFalse(XfInstallFix.forgetFixKeyIfUnused(ctx, Verdict.GOOD, 0, false));
		assertTrue(key.isFile());
	}

	@Test
	public void onlyAGoodShellReinstallDropsTheKey() {
		assertFalse(XfInstallFix.shouldForgetFixKey(Verdict.GOOD, XfInstallFix.WAY_SIMPLE, true, false));
		assertFalse(XfInstallFix.shouldForgetFixKey(Verdict.BAD, XfInstallFix.WAY_SHELL, true, false));
		assertFalse(XfInstallFix.shouldForgetFixKey(Verdict.UNKNOWN, XfInstallFix.WAY_SHELL, true, false));
		assertFalse(XfInstallFix.shouldForgetFixKey(Verdict.GOOD, XfInstallFix.WAY_SHELL, false, false));
		assertFalse(XfInstallFix.shouldForgetFixKey(Verdict.GOOD, XfInstallFix.WAY_SHELL, true, true));
		assertTrue(XfInstallFix.shouldForgetFixKey(Verdict.GOOD, XfInstallFix.WAY_SHELL, true, false));
	}

	@Test
	public void plainOfferOnlyWhenNothingElseCoversIt() {
		assertTrue(XfInstallFix.shouldOffer(Verdict.BAD, true, false, false, false));
		// The guided setup opens at this start with the same Fix row
		assertFalse(XfInstallFix.shouldOffer(Verdict.BAD, true, false, true, false));
		// Projection does not go through Android Auto
		assertFalse(XfInstallFix.shouldOffer(Verdict.BAD, true, false, false, true));
		assertFalse(XfInstallFix.shouldOffer(Verdict.BAD, true, true, false, false));
		assertFalse(XfInstallFix.shouldOffer(Verdict.BAD, false, false, false, false));
		assertFalse(XfInstallFix.shouldOffer(Verdict.UNKNOWN, true, false, false, false));
		assertFalse(XfInstallFix.shouldOffer(Verdict.GOOD, true, false, false, false));
	}

	@Test
	public void verdictRule() {
		int sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
		assertEquals(Verdict.GOOD, XfInstallFix.verdict(XfInstallFix.PLAY_STORE, "com.google.android.packageinstaller", sdk));
		assertEquals(Verdict.BAD, XfInstallFix.verdict(XfInstallFix.PLAY_STORE, XfInstallFix.SHELL, sdk));
		assertEquals(Verdict.BAD, XfInstallFix.verdict("com.example", null, sdk));
		assertEquals(Verdict.UNKNOWN, XfInstallFix.verdict("?", null, sdk));
	}
}
