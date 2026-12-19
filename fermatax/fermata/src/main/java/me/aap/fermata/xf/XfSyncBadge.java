package me.aap.fermata.xf;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

/**
 * xFermaTube: the ⏱ sync badge over a local video, the same one the web pages draw over theirs
 * (assets/xf-video-delay.js, #xf-delay-ui): a dim pill in the top left corner with the delay; a tap
 * opens it for 4 s with −/+ (10 ms; the projection has 100 ms steps too, and goes below zero where
 * the sound waits). The value is the one the pages and the car screen's −/+ keep
 * ({@link XfEngineSync#adjust}), so a change is taken by the running engine at once.
 * <p>
 * Under the delay, small: what the microphone measurement is doing ({@link XfMicSync}:
 * "🎤 listening…", "🎤 230 ms ✓", "🎤 paused" after the delay was set by hand). The open badge has a
 * 🎤 button that lets the measurement go on again.
 * <p>
 * Only on the car screen: on the phone no delay applies and no badge is shown.
 */
public final class XfSyncBadge extends LinearLayout
		implements SharedPreferences.OnSharedPreferenceChangeListener {
	private static final String TAG = "xf-sync-badge";
	private static final int OPEN_MS = 4000;
	private static final float CLOSED_ALPHA = .35f;
	private final TextView label, status;
	private final View[] steps;
	@Nullable
	private Runnable onMic;
	private final Runnable close = () -> setOpen(false);
	private boolean open;

	/** Puts the badge over this video view (a FrameLayout) when it is on the car screen. Main thread. */
	public static void attach(@Nullable ViewGroup video) {
		attach(video, null);
	}

	/** @param onMic run when 🎤 is tapped in the open badge (the measurement goes on again); null: no 🎤 */
	public static void attach(@Nullable ViewGroup video, @Nullable Runnable onMic) {
		if (video == null) return;
		boolean car = XfPictureDelay.isCar(XfEngineSync.connection(video.getContext()));
		View old = video.findViewWithTag(TAG);
		if (!car) {
			if (old != null) video.removeView(old);
			return;
		}
		if (old != null) {
			((XfSyncBadge) old).onMic = onMic;
			((XfSyncBadge) old).show();
			return;
		}
		XfSyncBadge b = new XfSyncBadge(video.getContext(), onMic);
		int m = b.dp(8);
		FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
		lp.setMargins(m, m, m, m);
		video.addView(b, lp);
	}

	public static void detach(@Nullable ViewGroup video) {
		View old = (video == null) ? null : video.findViewWithTag(TAG);
		if (old != null) video.removeView(old);
	}

	/** The measurement's short text under the delay ("" none). Main thread. */
	public static void status(@Nullable ViewGroup video, @Nullable String text) {
		View b = (video == null) ? null : video.findViewWithTag(TAG);
		if (!(b instanceof XfSyncBadge)) return;
		TextView s = ((XfSyncBadge) b).status;
		boolean none = (text == null) || text.isEmpty();
		s.setText(none ? "" : text);
		s.setVisibility(none ? GONE : VISIBLE);
	}

	private XfSyncBadge(Context c, @Nullable Runnable onMic) {
		super(c);
		this.onMic = onMic;
		setTag(TAG);
		setOrientation(HORIZONTAL);
		setGravity(Gravity.CENTER_VERTICAL);
		setPadding(dp(6), dp(4), dp(6), dp(4));
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(0x8c000000);
		bg.setCornerRadius(dp(22));
		setBackground(bg);
		boolean proj = XfSyncPrefs.PROJ.equals(XfEngineSync.connection(c));
		steps = new View[]{proj ? step(-100) : null, step(-10), null, step(10), proj ? step(100) : null,
				(onMic != null) ? micButton() : null};
		label = new TextView(c);
		label.setTextColor(0xffffffff);
		label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
		label.setTypeface(Typeface.DEFAULT_BOLD);
		label.setGravity(Gravity.CENTER);
		label.setMinWidth(dp(84));
		label.setMinHeight(dp(40));
		label.setPadding(dp(4), 0, dp(4), 0);
		status = new TextView(c);
		status.setTextColor(0xffffffff);
		status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
		status.setGravity(Gravity.CENTER);
		status.setSingleLine(true);
		status.setEllipsize(android.text.TextUtils.TruncateAt.END);
		status.setMaxWidth(dp(220));
		status.setVisibility(GONE);
		LinearLayout mid = new LinearLayout(c);
		mid.setOrientation(VERTICAL);
		mid.setGravity(Gravity.CENTER);
		mid.addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
		mid.addView(status, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
		mid.setOnClickListener(v -> setOpen(!open));
		label.setOnClickListener(v -> setOpen(!open));
		for (int i = 0; i < steps.length; i++) {
			View v = (i == 2) ? mid : steps[i];
			if (v == null) continue;
			LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, (i == 2) ? LayoutParams.WRAP_CONTENT : dp(40));
			if (getChildCount() != 0) lp.setMarginStart(dp(6));
			addView(v, lp);
		}
		setOpen(false);
		show();
	}

	private TextView step(int ms) {
		TextView b = new TextView(getContext());
		b.setText((ms < 0 ? "\u2212" : "+") + Math.abs(ms));
		b.setTextColor(0xffffffff);
		b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
		b.setTypeface(Typeface.DEFAULT_BOLD);
		b.setGravity(Gravity.CENTER);
		b.setMinWidth(dp(44));
		b.setPadding(dp(8), 0, dp(8), 0);
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(0x2effffff);
		bg.setCornerRadius(dp(20));
		b.setBackground(bg);
		b.setOnClickListener(v -> {
			// By hand: the one change that pauses the microphone measurement and teaches its correction.
			XfMicSync.byHand(() -> XfEngineSync.adjust(getContext(), ms));
			show();
			setOpen(true);
		});
		return b;
	}

	private TextView micButton() {
		TextView b = step(0);
		b.setText("\uD83C\uDFA4");
		b.setOnClickListener(v -> {
			Runnable r = onMic;
			if (r != null) r.run();
			setOpen(true);
		});
		return b;
	}

	/** The label for a delay, as the pages write it: "⏱ 120 ms", "⏱ −80 ms". */
	static String text(int ms) {
		return "\u23f1 " + ((ms < 0) ? "\u2212" + (-(long) ms) : String.valueOf(ms)) + " ms";
	}

	private void show() {
		label.setText(text(XfEngineSync.saved(getContext())));
	}

	private void setOpen(boolean o) {
		open = o;
		removeCallbacks(close);
		for (View v : steps) {
			if (v != null) v.setVisibility(o ? VISIBLE : GONE);
		}
		animate().alpha(o ? 1f : CLOSED_ALPHA).setDuration(300).start();
		if (o) postDelayed(close, OPEN_MS);
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		XfSyncPrefs.prefs(getContext()).registerOnSharedPreferenceChangeListener(this);
		show();
	}

	@Override
	protected void onDetachedFromWindow() {
		XfSyncPrefs.prefs(getContext()).unregisterOnSharedPreferenceChangeListener(this);
		// Closed when it is seen again: its timer is gone with the window.
		setOpen(false);
		super.onDetachedFromWindow();
	}

	@Override
	public void onSharedPreferenceChanged(SharedPreferences p, @Nullable String key) {
		// Changed elsewhere too: the car screen's own −/+, a web page's badge.
		post(this::show);
	}

	private int dp(int v) {
		return Math.round(v * getResources().getDisplayMetrics().density);
	}
}
