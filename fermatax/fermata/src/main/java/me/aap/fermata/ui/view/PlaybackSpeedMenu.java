package me.aap.fermata.ui.view;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import me.aap.utils.ui.activity.ActivityDelegate;

import me.aap.fermata.R;
import me.aap.fermata.media.lib.MediaLib.BrowsableItem;
import me.aap.fermata.media.lib.MediaLib.Item;
import me.aap.fermata.media.pref.MediaPrefs;
import me.aap.fermata.media.service.MediaSessionCallback;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.function.BooleanSupplier;
import me.aap.utils.function.DoubleSupplier;
import me.aap.utils.pref.BasicPreferenceStore;
import me.aap.utils.pref.PreferenceSet;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.PreferenceStore.Pref;
import me.aap.utils.ui.menu.OverlayMenu;
import me.aap.utils.ui.menu.OverlayMenuView;

final class PlaybackSpeedMenu implements OverlayMenu.CloseHandler {
	private final MainActivityDelegate activity;
	private PrefStore store;

	PlaybackSpeedMenu(MainActivityDelegate activity) {
		this.activity = activity;
	}

	void build(OverlayMenu.Builder builder, Item item) {
		store = new PrefStore(item);
		// YouTube / Web „aplankas“ – bendra visų video šaknis (ExtRoot), ne tikras aplankas: nerodom
		store.showFolder = !(item.getParent() instanceof me.aap.fermata.media.lib.ExtRoot);
		Context ctx = builder.getMenu().getContext();
		int accent = (builder.getMenu() instanceof OverlayMenuView m) ? m.getXfCarAccent() : 0;
		if (accent != 0) {
			buildCar(builder, ctx, accent);
			return;
		}
		PreferenceSet set = new PreferenceSet();

		// Greiti mygtukai: vienu paspaudimu, be slankiklio tempimo (automobilyje patogiau)
		set.addView(o -> o.view = () -> presetRow(ctx, textColor(ctx), 0));
		set.addFloatPref(options -> {
			options.title = R.string.speed;
			options.store = store;
			options.pref = MediaPrefs.SPEED;
			options.scale = 0.05f; // 0.05 žingsnis, kad tiktų 0.75 / 1.25
			options.seekMin = 2;
			options.seekMax = 40;
		});
		// Aiškiau nei „Current track / Current folder“: be varnelės greitis galioja visiems video
		set.addBooleanPref(options -> {
			options.title = R.string.speed_only_video;
			options.subtitle = R.string.speed_scope_hint;
			options.store = store;
			options.pref = store.track;
		});
		if (store.showFolder) {
			set.addBooleanPref(options -> {
				options.title = R.string.speed_only_folder;
				options.store = store;
				options.pref = store.folder;
			});
		}
		set.addButton(o -> {
			o.title = R.string.speed_reset;
			o.subtitle = R.string.speed_reset_hint;
			o.hideChevron = true;
			o.onClick = store::reset;
		});

		set.addToMenu(builder, true);
		builder.setCloseHandlerHandler(this);
	}

	private static final float[] PRESETS = {0.75f, 1f, 1.25f, 1.5f, 2f};
	static final int CAR_TEXT = 0xFFF2F4F6;
	static final int CAR_MUTED = 0xFF9AA3AD;
	private static final float STEP = 0.05f;
	private static final float MIN = 0.1f;
	private static final float MAX = 2f;

