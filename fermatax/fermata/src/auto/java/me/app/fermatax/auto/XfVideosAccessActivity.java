package me.app.fermatax.auto;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import me.aap.fermata.xf.XfCarFiles;
import me.aap.fermata.xf.XfLog;

/**
 * xFermaTube: asks, on the phone's own screen, to let "Files" see the videos kept on the phone. The
 * car screen cannot show Android's question, so the files page opens this (see
 * {@link XfCarFiles#askVideos}). Nothing to see of its own: Android's question over a clear window,
 * and the app's page in the phone settings when the question may no longer be asked.
 */
public final class XfVideosAccessActivity extends Activity {
	private static final String TAG = "XfFiles";

	@Override
	protected void onCreate(@Nullable Bundle state) {
		super.onCreate(state);
		setTurnScreenOn(true);
		if (XfCarFiles.videosAllowed(this)) {
			finish();
			return;
		}
		if (state == null) requestPermissions(XfCarFiles.videosRequest(), 1);
	}

	@Override
	public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] res) {
		super.onRequestPermissionsResult(code, perms, res);
		boolean ok = XfCarFiles.videosAllowed(this);
		boolean some = !ok && (res.length > 1) && (res[1] == PackageManager.PERMISSION_GRANTED);
		XfLog.i(TAG, "videos on the phone: " + (ok ? "allowed" : some ? "only chosen ones" : "not allowed"));
		if (!ok && (perms.length > 0) && !shouldShowRequestPermissionRationale(perms[0])) {
			// Refused for good before: Android no longer asks, only the app's settings page can allow it.
			try {
				startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
						Uri.fromParts("package", getPackageName(), null)));
			} catch (RuntimeException e) {
				XfLog.w(TAG, "the app's settings page did not open: " + e.getClass().getSimpleName());
			}
		}
		finish();
	}
}
