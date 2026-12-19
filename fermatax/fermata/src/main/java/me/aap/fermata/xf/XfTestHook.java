package me.aap.fermata.xf;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.view.View;
import android.widget.ScrollView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.fermata.ui.view.ControlPanelView;

/**
 * Tik debug versijoje: automobilio ekrano UI testams per adb (DHU neturi slinkimo), pvz.
 * <pre>
 * adb shell am broadcast -a me.app.fermataX.XF_TEST -p me.app.fermataX.auto.debug --ei size 150
 * adb shell am broadcast -a me.app.fermataX.XF_TEST -p me.app.fermataX.auto.debug --es cmd bar
 * adb shell am broadcast -a me.app.fermataX.XF_TEST -p me.app.fermataX.auto.debug --es cmd more
 * adb shell am broadcast -a me.app.fermataX.XF_TEST -p me.app.fermataX.auto.debug --es cmd scroll
 * adb shell am broadcast -a me.app.fermataX.XF_TEST -p me.app.fermataX.auto.debug --es cmd click --es id speed
 * adb shell am broadcast -a me.app.fermataX.XF_TEST -p me.app.fermataX.auto.debug --es cmd close
 * </pre>
 * size – juostos dydis %, bar – parodo juostą, more – atidaro More, scroll – meniu į apačią,
 * click – paspaudžia meniu punktą pagal id vardą, close – uždaro meniu.
 */
public final class XfTestHook {
	public static final String ACTION = "me.app.fermataX.XF_TEST";

	private XfTestHook() {
	}

	@Nullable
	public static BroadcastReceiver register(MainActivityDelegate a) {
		if (!BuildConfig.DEBUG || !a.isCarActivityNotMirror()) return null;
		BroadcastReceiver r = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				a.post(() -> handle(a, intent));
			}
		};
		try {
			ContextCompat.registerReceiver(a.getContext(), r, new IntentFilter(ACTION),
					ContextCompat.RECEIVER_EXPORTED);
			return r;
		} catch (Throwable ex) {
			XfLog.w("xfTest", "register failed: " + ex);
			return null;
		}
	}

	public static void unregister(MainActivityDelegate a, @Nullable BroadcastReceiver r) {
		if (r == null) return;
		try {
			a.getContext().unregisterReceiver(r);
		} catch (Throwable ignore) {
		}
	}

	/** Juostos matmenys žurnale (xfTest dump …): testas tikrina skaičius, ne tik vaizdą. */
	private static void dump(ControlPanelView cp) {
		// XfLog eilutė – iki 300 simbolių, todėl dvi eilutės: plytelės ir ⏮⏪⏯⏩⏭
		StringBuilder sb = new StringBuilder("dump tiles w=").append(cp.getWidth())
				.append(" h=").append(cp.getHeight()).append(" rows=").append(cp.xfControlRows())
				.append(" d=").append(cp.getResources().getDisplayMetrics().density)
				.append(" g=").append(guide(cp, R.id.control_panel_transport_start))
				.append('-').append(guide(cp, R.id.control_panel_transport_end));
		dumpViews(cp, sb, R.id.show_hide_bars, R.id.xf_tools_left, R.id.xf_tools_right, R.id.control_menu_button);
		XfLog.i("xfTest", sb.toString());
		sb = new StringBuilder("dump transport");
		dumpViews(cp, sb, R.id.control_prev, R.id.control_rw, R.id.control_play_pause, R.id.control_ff,
				R.id.control_next);
		XfLog.i("xfTest", sb.toString());
	}

	private static String guide(ControlPanelView cp, int id) {
		View g = cp.findViewById(id);
		if ((g != null) &&
				(g.getLayoutParams() instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams lp))
			return String.valueOf(Math.round(lp.guidePercent * 1000) / 1000F);
		return "?";
	}

	/** Kiekvienam: kairė-dešinė plotis x aukštis, transportui ir paraštės (ikonos dydis = dydis - 2 × paraštė). */
	private static void dumpViews(ControlPanelView cp, StringBuilder sb, int... ids) {
		for (int id : ids) {
			View v = cp.findViewById(id);
			if ((v == null) || (v.getVisibility() != View.VISIBLE)) continue;
			String n = cp.getResources().getResourceEntryName(id);
			sb.append(" | ").append(n.replace("control_", "").replace("xf_tools_", "")).append(' ')
					.append(v.getLeft()).append('-').append(v.getRight()).append(' ')
					.append(v.getWidth()).append('x').append(v.getHeight());
			if (v instanceof me.aap.fermata.ui.view.AdaptiveTransportButton)
				sb.append(" p").append(v.getPaddingLeft()).append('/').append(v.getPaddingTop());
		}
	}

	private static void handle(MainActivityDelegate a, Intent i) {
		try {
			if (i.hasExtra("size")) {
				int size = i.getIntExtra("size", 100);
				XfLog.i("xfTest", "size " + size);
				a.getPrefs().applyIntPref(MainActivityPrefs.XF_CAR_CONTROLS_SIZE, size);
			}
			String cmd = i.getStringExtra("cmd");
			if (cmd == null) return;
			XfLog.i("xfTest", "cmd " + cmd);
			ControlPanelView cp = a.getControlPanel();
			View menu = a.findViewById(R.id.control_menu);
			switch (cmd) {
				case "bar" -> {
					if (cp != null) cp.xfTestShowControls();
				}
				case "more" -> {
					if (cp != null) cp.showMenu();
				}
				case "scroll" -> {
					if (menu instanceof ScrollView s) s.fullScroll(View.FOCUS_DOWN);
				}
				case "click" -> {
					String name = i.getStringExtra("id");
					int id = (name == null) ? 0 :
							a.getContext().getResources().getIdentifier(name, "id", a.getContext().getPackageName());
					View v = ((id != 0) && (menu != null)) ? menu.findViewById(id) : null;
					if (v != null) v.performClick();
					else XfLog.w("xfTest", "no menu item " + name);
				}
				case "close" -> {
					if (menu instanceof me.aap.utils.ui.menu.OverlayMenu m) m.hide();
				}
				case "dump" -> {
					if (cp != null) dump(cp);
				}
				default -> XfLog.w("xfTest", "unknown cmd " + cmd);
			}
		} catch (Throwable ex) {
			XfLog.w("xfTest", "failed: " + ex);
		}
	}
}