	/**
	 * Automobilyje – tokio pat stiliaus kaip kiti meniu (ne senos nustatymų kortelės): greičio mygtukai,
	 * −/+ smulkiam derinimui, dabartinis greitis antraštės žymėje, jungiklis „tik šiam video“, atstatymas.
	 */
	private void buildCar(OverlayMenu.Builder b, Context ctx, int accent) {
		float d = ctx.getResources().getDisplayMetrics().density;
		LinearLayout box = new LinearLayout(ctx);
		box.setOrientation(LinearLayout.VERTICAL);
		box.addView(presetRow(ctx, CAR_TEXT, accent));
		box.addView(stepRow(ctx));
		b.setView(box);

		Runnable badge = () -> b.setXfBadge(label(store.getFloatPref(MediaPrefs.SPEED)));
		badge.run();
		// Klausytojai laikomi silpna nuoroda: stipri – view žymėje, kol meniu atidarytas
		PreferenceStore.Listener bl = (s, prefs) -> {
			if (prefs.contains(MediaPrefs.SPEED)) box.post(badge);
		};
		box.setTag(bl);
		store.addBroadcastListener(bl);

		b.addItem(1, R.drawable.speed, R.string.speed_only_video)
				.setChecked(store.getBooleanPref(store.track), false).setHandler(i -> {
					store.applyBooleanPref(store.track, !store.getBooleanPref(store.track));
					store.apply();
					return true;
				});
		if (store.showFolder) {
			b.addItem(2, me.aap.utils.R.drawable.folder, R.string.speed_only_folder)
					.setChecked(store.getBooleanPref(store.folder), false).setHandler(i -> {
						store.applyBooleanPref(store.folder, !store.getBooleanPref(store.folder));
						store.apply();
						return true;
					});
		}
		TextView hint = new TextView(ctx);
		hint.setText(R.string.speed_scope_hint);
		hint.setTextColor(CAR_MUTED);
		hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
		hint.setPadding(Math.round(20 * d), Math.round(2 * d), Math.round(20 * d), Math.round(8 * d));
		b.setView(hint);

		b.addItem(3, R.drawable.refresh, R.string.speed_reset).setHandler(i -> {
			store.reset();
			return true;
		});
		b.setCloseHandlerHandler(this);
	}

