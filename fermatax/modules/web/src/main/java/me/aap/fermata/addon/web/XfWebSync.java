package me.aap.fermata.addon.web;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.SystemClock;

import java.util.Objects;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.addon.AddonManager;
import me.aap.fermata.addon.web.yt.XfMicRecorder;
import me.aap.fermata.addon.web.yt.YoutubeAddon;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.xf.XfConfig;
import me.aap.fermata.xf.XfLog;
import me.aap.utils.log.Log;

/**
 * xFermaTube: A/V sync (the delayed picture and the microphone measurement, assets/xf-video-delay.js)
 * on the pages of the Web browser, not only on YouTube.
 * <p>
 * Any site can be open in the browser and the scripts of all its frames reach the same JS bridge.
 * So everything here works on the car screen only and while the page is shown, the input is
 * short and limited in rate, and the microphone is used only while sound is playing. The page
 * gets a loudness curve, never the sound itself (see {@link XfMicRecorder}), and only if it is
 * still the page that asked.
 * <p>
 * The delay belongs to the connection (the car and USB or wireless), not to the site, and a
 * site's localStorage is its own. So the last delay set anywhere is kept here and handed to
 * every Web page as its starting value.
 */
public final class XfWebSync {
	private static final String PREFS = me.aap.fermata.xf.XfSyncPrefs.PREFS;
	private static final String PROJ = me.aap.fermata.xf.XfSyncPrefs.PROJ;
	private static final int MAX_ARG = 32;      // "wifi;3000;-500" and "11.5;ask" are much shorter
	private static final int MAX_LOG = 400;
	private static final long STATE_GAP_MS = 500;
	private static String script;
	private static String selectScript;
	private static String shiftScript;
	private static long stateAt;
	/** Every web view made (YouTube's too), main thread: see {@link #track(FermataWebView)}. */
	private static final java.util.WeakHashMap<FermataWebView, Boolean> views = new java.util.WeakHashMap<>();
	private static boolean listening;

	private XfWebSync() {
	}

	/**
	 * The start page of the Web browser: all bookmarks as big buttons, one tap opens one. Made by
	 * the app at this address (no such site exists: ".invalid" is never a real domain), so Back
	 * returns to it like to any page.
	 */
	public static final String START_URL = "https://xf.invalid/start";

	public static boolean isStartPage(String url) {
		return (url != null) && (url.equals(START_URL) || url.startsWith(START_URL + "?") ||
				url.startsWith(START_URL + "#"));
	}

	/** The start page is for the plain browser only (with the Web program on). */
	public static boolean startPageEnabled() {
		return XfConfig.WEB_PROTO;
	}

	/** Answers the browser's request for {@link #START_URL}; null for any other request. */
	static android.webkit.WebResourceResponse startPage(android.webkit.WebView view,
			android.webkit.WebResourceRequest request) {
		if (!startPageEnabled() || !request.isForMainFrame() ||
				!isStartPage(request.getUrl().toString()) || (view == null) ||
				(view.getClass() != FermataWebView.class)) return null;
		WebBrowserAddon addon = AddonManager.get().getAddon(WebBrowserAddon.class);
		java.util.Map<String, String> all = (addon == null) ? java.util.Collections.emptyMap() :
				addon.getBookmarks();
		byte[] html = startHtml(all).getBytes(java.nio.charset.StandardCharsets.UTF_8);
		java.util.Map<String, String> h = new java.util.HashMap<>();
		h.put("Cache-Control", "no-store");
		return new android.webkit.WebResourceResponse("text/html", "UTF-8", 200, "OK", h,
				new java.io.ByteArrayInputStream(html));
	}

	static String startHtml(java.util.Map<String, String> bookmarks) {
		return startHtml(bookmarks, XfWebTabs.list(), XfWebTabs.current());
	}

