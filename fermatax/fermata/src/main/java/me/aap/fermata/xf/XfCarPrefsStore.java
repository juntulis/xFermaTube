package me.aap.fermata.xf;

import static me.aap.fermata.xf.XfCarPrefKeys.*;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

import me.aap.utils.function.BooleanSupplier;
import me.aap.utils.function.IntSupplier;
import me.aap.utils.function.LongSupplier;
import me.aap.utils.function.DoubleSupplier;
import me.aap.utils.function.Supplier;
import me.aap.utils.pref.BasicPreferenceStore;

/**
 * xFermaTube: the car screen's settings (prefs "xf_projection", {@link XfCarPrefKeys}) as preference rows of the
 * phone Settings. The rows' prefs are views of the stored values: a list row's value is the index or the stored
 * number itself (valuesMap), and a change is written straight to the car's keys in the car's own types, so the car
 * screen reads it the next time it builds (or at once, if it listens to the file).
 */
public final class XfCarPrefsStore extends BasicPreferenceStore {
	/** 0 dashboard, 1 split. */
	public static final Pref<IntSupplier> START = Pref.i("xf_car_start", 0);
	/** Our side's share in percent (one of {@link XfCarPrefKeys#SPLIT_PERCENTS}). */
	public static final Pref<IntSupplier> SPLIT = Pref.i("xf_car_split", 50);
	/** 0 left (the driver's side), 1 right. */
	public static final Pref<IntSupplier> EDGE = Pref.i("xf_car_edge", 0);
	/** 0 top, 1 middle, 2 bottom. */
	public static final Pref<IntSupplier> PLACE = Pref.i("xf_car_place", 1);
	/** Percent, one of {@link XfCarPrefKeys#RAIL_SIZES}. */
	public static final Pref<IntSupplier> SIZE = Pref.i("xf_car_size", RAIL_SIZE_DEFAULT);
	/** Percent, one of {@link XfCarPrefKeys#RAIL_ALPHAS}. */
	public static final Pref<IntSupplier> IDLE = Pref.i("xf_car_idle", RAIL_ALPHA_DEFAULT);
	/** Seconds, one of {@link XfCarPrefKeys#MENU_TIMEOUTS}. */
	public static final Pref<IntSupplier> TIMEOUT = Pref.i("xf_car_timeout", MENU_TIMEOUT_DEFAULT);
	/** Index into {@link XfCarPrefKeys#ASSISTANTS}. */
	public static final Pref<IntSupplier> ASSISTANT_PREF = Pref.i("xf_car_assistant", 0);
	/** 0 Google Maps, 1 Waze. */
	public static final Pref<IntSupplier> GEMINI_NAV = Pref.i("xf_car_gemini_nav", 1);
	public static final Pref<BooleanSupplier> MOTION = Pref.b("xf_car_reduce_motion", false);
	private static final Map<String, Pref<BooleanSupplier>> menuPrefs = new HashMap<>();

	private final SharedPreferences prefs;
	@Nullable
	private final IntConsumer onEdge;

	/**
	 * @param onEdge called with the new edge (0 left, 1 right) after it changes: the phone's own nav bar follows it,
	 *               so there is one setting for the side of the car screen.
	 */
	public XfCarPrefsStore(SharedPreferences prefs, @Nullable IntConsumer onEdge) {
		this.prefs = prefs;
		this.onEdge = onEdge;
	}

