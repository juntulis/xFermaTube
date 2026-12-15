package me.aap.fermata.xf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class XfCarFinderGoneTest {
	@Test
	public void whatFindCarLeftOnThePhoneIsRemovedAndTheRestStays() throws Exception {
		Context ctx = RuntimeEnvironment.getApplication();
		ctx.getSharedPreferences(XfCarFinderGone.PREFS, Context.MODE_PRIVATE).edit()
				.putString("parking_location", "{}").commit();
		ctx.getSharedPreferences("other", Context.MODE_PRIVATE).edit().putString("k", "v").commit();
		File photos = new File(ctx.getFilesDir(), XfCarFinderGone.PHOTOS);
		assertTrue(photos.mkdirs());
		Files.write(new File(photos, "p.jpg").toPath(), "x".getBytes(StandardCharsets.UTF_8));
		File tiles = new File(new File(ctx.getCacheDir(), XfCarFinderGone.MAP_CACHE), "1");
		assertTrue(tiles.mkdirs());
		File other = new File(ctx.getFilesDir(), "other.txt");
		Files.write(other.toPath(), "x".getBytes(StandardCharsets.UTF_8));
		NotificationManager nm = ctx.getSystemService(NotificationManager.class);
		nm.createNotificationChannel(new NotificationChannel(XfCarFinderGone.CHANNEL, "Find Car",
				NotificationManager.IMPORTANCE_HIGH));
		nm.createNotificationChannel(new NotificationChannel("other", "Other", NotificationManager.IMPORTANCE_LOW));

		XfCarFinderGone.cleanNow(ctx);

		assertNull(ctx.getSharedPreferences(XfCarFinderGone.PREFS, Context.MODE_PRIVATE)
				.getString("parking_location", null));
		assertFalse(photos.exists());
		assertFalse(tiles.getParentFile().exists());
		assertNull(nm.getNotificationChannel(XfCarFinderGone.CHANNEL));
		assertEquals("v", ctx.getSharedPreferences("other", Context.MODE_PRIVATE).getString("k", null));
		assertTrue(other.exists());
		assertTrue(nm.getNotificationChannel("other") != null);

		// Nothing left: a second run changes nothing and does not fail.
		XfCarFinderGone.cleanNow(ctx);
		assertTrue(other.exists());
	}
}