	/** − / + po 0.05 (automobilyje slankiklio nėra). */
	private View stepRow(Context ctx) {
		float d = ctx.getResources().getDisplayMetrics().density;
		LinearLayout row = new LinearLayout(ctx);
		row.setOrientation(LinearLayout.HORIZONTAL);
		int p = Math.round(8 * d);
		row.setPadding(p, 0, p, p);
		for (int dir : new int[]{-1, 1}) {
			TextView t = button(ctx, (dir < 0) ? "− 0.05" : "+ 0.05", CAR_TEXT, d);
			t.setBackground(buttonBg(d, CAR_TEXT, false));
			t.setOnClickListener(x -> {
				float v = store.getFloatPref(MediaPrefs.SPEED) + dir * STEP;
				v = Math.round(Math.max(MIN, Math.min(MAX, v)) / STEP) * STEP;
				store.applyFloatPref(MediaPrefs.SPEED, v);
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(48 * d), 1F);
			int m = Math.round(3 * d);
			lp.setMargins(m, 0, m, 0);
			row.addView(t, lp);
		}
		return row;
	}

	/** Ta pati teksto spalva kaip PreferenceView eilučių (glass tema – jos spalva, kitaip temos). */
	private static int textColor(Context ctx) {
		ActivityDelegate a = ActivityDelegate.get(ctx);
		if ((a != null) && a.isGlassTheme()) return a.getGlassTextPrimary();
		TypedArray ta = ctx.obtainStyledAttributes(new int[]{android.R.attr.textColorPrimary});
		ColorStateList c = ta.getColorStateList(0);
		ta.recycle();
		return (c != null) ? c.getDefaultColor() : Color.WHITE;
	}

	static TextView button(Context ctx, String text, int color, float d) {
		TextView b = new TextView(ctx);
		b.setText(text);
		b.setTextColor(color);
		b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
		b.setGravity(Gravity.CENTER);
		b.setSingleLine(true);
		b.setFocusable(true);
		b.setClickable(true);
		return b;
	}

	static GradientDrawable buttonBg(float d, int color, boolean on) {
		GradientDrawable bg = new GradientDrawable();
		bg.setCornerRadius(10 * d);
		bg.setColor(withAlpha(color, on ? 0x33 : 0x12));
		bg.setStroke(Math.max(1, Math.round(d)), withAlpha(color, on ? 0xCC : 0x22));
		return bg;
	}

	/** @param accent pasirinkto mygtuko spalva automobilyje; 0 – paryškinama teksto spalva */
	private View presetRow(Context ctx, int color, int accent) {
		float d = ctx.getResources().getDisplayMetrics().density;
		LinearLayout row = new LinearLayout(ctx);
		row.setOrientation(LinearLayout.HORIZONTAL);
		int p = Math.round(8 * d);
		row.setPadding(p, p, p, p);
		TextView[] buttons = new TextView[PRESETS.length];

		Runnable mark = () -> {
			float cur = store.getFloatPref(MediaPrefs.SPEED);
			for (int i = 0; i < buttons.length; i++) {
				boolean on = Math.abs(cur - PRESETS[i]) < 0.01f;
				int c = (on && (accent != 0)) ? accent : color;
				buttons[i].setBackground(buttonBg(d, c, on));
				buttons[i].setTextColor(c);
				buttons[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
			}
		};

		for (int i = 0; i < PRESETS.length; i++) {
			float v = PRESETS[i];
			TextView b = button(ctx, label(v), color, d);
			b.setOnClickListener(x -> store.applyFloatPref(MediaPrefs.SPEED, v));
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(48 * d), 1F);
			int m = Math.round(3 * d);
			lp.setMargins(m, 0, m, 0);
			row.addView(b, lp);
			buttons[i] = b;
		}
		mark.run();
		PreferenceStore.Listener l = (s, prefs) -> {
			if (prefs.contains(MediaPrefs.SPEED)) row.post(mark);
		};
		row.setTag(l); // stipri nuoroda (store laiko silpną)
		store.addBroadcastListener(l);
		return row;
	}

	/** 1 → „1x“, 0.75 → „0.75x“, 1.3000001 → „1.3x“. */
	private static String label(float v) {
		String s = String.format(java.util.Locale.US, "%.2f", v);
		s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
		return s + "x";
	}

	static int withAlpha(int color, int alpha) {
		return (color & 0x00FFFFFF) | (alpha << 24);
	}

	@Override
	public void menuClosed(OverlayMenu menu) {
		store.apply();
	}

	private final class PrefStore extends BasicPreferenceStore {
		private final Pref<BooleanSupplier> track = Pref.b("TRACK", false);
		private final Pref<BooleanSupplier> folder = Pref.b("FOLDER", false);
		private final MediaSessionCallback callback =
				activity.getMediaServiceBinder().getMediaSessionCallback();
		private final Item item;
		private boolean showFolder = true;

		/** Normalus greitis visiems video: nuimamos „tik šiam video / aplankui“ varnelės. */
		private void reset() {
			applyBooleanPref(track, false);
			applyBooleanPref(folder, false);
			applyFloatPref(MediaPrefs.SPEED, 1f);
			apply();
		}

		private PrefStore(Item item) {
			this.item = item;
			MediaPrefs prefs = item.getPrefs();
			BrowsableItem parent = item.getParent();
			boolean set = false;

			try (PreferenceStore.Edit edit = editPreferenceStore()) {
				if (prefs.hasPref(MediaPrefs.SPEED)) {
					edit.setBooleanPref(track, true);
					edit.setFloatPref(MediaPrefs.SPEED, prefs.getFloatPref(MediaPrefs.SPEED));
					set = true;
				} else {
					edit.setBooleanPref(track, false);
				}

				if (parent != null) {
					prefs = parent.getPrefs();
					if (prefs.hasPref(MediaPrefs.SPEED)) {
						edit.setBooleanPref(folder, true);
						if (!set) {
							edit.setFloatPref(MediaPrefs.SPEED, prefs.getFloatPref(MediaPrefs.SPEED));
							set = true;
						}
					} else {
						edit.setBooleanPref(folder, false);
					}
				} else {
					edit.setBooleanPref(folder, false);
				}

				if (!set) edit.setFloatPref(MediaPrefs.SPEED,
						callback.getPlaybackControlPrefs().getFloatPref(MediaPrefs.SPEED));
			}
		}

		private void apply() {
			BrowsableItem parent = item.getParent();
			boolean set = false;

			if (getBooleanPref(track)) {
				item.getPrefs().applyFloatPref(MediaPrefs.SPEED, getFloatPref(MediaPrefs.SPEED));
				set = true;
			} else {
				item.getPrefs().removePref(MediaPrefs.SPEED);
			}

			if (parent != null) {
				// Paslėptas „aplankas“ (YouTube / Web) – senas jo greitis išvalomas, kitaip liktų galioti visiems
				if (showFolder && getBooleanPref(folder)) {
					parent.getPrefs().applyFloatPref(MediaPrefs.SPEED,
							getFloatPref(MediaPrefs.SPEED));
					set = true;
				} else {
					parent.getPrefs().removePref(MediaPrefs.SPEED);
				}
			}

			if (!set) callback.getPlaybackControlPrefs()
					.applyFloatPref(MediaPrefs.SPEED, getFloatPref(MediaPrefs.SPEED));
		}

		@Override
		public void applyFloatPref(boolean removeDefault, Pref<? extends DoubleSupplier> pref,
				float value) {
			if (value == 0.0f) value = 0.1f;
			super.applyFloatPref(removeDefault, pref, value);
			if (callback.isPlaying()) callback.onSetPlaybackSpeed(value);
		}
	}
}