	public static XfCarPrefsStore create(Context ctx, @Nullable IntConsumer onEdge) {
		return new XfCarPrefsStore(ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE),
				onEdge);
	}

	/** The switch of one car menu item (on: shown in the car menu). */
	public static synchronized Pref<BooleanSupplier> menuItem(String id) {
		return menuPrefs.computeIfAbsent(id, k -> Pref.b("xf_car_menu_" + k, true));
	}

	public SharedPreferences prefs() {
		return prefs;
	}

	public String sideApp() {
		String p = prefs.getString(SIDE_APP, SIDE_APP_DEFAULT);
		return ((p == null) || p.isEmpty()) ? SIDE_APP_DEFAULT : p;
	}

	public void setSideApp(String pkg) {
		prefs.edit().putString(SIDE_APP, pkg).apply();
	}

	@Override
	public int getIntPref(Pref<? extends IntSupplier> pref) {
		if (pref == START) return START_SPLIT.equals(prefs.getString(START_MODE, START_DASHBOARD)) ? 1 : 0;
		if (pref == SPLIT) return splitPercent(prefs.getFloat(SPLIT_FRACTION, .5f));
		if (pref == EDGE) return EDGE_RIGHT.equals(prefs.getString(MENU_EDGE, EDGE_LEFT)) ? 1 : 0;
		if (pref == PLACE) return railPlaceIndex(prefs.getFloat(MENU_RAIL_Y, 0f));
		if (pref == SIZE) return RAIL_SIZES[nearest(RAIL_SIZES, prefs.getInt(MENU_RAIL_SIZE, RAIL_SIZE_DEFAULT))];
		if (pref == IDLE) return RAIL_ALPHAS[nearest(RAIL_ALPHAS, prefs.getInt(MENU_RAIL_ALPHA, RAIL_ALPHA_DEFAULT))];
		if (pref == TIMEOUT)
			return MENU_TIMEOUTS[nearest(MENU_TIMEOUTS, prefs.getInt(MENU_TIMEOUT_S, MENU_TIMEOUT_DEFAULT))];
		if (pref == ASSISTANT_PREF) return assistantIndex(prefs.getString(ASSISTANT, ASSISTANTS[0]));
		if (pref == GEMINI_NAV) return prefs.getBoolean(GEMINI_NAV_WAZE, true) ? 1 : 0;
		return super.getIntPref(pref);
	}

	@Override
	public boolean getBooleanPref(Pref<? extends BooleanSupplier> pref) {
		if (pref == MOTION) return prefs.getBoolean(REDUCE_MOTION, false);
		String item = menuItemId(pref);
		if (item != null) return enabledMenuItems(prefs.getString(MENU_ITEMS_KEY, null)).contains(item);
		return super.getBooleanPref(pref);
	}

	@Override
	public boolean hasPref(Pref<?> pref, boolean checkParent) {
		return true;
	}

	@Nullable
	private static synchronized String menuItemId(Pref<?> pref) {
		for (Map.Entry<String, Pref<BooleanSupplier>> e : menuPrefs.entrySet()) {
			if (e.getValue() == pref) return e.getKey();
		}
		return null;
	}

	@Override
	public Edit editPreferenceStore(boolean removeDefault) {
		return new Edit() {
			private final SharedPreferences.Editor e = prefs.edit();
			private final List<Pref<?>> changed = new ArrayList<>();
			private int edge = -1;

			@Override
			public void setBooleanPref(Pref<? extends BooleanSupplier> pref, boolean value) {
				if (pref == MOTION) {
					e.putBoolean(REDUCE_MOTION, value);
				} else {
					String item = menuItemId(pref);
					if (item == null) return;
					e.putString(MENU_ITEMS_KEY, toggleMenuItem(prefs.getString(MENU_ITEMS_KEY, null), item, value));
				}
				changed.add(pref);
			}

			@Override
			public void setIntPref(Pref<? extends IntSupplier> pref, int v) {
				if (pref == START) {
					e.putString(START_MODE, (v == 1) ? START_SPLIT : START_DASHBOARD);
				} else if (pref == SPLIT) {
					e.putFloat(SPLIT_FRACTION, Math.max(30, Math.min(80, v)) / 100f);
				} else if (pref == EDGE) {
					e.putString(MENU_EDGE, (v == 1) ? EDGE_RIGHT : EDGE_LEFT);
					edge = (v == 1) ? 1 : 0;
				} else if (pref == PLACE) {
					e.putFloat(MENU_RAIL_Y, RAIL_PLACES[Math.max(0, Math.min(2, v))]);
				} else if (pref == SIZE) {
					e.putInt(MENU_RAIL_SIZE, RAIL_SIZES[nearest(RAIL_SIZES, v)]);
				} else if (pref == IDLE) {
					e.putInt(MENU_RAIL_ALPHA, RAIL_ALPHAS[nearest(RAIL_ALPHAS, v)]);
				} else if (pref == TIMEOUT) {
					e.putInt(MENU_TIMEOUT_S, MENU_TIMEOUTS[nearest(MENU_TIMEOUTS, v)]);
				} else if (pref == ASSISTANT_PREF) {
					e.putString(ASSISTANT, ASSISTANTS[Math.max(0, Math.min(ASSISTANTS.length - 1, v))]);
				} else if (pref == GEMINI_NAV) {
					e.putBoolean(GEMINI_NAV_WAZE, v == 1);
				} else {
					return;
				}
				changed.add(pref);
			}

			@Override
			public void setIntArrayPref(Pref<? extends Supplier<int[]>> pref, int[] value) {
			}

			@Override
			public void setLongPref(Pref<? extends LongSupplier> pref, long value) {
			}

			@Override
			public void setFloatPref(Pref<? extends DoubleSupplier> pref, float value) {
			}

			@Override
			public void setStringPref(Pref<? extends Supplier<String>> pref, String value) {
			}

			@Override
			public void setStringArrayPref(Pref<? extends Supplier<String[]>> pref, String[] value) {
			}

			@Override
			public void removePref(Pref<?> pref) {
			}

			@Override
			public boolean isRemoveDefault() {
				return false;
			}

			@Override
			public void apply() {
				if (changed.isEmpty()) return;
				e.apply();
				List<Pref<?>> list = Collections.unmodifiableList(new ArrayList<>(changed));
				changed.clear();
				if ((edge >= 0) && (onEdge != null)) onEdge.accept(edge);
				fireBroadcastEvent(l -> l.onPreferenceChanged(XfCarPrefsStore.this, list));
			}
		};
	}
}
