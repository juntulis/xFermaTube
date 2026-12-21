package me.app.fermatax.auto.projui;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.dp;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.eyebrow;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.pressable;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.text;
import static me.app.fermatax.auto.projui.XfProjRail.MUTED;
import static me.app.fermatax.auto.projui.XfProjRail.PRI;
import static me.app.fermatax.auto.projui.XfProjRail.PRI_ON;
import static me.app.fermatax.auto.projui.XfProjRail.SURF;
import static me.app.fermatax.auto.projui.XfProjRail.SURF2;
import static me.app.fermatax.auto.projui.XfProjRail.SURF3;
import static me.app.fermatax.auto.projui.XfProjRail.TEXT;
import static me.app.fermatax.auto.projui.XfProjRail.round;

import me.aap.fermata.xf.XfNotifState;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.xf.XfLog;

/**
 * The side menu's app drawer (docs/design/m3-expressive.html): the apps used last on top, then all the
 * phone's apps with our YouTube and Web first; "Pin" chooses which ones the side menu shows; Home and
 * Settings in its header. A touched app asks where it opens: the left side, the right side or the whole
 * screen. With the drag setting on, an app held for a moment can be dragged onto a side instead.
 */
final class XfProjDrawer {
	private static final String TAG = "XfProjDrawer";
	/** Our own pages among the apps. */
	static final String YOUTUBE = "xf:youtube", WEB = "xf:web";
	/** An app held and dragged onto a side opens there (default on); a touch always asks. */
	static final String PREF_DRAG = "apps_drag";
	/** The search field with its own keyboard in the app list (default on). */
	static final String PREF_SEARCH = "apps_search";
	/** The window shares offered with the "where?" question (the app's part of the width, %). */
	/** An app window's widths to choose (the side app's share stays within 20–70 %: our side keeps 30 %). */
	static final int[] SHARES = {30, 40, 50, 60, 70};
	private static final String[] KEYS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
	private static final int COLUMNS = 5, SHEET_W = 520, HOLD_MS = 300, NOTES_W = 400, NOTES_MAX = 6;
	private static final int FULL_SCREEN = XfProjHost.SIDE_DEFAULT;
	@Nullable private static volatile List<XfProjDashboardViews.App> cache;

	private final Context ctx;
	private final XfProjHost host;
	private final XfProjRail rail;
	private final Handler main = new Handler(Looper.getMainLooper());
	@Nullable private FrameLayout layer;
	@Nullable private Where where;
	@Nullable private FrameLayout notes;
	private boolean pinning;
	/** What was typed in the search field, and whether its keyboard shows. */
	private String query = "";
	private boolean typing;

	XfProjDrawer(Context ctx, XfProjHost host, XfProjRail rail) {
		this.ctx = ctx;
		this.host = host;
		this.rail = rail;
	}

	boolean isOpen() {
		return (layer != null) || (where != null) || (notes != null);
	}

	void toggle() {
		if (layer != null) close();
		else open();
	}

	/** Back: the question first, then the pin mode, then the drawer. */
	boolean back() {
		if (notes != null) {
			closeNotes();
			rail.arm();
			return true;
		}
		if (where != null) {
			// Like Cancel: the drawer under the question shows again, or the menu's countdown goes on.
			cancelWhere();
			return true;
		}
		if (layer == null) return false;
		if (typing) {
			typing = false;
			rebuild();
		} else if (pinning) {
			pinning = false;
		rail.setArranging(false);
			rebuild();
		} else {
			close();
		}
		return true;
	}

	/** The projection goes away. */
	void dismiss() {
		main.removeCallbacksAndMessages(null);
		closeWhere();
		closeNotes();
		removeLayer();
	}

	// ------------------------------------------------------------------ the notification list

	/** The status block was touched: the unread messages, each with its app, beside the menu. */
	void toggleNotes() {
		if (notes != null) {
			closeNotes();
			rail.arm();
			return;
		}
		closeWhere();
		removeLayer();
		pinning = false;
		rail.setArranging(false);
		FrameLayout l = notes = new FrameLayout(ctx);
		l.setOnClickListener(v -> {
			closeNotes();
			rail.arm();
		});
		host.overlayRoot().addView(l, rail.layerIndex(), new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		rail.hold();
		fillNotes();
		XfLog.i(TAG, "notification list opened");
	}

	/** A message came or went while the list shows. */
	void notesChanged() {
		if (notes != null) fillNotes();
	}

	private void closeNotes() {
		FrameLayout l = notes;
		notes = null;
		if ((l != null) && (l.getParent() instanceof FrameLayout)) ((FrameLayout) l.getParent()).removeView(l);
	}

	private void fillNotes() {
		FrameLayout l = notes;
		if (l == null) return;
		l.removeAllViews();
		LinearLayout card = new LinearLayout(ctx);
		card.setOrientation(LinearLayout.VERTICAL);
		card.setBackground(round(SURF, dp(ctx, 32)));
		card.setElevation(dp(ctx, 10));
		card.setClickable(true);
		int p = dp(ctx, 16);
		card.setPadding(p, p, p, p);
		TextView title = text(ctx, "Notifications", 20, TEXT);
		title.setTypeface(Typeface.DEFAULT_BOLD);
		title.setPadding(dp(ctx, 6), 0, 0, dp(ctx, 6));
		card.addView(title, MATCH_PARENT, WRAP_CONTENT);
		List<XfNotifState.Message> list = XfNotifState.get().unread();
		if (list.isEmpty()) {
			TextView none = text(ctx, "Nothing new", 16, MUTED);
			none.setPadding(dp(ctx, 6), dp(ctx, 8), 0, dp(ctx, 8));
			card.addView(none, MATCH_PARENT, WRAP_CONTENT);
		}
		int shown = 0;
		for (XfNotifState.Message m : list) {
			if (shown++ >= NOTES_MAX) break;
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
			lp.topMargin = dp(ctx, 6);
			card.addView(note(m), lp);
		}
		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(ctx, NOTES_W), WRAP_CONTENT, Gravity.LEFT | Gravity.TOP);
		lp.setMargins(rail.inset(), dp(ctx, 12), dp(ctx, 12), dp(ctx, 12));
		l.addView(card, lp);
	}

