package me.app.fermatax.auto.carapps;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import me.aap.fermata.xf.XfLog;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import me.aap.fermata.ui.carapps.PhoneAppsReasonText;
import me.app.fermatax.auto.carapps.adb.AdbRecoveryJob;
import me.app.fermatax.auto.projui.XfMotion;
import me.app.fermatax.auto.projui.XfProjHost;
import me.app.fermatax.auto.projui.XfSideDrop;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * xFermaTube Projection mode, split screen: the right side shows another phone app (Waze).
 * <p>
 * The "Phone apps" shell server owns a trusted virtual display that draws into this pane's surface
 * and starts the app there; touches on the pane go to that display through the server.
 */
@SuppressLint("ViewConstructor")
public final class XfSplitPane extends FrameLayout implements SurfaceHolder.Callback {
	private static final String TAG = "XfSplitPane";
	public static final String DEFAULT_APP = "com.waze";
	private static final String PREFS = "xf_projection";
	private static final String PREF_APP = "split_app";

	// The car palette (docs/proto/animations-claude.html :root).
	private static final int BG = 0xFF07090D, CARD = 0xFF12161D, CARD_HI = 0xFF1A1F28, LINE = 0x17FFFFFF;
	private static final int TEXT = 0xFFF1F5F9, MUTED = 0xFF94A3B8, BLUE = 0xFF4F8DFF, VEIL_BG = 0xFF0B1220;

	/** What stops the app on this side: nothing, no launchable screen, or the launch was refused. */
	static final int LAUNCH_OK = 0, LAUNCH_NOT_INSTALLED = 1, LAUNCH_FAILED = 2;

	private static final String PREF_APP2 = "split_app2";
	private final CarDisplayClient client = CarDisplayClient.get();
	/** Shows the server's second display (two apps side by side) instead of the side display. */
	private final boolean second;
	/** The second display comes after the side display: a few tries before the attach counts as failed. */
	private int secondTries;
	private String appPackage;
	private LinearLayout picker;
	@Nullable private XfProjHost host;
	private final SurfaceView surface;
	/** Opaque status above the surface: an icon, a headline, one line and up to two real actions. */
	private final LinearLayout status;
	private final ImageView statusIcon;
	private final TextView statusHeadline, statusLine;
	private final TextView primaryButton, secondaryButton;
	private int primaryAction, secondaryAction;
	/** Opaque veil above the status: the side app's icon while the surface resizes or the app changes. */
	private final FrameLayout veil;
	private final ImageView veilIcon;
	private final ExecutorService commands = Executors.newSingleThreadExecutor();
	private final Handler main = new Handler(Looper.getMainLooper());
	private final Runnable update = this::update;
	private final Consumer<CarDisplayClient.State> stateListener = s -> postToPane(update);
	private boolean acceptingCallbacks, released, appLaunched, moveTask;
	@Nullable private Consumer<Boolean> moveResult;
	/** The notification content to open here (a message), or the call's, if its screen isn't up on the phone. */
	@Nullable private PendingIntent pending;
	private volatile int launchVersion, backVersion;
	private int launchProblem = LAUNCH_OK;
	private boolean attachFailed;
	/** A retried attach runs on the command thread; tryAttach waits for it. seq makes older results stale. */
	private boolean attachInFlight;
	private volatile int attachSeq;
	private boolean attached;
	private int attachedEpoch;
	/** Last setDisplayAwake sent for the attached display: -1 unknown (a new display), 0 asleep, 1 awake. */
	private int awakeSent = -1;
	private boolean touching;
	private long touchDownTime;
	private float lastX;
	private float lastY;
	private String loggedProblem;
	private int loggedTouches;
	@Nullable private String iconPkg;
	@Nullable private Drawable iconCache;

	public XfSplitPane(Context context, String appPackage) {
		this(context, appPackage, false);
	}

