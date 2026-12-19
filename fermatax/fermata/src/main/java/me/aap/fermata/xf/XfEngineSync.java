package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.log.Log;

/**
 * xFermaTube: the picture delay of a player engine (local video files), from the same saved
 * values as the web pages' sync ({@link XfSyncPrefs}: "d_usb", "d_wifi", the projection's per car).
 * <p>
 * One per engine. The engine tells which screen its picture is on ({@link #setView}); only on the
 * car screen a delay applies, on the phone it is 0. A value changed while a video plays (the car
 * screen's −/+, a web page's ⏱, {@link #adjust}) is taken at once: the prefs tell. The renderer
 * reads {@link #pictureMs()} on the playback thread for every pass, so that is one volatile read.
 */
public final class XfEngineSync implements SharedPreferences.OnSharedPreferenceChangeListener {
	private final Context app;
	private final SharedPreferences prefs;
	@Nullable
	private Context view;
	private String conn = XfPictureDelay.PHONE;
	private volatile int pictureMs;
	private boolean closed;

	public XfEngineSync(Context ctx) {
		app = ctx.getApplicationContext();
		prefs = XfSyncPrefs.prefs(app);
		// (the prefs keep listeners weakly: this object is held by its engine)
		prefs.registerOnSharedPreferenceChangeListener(this);
	}

	/** The picture is shown in a view of this context now; null: no picture. Main thread. */
	public void setView(@Nullable Context viewContext) {
		view = viewContext;
		refresh();
	}

	/**
	 * Looks again at how the car is connected and what is saved for that. Main thread; called when
	 * playback is prepared, started or moved to another view (the cable can be pulled in between).
	 */
	public void refresh() {
		if (closed) return;
		String c = (view == null) ? XfPictureDelay.PHONE : connection(view);
		String name = XfSyncPrefs.prefName(app, "d_", c);
		int ms = XfPictureDelay.pictureMs(c, prefs.contains(name), prefs.getInt(name, 0));
		if ((ms == pictureMs) && c.equals(conn)) return;
		conn = c;
		pictureMs = ms;
		XfLog.i("xfSync", "player: " + c + ", the picture waits " + ms + " ms");
	}

	/** How long the picture waits, in ms (0: as without this). Any thread. */
	public int pictureMs() {
		return pictureMs;
	}

	public void close() {
		closed = true;
		view = null;
		pictureMs = 0;
		prefs.unregisterOnSharedPreferenceChangeListener(this);
	}

	@Override
	public void onSharedPreferenceChanged(SharedPreferences p, @Nullable String key) {
		// Any key: the projection's delay is kept per car, and the car's name is a key too.
		refresh();
	}

	/**
	 * How the screen of this view's activity is connected: "phone" (not the car screen), "usb"
	 * (Android Auto over the cable), "wifi" (wireless) or "proj" (xFermaTube Projection). The same
	 * rule as the web pages' (XfWebSync.connection in the web module, which this module cannot see).
	 */
	public static String connection(Context viewContext) {
		try {
			if (!MainActivityDelegate.get(viewContext).isCarActivity()) return XfPictureDelay.PHONE;
			if (me.aap.fermata.auto.AutomotiveConnectionState.get().isOwnProjection())
				return XfSyncPrefs.PROJ;
			Context ctx = viewContext.getApplicationContext();
			android.hardware.usb.UsbManager usb =
					(android.hardware.usb.UsbManager) ctx.getSystemService(Context.USB_SERVICE);
			android.hardware.usb.UsbAccessory[] acc = (usb != null) ? usb.getAccessoryList() : null;
			if ((acc != null) && (acc.length > 0)) return XfPictureDelay.USB;
			// Charging over a cable in the car = Android Auto over the cable (wireless: not charging,
			// or on a wireless charger).
			android.content.Intent bat = ctx.registerReceiver(null,
					new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
			int plugged = (bat != null) ? bat.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) : 0;
			if ((plugged == android.os.BatteryManager.BATTERY_PLUGGED_USB) ||
					(plugged == android.os.BatteryManager.BATTERY_PLUGGED_AC)) return XfPictureDelay.USB;
			return XfPictureDelay.WIFI;
		} catch (Throwable ex) {
			// Not known (no activity for this context, an error): no delay rather than a wrong one.
			Log.d(ex, "xF connection type");
			return XfPictureDelay.PHONE;
		}
	}

	/** The delay saved for this view's connection, in ms (0 on the phone). For showing it. */
	public static int saved(Context viewContext) {
		String c = connection(viewContext);
		if (!XfPictureDelay.isCar(c)) return 0;
		Context app = viewContext.getApplicationContext();
		if (XfSyncPrefs.PROJ.equals(c)) return XfSyncPrefs.projectionDelayMs(app);
		int ms = XfSyncPrefs.prefs(app).getInt(XfSyncPrefs.prefName(app, "d_", c), 0);
		return Math.max(0, Math.min(XfSyncPrefs.MAX_MS, ms));
	}

	/**
	 * Moves the delay of this view's connection by deltaMs and saves it where the web pages keep
	 * theirs, so a running engine takes it at once. For a −/+ control on the car screen. Returns the
	 * new delay; on the phone nothing is saved and 0 is returned. Main thread.
	 */
	public static int adjust(Context viewContext, int deltaMs) {
		String c = connection(viewContext);
		if (!XfPictureDelay.isCar(c)) return 0;
		Context app = viewContext.getApplicationContext();
		if (XfSyncPrefs.PROJ.equals(c)) return XfSyncPrefs.adjustProjectionDelay(app, deltaMs);
		SharedPreferences p = XfSyncPrefs.prefs(app);
		String dk = XfSyncPrefs.prefName(app, "d_", c), ok = XfSyncPrefs.prefName(app, "o_", c);
		int now = Math.max(0, Math.min(XfSyncPrefs.MAX_MS, p.getInt(dk, 0)));
		int next = XfPictureDelay.adjusted(c, now, deltaMs);
		if ((next != now) || !p.contains(dk)) {
			SharedPreferences.Editor e = p.edit().putInt(dk, next);
			// (the pages read the delay and the microphone correction as a pair)
			if (!p.contains(ok)) e.putInt(ok, 0);
			e.apply();
		}
		return next;
	}
}