	/** One message: its app's icon, who it is from, then the app's name and how long ago. Never the text. */
	private View note(XfNotifState.Message m) {
		LinearLayout row = new LinearLayout(ctx);
		row.setGravity(Gravity.CENTER_VERTICAL);
		row.setBackground(round(SURF2, dp(ctx, 22)));
		int p = dp(ctx, 10);
		row.setPadding(p, p, dp(ctx, 14), p);
		int size = dp(ctx, 48);
		ImageView icon = appButton(ctx, m.pkg, size);
		if (icon != null) {
			icon.setClickable(false);
			icon.setFocusable(false);
			row.addView(icon, size, size);
		}
		LinearLayout col = new LinearLayout(ctx);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setPadding(dp(ctx, 12), 0, 0, 0);
		CharSequence app = label(m.pkg);
		TextView who = text(ctx, m.title.isEmpty() ? ((app == null) ? "Message" : app) : m.title, 17, TEXT);
		who.setTypeface(Typeface.DEFAULT_BOLD);
		who.setSingleLine(true);
		who.setEllipsize(android.text.TextUtils.TruncateAt.END);
		col.addView(who, MATCH_PARENT, WRAP_CONTENT);
		String sub = (app == null) ? "" : app.toString();
		if (m.when > 0) {
			CharSequence ago = android.text.format.DateUtils.getRelativeTimeSpanString(m.when, System.currentTimeMillis(),
					android.text.format.DateUtils.MINUTE_IN_MILLIS);
			sub = sub.isEmpty() ? ago.toString() : (sub + " · " + ago);
		}
		TextView from = text(ctx, sub, 13, MUTED);
		from.setSingleLine(true);
		from.setEllipsize(android.text.TextUtils.TruncateAt.END);
		col.addView(from, MATCH_PARENT, WRAP_CONTENT);
		row.addView(col, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
		row.setContentDescription((app == null) ? "Message" : ("Message, " + app));
		row.setFocusable(true);
		pressable(row, 22);
		row.setOnClickListener(v -> {
			closeNotes();
			XfLog.i(TAG, "notification list: message opened");
			host.openMessage(m.pkg, m.contentIntent);
			rail.setExpanded(true);
		});
		return row;
	}

	private void close() {
		removeLayer(true);
		pinning = false;
		rail.setArranging(false);
		// The pins chosen show at once, and the menu's fold countdown starts over.
		rail.setExpanded(true);
	}

	private void removeLayer() {
		removeLayer(false);
	}

	/** slide: the sheet leaves towards the menu it came from while the dimming fades, then the layer goes. */
	private void removeLayer(boolean slide) {
		FrameLayout l = layer;
		layer = null;
		query = "";
		typing = false;
		if ((l == null) || !(l.getParent() instanceof FrameLayout)) return;
		FrameLayout parent = (FrameLayout) l.getParent();
		if (!slide || (l.getChildCount() == 0)) {
			l.animate().cancel();
			parent.removeView(l);
			return;
		}
		// Gone for the touch at once: only the picture lingers.
		l.setClickable(false);
		l.setOnClickListener(null);
		View sheet = l.getChildAt(0);
		sheet.animate().cancel();
		if (!XfMotion.reduced(ctx)) {
			sheet.animate().translationX(-dp(ctx, SLIDE)).setDuration(CLOSE_MS).setInterpolator(XfMotion.EMPHASIZED_ACCEL);
		}
		l.animate().alpha(0f).setDuration(XfMotion.dur(ctx, CLOSE_MS)).setInterpolator(XfMotion.STANDARD)
				.withEndAction(() -> parent.removeView(l));
	}

	/** dp the sheet travels from the menu's side, and how long it takes in and out. */
	private static final int SLIDE = 56;
	private static final long OPEN_MS = 260, CLOSE_MS = 150;
	/** The next sheet built slides in (set when the drawer opens; a rebuild after that stays still). */
	private boolean entering;

	private void open() {
		if (layer != null) return;
		closeWhere();
		closeNotes();
		FrameLayout l = layer = new FrameLayout(ctx);
		l.setBackgroundColor(0x66000000);
		l.setOnClickListener(v -> close());
		FrameLayout root = host.overlayRoot();
		// Under the menu's bar (added before this layer): the bar stays touchable beside the sheet.
		root.addView(l, rail.layerIndex(), new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
		rail.hold();
		entering = true;
		rebuild();
		load(); // each time: apps installed or removed since show up
		XfLog.i(TAG, "app drawer opened");
	}

	/**
	 * Reads the list ahead, as soon as the car's menu exists: the first open then shows it at once (2026-12-19,
	 * the owner: after getting into the car the list took very long to come).
	 */
	void warm() {
		if (cache == null) load();
	}

	/** When each app read before was last updated: its name and icon are read again only after an update. */
	private static final java.util.Map<String, Long> updated = new java.util.concurrent.ConcurrentHashMap<>();
	private static final java.util.concurrent.atomic.AtomicBoolean loading = new java.util.concurrent.atomic.AtomicBoolean();

	private void load() {
		if (!loading.compareAndSet(false, true)) return; // one reading at a time; it ends with the list of now
		Context app = ctx.getApplicationContext();
		new Thread(() -> {
			long t0 = android.os.SystemClock.elapsedRealtime();
			int read = 0;
			List<XfProjDashboardViews.App> apps = new ArrayList<>();
			List<XfProjDashboardViews.App> was = cache;
			try {
				java.util.Map<String, XfProjDashboardViews.App> known = new java.util.HashMap<>();
				if (was != null) {
					for (XfProjDashboardViews.App a : was) known.put(a.pkg, a);
				}
				PackageManager pm = app.getPackageManager();
				Intent launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
				java.util.Set<String> seen = new java.util.HashSet<>();
				for (ResolveInfo r : pm.queryIntentActivities(launch, 0)) {
					String pkg = r.activityInfo.packageName;
					if (pkg.equals(app.getPackageName()) || !seen.add(pkg)) continue;
					try {
						long at = pm.getPackageInfo(pkg, 0).lastUpdateTime;
						XfProjDashboardViews.App a = known.get(pkg);
						Long before = updated.get(pkg);
						if ((a == null) || (before == null) || (before != at)) {
							a = new XfProjDashboardViews.App(pkg, r.loadLabel(pm), r.loadIcon(pm));
							updated.put(pkg, at);
							read++;
						}
						apps.add(a);
					} catch (PackageManager.NameNotFoundException | RuntimeException e) {
						// One app without an icon does not hide the ones after it.
					}
				}
				apps.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.label.toString(), b.label.toString()));
			} catch (RuntimeException e) {
				XfLog.i(TAG, "app list not read: " + e.getClass().getSimpleName());
				if (cache != null) return; // the list read before stays
			} finally {
				loading.set(false);
			}
			cache = apps;
			if (read > 0) {
				XfLog.i(TAG, "app list: " + apps.size() + " apps, " + read + " read in " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms");
			}
			// The same apps as before: the sheet (and how far it is scrolled) is left alone.
			if ((was != null) && (was.size() == apps.size()) && (read == 0)) return;
			main.post(() -> {
				if (layer != null) rebuild();
			});
		}, "xf-apps").start();
	}

	// ------------------------------------------------------------------ the sheet

	private void rebuild() {
		FrameLayout l = layer;
		if (l == null) return;
		l.removeAllViews();
		// Pinning: the menu's own icons shake and are dragged to their places.
		rail.setArranging(pinning);
		LinearLayout sheet = new LinearLayout(ctx);
		sheet.setOrientation(LinearLayout.VERTICAL);
		sheet.setBackground(round(SURF, dp(ctx, 32)));
		sheet.setElevation(dp(ctx, 10));
		sheet.setClickable(true);
		int pad = dp(ctx, 18);
		sheet.setPadding(pad, dp(ctx, 14), pad, dp(ctx, 12));

		LinearLayout head = new LinearLayout(ctx);
		head.setGravity(Gravity.CENTER_VERTICAL);
		TextView title = text(ctx, pinning ? "Pin to the menu" : "Apps", 24, TEXT);
		title.setTypeface(Typeface.DEFAULT_BOLD);
		boolean search = !pinning && host.prefs().getBoolean(PREF_SEARCH, true);
		head.addView(title, new LinearLayout.LayoutParams(search ? WRAP_CONTENT : 0, WRAP_CONTENT, search ? 0f : 1f));
		if (search) {
			// The search right beside the title, the two buttons after it.
			View f = searchField();
			LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, dp(ctx, 52), 1f);
			flp.leftMargin = dp(ctx, 18);
			flp.rightMargin = dp(ctx, 6);
			head.addView(f, flp);
		}
		Runnable pin = () -> {
			pinning = !pinning;
			typing = false;
			rebuild();
		};
		if (pinning) {
			head.addView(pill("Done", null, true, pin));
		} else {
			// Round icon buttons, as the home screen's own.
			head.addView(headButton(new XfProjDashboardViews.LineIcon(PIN, TEXT), "Pin", pin));
			head.addView(headButton(new XfProjMenuIcon("settings", TEXT),
					"Settings", () -> {
				close();
				host.showSettings(null);
			}));
		}
		sheet.addView(head, MATCH_PARENT, WRAP_CONTENT);

		List<String> pins = XfProjRail.pins(host);
		if (pinning && (pins.size() > 1)) {
			TextView hint = text(ctx, "Drag the icons in the menu on the left to put them in order.", 15, MUTED);
			hint.setPadding(dp(ctx, 4), dp(ctx, 10), 0, 0);
			sheet.addView(hint, MATCH_PARENT, WRAP_CONTENT);
		}

		sheet.addView(section(pinning ? ("Pinned " + pins.size() + " of " + XfProjPlan.MAX_PINS) : "All apps"));
		ScrollView scroll = new ScrollView(ctx);
		scroll.setVerticalScrollBarEnabled(false);
		LinearLayout grid = new LinearLayout(ctx);
		grid.setOrientation(LinearLayout.VERTICAL);
		List<String> keys = new ArrayList<>();
		List<XfProjDashboardViews.App> apps = cache;
		boolean plain = !pinning && !(search && !query.isEmpty());
		// The top line: the apps opened last, with no heading (2026-12-19, the owner); the others follow by
		// name. A line not full is filled with empty places, so the alphabet starts on a line of its own.
		if (plain && (apps != null)) {
			for (String r : recent()) {
				if (pins.contains(r)) continue; // one touch away in the menu already
				for (XfProjDashboardViews.App a : apps) {
					if (a.pkg.equals(r)) {
						keys.add(r);
						break;
					}
				}
			}
			while ((keys.size() % COLUMNS) != 0) keys.add(null);
		}
		// YouTube and Web already in the menu on the left are not repeated here (the same day); while
		// pinning and in a search they are listed all the same.
		if (!plain || !pins.contains(YOUTUBE)) keys.add(YOUTUBE);
		if (!plain || !pins.contains(WEB)) keys.add(WEB);
		if (apps != null) for (XfProjDashboardViews.App a : apps) if (!keys.contains(a.pkg)) keys.add(a.pkg);
		if (search && !query.isEmpty()) {
			keys.removeIf(k -> {
				CharSequence n = label(k);
				return (n == null) || !XfProjPlan.matches(n, query);
			});
			if (keys.isEmpty() && (apps != null)) {
				TextView none = text(ctx, "No app with this name", 16, MUTED);
				none.setPadding(dp(ctx, 4), dp(ctx, 12), 0, 0);
				grid.addView(none);
			}
		}
		LinearLayout line = null;
		for (int i = 0; i < keys.size(); i++) {
			if ((i % COLUMNS) == 0) {
				line = new LinearLayout(ctx);
				grid.addView(line, MATCH_PARENT, WRAP_CONTENT);
			}
			String k = keys.get(i);
			line.addView((k == null) ? new View(ctx) : tile(k, pins.contains(k)), new LinearLayout.LayoutParams(0, dp(ctx, 108), 1f));
		}
		// The last line keeps the tiles' width.
		for (int i = keys.size(); (line != null) && ((i % COLUMNS) != 0); i++) {
			line.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
		}
		if (apps == null) {
			TextView wait = text(ctx, "Reading the phone's apps…", 16, MUTED);
			wait.setPadding(0, dp(ctx, 12), 0, 0);
			grid.addView(wait);
		}
		scroll.addView(grid, MATCH_PARENT, WRAP_CONTENT);
		sheet.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

		if (search && typing) {
			sheet.addView(keyboard(), MATCH_PARENT, WRAP_CONTENT);
		} else if (pinning) {
			TextView hint = text(ctx, "Touch an app to pin it or to take it off the menu", 15, MUTED);
			hint.setPadding(0, dp(ctx, 8), 0, 0);
			sheet.addView(hint, MATCH_PARENT, WRAP_CONTENT);
		}

		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(ctx, SHEET_W), MATCH_PARENT, Gravity.LEFT);
		int m = dp(ctx, 10);
		lp.setMargins(rail.inset() + dp(ctx, 4), m, m, m);
		l.addView(sheet, lp);
		if (entering) {
			entering = false;
			// Out of the menu's side: the dimming fades in while the sheet slides to its place.
			l.setAlpha(0f);
			l.animate().alpha(1f).setDuration(XfMotion.dur(ctx, 160)).setInterpolator(XfMotion.DECEL);
			if (!XfMotion.reduced(ctx)) {
				sheet.setTranslationX(-dp(ctx, SLIDE));
				sheet.animate().translationX(0f).setDuration(OPEN_MS).setInterpolator(XfMotion.EMPHASIZED_DECEL);
			}
		}
	}

	/** The search field: what was typed, or its prompt; a touch shows or hides the keyboard. */
	private View searchField() {
		LinearLayout f = new LinearLayout(ctx);
		f.setGravity(Gravity.CENTER_VERTICAL);
		int h = dp(ctx, 52);
		f.setMinimumHeight(h);
		f.setPadding(dp(ctx, 20), 0, dp(ctx, 8), 0);
		GradientDrawable bg = round(SURF2, h / 2f);
		if (typing) bg.setStroke(dp(ctx, 2), PRI);
		f.setBackground(bg);
		TextView t = text(ctx, query.isEmpty() ? "Search apps" : query + (typing ? "|" : ""), 17, query.isEmpty() ? MUTED : TEXT);
		t.setSingleLine(true);
		f.addView(t, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
		if (!query.isEmpty()) {
			f.addView(key("✕", "Clear the search", true, () -> {
				query = "";
				rebuild();
			}));
		}
		f.setContentDescription("Search apps");
		f.setFocusable(true);
		f.setOnClickListener(v -> {
			typing = !typing;
			rebuild();
		});
		pressable(f, 26);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH_PARENT, h);
		lp.topMargin = dp(ctx, 10);
		f.setLayoutParams(lp);
		return f;
	}

	/** The search field's own keyboard, at the bottom of the sheet (the car has none). */
	private View keyboard() {
		LinearLayout kb = new LinearLayout(ctx);
		kb.setOrientation(LinearLayout.VERTICAL);
		kb.setPadding(0, dp(ctx, 6), 0, 0);
		for (String letters : KEYS) {
			LinearLayout row = new LinearLayout(ctx);
			row.setGravity(Gravity.CENTER);
			for (char c : letters.toCharArray()) {
				String ch = String.valueOf(c);
				row.addView(wide(key(ch.toUpperCase(java.util.Locale.ROOT), "Letter " + ch, true, () -> type(query + ch)), 1f));
			}
			kb.addView(row, MATCH_PARENT, WRAP_CONTENT);
		}
		LinearLayout row = new LinearLayout(ctx);
		row.addView(wide(key("Hide", "Hide the keyboard", true, () -> {
			typing = false;
			rebuild();
		}), 2f));
		row.addView(wide(key("Space", "Space", true, () -> type(query + " ")), 4f));
		row.addView(wide(key("⌫", "Delete a letter", !query.isEmpty(),
				() -> type(query.substring(0, Math.max(0, query.length() - 1)))), 2f));
		kb.addView(row, MATCH_PARENT, WRAP_CONTENT);
		return kb;
	}

	private void type(String q) {
		query = (q.length() > 24) ? q.substring(0, 24) : q;
		rebuild();
	}

	private static View wide(View key, float weight) {
		LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) key.getLayoutParams();
		lp.width = 0;
		lp.weight = weight;
		return key;
	}

	/** A small round-cornered key: a keyboard letter, an arrow. */
	private View key(String label, String says, boolean enabled, Runnable action) {
		TextView k = text(ctx, label, 18, TEXT);
		k.setTypeface(Typeface.DEFAULT_BOLD);
		k.setGravity(Gravity.CENTER);
		k.setBackground(round(SURF3, dp(ctx, 14)));
		k.setContentDescription(says);
		k.setFocusable(true);
		k.setAlpha(enabled ? 1f : .3f);
		if (enabled) {
			k.setOnClickListener(v -> action.run());
			pressable(k, 14);
		}
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44));
		lp.setMargins(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
		k.setLayoutParams(lp);
		return k;
	}

	private boolean dragOn() {
		return host.prefs().getBoolean(PREF_DRAG, true);
	}

	private TextView section(String title) {
		TextView t = eyebrow(ctx, title, MUTED);
		t.setPadding(dp(ctx, 4), dp(ctx, 12), 0, dp(ctx, 8));
		return t;
	}

	static final String PIN = "M9 4h6l-1 6 3 3.5H7l3-3.500zM12 13.5V21";

	/** A button of the drawer's header: a round icon with its name under it. */
	private View headButton(android.graphics.drawable.Drawable icon, String description, Runnable action) {
		LinearLayout col = new LinearLayout(ctx);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setGravity(Gravity.CENTER_HORIZONTAL);
		ImageView b = new ImageView(ctx);
		int size = dp(ctx, 46), p = dp(ctx, 12);
		b.setImageDrawable(icon);
		b.setPadding(p, p, p, p);
		b.setBackground(round(SURF2, size / 2f));
		col.addView(b, size, size);
		TextView t = text(ctx, description, 12, MUTED);
		t.setGravity(Gravity.CENTER);
		t.setSingleLine(true);
		col.addView(t, WRAP_CONTENT, WRAP_CONTENT);
		col.setContentDescription(description);
		col.setFocusable(true);
		col.setOnClickListener(v -> action.run());
		pressable(col, 16);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 68), WRAP_CONTENT);
		lp.leftMargin = dp(ctx, 4);
		col.setLayoutParams(lp);
		return col;
	}

	/** A pill button; with key: the app's icon before its name. */
	private View pill(CharSequence label, @Nullable String key, boolean on, @Nullable Runnable action) {
		LinearLayout p = new LinearLayout(ctx);
		p.setGravity(Gravity.CENTER_VERTICAL);
		int h = dp(ctx, 52);
		p.setMinimumHeight(h);
		p.setPadding(dp(ctx, key == null ? 20 : 8), 0, dp(ctx, 20), 0);
		p.setBackground(round(on ? PRI : SURF3, h / 2f));
		if (key != null) {
			ImageView icon = appButton(ctx, key, dp(ctx, 36));
			if (icon != null) {
				icon.setClickable(false);
				icon.setFocusable(false);
				LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36));
				ilp.rightMargin = dp(ctx, 10);
				p.addView(icon, ilp);
			}
		}
		TextView t = text(ctx, label, 16, on ? PRI_ON : TEXT);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		t.setSingleLine(true);
		t.setMaxWidth(dp(ctx, 150));
		p.addView(t);
		p.setContentDescription(label);
		p.setFocusable(true);
		if (action != null) p.setOnClickListener(v -> action.run());
		pressable(p, 26);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP_CONTENT, h);
		lp.leftMargin = dp(ctx, 8);
		p.setLayoutParams(lp);
		return p;
	}

	private View tile(String key, boolean pinned) {
		FrameLayout box = new FrameLayout(ctx);
		LinearLayout col = new LinearLayout(ctx);
		col.setOrientation(LinearLayout.VERTICAL);
		col.setGravity(Gravity.CENTER_HORIZONTAL);
		col.setPadding(dp(ctx, 4), dp(ctx, 8), dp(ctx, 4), 0);
		int size = dp(ctx, 58);
		ImageView icon = appButton(ctx, key, size);
		if (icon != null) {
			icon.setClickable(false);
			icon.setFocusable(false);
			col.addView(icon, size, size);
		}
		CharSequence name = label(key);
		TextView t = text(ctx, name == null ? "" : name, 15, TEXT);
		t.setGravity(Gravity.CENTER);
		t.setSingleLine(true);
		t.setEllipsize(TextUtils.TruncateAt.END);
		LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
		tlp.topMargin = dp(ctx, 6);
		col.addView(t, tlp);
		box.addView(col, MATCH_PARENT, MATCH_PARENT);
		if (pinned) {
			View dot = new View(ctx);
			GradientDrawable d = round(PRI, dp(ctx, 7));
			d.setStroke(dp(ctx, 2), SURF);
			dot.setBackground(d);
			FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14),
					Gravity.TOP | Gravity.CENTER_HORIZONTAL);
			dlp.setMargins(dp(ctx, 44), dp(ctx, 6), 0, 0);
			box.addView(dot, dlp);
		}
		box.setFocusable(true);
		box.setContentDescription(name);
		pressable(box, 20);
		wire(box, key);
		return box;
	}

	/** A touch asks for the side (or pins); held and moved, with the drag setting on, the app is dragged to a side. */
	@SuppressLint("ClickableViewAccessibility")
	private void wire(View v, String key) {
		boolean[] held = {false};
		v.setOnClickListener(x -> {
			if (pinning) {
				// An app taken off the phone holds no place among the four.
				List<String> now = new ArrayList<>(XfProjRail.pins(host));
				now.removeIf(k -> label(k) == null);
				List<String> next = XfProjPlan.togglePin(now, key);
				if (next != now) host.prefs().edit().putString(XfProjRail.PREF_PINS, XfProjPlan.format(next)).apply();
				rail.pinsChanged();
				rebuild();
			} else if (held[0]) {
				held[0] = false; // the hold asked already
			} else {
				launch(key);
			}
		});
		v.setOnTouchListener(new View.OnTouchListener() {
			private final Runnable lift = this::lift;
			private boolean dragging;
			private float x, y, downX, downY;
			private final int slop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();

			private void lift() {
				if (pinning || (layer == null)) return;
				if (!dragOn()) {
					// Held: "where?" again (the place and the width to remember).
					held[0] = true;
					v.setPressed(false);
					ask(key);
					return;
				}
				dragging = true;
				v.setPressed(false);
				v.getParent().requestDisallowInterceptTouchEvent(true);
				ask(key);
				Where w = where;
				if (w != null) w.hover(x, y);
			}

			@Override
			public boolean onTouch(View view, MotionEvent e) {
				x = e.getRawX();
				y = e.getRawY();
				switch (e.getActionMasked()) {
					case MotionEvent.ACTION_DOWN:
						dragging = false;
						held[0] = false;
						downX = x;
						downY = y;
						main.removeCallbacks(lift);
						main.postDelayed(lift, HOLD_MS);
						return false;
					case MotionEvent.ACTION_MOVE:
						if (!dragging) {
							// A swipe or a scroll is not a hold: nothing is lifted.
							if (Math.hypot(x - downX, y - downY) > slop) main.removeCallbacks(lift);
							return false;
						}
						if (where != null) where.hover(x, y);
						return true;
					case MotionEvent.ACTION_UP:
					case MotionEvent.ACTION_CANCEL:
						main.removeCallbacks(lift);
						if (!dragging) return false;
						dragging = false;
						Where w = where;
						// Let go over a side: it opens there; anywhere else the question stays to be answered by a touch.
						if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) cancelWhere(); // the drag was taken away
						else if (w != null) w.drop(x, y);
						return true;
					default:
						return dragging;
				}
			}
		});
	}

	// ------------------------------------------------------------------ apps

	@Nullable
	private CharSequence label(String key) {
		if (YOUTUBE.equals(key)) return "YouTube";
		if (WEB.equals(key)) return "Web";
		List<XfProjDashboardViews.App> apps = cache;
		if (apps != null) for (XfProjDashboardViews.App a : apps) if (a.pkg.equals(key)) return a.label;
		XfProjDashboardViews.App a = XfProjDashboardViews.installed(ctx, key);
		return (a == null) ? null : a.label;
	}

	/** An app's round icon (our pages: their glyph on the warm gradient); null when the app is gone. */
	@Nullable
	static ImageView appButton(Context ctx, String key, int size) {
		ImageView b = new ImageView(ctx);
		if (YOUTUBE.equals(key) || WEB.equals(key)) {
			String id = YOUTUBE.equals(key) ? "youtube" : "web";
			b.setImageDrawable(new XfProjMenuIcon(id, 0xffffffff));
			int p = Math.round(size * .24f);
			b.setPadding(p, p, p, p);
			GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
					XfProjDashboardViews.destinationColors(id));
			bg.setCornerRadius(size / 2f);
			b.setBackground(bg);
			b.setContentDescription(YOUTUBE.equals(key) ? "YouTube" : "Web");
		} else {
			XfProjDashboardViews.App a = null;
			List<XfProjDashboardViews.App> apps = cache;
			if (apps != null) for (XfProjDashboardViews.App c : apps) if (c.pkg.equals(key)) a = c;
			if (a == null) a = XfProjDashboardViews.installed(ctx, key);
			if (a == null) return null;
			// A drawable can be in one view only: each button gets its own.
			android.graphics.drawable.Drawable.ConstantState cs = a.icon.getConstantState();
			b.setImageDrawable(cs == null ? a.icon : cs.newDrawable(ctx.getResources()).mutate());
			b.setScaleType(ImageView.ScaleType.FIT_CENTER);
			b.setBackground(round(SURF2, size / 2f));
			b.setContentDescription(a.label);
		}
		XfProjRail.circle(b);
		b.setFocusable(true);
		pressable(b, Math.round(size / 2f / ctx.getResources().getDisplayMetrics().density));
		return b;
	}

	// ------------------------------------------------------------------ where?

	/** A touch: the app opens on its own place (set here or in Settings); without one it asks. */
	void launch(String key) {
		String at = host.appPlace(key);
		if ("l".equals(at)) place(key, XfProjHost.SIDE_LEFT);
		else if ("r".equals(at)) place(key, XfProjHost.SIDE_RIGHT);
		else if ("f".equals(at)) place(key, FULL_SCREEN);
		else ask(key);
	}

	/** Asks where key opens (the drawer hides under the question). */
	void ask(String key) {
		closeWhere();
		closeNotes();
		CharSequence name = label(key);
		if (name == null) return;
		FrameLayout l = layer;
		// Not hidden: the tile being dragged keeps its touch.
		if (l != null) l.setAlpha(0f);
		rail.hold();
		Where w = where = new Where(key, name);
		host.overlayRoot().addView(w, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
	}

	private void closeWhere() {
		Where w = where;
		where = null;
		if ((w != null) && (w.getParent() instanceof FrameLayout)) ((FrameLayout) w.getParent()).removeView(w);
	}

	/** Cancel: back to the drawer when the question came from it, else just gone. */
	private void cancelWhere() {
		closeWhere();
		FrameLayout l = layer;
		if (l != null) l.setAlpha(1f);
		else rail.arm();
	}

	/** The apps opened last from here, newest first (their names stay on the phone, never in the log). */
	static final String PREF_RECENT = "apps_recent";

	private List<String> recent() {
		List<String> l = new ArrayList<>();
		for (String p : host.prefs().getString(PREF_RECENT, "").split(",")) {
			if (!p.isEmpty() && !l.contains(p) && (l.size() < COLUMNS)) l.add(p);
		}
		return l;
	}

	private void used(String key) {
		if (YOUTUBE.equals(key) || WEB.equals(key)) return;
		List<String> l = recent();
		l.remove(key);
		l.add(0, key);
		while (l.size() > COLUMNS) l.remove(l.size() - 1);
		host.prefs().edit().putString(PREF_RECENT, String.join(",", l)).apply();
	}

	private void place(String key, int side) {
		used(key);
		closeWhere();
		removeLayer();
		pinning = false;
		rail.setArranging(false);
		XfLog.i(TAG, "app placed: " + (side == XfProjHost.SIDE_LEFT ? "left" : side == XfProjHost.SIDE_RIGHT ? "right" : "whole screen"));
		// Remembered for this app (its name stays out of the log).
		host.prefs().edit().putString(XfProjHost.PREF_APP_PLACE + key,
				side == XfProjHost.SIDE_LEFT ? "l" : side == XfProjHost.SIDE_RIGHT ? "r" : "f").apply();
		if (YOUTUBE.equals(key) || WEB.equals(key)) {
			if (YOUTUBE.equals(key)) host.showYoutube();
			else host.openWeb();
			if (side == FULL_SCREEN) host.closeSplit();
			else {
				host.moveOurSide(side); // a closed split opens with the default side app beside it
				float share = XfProjPlan.share(host.prefs().getFloat(XfProjHost.PREF_APP_SHARE + key, 0f));
				if (share > 0f) host.setOurShare(share);
			}
		} else if (side == FULL_SCREEN) {
			host.openAppFull(key);
		} else {
			host.openAppAt(key, side);
		}
		rail.setExpanded(true);
	}

	/** "Waze – where?": the two sides to touch, Whole screen and Cancel under them. */
	private final class Where extends FrameLayout {
		private final String key;
		private final TextView left, right;
		private LinearLayout widths;

		/** "Width": the window's share of the screen on a side; the one chosen is remembered for this app. */
		private void fillWidths() {
			widths.removeAllViews();
			TextView t = text(ctx, "Width", 16, MUTED);
			t.setPadding(0, 0, dp(ctx, 6), 0);
			widths.addView(t);
			int now = Math.round(host.appShare(key) * 100);
			for (int pct : SHARES) {
				widths.addView(pill(pct + " %", null, pct == now, () -> {
					host.prefs().edit().putFloat(XfProjHost.PREF_APP_SHARE + key, pct / 100f).apply();
					fillWidths();
				}));
			}
		}

		Where(String key, CharSequence name) {
			super(ctx);
			this.key = key;
			setBackgroundColor(0xb3000000);
			setOnClickListener(v -> cancelWhere());
			LinearLayout col = new LinearLayout(ctx);
			col.setOrientation(LinearLayout.VERTICAL);
			int m = dp(ctx, 16);
			col.setPadding(rail.inset() + m, m, m, m);
			TextView title = text(ctx, name + " – where?", 24, TEXT);
			title.setTypeface(Typeface.DEFAULT_BOLD);
			title.setGravity(Gravity.CENTER);
			col.addView(title, MATCH_PARENT, WRAP_CONTENT);
			LinearLayout zones = new LinearLayout(ctx);
			left = zone("Left", XfProjHost.SIDE_LEFT);
			right = zone("Right", XfProjHost.SIDE_RIGHT);
			LinearLayout.LayoutParams zl = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
			zl.rightMargin = dp(ctx, 8);
			zones.addView(left, zl);
			LinearLayout.LayoutParams zr = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
			zr.leftMargin = dp(ctx, 8);
			zones.addView(right, zr);
			LinearLayout.LayoutParams zlp = new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f);
			zlp.topMargin = zlp.bottomMargin = dp(ctx, 12);
			col.addView(zones, zlp);
			widths = new LinearLayout(ctx);
			widths.setGravity(Gravity.CENTER);
			fillWidths();
			LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
			wlp.bottomMargin = dp(ctx, 10);
			col.addView(widths, wlp);
			LinearLayout row = new LinearLayout(ctx);
			row.setGravity(Gravity.CENTER);
			row.addView(pill("Whole screen", null, true, () -> place(key, FULL_SCREEN)));
			row.addView(pill("Cancel", null, false, XfProjDrawer.this::cancelWhere));
			col.addView(row, MATCH_PARENT, WRAP_CONTENT);
			addView(col, MATCH_PARENT, MATCH_PARENT);
		}

		private TextView zone(String label, int side) {
			TextView z = text(ctx, label, 32, TEXT);
			z.setTypeface(Typeface.DEFAULT_BOLD);
			z.setGravity(Gravity.CENTER);
			z.setFocusable(true);
			paint(z, false);
			z.setOnClickListener(v -> place(key, side));
			pressable(z, 32);
			return z;
		}

		private void paint(TextView z, boolean hot) {
			GradientDrawable d = round(hot ? 0x668fd3ff : 0xe61d2330, dp(ctx, 32));
			d.setStroke(dp(ctx, 2), hot ? PRI : 0x558fd3ff);
			z.setBackground(d);
		}

		@Nullable
		private TextView at(float rawX, float rawY) {
			int[] p = new int[2];
			for (TextView z : new TextView[]{left, right}) {
				z.getLocationOnScreen(p);
				if ((rawX >= p[0]) && (rawX < p[0] + z.getWidth()) && (rawY >= p[1]) && (rawY < p[1] + z.getHeight())) return z;
			}
			return null;
		}

		/** A dragged app is over this point: its side lights up. */
		void hover(float rawX, float rawY) {
			TextView z = at(rawX, rawY);
			paint(left, z == left);
			paint(right, z == right);
		}

		void drop(float rawX, float rawY) {
			TextView z = at(rawX, rawY);
			paint(left, false);
			paint(right, false);
			if (z != null) place(key, (z == left) ? XfProjHost.SIDE_LEFT : XfProjHost.SIDE_RIGHT);
		}
	}
}