	/** second: the pane of the second display (two apps side by side), with its own remembered app. */
	public XfSplitPane(Context context, String appPackage, boolean second) {
		super(context);
		this.appPackage = appPackage;
		this.second = second;
		setBackgroundColor(Color.BLACK);
		surface = new SurfaceView(context);
		surface.getHolder().addCallback(this);
		surface.setOnTouchListener((v, e) -> {
			forwardTouch(e);
			return true;
		});
		addView(surface, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

		status = new LinearLayout(context);
		status.setOrientation(LinearLayout.VERTICAL);
		status.setGravity(Gravity.CENTER);
		status.setBackgroundColor(BG);
		status.setClickable(true); // Touches on the message must not reach the app below; only its buttons act.
		int pad = dp(24);
		status.setPadding(pad, pad, pad, pad);
		statusIcon = new ImageView(context);
		status.addView(statusIcon, new LinearLayout.LayoutParams(dp(64), dp(64)));
		statusHeadline = text(context, 24f, TEXT, true);
		LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
		hl.topMargin = dp(16);
		status.addView(statusHeadline, hl);
		statusLine = text(context, 16f, MUTED, false);
		LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
		ll.topMargin = dp(6);
		status.addView(statusLine, ll);
		LinearLayout buttons = new LinearLayout(context);
		buttons.setGravity(Gravity.CENTER);
		LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
		bl.topMargin = dp(20);
		status.addView(buttons, bl);
		primaryButton = button(context, true);
		primaryButton.setOnClickListener(v -> act(primaryAction));
		buttons.addView(primaryButton, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(64)));
		secondaryButton = button(context, false);
		secondaryButton.setOnClickListener(v -> act(secondaryAction));
		LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(64));
		sl.setMarginStart(dp(12));
		buttons.addView(secondaryButton, sl);
		addView(status, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

		veil = new FrameLayout(context);
		veil.setBackgroundColor(VEIL_BG);
		veil.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
		veil.setVisibility(GONE);
		veilIcon = new ImageView(context);
		veil.addView(veilIcon, new LayoutParams(dp(80), dp(80), Gravity.CENTER));
		addView(veil, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
	}

	private static TextView text(Context ctx, float sp, int color, boolean bold) {
		TextView t = new TextView(ctx);
		t.setTextSize(sp);
		t.setTextColor(color);
		t.setGravity(Gravity.CENTER);
		if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
		return t;
	}

	/** A 64 dp pill: blue for the main action, a dark card with a hairline for the other; ripple and press dip. */
	private TextView button(Context ctx, boolean primary) {
		TextView b = text(ctx, 18f, primary ? Color.WHITE : TEXT, true);
		b.setMinWidth(dp(176));
		b.setPadding(dp(28), 0, dp(28), 0);
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(primary ? BLUE : CARD_HI);
		if (!primary) bg.setStroke(Math.max(1, dp(1)), LINE);
		bg.setCornerRadius(dp(32));
		b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, null));
		b.setClickable(true);
		b.setFocusable(true);
		XfMotion.press(b);
		return b;
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		if (released) return;
		synchronized (main) {
			acceptingCallbacks = true;
		}
		client.addStateListener(stateListener);
		// A server started over adb outlives this process: ask it to hand its binder over again.
		if (client.state() != CarDisplayClient.State.READY) CarDisplayClient.pingServer(getContext());
		client.ensureRunning(getContext(), "projection");
		update();
	}

	@Override
	protected void onDetachedFromWindow() {
		cancelTouch();
		client.removeStateListener(stateListener);
		stopCallbacks();
		hideVeilNow();
		attached = false;
		appLaunched = false;
		attachSeq++; // its result was discarded with the callbacks
		attachInFlight = false;
		super.onDetachedFromWindow();
	}

	private void postToPane(Runnable task) {
		synchronized (main) {
			if (acceptingCallbacks) main.post(task);
		}
	}

	private void stopCallbacks() {
		launchVersion++;
		resetWatch(); // its pending checks are discarded below
		synchronized (main) {
			acceptingCallbacks = false;
			main.removeCallbacks(update);
			main.removeCallbacksAndMessages(null); // Also discard pending launch results.
		}
	}

	/** The app the user chose for this side last time; Waze until then, or if it was removed since. */
	public static String savedApp(Context ctx) {
		String p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_APP, DEFAULT_APP);
		return (ctx.getPackageManager().getLaunchIntentForPackage(p) != null) ? p : DEFAULT_APP;
	}

	/** The app of the second pane (two apps side by side); "" until one was chosen, or if it was removed since. */
	public static String savedSecondApp(Context ctx) {
		String p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_APP2, "");
		return (!p.isEmpty() && (ctx.getPackageManager().getLaunchIntentForPackage(p) != null)) ? p : "";
	}

	public boolean isPickerOpen() {
		return picker != null;
	}

	@Nullable
	private Runnable onSecondGone;

	/** The second pane only: run on the main thread when its app left the display (closed, or by Back). */
	public void setOnSecondGone(@Nullable Runnable r) {
		onSecondGone = r;
	}

	// ------------------------------------------------------------------ this pane's display on the server

	private int attachDisplay(Surface s, int w, int h, int dpi) {
		return second ? client.attachSecond(s, w, h, dpi) : client.attach(s, w, h, dpi);
	}

	private void setDisplaySurface(@Nullable Surface s, int w, int h, int dpi) {
		if (second) client.setSecondSurface(s, w, h, dpi);
		else client.setSurface(s, w, h, dpi);
	}

	private int launchOnDisplay(ComponentName c, int flags) {
		return second ? client.launchSecond(c, flags) : client.launch(c, flags);
	}

	private int tasksShown() {
		return second ? client.secondTasksShown() : client.sideTasksShown();
	}

	private void keyToDisplay(int keyCode) {
		if (second) client.injectSecondKey(keyCode);
		else client.injectKey(keyCode);
	}

	private void touchToDisplay(MotionEvent e) {
		if (second) client.injectSecond(e);
		else client.inject(e);
	}

	// ------------------------------------------------------------------ app picker

	public void setHost(@Nullable XfProjHost host) {
		if (this.host == host) return;
		this.host = host;
		if (picker != null) {
			hidePicker();
			showPicker();
		}
	}

	/** The phone's apps, like its app drawer: the one tapped is shown on this side from now on. */
	public void togglePicker() {
		if (picker != null) hidePicker();
		else showPicker();
	}

	/** Back's first step: closes the app picker if it is open; true if it was. */
	public boolean closePicker() {
		if (picker == null) return false;
		hidePicker();
		return true;
	}

	private void hidePicker() {
		if (picker != null) {
			removeView(picker);
			picker = null;
		}
	}

	@Override
	protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
		if (picker != null) {
			picker.setLayoutDirection(host != null && host.isSwapped() ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
		}
		super.onLayout(changed, left, top, right, bottom);
	}

	private void showPicker() {
		backVersion++;
		Context ctx = getContext();
		PackageManager pm = ctx.getPackageManager();
		Map<String, App> installed = new LinkedHashMap<>();
		Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
		for (ResolveInfo r : pm.queryIntentActivities(main, 0)) {
			if (r.activityInfo == null) continue;
			String pkg = r.activityInfo.packageName;
			if (pkg.equals(ctx.getPackageName()) || pkg.startsWith("com.google.android.apps.automotive.")
					|| installed.containsKey(pkg)) continue;
			installed.put(pkg, new App(pkg, String.valueOf(r.loadLabel(pm)), r));
		}
		List<App> apps = new ArrayList<>(installed.values());
		Collections.sort(apps, (a, b) -> a.label.compareToIgnoreCase(b.label));
		picker = new LinearLayout(ctx);
		picker.setBackgroundColor(BG);
		picker.setClickable(true); // Blank space must not send touches to the projected app.
		picker.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		FrameLayout body = new FrameLayout(ctx);
		body.setLayoutDirection(LAYOUT_DIRECTION_LOCALE);
		picker.addView(body, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
		LinearLayout column = new LinearLayout(ctx);
		column.setOrientation(LinearLayout.VERTICAL);
		body.addView(column, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		if (apps.isEmpty()) {
			TextView empty = text(ctx, 20f, MUTED, true);
			empty.setText("No phone apps found");
			column.addView(empty, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
			addView(picker, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
			XfLog.i(TAG, "app picker: no apps");
			return;
		}
		addRecent(column, installed);
		addHeader(column, "ALL APPS");

		int pad = dp(12);
		GridView g = new GridView(ctx);
		g.setNumColumns(GridView.AUTO_FIT);
		g.setColumnWidth(dp(104));
		g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
		g.setSelector(new ColorDrawable(Color.TRANSPARENT)); // each tile draws its own ripple
		if (host != null) g.setHorizontalSpacing(pad);
		g.setVerticalSpacing(pad);
		g.setPadding(pad, pad, pad, pad);
		g.setClipToPadding(false);
		g.setAdapter(new BaseAdapter() {
			@Override
			public int getCount() {
				return apps.size();
			}

			@Override
			public Object getItem(int position) {
				return apps.get(position);
			}

			@Override
			public long getItemId(int position) {
				return position;
			}

			@Override
			public View getView(int position, View convertView, ViewGroup parent) {
				return tile(apps.get(position), (LinearLayout) convertView, false);
			}
		});
		g.setOnItemClickListener((parent, v, position, id) -> pick(apps.get(position).pkg));
		column.addView(g, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
		addIndex(body, g, apps);
		addView(picker, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		XfLog.i(TAG, "app picker: " + apps.size() + " apps");
	}

	private void addRecent(LinearLayout column, Map<String, App> installed) {
		SharedPreferences prefs = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
		Set<String> candidates = new LinkedHashSet<>();
		for (String pkg : prefs.getString(XfProjHost.PREF_RECENT_APPS, "").split(",")) candidates.add(pkg.trim());
		candidates.add(appPackage);
		for (String pkg : prefs.getString(XfProjHost.PREF_DASH_APPS, "").split(",")) candidates.add(pkg.trim());
		LinearLayout row = new LinearLayout(getContext());
		for (String pkg : candidates) {
			App app = installed.get(pkg);
			if (app == null) continue;
			LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(104), LayoutParams.MATCH_PARENT);
			lp.setMarginEnd(dp(8));
			row.addView(tile(app, null, true), lp);
			if (row.getChildCount() == 8) break;
		}
		if (row.getChildCount() == 0) return;
		addHeader(column, "RECENT");
		HorizontalScrollView scroll = new HorizontalScrollView(getContext());
		scroll.setHorizontalScrollBarEnabled(false);
		row.setPadding(dp(12), 0, dp(4), 0);
		scroll.addView(row);
		column.addView(scroll);
	}

	private void addHeader(LinearLayout column, String title) {
		TextView header = new TextView(getContext());
		header.setText(title);
		header.setTextColor(MUTED);
		header.setTextSize(13);
		header.setTypeface(Typeface.DEFAULT_BOLD);
		header.setLetterSpacing(0.08f);
		header.setPadding(dp(12), dp(12), dp(12), dp(6));
		column.addView(header);
	}

	private LinearLayout tile(App app, LinearLayout item, boolean recent) {
		Context ctx = getContext();
		if (item == null) {
			item = new LinearLayout(ctx);
			item.setOrientation(LinearLayout.VERTICAL);
			item.setGravity(Gravity.CENTER_HORIZONTAL);
			if (recent) {
				item.setBackground(card(CARD_HI));
				item.setPadding(dp(4), dp(6), dp(4), dp(6));
			}
			GradientDrawable mask = card(Color.WHITE);
			item.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask));
			XfMotion.press(item);
			item.addView(new ImageView(ctx), new LinearLayout.LayoutParams(dp(56), dp(56)));
			TextView label = new TextView(ctx);
			label.setTextColor(TEXT);
			label.setTextSize(16f);
			label.setGravity(Gravity.CENTER);
			label.setMaxLines(2);
			label.setEllipsize(android.text.TextUtils.TruncateAt.END);
			label.setPadding(0, dp(6), 0, 0);
			item.addView(label);
		}
		// A layout pass can rebind the same cell while it owns a drag.
		if (app.pkg.equals(item.getTag())) return item;
		item.setTag(app.pkg);
		if (app.icon == null) {
			PackageManager pm = ctx.getPackageManager();
			try {
				app.icon = app.info.loadIcon(pm);
			} catch (Exception e) {
				app.icon = pm.getDefaultActivityIcon();
			}
		}
		Drawable.ConstantState state = app.icon.getConstantState();
		((ImageView) item.getChildAt(0)).setImageDrawable(state == null ? app.icon : state.newDrawable(getResources()));
		((TextView) item.getChildAt(1)).setText(app.label);
		if (host != null || recent) item.setOnClickListener(v -> pick(app.pkg));
		if (host != null) XfSideDrop.bind(host, item, app.pkg, null);
		return item;
	}

	@SuppressLint("ClickableViewAccessibility")
	private void addIndex(FrameLayout body, GridView grid, List<App> apps) {
		Map<Character, Integer> first = new TreeMap<>();
		for (int i = 0; i < apps.size(); i++) {
			String label = apps.get(i).label.trim();
			char c = label.isEmpty() ? '#' : Character.toUpperCase(label.charAt(0));
			first.putIfAbsent(c >= 'A' && c <= 'Z' ? c : '#', i);
		}
		TextView bubble = new TextView(getContext());
		bubble.setTextColor(TEXT);
		bubble.setTextSize(38);
		bubble.setGravity(Gravity.CENTER);
		bubble.setBackground(card(0xEB1A1F28));
		bubble.setVisibility(GONE);
		body.addView(bubble, new LayoutParams(dp(80), dp(80), Gravity.CENTER));

		LinearLayout strip = new LinearLayout(getContext());
		strip.setOrientation(LinearLayout.VERTICAL);
		strip.setBackgroundColor(CARD);
		picker.addView(strip, new LinearLayout.LayoutParams(dp(56), LayoutParams.MATCH_PARENT));
		for (Map.Entry<Character, Integer> entry : first.entrySet()) {
			TextView letter = new TextView(getContext());
			letter.setText(entry.getKey().toString());
			letter.setTextColor(MUTED);
			letter.setTextSize(14);
			letter.setIncludeFontPadding(false);
			letter.setGravity(Gravity.CENTER);
			int position = entry.getValue();
			letter.setOnClickListener(v -> grid.setSelection(position));
			strip.addView(letter, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
			letter.setOnTouchListener((v, event) -> {
				switch (event.getActionMasked()) {
					case MotionEvent.ACTION_DOWN:
					case MotionEvent.ACTION_MOVE:
						float y = v.getTop() + event.getY();
						int index = 0;
						while (index + 1 < strip.getChildCount() && y >= strip.getChildAt(index).getBottom()) index++;
						TextView target = (TextView) strip.getChildAt(index);
						if (bubble.getVisibility() != VISIBLE || bubble.getTag() != target) {
							grid.setSelection(first.get(target.getText().charAt(0)));
							bubble.setTag(target);
							bubble.setText(target.getText());
							bubble.setVisibility(VISIBLE);
						}
						return true;
					case MotionEvent.ACTION_CANCEL:
					case MotionEvent.ACTION_UP:
						bubble.setVisibility(GONE);
						return true;
					default:
						return true;
				}
			});
		}
	}

	private GradientDrawable card(int color) {
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(color);
		bg.setCornerRadius(dp(18));
		return bg;
	}

	private int dp(int value) {
		return Math.round(value * getResources().getDisplayMetrics().density);
	}

	/**
	 * A tap in the picker. With the projection's host it opens like any side app (recent apps); the
	 * default side app is then chosen in the Car screen settings only. Without a host the tapped app
	 * becomes the default, as before.
	 */
	private void pick(String pkg) {
		XfProjHost h = host;
		if (second) {
			// Its own app, remembered apart from the side app.
			getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(PREF_APP2, pkg).apply();
			openApp(pkg);
			return;
		}
		if (h != null) {
			hidePicker();
			h.openSideApp(pkg, XfProjHost.SIDE_DEFAULT);
			return;
		}
		getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(PREF_APP, pkg).apply();
		openApp(pkg);
	}

	/** The package shown on this side. */
	public String app() {
		return appPackage;
	}

	/** Shows pkg on this side now, without changing the default side app. */
	public void openApp(String pkg) {
		if (released) return;
		moveTask = false;
		pending = null;
		cancelMove();
		hidePicker();
		appPackage = pkg;
		loggedProblem = null;
		launchSwitched();
		update();
	}

	/**
	 * Moves pkg's open screen (the dialer's call screen) from the phone to this side instead of starting the app:
	 * the call's own screen, as on the phone. The result gets true once it's here, false if the phone had none.
	 */
	public void showTask(String pkg, @Nullable PendingIntent content, @Nullable Consumer<Boolean> result) {
		if (released) return;
		cancelMove();
		hidePicker();
		appPackage = pkg;
		moveTask = true;
		pending = content;
		moveResult = result;
		loggedProblem = null;
		launchSwitched();
		update();
	}

	/**
	 * Opens a notification's content (a message's conversation) on this side: the app's own screen for it,
	 * so the answer is typed here. Without content, or if it won't open here, the app's start screen.
	 */
	public void openContent(String pkg, @Nullable PendingIntent content) {
		if (released) return;
		if (content == null) {
			openApp(pkg);
			return;
		}
		cancelMove();
		hidePicker();
		appPackage = pkg;
		moveTask = false;
		pending = content;
		loggedProblem = null;
		launchSwitched();
		update();
	}

	/** A pending move is replaced: it answers "not here" now (posted, so the caller's state settles first). */
	private void cancelMove() {
		Consumer<Boolean> old = moveResult;
		moveResult = null;
		if (old != null) main.post(() -> old.accept(false));
	}

	private static final class App {
		final String pkg;
		final String label;
		final ResolveInfo info;
		Drawable icon;

		App(String pkg, String label, ResolveInfo info) {
			this.pkg = pkg;
			this.label = label;
			this.info = info;
		}
	}

	/**
	 * Hidden (the split is closed): the surface goes away with the pane, so the server's display stops drawing,
	 * and the side display is put to sleep so its app pauses; shown again, it wakes before the first frame.
	 */
	@Override
	public void setVisibility(int visibility) {
		if (visibility != VISIBLE) {
			backVersion++;
			if (veil != null) hideVeilNow();
		}
		super.setVisibility(visibility);
		surface.setVisibility(visibility);
		if (!attached) return;
		if (visibility == VISIBLE) {
			wakeIfShown(); // usually the surface comes later: surfaceChanged wakes it then
			relaunchIfShown();
		} else {
			sideAwake(false);
		}
	}

	/** The projection ends: the server's display stops drawing here. */
	public void release() {
		if (released) return;
		if (attached) sideAwake(false);
		released = true;
		stopCallbacks();
		commands.shutdownNow();
		cancelTouch();
		hidePicker();
		hideVeilNow();
		client.removeStateListener(stateListener);
		if (attached) setDisplaySurface(null, 0, 0, 0);
		attached = false;
		// The second display goes with its pane (its app is closed, not left to land on the phone's screen).
		if (second) new Thread(client::releaseSecond, "xf-second-release").start();
	}

	/** Tells the side display to sleep or wake; once per change for the attached display. */
	/** Awake only when someone sees it: the pane and all its parents shown, and its surface there. */
	private void wakeIfShown() {
		Surface s = surface.getHolder().getSurface();
		if (attached && isShown() && (s != null) && s.isValid()) sideAwake(true);
	}

	private void sideAwake(boolean awake) {
		int v = awake ? 1 : 0;
		if (awakeSent == v) return;
		awakeSent = v;
		if (!second) client.setDisplayAwake(awake); // the second display sleeps and wakes with the first
		// Tasks read across a sleep don't count; awake, the watch starts again (after WATCH_MS, once it shows).
		resetWatch();
		if (awake) startWatch();
	}

	private void update() {
		if (released || !isAttachedToWindow()) return;
		CarDisplayClient.State s = client.state();
		if (s == CarDisplayClient.State.READY) {
			tryAttach();
			// surfaceCreated comes later, or a retried attach is still running: the result calls update()
			if (!attached && !attachFailed) return;
		} else {
			if (attached) launchVersion++;
			attached = false;
			attachFailed = false;
			attachSeq++; // a retried attach still running belongs to the old server
			attachInFlight = false;
			secondTries = 0;
			appLaunched = false;
			awakeSent = -1;
			String why = s + " " + client.lastFailure();
			if (!why.equals(loggedProblem)) XfLog.i(TAG, "not shown: " + (loggedProblem = why));
		}
		// only a stopped helper asks the job scheduler (a binder call)
		boolean jobPending = ((s == CarDisplayClient.State.FAILED) || (s == CarDisplayClient.State.IDLE))
				&& AdbRecoveryJob.isPending(getContext());
		showStatus(describe(me.aap.fermata.ui.carapps.CarAppsFeature.isEnabled(), s, client.lastFailure(), jobPending,
				attachFailed, client.isPhoneLocked(), client.isPhoneAsleep(), launchProblem, appLabel()));
	}

	// ------------------------------------------------------------------ status: one state, one remedy

	/**
	 * What the pane says instead of the app, in the driver's terms: a headline, at most one line, and the
	 * actions that really help in that state (docs/review/ux-audit.claude.md S1-S2). Every button does
	 * something: start the helper again, attach the display again, launch again, choose an app, wake the
	 * phone. States the car can't fix (turned off, locked, starting) have no button.
	 */
	static final class Status {
		static final int NONE = 0, START_HELPER = 1, REATTACH = 2, RELAUNCH = 3, CHOOSE_APP = 4, WAKE_PHONE = 5;
		final String headline;
		final String line;
		final int action;
		final int secondary;

		Status(String headline, String line, int action, int secondary) {
			this.headline = headline;
			this.line = line;
			this.action = action;
			this.secondary = secondary;
		}

		@Nullable
		static String label(int action) {
			switch (action) {
				case START_HELPER:
				case REATTACH:
				case RELAUNCH:
					return "Try again";
				case CHOOSE_APP:
					return "Choose app";
				case WAKE_PHONE:
					return "Wake phone";
				default:
					return null;
			}
		}
	}

	private static final String SETTING = PhoneAppsReasonText.WHEN_PARKED;

	/**
	 * Null when nothing covers the app (ready, attached, launched or launching). A failed start reads as the phone's
	 * Settings row does (PhoneAppsReasonText); jobPending: the recovery job starts it on the next Wi-Fi.
	 */
	@Nullable
	@VisibleForTesting
	static Status describe(boolean featureOn, CarDisplayClient.State s, String failure, boolean jobPending,
			boolean attachFailed, boolean locked, boolean asleep, int launchProblem, CharSequence app) {
		if (s == CarDisplayClient.State.READY) {
			if (attachFailed) return new Status("Couldn't show " + app, "", Status.REATTACH, Status.NONE);
			// A display sharing the phone's power stops its apps while the phone sleeps or is locked.
			if (locked) return new Status("Unlock the phone", "to show " + app + " here", Status.NONE, Status.NONE);
			if (asleep) {
				return new Status("The phone's screen is off", "Wake it to show " + app + " here", Status.WAKE_PHONE,
						Status.NONE);
			}
			if (launchProblem == LAUNCH_NOT_INSTALLED) {
				return new Status("App unavailable", app + " can't be opened on this side", Status.CHOOSE_APP,
						Status.NONE);
			}
			if (launchProblem == LAUNCH_FAILED) {
				return new Status("Couldn't open " + app, "", Status.RELAUNCH, Status.CHOOSE_APP);
			}
			return null;
		}
		if (!featureOn) return new Status("Phone apps are off", SETTING, Status.NONE, Status.NONE);
		if (s == CarDisplayClient.State.IDLE) {
			// not started in this process yet (an app restart): the queued job may already be waiting for Wi-Fi
			PhoneAppsReasonText.Kind k = PhoneAppsReasonText.kind(false, null, jobPending);
			if (k != null) {
				return new Status(PhoneAppsReasonText.carHeadline(k), PhoneAppsReasonText.carLine(k),
						Status.START_HELPER, Status.NONE);
			}
			return new Status("Phone apps aren't running", "", Status.START_HELPER, Status.NONE);
		}
		if (s != CarDisplayClient.State.FAILED) return new Status("Starting " + app + "…", "", Status.NONE, Status.NONE);
		// the reason code goes to the log (update), not to the driver; a tap tries again, as the reason may be gone
		PhoneAppsReasonText.Kind k = PhoneAppsReasonText.kind(true, failure, jobPending);
		return new Status(PhoneAppsReasonText.carHeadline(k), PhoneAppsReasonText.carLine(k), Status.START_HELPER,
				Status.NONE);
	}

	private void showStatus(@Nullable Status st) {
		if (st == null) {
			status.setVisibility(GONE);
			return;
		}
		statusIcon.setImageDrawable(appIcon(appPackage));
		statusHeadline.setText(st.headline);
		statusLine.setText(st.line);
		statusLine.setVisibility(st.line.isEmpty() ? GONE : VISIBLE);
		primaryAction = st.action;
		secondaryAction = st.secondary;
		setButton(primaryButton, st.action);
		setButton(secondaryButton, st.secondary);
		((View) primaryButton.getParent()).setVisibility(st.action == Status.NONE ? GONE : VISIBLE);
		status.setVisibility(VISIBLE);
		// The opaque message replaces the veil: nothing behind it can show through.
		if (veil.getVisibility() == VISIBLE && !veilLifting) fadeVeil(veilToken, XfMotion.REDUCED_MS);
	}

	private static void setButton(TextView b, int action) {
		String label = Status.label(action);
		b.setText(label);
		b.setVisibility(label == null ? GONE : VISIBLE);
	}

	/** A button on the message: its state's remedy. */
	private void act(int action) {
		if (released) return;
		switch (action) {
			case Status.START_HELPER: {
				// One more start: the reason may be gone (Wi-Fi is back, the setup is done).
				CarDisplayClient.State s = client.state();
				if ((s != CarDisplayClient.State.READY) && (s != CarDisplayClient.State.STARTING)) {
					XfLog.i(TAG, "retry: start the helper");
					CarDisplayClient.pingServer(getContext());
					client.ensureRunning(getContext(), "projection_tap");
				}
				update();
				break;
			}
			case Status.REATTACH:
				XfLog.i(TAG, "retry: attach the display");
				reattach();
				break;
			case Status.RELAUNCH:
				XfLog.i(TAG, "retry: launch");
				if (attached) {
					coverForRetry();
					launchApp();
				}
				update();
				break;
			case Status.CHOOSE_APP:
				if (picker == null) showPicker();
				break;
			case Status.WAKE_PHONE:
				XfLog.i(TAG, "retry: wake the phone");
				client.wakeScreen();
				break;
			default:
				break;
		}
	}

	/**
	 * Try again after a failed attach: the attach (a binder call an unresponsive server can hold) runs on the
	 * command thread, and its result counts only for the same surface, server and retry.
	 */
	private void reattach() {
		if (released || attached || attachInFlight) return;
		Surface s = surface.getHolder().getSurface();
		if ((s == null) || !s.isValid()) { // no surface now: surfaceCreated attaches it when there is one
			attachFailed = false;
			update();
			return;
		}
		Rect f = surface.getHolder().getSurfaceFrame();
		int w = f.width(), h = f.height(), dpi = dpi(w), epoch = client.serverEpoch(), seq = ++attachSeq;
		sentDpi = dpi;
		attachInFlight = true;
		attachFailed = false; // update() leaves the message as it is until the result
		coverForRetry();
		commands.execute(() -> {
			int id = (seq == attachSeq) ? attachDisplay(s, w, h, dpi) : -1;
			postToPane(() -> {
				if (seq != attachSeq) return; // a newer retry, a lost server or a detach owns it now
				attachInFlight = false;
				if (released || !isAttachedToWindow()) return;
				boolean current = (client.state() == CarDisplayClient.State.READY) && (epoch == client.serverEpoch()) &&
						(surface.getHolder().getSurface() == s) && s.isValid();
				XfLog.i(TAG, "re-attach " + w + "x" + h + " -> display " + id + (current ? "" : " (stale)"));
				if (current) onAttached(id, epoch);
				update(); // stale: attaches again for what is current now
			});
		});
	}

	private void onAttached(int id, int epoch) {
		if (id < 0) {
			attached = false;
			attachFailed = true;
			return;
		}
		attached = true;
		attachFailed = false;
		attachedEpoch = epoch;
		awakeSent = -1; // a new or re-attached display: tell it again
		wakeIfShown();
		launchApp();
	}

	private void tryAttach() {
		if (released || attachInFlight) return;
		if (attached && (attachedEpoch == client.serverEpoch())) return;
		SurfaceHolder h = surface.getHolder();
		Surface s = h.getSurface();
		if ((s == null) || !s.isValid()) return; // surfaceCreated comes later
		Rect f = h.getSurfaceFrame();
		int d = dpi(f.width());
		int id = attachDisplay(s, f.width(), f.height(), d);
		sentDpi = d;
		if (second && (id < 0) && (secondTries++ < 5)) {
			// The side display may not be attached yet (both come up together): look again shortly.
			main.postDelayed(update, 800);
			return;
		}
		if (id >= 0) secondTries = 0;
		XfLog.i(TAG, "attach " + f.width() + "x" + f.height() + " " + d + "dpi (car " + carDpi() + ", size " +
				appScale() + "%) -> display " + id);
		onAttached(id, client.serverEpoch());
	}

	/** openApp / showTask / openContent: the new app's veil covers the old one, then the task changes (§4.10). */
	private void launchSwitched() {
		launchProblem = LAUNCH_OK;
		if (!attached) return; // tryAttach launches it once the display is there
		int seq = ++switchSeq;
		if (!isShown() || status.getVisibility() == VISIBLE) {
			launchApp(); // nothing of the old app shows: no veil needed
			return;
		}
		coverVeil(SWITCH_COVER_MS);
		veilWaitsForLaunch = true;
		// The previous app's launch still running must not answer for this one (nor lift its veil).
		int version = ++launchVersion;
		main.postDelayed(() -> {
			// Replaced meanwhile (another switch, or a re-attach launched it already): that one answers.
			if (released || seq != switchSeq || version != launchVersion || !attached) return;
			if (!XfMotion.reduced(getContext())) {
				veilIcon.setScaleX(.9f);
				veilIcon.setScaleY(.9f);
				veilIcon.animate().scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
			}
			launchApp();
			update(); // a launch that fails at once (no launchable screen) shows its message now, not after the failsafe
		}, XfMotion.dur(getContext(), SWITCH_COVER_MS));
	}

	private void launchApp() {
		int version = ++launchVersion, epoch = attachedEpoch;
		appLaunched = false;
		launchProblem = LAUNCH_OK;
		resetWatch();
		taskSeen = false;
		relaunchOnShow = false;
		applyDpi(); // this app's own text size, before it starts
		if (moveTask) {
			moveTaskHere(version, epoch);
			return;
		}
		Intent i = getContext().getPackageManager().getLaunchIntentForPackage(appPackage);
		ComponentName c = (i == null) ? null : i.getComponent();
		// One send per tap: a later surface (re-attach) starts the app, not the notification's action again.
		PendingIntent content = pending;
		pending = null;
		String pkg = appPackage;
		if (c == null && content == null) {
			launchProblem = LAUNCH_NOT_INSTALLED;
			XfLog.i(TAG, "side app: no launchable screen");
			return; // the caller's update() shows it
		}
		commands.execute(() -> {
			if (!currentCommand(version, epoch)) return;
			if (content != null) {
				// The message's own conversation; once open it stays the side's app (a new surface starts the app).
				boolean opened = client.openHere(content, pkg) >= 0;
				XfLog.i(TAG, "side content open -> " + opened);
				if (opened || c == null) {
					postToPane(() -> {
						if (released || !isAttachedToWindow() || !currentCommand(version, epoch)) return;
						appLaunched = opened;
						launchProblem = opened ? LAUNCH_OK : LAUNCH_FAILED;
						onLaunchResult();
						update();
						startWatch();
					});
					return;
				}
				if (!currentCommand(version, epoch)) return; // replaced while the server was busy
			}
			int res = launchOnDisplay(c, Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP |
					Intent.FLAG_ACTIVITY_SINGLE_TOP);
			postToPane(() -> {
				if (released || !isAttachedToWindow() || !currentCommand(version, epoch)) return;
				appLaunched = res == 0;
				launchProblem = appLaunched ? LAUNCH_OK : LAUNCH_FAILED;
				XfLog.i(TAG, "side app launch -> " + res);
				onLaunchResult();
				update();
				startWatch();
			});
		});
	}

	/** The call screen opens a moment after the call's notification: a few tries, about 5 s. */
	private void moveTaskHere(int version, int epoch) {
		String pkg = appPackage;
		Consumer<Boolean> result = moveResult;
		PendingIntent content = pending;
		pending = null; // sent at most once, see launchApp
		commands.execute(() -> {
			int task = -1;
			for (int i = 0; (i < 16) && (task < 0); i++) {
				if (i > 0) SystemClock.sleep(300);
				if (!currentCommand(version, epoch)) return; // the openApp/showTask that replaced it answers
				task = client.moveTaskHere(pkg);
				// Still no call screen after ~1 s (the phone was in use: the call only rings in a banner):
				// open the call's own screen here from its notification, once.
				if (task < 0 && i == 3 && content != null && currentCommand(version, epoch)) {
					task = client.openHere(content, pkg);
				}
			}
			boolean here = task >= 0;
			postToPane(() -> {
				if (released || !isAttachedToWindow() || !currentCommand(version, epoch)) return;
				if (moveResult != result) return;
				moveResult = null;
				appLaunched = here;
				XfLog.i(TAG, "side task move -> " + here);
				onLaunchResult();
				update();
				if (result != null) result.accept(here);
			});
		});
	}

	private boolean currentCommand(int version, int epoch) {
		return version == launchVersion && client.state() == CarDisplayClient.State.READY &&
				epoch == client.serverEpoch();
	}

	/**
	 * Sends Back only to a visible, successfully launched app on this display; false if there is none
	 * (the status or error screen, the picker), so the caller can go back elsewhere.
	 */
	public boolean back() {
		if (released || !attached || !appLaunched || !isShown() || picker != null ||
				status.getVisibility() == VISIBLE) return false;
		Surface target = surface.getHolder().getSurface();
		if (target == null || !target.isValid()) return false;
		int version = launchVersion, epoch = attachedEpoch, back = backVersion;
		commands.execute(() -> {
			if (back == backVersion && currentCommand(version, epoch) &&
					!client.isPhoneLocked() && !client.isPhoneAsleep()) {
				// Counted first: only an app that showed before this Back can have been closed by it.
				boolean shownBefore = tasksShown() > 0;
				keyToDisplay(KeyEvent.KEYCODE_BACK);
				if (shownBefore) postToPane(() -> checkAfterBack(version, epoch));
				else XfLog.i(TAG, "Back sent, no task counted before it");
			} else {
				XfLog.i(TAG, "Back not sent: " + (client.isPhoneLocked() ? "phone locked" :
						client.isPhoneAsleep() ? "phone asleep" : "stale"));
			}
		});
		return true;
	}

	// ------------------------------------------------------------------ the side app leaving its display

	/** After a Back: looks this often (a few times) whether the app left the display. */
	private static final long GONE_CHECK_MS = 400;
	private static final int GONE_CHECKS = 4;
	/** While shown: looks this often whether the app is still there (it may close or crash by itself). */
	private static final long WATCH_MS = 3000;
	/** Bumped on every launch, wake/sleep or new check chain: older checks then do nothing. */
	private int goneSeq;
	/** A check chain of goneSeq is scheduled. */
	private boolean watching;
	/** Since the last launch a task was seen showing here: only then can "none" mean it left. */
	private boolean taskSeen;
	private int emptyReads;
	/** For the log only: the last reason a watch stopped and the last count read (each logged once). */
	private String lastWatchStop;
	private int lastTasksRead = Integer.MIN_VALUE;
	/** The app left by itself or by Back and the split closed: shown again, it starts again. */
	private boolean relaunchOnShow;

	private void resetWatch() {
		goneSeq++;
		watching = false;
		emptyReads = 0;
	}

	private void checkAfterBack(int version, int epoch) {
		if (version != launchVersion || epoch != attachedEpoch) return;
		resetWatch();
		taskSeen = true; // counted before the Back
		scheduleCheck(GONE_CHECK_MS, true, 1);
	}

	/** Starts the slow watch if nothing checks yet: the app launched, or the display woke up. */
	private void startWatch() {
		if (watching || released || moveTask || !appLaunched) return;
		scheduleCheck(WATCH_MS, false, 0);
	}

	private void scheduleCheck(long delayMs, boolean byBack, int attempt) {
		int seq = goneSeq, version = launchVersion, epoch = attachedEpoch;
		watching = true;
		main.postDelayed(() -> {
			if (checkStale(seq, version, epoch, byBack)) return;
			commands.execute(() -> {
				int n = currentCommand(version, epoch) ? tasksShown() : -1;
				postToPane(() -> onTasksRead(seq, version, epoch, byBack, attempt, n));
			});
		}, delayMs);
	}

	/**
	 * A check that no longer applies: a newer chain, another launch or server, or the side isn't shown, awake and
	 * usable (asleep or locked, its tasks don't show anyway). The current chain then ends.
	 */
	private boolean checkStale(int seq, int version, int epoch, boolean byBack) {
		if (seq != goneSeq) return true;
		Surface s = surface.getHolder().getSurface();
		String why = released ? "released" : !isAttachedToWindow() ? "detached" :
				(version != launchVersion || epoch != attachedEpoch) ? "newer launch" : !attached ? "not attached" :
				!appLaunched ? "not launched" : (moveTask && !byBack) ? "moved task" : !isShown() ? "hidden" :
				(awakeSent != 1) ? "display asleep" : ((s == null) || !s.isValid()) ? "no surface" :
				client.isPhoneLocked() ? "phone locked" : client.isPhoneAsleep() ? "phone asleep" : null;
		if (why != null) {
			watching = false;
			if (!why.equals(lastWatchStop)) XfLog.i(TAG, "side watch stops: " + (lastWatchStop = why));
		}
		return why != null;
	}

	/** n: the tasks showing on the side display, -1 unknown. Two "none" in a row: the app left. */
	private void onTasksRead(int seq, int version, int epoch, boolean byBack, int attempt, int n) {
		if (checkStale(seq, version, epoch, byBack)) return;
		lastWatchStop = null;
		if (byBack || (n != lastTasksRead)) XfLog.i(TAG, "side tasks " + n + (byBack ? " after Back #" + attempt : ""));
		lastTasksRead = n;
		if (n > 0) {
			taskSeen = true;
			emptyReads = 0;
		} else if ((n == 0) && taskSeen) {
			if (++emptyReads >= 2) {
				sideAppGone(byBack);
				return;
			}
			scheduleCheck(GONE_CHECK_MS, byBack, attempt + 1);
			return;
		}
		if (byBack && (n >= 0) && (attempt < GONE_CHECKS)) scheduleCheck(GONE_CHECK_MS, true, attempt + 1);
		else if (!moveTask) scheduleCheck(WATCH_MS, false, 0);
		else watching = false;
	}

	/** The app is gone from the side display: our side gets the whole screen, as when the user closes the split. */
	private void sideAppGone(boolean byBack) {
		resetWatch();
		if (second) {
			// The second app left: our side returns in its place (shown again, the app starts again).
			appLaunched = false;
			relaunchOnShow = true;
			XfLog.i(TAG, byBack ? "second app closed by Back" : "second app closed by itself");
			Runnable gone = onSecondGone;
			if (gone != null) gone.run();
			return;
		}
		XfProjHost h = host;
		if (h == null) return; // no split to close here: the status stays as it is
		appLaunched = false;
		relaunchOnShow = true;
		XfLog.i(TAG, byBack ? "side app closed by Back: split closed" : "side app closed by itself: split closed");
		if (h.isSplitOpen()) h.sideAppClosed();
	}

	/** Shown again after its app left: started again, as the side should show it. */
	private void relaunchIfShown() {
		if (!relaunchOnShow || released || !attached || !isShown()) return;
		Surface s = surface.getHolder().getSurface();
		if ((s == null) || !s.isValid()) return; // surfaceChanged comes with it
		relaunchOnShow = false;
		launchApp();
		update();
	}

	/** The app's name; never its package id (an app that is gone has no name to show). */
	private CharSequence appLabel() {
		try {
			android.content.pm.PackageManager pm = getContext().getPackageManager();
			return pm.getApplicationLabel(pm.getApplicationInfo(appPackage, 0));
		} catch (Exception e) {
			return "this app";
		}
	}

	/** The app's icon, a drawable of its own for each view (the status and the veil show it at different sizes). */
	private Drawable appIcon(String pkg) {
		if (!pkg.equals(iconPkg) || iconCache == null) {
			PackageManager pm = getContext().getPackageManager();
			Drawable d;
			try {
				d = pm.getApplicationIcon(pkg);
			} catch (Exception e) {
				d = pm.getDefaultActivityIcon();
			}
			iconPkg = pkg;
			iconCache = d;
		}
		Drawable.ConstantState state = iconCache.getConstantState();
		return (state == null) ? iconCache : state.newDrawable(getResources());
	}

	// ------------------------------------------------------------------ the side display's density (text size)

	/** The side display's dpi range; the per-app size in % and its step. */
	@VisibleForTesting
	static final int MIN_DPI = 120, MAX_DPI = 480, SCALE_MIN = 60, SCALE_MAX = 160, SCALE_STEP = 10;
	/**
	 * The side app at 100 % is drawn this much larger than the car's own UI (%): its 48 dp buttons ≈ 14 mm on
	 * the Taycan (10 mm at the car's dpi), big enough to hit while driving (owner 2026-12-10).
	 */
	@VisibleForTesting
	static final int TARGET_SCALE_PCT = 140;
	/**
	 * ...but a side narrower than about half the screen keeps this many dp, where MIN_DPI allows: the narrower the
	 * window, the further its content zooms out, instead of a few huge buttons (owner 2026-12-14; it was 360).
	 */
	@VisibleForTesting
	static final int MIN_WIDTH_DP = 420;
	/** The width rule's dpi moves in these steps (it is applied when a divider drag ends, not during it). */
	private static final int AUTO_DPI_STEP = 10;
	private static final String PREF_SCALE = "side_app_size:"; // + package; the app's own phone, never logged
	/** The dpi last given to the side display (attach, setSurface). */
	private int sentDpi = -1;
	@Nullable private TextView scaleLabel;
	private final Runnable hideScaleLabel = () -> {
		TextView l = scaleLabel;
		if (l != null) l.animate().alpha(0f).setDuration(XfMotion.SHORT).withEndAction(() -> l.setVisibility(GONE)).start();
	};

	/**
	 * The side display's density for a side widthPx wide: {@link #TARGET_SCALE_PCT} of the car's dpi (big buttons),
	 * lowered on a narrow side so it is at least {@link #MIN_WIDTH_DP} dp wide (in {@link #AUTO_DPI_STEP} steps),
	 * times the app's size in %, within {@link #MIN_DPI}..{@link #MAX_DPI}.
	 */
	@VisibleForTesting
	static int sideDpi(int widthPx, int carDpi, int scalePct) {
		int auto = carDpi * TARGET_SCALE_PCT / 100;
		if (widthPx > 0) {
			int byWidth = (widthPx * 160 / MIN_WIDTH_DP) / AUTO_DPI_STEP * AUTO_DPI_STEP;
			auto = Math.min(auto, Math.max(MIN_DPI, byWidth));
		}
		auto = clamp(auto, MIN_DPI, MAX_DPI);
		return clamp(Math.round(auto * clamp(scalePct, SCALE_MIN, SCALE_MAX) / 100f), MIN_DPI, MAX_DPI);
	}

	private static int clamp(int v, int min, int max) {
		return Math.max(min, Math.min(max, v));
	}

	private int carDpi() {
		return getResources().getDisplayMetrics().densityDpi;
	}

	private int dpi(int widthPx) {
		return sideDpi(widthPx, carDpi(), appScale());
	}

	/** The side app's size in % (100 = automatic by the side's width), remembered for each app. */
	public int appScale() {
		int v = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(PREF_SCALE + appPackage, 100);
		return clamp(v, SCALE_MIN, SCALE_MAX);
	}

	/**
	 * A− (dir < 0) or A+ (dir > 0): the side app's size one step smaller or larger, for this app from now on, applied
	 * at once. At the end of the range (or where the display's dpi can't go further) nothing changes; the label says so.
	 */
	public void adjustAppScale(int dir) {
		if (released || dir == 0) return;
		int cur = appScale();
		int next = clamp(cur + Integer.signum(dir) * SCALE_STEP, SCALE_MIN, SCALE_MAX);
		int w = surface.getHolder().getSurfaceFrame().width();
		if (w <= 0) w = getWidth();
		if ((next == cur) || (sideDpi(w, carDpi(), next) == sideDpi(w, carDpi(), cur))) {
			showScaleLabel(dir < 0 ? "Smallest size" : "Largest size");
			return;
		}
		getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_SCALE + appPackage, next).apply();
		showScaleLabel("Size " + next + " %");
		// Applied once the presses stop: each density change makes the app (Waze) lay itself out again, which
		// takes it seconds; a change per press piled them up and the whole car screen lagged.
		removeCallbacks(applyScale);
		postDelayed(applyScale, SCALE_APPLY_MS);
	}

	/** "Aa": the sizes offered under the button (100 = by the window's width alone). */
	// 2026-12-19, the owner: 70 % was still too big at times, 130 % too big to be of use on his car.
	public static final int[] SCALE_CHOICES = {60, 70, 85, 100, 115};

	/** "Aa": this size for this app from now on. */
	public void setAppScale(int pct) {
		if (released) return;
		int next = clamp(pct, SCALE_MIN, SCALE_MAX);
		if (next == appScale()) return;
		getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_SCALE + appPackage, next).apply();
		removeCallbacks(applyScale);
		postDelayed(applyScale, SCALE_APPLY_MS);
	}

	/** A−/A+ presses closer than this are one change. */
	private static final long SCALE_APPLY_MS = 800;
	/** The side's new density follows this long after its last resize (the end of a drag). */
	private static final long RESIZE_DPI_MS = 600;
	private final Runnable applyScale = this::applyDpi;

	/** Gives the side display this app's dpi for the side's width now, if it changed: a live density change. */
	private void applyDpi() {
		if (released || !attached || (attachedEpoch != client.serverEpoch())) return;
		SurfaceHolder holder = surface.getHolder();
		Surface s = holder.getSurface();
		if ((s == null) || !s.isValid()) return; // the next surfaceChanged gives it
		Rect f = holder.getSurfaceFrame();
		int d = dpi(f.width());
		if (d == sentDpi) return;
		// The app lays itself out again under a veil; one already there for an app switch covers it and lifts
		// itself. Any other veil (a resize) is re-armed: its own lift may be stale by now.
		boolean veiled = veil.getVisibility() == VISIBLE;
		boolean cover = isShown() && (status.getVisibility() != VISIBLE) && !(veiled && veilWaitsForLaunch);
		if (cover && !veiled) showVeil();
		sentDpi = d;
		setDisplaySurface(s, f.width(), f.height(), d);
		XfLog.i(TAG, "side display " + d + "dpi (size " + appScale() + "%)");
		if (cover) liftVeilAfterFirstFrame(120);
	}

	private void showScaleLabel(String text) {
		TextView l = scaleLabel;
		if (l == null) {
			l = text(getContext(), 18f, TEXT, true);
			l.setPadding(dp(20), dp(10), dp(20), dp(10));
			l.setBackground(card(0xEB1A1F28));
			l.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
			addView(l, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
			scaleLabel = l;
		}
		l.bringToFront(); // above the veil and the picker
		l.setText(text);
		l.animate().cancel();
		l.setAlpha(1f);
		l.setVisibility(VISIBLE);
		removeCallbacks(hideScaleLabel);
		postDelayed(hideScaleLabel, 1500);
	}

	@Override
	public void surfaceCreated(@NonNull SurfaceHolder holder) {
		if (client.state() == CarDisplayClient.State.READY) update();
	}

	@Override
	public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
		if (veil.getVisibility() == VISIBLE) { // a resize under this veil
			veilSurfaceToken = veilToken;
			veilSurfaceW = width;
			veilSurfaceH = height;
		}
		if (attached && (attachedEpoch == client.serverEpoch())) {
			// A divider or tab drag resizes the pane many times: the app keeps its density until the resizes stop,
			// then gets the new one once (each density change makes it, e.g. Waze, lay itself out for seconds).
			int d = dpi(width);
			removeCallbacks(applyScale);
			if ((sentDpi > 0) && (d != sentDpi)) {
				postDelayed(applyScale, RESIZE_DPI_MS);
				d = sentDpi;
			}
			sentDpi = d;
			setDisplaySurface(holder.getSurface(), width, height, d);
			wakeIfShown();
			relaunchIfShown();
		} else if (client.state() == CarDisplayClient.State.READY) {
			update();
		}
		// The display has the pane's new size: the frame at it comes next.
		if (expectedSurfaceSize(width, height)) veilSignal();
	}

	@Override
	public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
		backVersion++;
		cancelTouch();
		if (attached) {
			sideAwake(false);
			setDisplaySurface(null, 0, 0, 0);
		}
	}

	private void forwardTouch(MotionEvent e) {
		if (!attached) return;
		int a = e.getActionMasked();
		if (a == MotionEvent.ACTION_DOWN) {
			touching = true;
			touchDownTime = e.getDownTime();
			// The first few, for the log: that touches arrive, and the pane's size. No positions: on a
			// dialer they would tell the digits typed.
			if (loggedTouches < 3) {
				loggedTouches++;
				XfLog.i(TAG, "touch on the side app, pane " + getWidth() + "x" + getHeight());
			}
		} else if ((a == MotionEvent.ACTION_UP) || (a == MotionEvent.ACTION_CANCEL)) {
			touching = false;
		}
		lastX = e.getX();
		lastY = e.getY();
		MotionEvent copy = MotionEvent.obtain(e); // pane coordinates are the display's
		copy.setSource(InputDevice.SOURCE_TOUCHSCREEN);
		touchToDisplay(copy);
		copy.recycle();
	}

	/** The app must not keep a finger "down" that no longer exists. */
	private void cancelTouch() {
		if (!touching) return;
		MotionEvent c = MotionEvent.obtain(touchDownTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL,
				lastX, lastY, 0);
		forwardTouch(c);
		c.recycle();
	}

	// ------------------------------------------------------------------ veil (docs/review/animations.claude.md §3, §4.10)

	/** The longest wait for the first frame at the new size; the veil lifts then even without a sign of it. */
	@VisibleForTesting
	static final long VEIL_FRAME_CAP_MS = 250;
	private static final long VEIL_LIFT_MS = 150;
	private static final long SWITCH_COVER_MS = 120, SWITCH_LIFT_DELAY_MS = 140, SWITCH_LIFT_MS = 180;
	/** A veil never stays: lifted after this whatever happens (a call screen may take ~5 s to move here). */
	@VisibleForTesting
	static final long VEIL_FAILSAFE_MS = 6000;

	/** Bumped on every cover and hide: a stale frame wait, delay or fade end does nothing. */
	private int veilToken;
	private boolean veilLiftArmed, veilFrameCounting, veilLifting, veilWaitsForLaunch;
	private long veilLiftDelay, veilLiftMs = VEIL_LIFT_MS;
	/** The last surfaceChanged under a veil: that veil's token and the size it reported. */
	private int veilSurfaceToken = -1, veilSurfaceW = -1, veilSurfaceH = -1;
	private int switchSeq;

	/**
	 * Motion (docs/review/animations.claude.md §3): an opaque veil with the side app's icon covers the
	 * surface at once, before a resize or an app switch. Idempotent; a running lift is cancelled.
	 */
	public void showVeil() {
		veilWaitsForLaunch = false;
		coverVeil(0);
	}

	/**
	 * Fades the veil out (150 ms, 120 with reduce motion) delayMs after the first frame at the new size: the
	 * next surfaceChanged at the pane's size plus two frames, or at most 250 ms. Only a surfaceChanged after
	 * {@link #showVeil} counts, so call showVeil before the resize (the change of layout) to get the fast path.
	 * Idempotent; a later {@link #showVeil} cancels it.
	 */
	public void liftVeilAfterFirstFrame(long delayMs) {
		veilWaitsForLaunch = false;
		armLift(delayMs, VEIL_LIFT_MS);
		// The resize under this veil already happened, or an opaque message covers the surface anyway.
		if (((veilSurfaceToken == veilToken) && expectedSurfaceSize(veilSurfaceW, veilSurfaceH)) ||
				(status.getVisibility() == VISIBLE)) {
			veilSignal();
		}
	}

	/** The size the surface gets for the pane as laid out now (a surfaceChanged for an older size doesn't count). */
	private boolean expectedSurfaceSize(int w, int h) {
		return (w > 0) && (h > 0) && (w == surface.getWidth()) && (h == surface.getHeight());
	}

	@VisibleForTesting
	View veilView() {
		return veil;
	}

	@VisibleForTesting
	View statusView() {
		return status;
	}

	private void coverVeil(long fadeInMs) {
		if (released) return;
		int t = ++veilToken;
		veilLiftArmed = veilFrameCounting = veilLifting = false;
		veilIcon.setImageDrawable(appIcon(appPackage));
		veilIcon.animate().cancel();
		veilIcon.setScaleX(1f);
		veilIcon.setScaleY(1f);
		boolean wasShown = veil.getVisibility() == VISIBLE;
		veil.animate().cancel();
		veil.setClickable(true); // Touches during a switch would land on the old app.
		veil.setVisibility(VISIBLE);
		if (fadeInMs <= 0) {
			veil.setAlpha(1f);
		} else {
			if (!wasShown) veil.setAlpha(0f);
			veil.animate().alpha(1f).setDuration(XfMotion.dur(getContext(), fadeInMs)).setInterpolator(XfMotion.STANDARD)
					.withLayer().start();
		}
		main.postDelayed(() -> {
			if (t == veilToken && !veilLifting) {
				XfLog.i(TAG, "veil: failsafe lift");
				fadeVeil(t, XfMotion.SHORT);
			}
		}, VEIL_FAILSAFE_MS);
	}

	/** A retry from the message: the veil takes the message's place until the app is back. */
	private void coverForRetry() {
		if (!isShown()) return;
		coverVeil(0);
		veilWaitsForLaunch = true;
	}

	/** A launch, content open or task move answered: the switch's veil lifts after the next frames. */
	private void onLaunchResult() {
		if (!veilWaitsForLaunch || veil.getVisibility() != VISIBLE) return;
		veilWaitsForLaunch = false;
		armLift(SWITCH_LIFT_DELAY_MS, SWITCH_LIFT_MS);
		veilSignal();
	}

	private void armLift(long delayMs, long fadeMs) {
		if (released || veil.getVisibility() != VISIBLE || veilLifting) return;
		veilLiftDelay = Math.max(0, delayMs);
		veilLiftMs = fadeMs;
		if (veilLiftArmed) return; // already waiting: the latest delay applies when the frame comes
		veilLiftArmed = true;
		veilFrameCounting = false;
		int t = veilToken;
		main.postDelayed(() -> veilFrameReady(t), VEIL_FRAME_CAP_MS);
	}

	/** The new frame is on its way: two vsyncs, then the lift's delay. */
	private void veilSignal() {
		if (!veilLiftArmed || veilFrameCounting) return;
		veilFrameCounting = true;
		int t = veilToken;
		Choreographer c = Choreographer.getInstance();
		c.postFrameCallback(f1 -> c.postFrameCallback(f2 -> veilFrameReady(t)));
	}

	private void veilFrameReady(int t) {
		if (released || t != veilToken || !veilLiftArmed) return;
		veilLiftArmed = false;
		long d = XfMotion.delay(getContext(), veilLiftDelay), ms = veilLiftMs;
		if (d == 0) fadeVeil(t, ms);
		else main.postDelayed(() -> fadeVeil(t, ms), d);
	}

	private void fadeVeil(int t, long ms) {
		if (t != veilToken || veil.getVisibility() != VISIBLE || veilLifting) return;
		veilLifting = true;
		veilLiftArmed = false;
		veilWaitsForLaunch = false;
		veil.setClickable(false); // the app takes touches again while the veil fades
		veil.animate().cancel();
		veil.animate().alpha(0f).setDuration(XfMotion.reduced(getContext()) ? XfMotion.REDUCED_MS : ms)
				.setInterpolator(XfMotion.STANDARD).withLayer().withEndAction(() -> {
					if (t != veilToken) return;
					veilLifting = false;
					veil.setVisibility(GONE);
				}).start();
	}

	private void hideVeilNow() {
		veilToken++;
		veilLiftArmed = veilFrameCounting = veilLifting = veilWaitsForLaunch = false;
		veil.animate().cancel();
		veilIcon.animate().cancel();
		veil.setAlpha(0f);
		veil.setVisibility(GONE);
	}
}
