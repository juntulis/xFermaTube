package me.aap.fermata.xf;

import android.app.Activity;
import android.content.Context;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.log.Log;
import me.aap.utils.ui.UiUtils;

/**
 * "Weather on the car screen": follow the car (the phone's approximate location, "all the time", asked only now) or
 * use a typed city (no location permission at all). Used by Settings → Car connection and by the car setup row.
 */
public final class XfWeatherSetup {
	/** Bumped by every weather choice and lookup: a lookup answers only while it is still the latest. */
	private static final AtomicInteger choice = new AtomicInteger();
	private static final ExecutorService LOOKUP =Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "xf-weather-place");
		t.setDaemon(true);
		return t;
	});

	private XfWeatherSetup() {
	}

	/** The Settings row's text for the current choice. */
	public static CharSequence summary(Context ctx) {
		String city = XfWeatherPlace.cityName(ctx);
		if (city != null) return ctx.getString(R.string.xf_weather_city_on, city);
		if (MainActivityDelegate.xfHasWeatherLocation(ctx)) return ctx.getString(R.string.xf_link_weather_on);
		boolean coarse = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
				android.content.pm.PackageManager.PERMISSION_GRANTED;
		return ctx.getString(coarse ? R.string.xf_link_weather_almost : R.string.xf_link_weather_off);
	}

	/** Asks how the weather should know where the car is; {@code done} runs after a change (main thread). */
	public static void choose(MainActivityDelegate a, Runnable done) {
		Context ctx = a.getContext();
		boolean city = XfWeatherPlace.hasCity(ctx);
		int checked = city ? 1 : MainActivityDelegate.xfHasWeatherLocation(ctx) ? 0 : -1;
		CharSequence[] items = {ctx.getString(R.string.xf_weather_follow), ctx.getString(R.string.xf_weather_city)};
		try {
			a.createDialogBuilder()
					.setTitle(R.string.xf_link_weather_title)
					.setSingleChoiceItems(items, checked, (d, which) -> {
						d.dismiss();
						choice.incrementAndGet();
						if (which == 0) {
							XfWeatherPlace.clearCity(ctx);
							a.xfSetUpWeather(done);
						} else {
							askCity(a, done);
						}
					})
					.setNegativeButton(R.string.xf_setup_cancel, null)
					.show();
		} catch (RuntimeException ex) {
			Log.e(ex, "Failed to show the weather choice");
		}
	}

	private static void askCity(MainActivityDelegate a, Runnable done) {
		Context ctx = a.getContext();
		EditText input = new EditText(ctx);
		input.setSingleLine(true);
		input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
		input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
		input.setHint(R.string.xf_weather_city_hint);
		String current = XfWeatherPlace.cityName(ctx);
		if (current != null) input.setText(current);
		FrameLayout box = new FrameLayout(ctx);
		int pad = (int) UiUtils.toPx(ctx, 20);
		box.setPadding(pad, pad / 2, pad, 0);
		box.addView(input);
		try {
			a.createDialogBuilder()
					.setTitle(R.string.xf_weather_city_title)
					.setView(box)
					.setNegativeButton(R.string.xf_setup_cancel, null)
					.setPositiveButton(R.string.xf_weather_city_find, (d, w) -> find(a, input.getText().toString(), done))
					.show();
		} catch (RuntimeException ex) {
			Log.e(ex, "Failed to show the city field");
		}
	}

	private static void find(MainActivityDelegate a, String typed, Runnable done) {
		Context ctx = a.getContext();
		if (typed.trim().isEmpty()) return;
		int gen = choice.incrementAndGet();
		Toast.makeText(ctx, R.string.xf_weather_city_looking, Toast.LENGTH_SHORT).show();
		LOOKUP.execute(() -> {
			List<XfWeatherPlace.Found> found = null;
			boolean offline = false;
			try {
				found = XfWeatherPlace.lookup(ctx, typed);
			} catch (IOException ex) {
				offline = true; // the typed text is not logged
			} catch (RuntimeException ex) {
				// The type only: a message could quote the typed text
				Log.e("City lookup failed: ", ex.getClass().getSimpleName());
			}
			List<XfWeatherPlace.Found> result = found;
			boolean noNetwork = offline;
			a.getHandler().post(() -> {
				// A newer choice (e.g. "follow the car" meanwhile) wins over a late answer
				if (gone(a) || (choice.get() != gen)) return;
				if ((result == null) || result.isEmpty()) {
					Toast.makeText(ctx, noNetwork ? R.string.xf_weather_city_offline : R.string.xf_weather_city_none,
							Toast.LENGTH_LONG).show();
				} else if (result.size() == 1) {
					save(a, result.get(0), done);
				} else {
					pick(a, result, done);
				}
			});
		});
	}

	private static void pick(MainActivityDelegate a, List<XfWeatherPlace.Found> found, Runnable done) {
		CharSequence[] labels = new CharSequence[found.size()];
		for (int i = 0; i < labels.length; i++) labels[i] = found.get(i).label;
		try {
			a.createDialogBuilder()
					.setTitle(R.string.xf_weather_city_pick)
					.setSingleChoiceItems(labels, -1, (d, which) -> {
						d.dismiss();
						save(a, found.get(which), done);
					})
					.setNegativeButton(R.string.xf_setup_cancel, null)
					.show();
		} catch (RuntimeException ex) {
			Log.e(ex, "Failed to show the places");
		}
	}

	private static void save(MainActivityDelegate a, XfWeatherPlace.Found f, Runnable done) {
		Context ctx = a.getContext();
		XfWeatherPlace.setCity(ctx, f);
		Toast.makeText(ctx, ctx.getString(R.string.xf_weather_city_saved, f.label), Toast.LENGTH_LONG).show();
		done.run();
	}

	private static boolean gone(MainActivityDelegate a) {
		var app = a.getAppActivity();
		return (app == null) || ((app.getContext() instanceof Activity act) && (act.isFinishing() || act.isDestroyed()));
	}
}
