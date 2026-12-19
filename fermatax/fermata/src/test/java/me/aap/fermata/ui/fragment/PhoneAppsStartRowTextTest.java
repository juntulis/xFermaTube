package me.aap.fermata.ui.fragment;

import static org.junit.Assert.assertEquals;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import me.aap.fermata.R;
import me.aap.fermata.xf.XfInstallFixTest;

/** The Start now row: the reason or the state, then how the last pairing ended when it did not end well. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = XfInstallFixTest.TestApp.class)
public class PhoneAppsStartRowTextTest {

	@Test
	public void outcomeIsShownOnlyWhileNotRunning() {
		Context ctx = RuntimeEnvironment.getApplication();
		int outcome = R.string.car_apps_setup_done_no_grant;
		String no = ctx.getString(outcome);
		String start = ctx.getString(R.string.xf_phone_apps_start_sub);

		assertEquals(start, PhoneAppsPrefsBuilder.startRowText(ctx, false, false, null, 0));
		assertEquals("replaces the generic line", no, PhoneAppsPrefsBuilder.startRowText(ctx, false, false, null, outcome));
		assertEquals("Why\n" + no, PhoneAppsPrefsBuilder.startRowText(ctx, false, false, "Why", outcome));
		assertEquals("Why", PhoneAppsPrefsBuilder.startRowText(ctx, false, false, "Why", 0));
		assertEquals(ctx.getString(R.string.xf_phone_apps_running_sub),
				PhoneAppsPrefsBuilder.startRowText(ctx, true, false, null, outcome));
		assertEquals(ctx.getString(R.string.xf_phone_apps_starting_sub),
				PhoneAppsPrefsBuilder.startRowText(ctx, false, true, null, outcome));
	}
}
