package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.Set;

/** The checklist's stored answers (skips, Unknown sources, what the guided setup saw) and the live snapshot. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class XfSetupProbeTest {
	private Application ctx;

	@Before
	public void setUp() {
		ctx = RuntimeEnvironment.getApplication();
		XfSetupProbe.reset(ctx);
	}

	@Test
	public void offeredOnlyOnThePhone() {
		assertFalse(XfSetupProbe.offered(true));
	}

	@Test
	public void theSnapshotReadsLiveStateAndTheMicrophoneRowFollowsThePermission() {
		List<XfSetupWizard.Row> rows = XfSetupProbe.rows(ctx);
		XfSetupWizard.Row mic = null;
		for (XfSetupWizard.Row r : rows) if (r.key.equals(XfSetupWizard.MICROPHONE)) mic = r;
		assertNotNull(mic);
		assertEquals(XfSetupWizard.Status.WARN, mic.status);

		org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.RECORD_AUDIO);
		for (XfSetupWizard.Row r : XfSetupProbe.rows(ctx)) {
			if (r.key.equals(XfSetupWizard.MICROPHONE)) assertEquals(XfSetupWizard.Status.OK, r.status);
		}
	}

	@Test
	public void aSkipIsStoredAndDroppedOnceTheRowIsGreen() {
		XfSetupProbe.skip(ctx, XfSetupWizard.MICROPHONE);
		assertEquals(Set.of(XfSetupWizard.MICROPHONE), XfSetupProbe.skips(ctx, XfSetupProbe.rows(ctx)));
		org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.RECORD_AUDIO);
		assertTrue(XfSetupProbe.skips(ctx, XfSetupProbe.rows(ctx)).isEmpty());
		// Forgotten for good: denied again later, the row is a new problem
		org.robolectric.Shadows.shadowOf(ctx).denyPermissions(android.Manifest.permission.RECORD_AUDIO);
		assertTrue(XfSetupProbe.skips(ctx, XfSetupProbe.rows(ctx)).isEmpty());
	}

	@Test
	public void unknownSourcesConfirmationIsRemembered() {
		assertFalse(XfSetupProbe.snapshot(ctx).aaSourcesConfirmed);
		XfSetupProbe.confirmAaSources(ctx);
		assertTrue(XfSetupProbe.snapshot(ctx).aaSourcesConfirmed);
	}

	@Test
	public void guidedSetupIsDueAtFirstStartOnly() {
		assertTrue(XfSetupProbe.dueAtStart(ctx));
		assertTrue("not shown yet: still due", XfSetupProbe.dueAtStart(ctx));
		XfSetupProbe.markShown(ctx, XfSetupProbe.rows(ctx));
		assertFalse(XfSetupProbe.dueAtStart(ctx));
	}

	@Test
	public void theReportHasNoPersonalData() {
		String r = XfSetupProbe.report(ctx);
		assertTrue(r, r.startsWith("=== xFermaTube car setup check ===\n"));
		assertTrue(r, r.contains("microphone: warn (not_granted)"));
		// Rows (after the version header, whose version name may have dots): no address-like token
		String rows = r.substring(r.indexOf("detailed_diagnostics:"));
		assertFalse(rows, rows.matches("(?s).*\\b\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\b.*"));
		assertFalse(r, r.matches("(?s).*([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}.*"));
		assertFalse(r, r.contains("@"));
	}
}