	static String startHtml(java.util.Map<String, String> bookmarks, java.util.List<XfWebTabs.Tab> tabs,
			int current) {
		StringBuilder b = new StringBuilder(4096 + (bookmarks.size() + tabs.size()) * 256);
		b.append("<!doctype html><html><head><meta charset=\"utf-8\">")
				.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
				.append("<title>Start</title><style>")
				// The car dashboard's look (XfProjDashboardViews): dark glass, 24 dp cards, dot + capital
				// section titles; the left 80 dp stay clear of the menu rail's handle.
				.append("html,body{margin:0;min-height:100%;color:#f1f5f9;font:500 20px/1.3 sans-serif;")
				.append("background:radial-gradient(900px 500px at 10% -10%,rgba(234,88,12,.14),transparent 60%),")
				.append("radial-gradient(900px 500px at 100% 0,rgba(59,130,246,.16),transparent 60%),#0b0d12}")
				.append("h2{display:flex;align-items:center;gap:10px;margin:22px 32px 12px 80px;font-size:15px;")
				.append("font-weight:700;letter-spacing:.14em;text-transform:uppercase;color:#91baff}")
				.append("h2:before{content:'';width:9px;height:9px;border-radius:5px;background:#4f8dff}")
				.append("h2.k{color:#ffb36b}h2.k:before{background:#ff9f43}")
				.append("main{padding:0 32px 8px 80px;display:grid;gap:16px;")
				.append("grid-template-columns:repeat(auto-fill,minmax(300px,1fr))}")
				.append(".t{position:relative;display:flex;min-width:0}")
				.append(".t>a.o{flex:1;padding-right:88px}")
				.append("a{display:flex;align-items:center;gap:16px;min-height:104px;min-width:0;")
				.append("padding:0 18px;border-radius:24px;background:#12161d;border:1px solid rgba(255,255,255,.09);")
				.append("color:inherit;text-decoration:none;overflow:hidden;box-sizing:border-box}")
				.append("a.o.c{background:linear-gradient(135deg,#15538a,#3b82f6 60%,#4c1d95);border-color:transparent}")
				.append("a.o.c .h{color:#dbe7ff}")
				.append("a.x{position:absolute;right:12px;top:50%;transform:translateY(-50%);min-height:0;")
				.append("width:64px;height:64px;padding:0;justify-content:center;border-radius:32px;border:0;")
				.append("background:rgba(255,255,255,.08);font-size:30px}")
				.append("a:active,a:focus{background:#1a1f28;outline:2px solid #91baff}")
				.append(".i{flex:none;width:60px;height:60px;border-radius:18px;display:flex;align-items:center;")
				.append("justify-content:center;font-size:28px;font-weight:800;color:#fff}")
				.append(".i0{background:linear-gradient(135deg,#7c3aed,#4338ca)}")
				.append(".i1{background:linear-gradient(135deg,#16a34a,#0f766e)}")
				.append(".i2{background:linear-gradient(135deg,#06b6d4,#0e7490)}")
				.append(".i3{background:linear-gradient(135deg,#ef4444,#9f1239)}")
				.append(".i4{background:linear-gradient(135deg,#f97316,#c2410c)}")
				.append(".i5{background:linear-gradient(135deg,#0ea5e9,#1d4ed8)}")
				.append(".w{display:flex;flex-direction:column;min-width:0}")
				.append(".n{font-weight:600;overflow:hidden;text-overflow:ellipsis;display:-webkit-box;")
				.append("-webkit-line-clamp:2;-webkit-box-orient:vertical}")
				.append(".h{margin-top:4px;font-size:15px;color:#94a3b8;white-space:nowrap;overflow:hidden;")
				.append("text-overflow:ellipsis}")
				.append(".e{margin:0 32px 24px 80px;padding:22px 24px;font-size:19px;color:#94a3b8;max-width:720px;")
				.append("border:2px dashed rgba(255,255,255,.18);border-radius:24px}")
				.append("</style></head><body>");
		if (!tabs.isEmpty()) {
			b.append("<h2>Open pages</h2><main>");
			for (int i = tabs.size() - 1; i >= 0; i--) {   // the newest first
				XfWebTabs.Tab t = tabs.get(i);
				String name = t.title.isEmpty() ? t.url : t.title;
				b.append("<div class=\"t\"><a class=\"o").append((i == current) ? " c" : "")
						.append("\" href=\"https://xf.invalid/tab?i=").append(i).append("\">")
						.append(siteIcon(t.url)).append("<span class=\"w\"><span class=\"n\">").append(html(name))
						.append("</span><span class=\"h\">").append(html(host(t.url))).append("</span></span></a>")
						.append("<a class=\"x\" aria-label=\"Close\" href=\"https://xf.invalid/close?i=")
						.append(i).append("\">×</a></div>");
			}
			b.append("</main>");
		}
		b.append("<h2 class=\"k\">Bookmarks</h2>");
		int n = 0;
		StringBuilder tiles = new StringBuilder();
		for (java.util.Map.Entry<String, String> e : bookmarks.entrySet()) {
			String url = e.getKey();
			if ((url == null) || !(url.startsWith("https://") || url.startsWith("http://"))) continue;
			String name = e.getValue();
			if ((name == null) || name.trim().isEmpty()) name = url;
			tiles.append("<a href=\"").append(html(url)).append("\">").append(siteIcon(url))
					.append("<span class=\"w\"><span class=\"n\">").append(html(name.trim()))
					.append("</span><span class=\"h\">").append(html(host(url))).append("</span></span></a>");
			n++;
		}
		if (n == 0) {
			b.append("<div class=\"e\">No bookmarks yet. Open a page, tap the bookmark button ")
					.append("in the top bar and choose “Bookmark this page”.</div>");
		} else {
			b.append("<main>").append(tiles).append("</main>");
		}
		return b.append("</body></html>").toString();
	}

