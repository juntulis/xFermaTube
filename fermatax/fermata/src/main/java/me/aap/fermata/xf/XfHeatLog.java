package me.aap.fermata.xf;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.CpuHeadroomParams;
import android.os.GpuHeadroomParams;
import android.os.health.SystemHealthManager;
import android.system.Os;
import android.system.OsConstants;

import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * xFermaTube: why does the phone get hot? While the car screen is on, one line every minute in the
 * app log (tag "xfHeat"): battery temperature, the phone's thermal state, charging and the battery
 * current, the phone screen, and how much CPU the app's own process used. The web page adds its own
 * line (video size, frames copied and drawn), since the page runs in a separate WebView process.
 */
public final class XfHeatLog {
	private static final long FIRST_MS = 20_000;
	private static final long EVERY_MS = 60_000;
	private static final Handler main = new Handler(Looper.getMainLooper());
	@Nullable
	private static Context app;
	private static boolean running;
	private static long lastCpuMs, lastWallMs;
	private static Map<String, Long> lastThreadTicks = new HashMap<>();
	private static final Runnable tick = new Runnable() {
		@Override
		public void run() {
			if (!running) return;
			try {
				XfLog.i("xfHeat", line());
			} catch (RuntimeException ex) {
				XfLog.w("xfHeat", "failed: " + ex);
			}
			main.postDelayed(this, EVERY_MS);
		}
	};

	private XfHeatLog() {
	}

	public static void start(Context ctx) {
		stop();
		app = ctx.getApplicationContext();
		running = true;
		lastCpuMs = Process.getElapsedCpuTime();
		lastWallMs = SystemClock.elapsedRealtime();
		lastThreadTicks = new HashMap<>();
		appendThreads(new StringBuilder(), 0); // the first line then shows the threads too
		main.postDelayed(tick, FIRST_MS);
	}

	public static void stop() {
		if (!running) return;
		running = false;
		main.removeCallbacks(tick);
	}

	private static String line() {
		Context c = app;
		StringBuilder sb = new StringBuilder(160);
		if (c == null) return "no context";

		int mV = 0;
		Intent b = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
		if (b != null) {
			int t = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
			if (t != Integer.MIN_VALUE) sb.append(String.format(Locale.ROOT, "battery %.1f°C", t / 10f));
			int lvl = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
			int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
			if ((lvl >= 0) && (scale > 0)) sb.append(' ').append(lvl * 100 / scale).append('%');
			int plug = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
			sb.append((plug == 0) ? ", not charging" : ", charging " + plugName(plug));
			mV = b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
		}

		BatteryManager bm = c.getSystemService(BatteryManager.class);
		if (bm != null) {
			long cur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
			if ((cur != Long.MIN_VALUE) && (cur != 0)) {
				// Should be µA; some phones give mA. Sign: + into the battery on most phones.
				double mA = (Math.abs(cur) > 20_000) ? cur / 1000.0 : cur;
				sb.append(String.format(Locale.ROOT, ", current %+.0f mA", mA));
				if (mV > 0) sb.append(String.format(Locale.ROOT, " (%.1f W)", Math.abs(mA) * mV / 1e6));
			}
		}

		PowerManager pm = c.getSystemService(PowerManager.class);
		if (pm != null) {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				sb.append(", thermal ").append(thermalName(pm.getCurrentThermalStatus()));
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				float h = pm.getThermalHeadroom(0);
				// 1.0 = the phone starts slowing itself down
				if (!Float.isNaN(h)) sb.append(String.format(Locale.ROOT, " (headroom %.2f of 1.0)", h));
			}
			sb.append(pm.isInteractive() ? ", phone screen on" : ", phone screen off");
		}

