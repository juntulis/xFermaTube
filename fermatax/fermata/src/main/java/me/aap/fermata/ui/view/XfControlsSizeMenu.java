package me.aap.fermata.ui.view;

import static me.aap.fermata.ui.view.PlaybackSpeedMenu.CAR_MUTED;
import static me.aap.fermata.ui.view.PlaybackSpeedMenu.CAR_TEXT;
import static me.aap.fermata.ui.view.PlaybackSpeedMenu.button;
import static me.aap.fermata.ui.view.PlaybackSpeedMenu.buttonBg;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.TextView;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.ui.menu.OverlayMenu;
import me.aap.utils.ui.menu.OverlayMenuView;

/**
 * xFermaTube: grotuvo juostos dydis automobilyje iš More meniu (tas pats nustatymas kaip
 * Nustatymai → Appearance). Pasirinkus juosta persikuria iškart (ControlPanelView.xfRebuild),
 * meniu lieka atidarytas, kad būtų matyti rezultatas ir galima būtų rinktis toliau.
 */
final class XfControlsSizeMenu {
	private static final int[] PCT = {70, 80, 90, 100, 110, 120, 130, 150};
	private final MainActivityDelegate activity;

	XfControlsSizeMenu(MainActivityDelegate activity) {
		this.activity = activity;
	}

	void build(OverlayMenu.Builder b) {
		Context ctx = b.getMenu().getContext();
		int accent = (b.getMenu() instanceof OverlayMenuView m) ? m.getXfCarAccent() : 0;
		float d = ctx.getResources().getDisplayMetrics().density;
		MainActivityPrefs prefs = activity.getPrefs();
		String auto = ctx.getString(R.string.xf_car_controls_size_auto);

		LinearLayout box = new LinearLayout(ctx);
		box.setOrientation(LinearLayout.VERTICAL);
		int p = Math.round(8 * d);
		box.setPadding(p, p, p, 0);
		TextView[] buttons = new TextView[PCT.length];
		int perRow = PCT.length / 2;
		LinearLayout row = null;

		for (int i = 0; i < PCT.length; i++) {
			if (i % perRow == 0) {
				row = new LinearLayout(ctx);
				row.setOrientation(LinearLayout.HORIZONTAL);
				row.setPadding(0, 0, 0, p);
				box.addView(row);
			}
			int v = PCT[i];
			TextView t = button(ctx, label(v, auto), CAR_TEXT, d);
			t.setOnClickListener(x -> {
				if (prefs.getIntPref(MainActivityPrefs.XF_CAR_CONTROLS_SIZE) != v)
					prefs.applyIntPref(MainActivityPrefs.XF_CAR_CONTROLS_SIZE, v);
			});
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(48 * d), 1F);
			int m = Math.round(3 * d);
			lp.setMargins(m, 0, m, 0);
			row.addView(t, lp);
			buttons[i] = t;
		}

		Runnable mark = () -> {
			int cur = prefs.getIntPref(MainActivityPrefs.XF_CAR_CONTROLS_SIZE);
			for (int i = 0; i < PCT.length; i++) {
				boolean on = cur == PCT[i];
				int c = (on && (accent != 0)) ? accent : CAR_TEXT;
				buttons[i].setBackground(buttonBg(d, c, on));
				buttons[i].setTextColor(c);
				buttons[i].setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
			}
			b.setXfBadge(label(cur, auto));
		};
		mark.run();
		// Nustatymų klausytojai laikomi silpna nuoroda: stipri – view žymėje, kol meniu atidarytas
		PreferenceStore.Listener l = (s, changed) -> {
			if (changed.contains(MainActivityPrefs.XF_CAR_CONTROLS_SIZE)) box.post(mark);
		};
		box.setTag(l);
		prefs.addBroadcastListener(l);
		b.setView(box);

		TextView hint = new TextView(ctx);
		hint.setText(R.string.xf_controls_size_hint);
		hint.setTextColor(CAR_MUTED);
		hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
		hint.setPadding(Math.round(20 * d), 0, Math.round(20 * d), Math.round(10 * d));
		b.setView(hint);
	}

	private static String label(int pct, String auto) {
		return (pct == 100) ? auto : (pct + " %");
	}
}