	/** A site's letter on a coloured square (the colour follows the site, so it stays the same). */
	private static String siteIcon(String url) {
		// The site's name, not its sub-domain: web.stremio.com -> stremio
		String[] p = host(url).split("\\.");
		String h = (p.length >= 2) ? p[p.length - 2] : p[0];
		if ((p.length >= 3) && (h.length() <= 3)) h = p[p.length - 3];   // bbc.co.uk -> bbc
		int cp = h.isEmpty() ? '?' : h.codePointAt(0);
		String letter = html(new String(Character.toChars(cp)).toUpperCase(java.util.Locale.ROOT));
		return "<span class=\"i i" + Math.floorMod(h.hashCode(), 6) + "\">" + letter + "</span>";
	}

	private static String host(String url) {
		try {
			String h = android.net.Uri.parse(url).getHost();
			if (h != null) return h.startsWith("www.") ? h.substring(4) : h;
		} catch (RuntimeException ignore) {
		}
		return url;
	}

	private static String html(String s) {
		StringBuilder b = new StringBuilder(s.length() + 16);
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '<' -> b.append("&lt;");
				case '>' -> b.append("&gt;");
				case '&' -> b.append("&amp;");
				case '"' -> b.append("&quot;");
				case '\'' -> b.append("&#39;");
				default -> b.append(c);
			}
		}
		return b.toString();
	}

	/**
	 * "phone": not on the car screen; "usb": Android Auto over the cable; "wifi": wireless;
	 * "proj": xFermaTube Projection (the app sends picture and sound itself: its own delays, and
	 * there the sound can wait, see XfSoundDelay).
	 */
	public static String connection(Context context) {
		try {
			if (!MainActivityDelegate.get(context).isCarActivity()) return "phone";
			if (me.aap.fermata.auto.AutomotiveConnectionState.get().isOwnProjection()) return PROJ;
			Context ctx = context.getApplicationContext();
			android.hardware.usb.UsbManager usb =
					(android.hardware.usb.UsbManager) ctx.getSystemService(Context.USB_SERVICE);
			android.hardware.usb.UsbAccessory[] acc = (usb != null) ? usb.getAccessoryList() : null;
			if ((acc != null) && (acc.length > 0)) return "usb";
			// Charging over a cable in the car = Android Auto over the cable (wireless: not charging,
			// or on a wireless charger).
			android.content.Intent bat = ctx.registerReceiver(null,
					new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
			int plugged = (bat != null) ? bat.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) : 0;
			if ((plugged == android.os.BatteryManager.BATTERY_PLUGGED_USB) ||
					(plugged == android.os.BatteryManager.BATTERY_PLUGGED_AC)) return "usb";
			return "wifi";
		} catch (Throwable ex) {
			Log.d(ex, "xF connection type");
			return "wifi";
		}
	}

	/** The plain browser only: YouTube has its own setup, other addons do not use the sync. */
	private static boolean isBrowser(FermataWebView v) {
		return XfConfig.WEB_PROTO && (v != null) && (v.getClass() == FermataWebView.class);
	}

	/** Known to be the car screen. Not known (no activity, an error) counts as "no". */
	private static boolean onCar(FermataWebView v) {
		try {
			return MainActivityDelegate.get(v.getContext()).isCarActivity();
		} catch (RuntimeException ex) {
			return false;
		}
	}

	/** A page of the browser, on the car screen and shown now. */
	private static boolean active(FermataWebView v) {
		return isBrowser(v) && v.isShown() && onCar(v);
	}

	/** A page of the Web browser has loaded: on the car screen it gets the sync script. */
	static void pageLoaded(FermataWebView v) {
		if (isBrowser(v)) {
			XfWebTabs.pageLoaded(v.getUrl(), v.getTitle());
			WebToolBarMediator.xfTabsChanged(v);
		}
		if (!isBrowser(v) || !onCar(v)) return;
		// Drop-down lists: the system list window cannot be shown on the car screen
		if (selectScript == null) selectScript = asset(v.getContext(), "xf-select.js");
		if (selectScript != null) v.evaluateJavascript(selectScript, null);
		String conn = connection(v.getContext());
		if (!"usb".equals(conn) && !"wifi".equals(conn) && !PROJ.equals(conn)) return;
		String js = script(v.getContext());
		if (js == null) return;
		v.evaluateJavascript("window.__xfWeb=true;window.__xfConn='" + conn + "';window.__xfBadge=" +
				badge() + ";window.__xfBadgePos='" + badgePos(true) + "';window.__xfSeed=" + seed(conn) +
				";" + js, null);
	}

	/**
	 * Protected (DRM) video: its frames cannot be copied, so the picture is delayed by moving the
	 * timestamps of the video track (assets/xf-mse-shift.js). That has to be in the page before its
	 * player starts, so it is added at document start, once for the plain browser on the car screen.
	 */
	static void installShift(FermataWebView v, boolean car) {
		if (!car || !isBrowser(v)) return;
		if (!androidx.webkit.WebViewFeature.isFeatureSupported(
				androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) return;
		if (shiftScript == null) shiftScript = asset(v.getContext(), "xf-mse-shift.js");
		if (shiftScript == null) return;
		try {
			androidx.webkit.WebViewCompat.addDocumentStartJavaScript(v, shiftScript,
					java.util.Collections.singleton("*"));
		} catch (RuntimeException ex) {
			Log.w(ex, "xF shift script");
		}
	}

	/**
	 * The picture delay for a DRM video of this page: the last known delay of the connection, or -1
	 * (not the browser on the car screen, no sync on this connection, no delay known yet).
	 * Called from the page on a JavaScript bridge thread.
	 */
	static int shiftMs(FermataWebView v) {
		if (!isBrowser(v) || !onCar(v)) return -1;
		String conn = connection(v.getContext());
		if (!"usb".equals(conn) && !"wifi".equals(conn) && !PROJ.equals(conn)) return -1;
		SharedPreferences p = prefs();
		if (!p.contains(name("d_", conn))) return -1;
		return Math.max(0, Math.min(3000, p.getInt(name("d_", conn), 0)));
	}

	private static String script(Context ctx) {
		if (script == null) script = asset(ctx, "xf-video-delay.js");
		return script;
	}

	private static String asset(Context ctx, String name) {
		try (java.io.InputStream in = ctx.getAssets().open(name)) {
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
			return out.toString("UTF-8");
		} catch (java.io.IOException ex) {
			Log.e(ex, "Failed to load " + name);
			return null;
		}
	}

	/** The "Show sync badge" setting of the YouTube part applies to the browser too. */
	private static boolean badge() {
		try {
			YoutubeAddon yt = AddonManager.get().getAddon(YoutubeAddon.class);
			return (yt == null) || yt.xfSyncBadge();
		} catch (RuntimeException ex) {
			return true;
		}
	}

	/** Where ⏱ sits ("x,y"), for YouTube or for the Web browser. */
	public static String badgePos(boolean web) {
		try {
			YoutubeAddon yt = AddonManager.get().getAddon(YoutubeAddon.class);
			return (yt == null) ? "0,0" : yt.xfBadgePos(web);
		} catch (RuntimeException ex) {
			return "0,0";
		}
	}

	/** ⏱ was dragged on a page: YouTube's view saves the YouTube place, a browser page the Web one. */
	static void saveBadgePos(FermataWebView v, String data) {
		boolean web;
		if (isBrowser(v)) web = true;
		else if (v instanceof me.aap.fermata.addon.web.yt.YoutubeWebView) web = false;
		else return;
		try {
			YoutubeAddon yt = AddonManager.get().getAddon(YoutubeAddon.class);
			if (yt != null) yt.xfSetBadgePos(web, data);
		} catch (RuntimeException ex) {
			Log.w(ex, "xF badge position");
		}
	}

	/** The prefs name of a connection's value: the projection's is kept per car (XfSyncPrefs). */
	private static String name(String prefix, String conn) {
		return me.aap.fermata.xf.XfSyncPrefs.prefName(FermataApplication.get(), prefix, conn);
	}

	private static SharedPreferences prefs() {
		return FermataApplication.get().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/**
	 * The last known delay and microphone correction of this connection, and the sync signal's
	 * constant (k: the page's sound reaches the microphone this much later than the app's own sync
	 * signal; it belongs to the phone, so another connection's value is used until this one has its own).
	 */
	/** For YouTube's page on the projection: "window.__xfSeed=…;" (its delay may have changed off the page). */
	public static String projectionSeedJs(String conn) {
		return PROJ.equals(conn) ? "window.__xfSeed=" + seed(conn) + ";" : "";
	}

	private static String seed(String conn) {
		SharedPreferences p = prefs();
		Integer k = p.contains(name("k_", conn)) ? Integer.valueOf(p.getInt(name("k_", conn), 0)) : null;
		for (String c : new String[]{"usb", "wifi", "phone"}) {
			if ((k == null) && p.contains("k_" + c)) k = p.getInt("k_" + c, 0);
		}
		String ks = (k != null) ? "k:" + k : "";
		if (!p.contains(name("d_", conn))) return ks.isEmpty() ? "null" : "{" + ks + "}";
		return "{d:" + p.getInt(name("d_", conn), 0) + ",o:" + p.getInt(name("o_", conn), 0) +
				(ks.isEmpty() ? "" : "," + ks) + "}";
	}

	/**
	 * The page reports the delay it now uses: "conn;delayMs;correctionMs[;signalK]" (the last: the
	 * sync signal's constant, see XfLinkProbe and seed()). Comes from page script:
	 * taken only for the connection the page really is on, as numbers within the script's own
	 * limits, and not more often than the script itself reports.
	 *
	 * @param conn the connection of the web view that sent it
	 */
	public static void saveState(String data, String conn) {
		if ((data == null) || (data.length() > MAX_ARG) || (conn == null)) return;
		boolean proj = PROJ.equals(conn);
		if (!"usb".equals(conn) && !"wifi".equals(conn) && !"phone".equals(conn) && !proj) return;
		// The microphone found the delay right as it is: the same values again, but news for XfReserveSync.
		boolean confirmed = proj && data.endsWith(";ok");
		if (confirmed) data = data.substring(0, data.length() - 3);
		String[] s = data.split(";", 5);
		if (((s.length != 3) && (s.length != 4)) || !conn.equals(s[0])) return;
		int min = proj ? -me.aap.fermata.xf.XfSoundDelay.MAX_MS : 0;
		// Projection: below zero the sound waits instead of the picture. At once (the user is
		// tuning by ear); only the saving below is limited in rate.
		if (proj) {
			try {
				int d = Integer.parseInt(s[1]);
				if ((d < min) || (d > 3000)) return;
				me.aap.fermata.xf.XfSoundDelay.set(FermataApplication.get(), Math.max(0, -d));
			} catch (NumberFormatException ignore) {
				return;
			}
		}
		long now = SystemClock.elapsedRealtime();
		if (!proj && (now - stateAt < STATE_GAP_MS)) return;
		try {
			int d = Integer.parseInt(s[1]);
			int o = Integer.parseInt(s[2]);
			if ((d < min) || (d > 3000) || (o < -500) || (o > 500)) return;
			Integer c = (s.length == 4) ? Integer.valueOf(Integer.parseInt(s[3])) : null;
			if ((c != null) && ((c < -500) || (c > 500))) return;
			if (confirmed) me.aap.fermata.xf.XfReserveSync.confirmed(FermataApplication.get());
			SharedPreferences p = prefs();
			if (p.contains(name("d_", conn)) && (p.getInt(name("d_", conn), 0) == d) && (p.getInt(name("o_", conn), 0) == o) &&
					((c == null) || (p.contains(name("k_", conn)) && (p.getInt(name("k_", conn), 0) == c))))
				return;
			if (!proj) stateAt = now;
			SharedPreferences.Editor e = p.edit().putInt(name("d_", conn), d).putInt(name("o_", conn), o);
			if (c != null) e.putInt(name("k_", conn), c);
			e.apply();
		} catch (NumberFormatException ignore) {
		}
	}

	/**
	 * A web view was made (main thread). A projection delay set on the car screen (XfSyncPrefs, the
	 * dashboard's −/+) then reaches its page at once, as if set with ⏱ there: the page applies it,
	 * keeps it and reports it back (saveState).
	 */
	static void track(FermataWebView v) {
		views.put(v, Boolean.TRUE);
		if (listening) return;
		listening = true;
		me.aap.fermata.xf.XfSyncPrefs.addProjectionListener(XfWebSync::projectionDelayChanged);
		me.aap.fermata.xf.XfSyncPrefs.addShiftListener(XfWebSync::projectionDelayShifted);
	}

	/**
	 * The car's sound became later by ms (XfReserveSync): every car page takes the new delay (a site's own delay moves
	 * by ms), auto stays on.
	 */
	private static void projectionDelayShifted(int ms) {
		for (FermataWebView v : new java.util.ArrayList<>(views.keySet())) {
			if ((v == null) || !onCar(v)) continue;
			try {
				v.evaluateJavascript("(function(){var x=window.__xfDelay;if(window.__xfConn==='" + PROJ +
						"'&&x&&x.shift)x.shift(" + ms + "," + me.aap.fermata.xf.XfSyncPrefs.projectionDelayMs(v.getContext()) + ");})()", null);
			} catch (RuntimeException ex) {
				Log.d(ex, "xF projection delay shift");
			}
		}
	}

	private static void projectionDelayChanged(int ms) {
		for (FermataWebView v : new java.util.ArrayList<>(views.keySet())) {
			if ((v == null) || !onCar(v)) continue;
			try {
				// Only a page whose sync runs for the projection (its range goes below zero there). The page on
				// screen takes it as set by hand with ⏱ (stops auto's steps, keeps a site's own delay); others
				// just start from it.
				String call = v.isShown() ? "x.manual?x.manual(" + ms + "):x.set(" + ms + ")" : "x.set(" + ms + ")";
				v.evaluateJavascript("(function(){var x=window.__xfDelay;if(window.__xfConn==='" + PROJ +
						"'&&x)" + call + ";})()", null);
			} catch (RuntimeException ex) {
				Log.d(ex, "xF projection delay");
			}
		}
	}

	/** {@link #saveState(String, String)} from a page of the browser. */
	static void saveState(FermataWebView v, String data) {
		if (active(v)) saveState(data, connection(v.getContext()));
	}

	static void log(FermataWebView v, String data) {
		if ((data != null) && (data.length() <= MAX_LOG) && active(v)) XfLog.fromPage("web " + data);
	}

	/**
	 * A microphone measurement asked by a page of the browser: on the car screen only, the page
	 * must be on screen and sound must be playing (the measurement compares the video's sound with
	 * what the microphone hears, so without sound there is nothing to measure). The result goes
	 * only to the page that asked: not after it was left or hidden.
	 */
	static void mic(FermataWebView v, String data) {
		if ((data == null) || (data.length() > MAX_ARG) || !active(v)) return;
		Context ctx = v.getContext();
		AudioManager am = (AudioManager) ctx.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
		if ((am == null) || !am.isMusicActive()) {
			XfLog.fromPage("web: microphone not used, no sound is playing");
			XfMicRecorder.refuse(v, "no sound playing");
			return;
		}
		// The permission cannot be asked on the car screen: drop the page's ";ask"
		int sep = data.indexOf(';');
		String url = v.getUrl();
		XfMicRecorder.record(v, (sep >= 0) ? data.substring(0, sep) : data,
				() -> active(v) && Objects.equals(url, v.getUrl()));
	}
}