		long cpu = Process.getElapsedCpuTime(), wall = SystemClock.elapsedRealtime();
		long dw = wall - lastWallMs;
		if (dw > 0) {
			sb.append(String.format(Locale.ROOT, ", app CPU %d%% of one core (of %d; web page not counted)",
					Math.round((cpu - lastCpuMs) * 100.0 / dw), Runtime.getRuntime().availableProcessors()));
		}
		lastCpuMs = cpu;
		lastWallMs = wall;
		appendThreads(sb, dw);
		appendPhoneHeadroom(sb);
		return sb.toString();
	}

	/** Busiest threads of the app's own process since the last line (names as Android gives them). */
	private static void appendThreads(StringBuilder sb, long dw) {
		File[] tasks = new File("/proc/self/task").listFiles();
		if (tasks == null) return;
		long tick = Os.sysconf(OsConstants._SC_CLK_TCK);
		if (tick <= 0) tick = 100;
		Map<String, Long> now = new HashMap<>();
		Map<String, Long> byName = new HashMap<>();
		for (File t : tasks) {
			String s = readFirstLine(new File(t, "stat"));
			if (s == null) continue;
			int open = s.indexOf('('), close = s.lastIndexOf(')');
			if ((open < 0) || (close < open)) continue;
			String name = s.substring(open + 1, close);
			String[] f = s.substring(close + 2).split(" ");
			if (f.length < 13) continue;
			long ticks;
			try {
				ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]); // utime + stime
			} catch (NumberFormatException ex) {
				continue;
			}
			String key = t.getName() + ' ' + name;
			now.put(key, ticks);
			Long prev = lastThreadTicks.get(key);
			long d = (prev == null) ? (lastThreadTicks.isEmpty() ? 0 : ticks) : ticks - prev;
			if (d > 0) {
				Long sum = byName.get(name);
				byName.put(name, (sum == null) ? d : sum + d);
			}
		}
		boolean first = lastThreadTicks.isEmpty();
		lastThreadTicks = now;
		if (first || (dw <= 0) || byName.isEmpty()) return;
		List<Map.Entry<String, Long>> top = new ArrayList<>(byName.entrySet());
		Collections.sort(top, (a, b) -> Long.compare(b.getValue(), a.getValue()));
		sb.append("; busiest threads:");
		for (int i = 0, n = Math.min(4, top.size()); i < n; i++) {
			long pct = Math.round(top.get(i).getValue() * 1000.0 / tick * 100.0 / dw);
			if (pct < 1) break;
			sb.append(i == 0 ? " " : ", ").append(top.get(i).getKey()).append(' ').append(pct).append('%');
		}
	}

	/** Android 16+: how much CPU and GPU the whole phone has left (100 = idle, 0 = fully busy). */
	private static void appendPhoneHeadroom(StringBuilder sb) {
		if (Build.VERSION.SDK_INT < 36) return;
		Context c = app;
		SystemHealthManager h = (c == null) ? null : c.getSystemService(SystemHealthManager.class);
		if (h == null) return;
		try {
			float cpu = h.getCpuHeadroom(new CpuHeadroomParams.Builder()
					.setCalculationType(CpuHeadroomParams.CPU_HEADROOM_CALCULATION_TYPE_AVERAGE).build());
			if (!Float.isNaN(cpu)) sb.append(String.format(Locale.ROOT, "; phone CPU free %.0f%%", cpu));
		} catch (RuntimeException ex) {
			sb.append("; phone CPU free n/a");
		}
		try {
			float gpu = h.getGpuHeadroom(new GpuHeadroomParams.Builder()
					.setCalculationType(GpuHeadroomParams.GPU_HEADROOM_CALCULATION_TYPE_AVERAGE).build());
			if (!Float.isNaN(gpu)) sb.append(String.format(Locale.ROOT, ", GPU free %.0f%%", gpu));
		} catch (RuntimeException ex) {
			sb.append(", GPU free n/a");
		}
	}

	@Nullable
	private static String readFirstLine(File f) {
		try (BufferedReader r = new BufferedReader(new FileReader(f))) {
			return r.readLine();
		} catch (IOException ex) {
			return null;
		}
	}

	private static String plugName(int plug) {
		return switch (plug) {
			case BatteryManager.BATTERY_PLUGGED_AC -> "charger";
			case BatteryManager.BATTERY_PLUGGED_USB -> "USB";
			case BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless pad";
			default -> "type " + plug;
		};
	}

	private static String thermalName(int s) {
		return switch (s) {
			case PowerManager.THERMAL_STATUS_NONE -> "none";
			case PowerManager.THERMAL_STATUS_LIGHT -> "light";
			case PowerManager.THERMAL_STATUS_MODERATE -> "moderate";
			case PowerManager.THERMAL_STATUS_SEVERE -> "severe";
			case PowerManager.THERMAL_STATUS_CRITICAL -> "critical";
			case PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency";
			case PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown";
			default -> "status " + s;
		};
	}
}
