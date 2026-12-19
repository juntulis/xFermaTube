package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.BG;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.FULL;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.ORANGE;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.TEXT;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.WRAP;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.column;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.dp;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.eyebrow;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.pressable;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.shape;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.text;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * xFermaTube Projection: the YouTube hero's mini player (prototype idea 2,
 * docs/proto/dashboard-ideas.html). Transparent: it lies over the hero's artwork and fills it.
 * Top left a "NOW PLAYING" badge with a pulsing dot and an equalizer; on the right −10 s, a big
 * white ⏯ disc and +10 s; at the bottom the title, where it plays and a white progress track with a
 * knob between the two times. Short heroes (< 200 dp) drop the badge and the second line. Gone
 * when nothing plays. Drives playback through the host only.
 */
public final class XfProjMiniPlayer extends LinearLayout {
	static final long SKIP_MS = 10_000L;
	private static final long TICK_MS = 1_000L;
	private final XfProjHost host;
	private final LinearLayout badge, timeRow;
	private final ImageView play, back, forward;
	private final Glyph playGlyph;
	private final TextView title, sub, at, length;
	private final XfProjContinueRow.Bar bar;
	private final Pulse pulse;
	private final Equalizer eq;
	private final Runnable changed = this::refresh;
	private final Runnable tick = this::tick;
	private boolean attached, shown, playing, compact;

	public XfProjMiniPlayer(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		setOrientation(VERTICAL);
		setBaselineAligned(false);
		// .mpinfo/.mpbar sit 22 dp from the left, the badge 16, the controls 18 from the right.
		setPadding(dp(c, 22), dp(c, 14), dp(c, 18), dp(c, 18));

		// .hbadge.now: 32 dp pill on 40 % black, dot + "NOW PLAYING" + equalizer.
		badge = new LinearLayout(c);
		badge.setGravity(Gravity.CENTER_VERTICAL);
		badge.setBackground(shape(c, 0x6607090d, 16, 0x14ffffff));
		badge.setPadding(dp(c, 12 - 5), 0, dp(c, 14), 0);
		pulse = new Pulse(c);
		LayoutParams lp = new LayoutParams(dp(c, 18), dp(c, 18));
		lp.rightMargin = dp(c, 9 - 5);
		badge.addView(pulse, lp);
		TextView now = eyebrow(c, "Now playing", TEXT);
		badge.addView(now, WRAP, WRAP);
		eq = new Equalizer(c);
		eq.lead(pulse);
		LayoutParams ep = new LayoutParams(dp(c, 18), dp(c, 14));
		ep.leftMargin = dp(c, 9);
		badge.addView(eq, ep);
		LayoutParams bp = new LayoutParams(WRAP, dp(c, 32));
		bp.leftMargin = dp(c, -6);
		addView(badge, bp);

		LinearLayout middle = new LinearLayout(c);
		middle.setBaselineAligned(false);
		addView(middle, new LayoutParams(FULL, 0, 1));

		LinearLayout info = column(c);
		info.setGravity(Gravity.BOTTOM);
		LayoutParams ip = new LayoutParams(0, FULL, 1);
		ip.rightMargin = dp(c, 28);
		middle.addView(info, ip);
		title = text(c, "", 24, TEXT);
		title.setTypeface(Typeface.DEFAULT_BOLD);
		title.setSingleLine();
		info.addView(title, FULL, WRAP);
		sub = text(c, "", 15, 0xfff3d9c6);
		sub.setSingleLine();
		LayoutParams sp = new LayoutParams(FULL, WRAP);
		sp.topMargin = dp(c, 3);
		info.addView(sub, sp);

		// .mpc: 52 dp skips, a 76 dp ⏯ (a 62 dp white disc in a 21 % white ring), 12 dp apart.
		LinearLayout controls = new LinearLayout(c);
		controls.setGravity(Gravity.CENTER_VERTICAL);
		LayoutParams cp = new LayoutParams(WRAP, WRAP);
		cp.gravity = Gravity.CENTER_VERTICAL;
		// The prototype lifts the controls a little above the centre (translateY(-58 %)).
		cp.bottomMargin = dp(c, 12);
		middle.addView(controls, cp);
		back = skip(c, Glyph.BACK10, "Back 10 seconds", () -> seek(-SKIP_MS));
		controls.addView(back, new LayoutParams(dp(c, 52), dp(c, 52)));
		playGlyph = new Glyph(Glyph.PLAY, BG);
		play = new ImageView(c);
		play.setImageDrawable(playGlyph);
		int pad = dp(c, (76 - 28) / 2f);
		play.setPadding(pad, pad, pad, pad);
		LayerDrawable disc = new LayerDrawable(new Drawable[]{shape(c, 0x36ffffff, 38, 0),
				shape(c, 0xffffffff, 31, 0)});
		int ring = dp(c, 7);
		disc.setLayerInset(1, ring, ring, ring, ring);
		play.setBackground(disc);
		play.setContentDescription("Play");
		play.setFocusable(true);
		play.setOnClickListener(v -> host.togglePlay());
		pressable(play, 38);
		LayoutParams pp = new LayoutParams(dp(c, 76), dp(c, 76));
		pp.leftMargin = pp.rightMargin = dp(c, 12);
		controls.addView(play, pp);
		forward = skip(c, Glyph.FWD10, "Forward 10 seconds", () -> seek(SKIP_MS));
		controls.addView(forward, new LayoutParams(dp(c, 52), dp(c, 52)));

		// .mpbar: 13 sp times either side of a 5 dp track with a 14 dp knob, 22 dp from both edges.
		timeRow = new LinearLayout(c);
		timeRow.setGravity(Gravity.CENTER_VERTICAL);
		LayoutParams tp = new LayoutParams(FULL, WRAP);
		tp.topMargin = dp(c, 20);
		tp.rightMargin = dp(c, 4);
		addView(timeRow, tp);
		at = time(c);
		timeRow.addView(at, WRAP, WRAP);
		bar = new XfProjContinueRow.Bar(c);
		bar.setColors(0x3affffff, 0xffffffff);
		bar.setTrack(dp(c, 5), dp(c, 7));
		LayoutParams kp = new LayoutParams(0, dp(c, 14), 1);
		// 12 dp gaps to the times, less the knob's half that overhangs the track ends.
		kp.leftMargin = kp.rightMargin = dp(c, 12 - 7);
		timeRow.addView(bar, kp);
		length = time(c);
		timeRow.addView(length, WRAP, WRAP);
		setVisibility(GONE);
	}

	private static TextView time(Context c) {
		TextView t = text(c, "", 0, 0xfffde7d6);
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
		t.setFontFeatureSettings("tnum");
		t.setSingleLine();
		return t;
	}

	/** .skip: 52 dp, 30 % black with a 18 % white line, a 30 dp white glyph. */
	private static ImageView skip(Context c, int kind, String label, Runnable action) {
		ImageView b = new ImageView(c);
		Glyph g = new Glyph(kind, 0xffffffff);
		g.stroke = 1.8f;
		b.setImageDrawable(g);
		int pad = dp(c, 11);
		b.setPadding(pad, pad, pad, pad);
		b.setBackground(shape(c, 0x4d07090d, 26, 0x2effffff));
		b.setContentDescription(label);
		b.setFocusable(true);
		b.setOnClickListener(v -> action.run());
		pressable(b, 26);
		return b;
	}

	private void seek(long delta) {
		host.seekBy(delta);
		refresh();
	}

	/** Title, ⏯ state and progress from the host; GONE when nothing plays on our side. */
	public void refresh() {
		String name = host.nowPlayingTitle();
		removeCallbacks(tick);
		if (name == null || name.isEmpty()) {
			shown = false;
			setVisibility(GONE);
			animate(false);
			return;
		}
		shown = true;
		setVisibility(VISIBLE);
		title.setText(name);
		String site = "web".equals(host.ourSection()) ? host.webSiteHost() : null;
		sub.setText(site != null ? site : "YouTube");
		playing = host.isPlaying();
		playGlyph.setKind(playing ? Glyph.PAUSE : Glyph.PLAY);
		play.setContentDescription(playing ? "Pause" : "Play");
		updateProgress();
		animate(playing);
		if (attached && playing) postDelayed(tick, TICK_MS);
	}

	private void tick() {
		if (!attached || getVisibility() != VISIBLE) return;
		refresh();
	}

	private void updateProgress() {
		long[] pos = host.playbackPosition();
		long now = (pos == null || pos.length < 2) ? -1L : pos[0], dur = (pos == null || pos.length < 2) ? 0L : pos[1];
		if (now < 0L) {
			timeRow.setVisibility(GONE);
			return;
		}
		timeRow.setVisibility(VISIBLE);
		at.setText(XfProjContinueRow.time(now));
		if (dur > 0L) {
			bar.setVisibility(VISIBLE);
			length.setVisibility(VISIBLE);
			bar.setFraction((float) ((double) Math.min(now, dur) / dur));
			length.setText(XfProjContinueRow.time(dur));
		} else {
			// Live or unknown length: the time only.
			bar.setVisibility(INVISIBLE);
			length.setVisibility(GONE);
		}
	}

	/** The dot pulses and the equalizer moves while playing (frozen, like the prototype, when paused). */
	private void animate(boolean on) {
		boolean run = on && attached && shown && isShown() && !XfMotion.reduced(getContext());
		pulse.setRunning(run);
		eq.setRunning(run);
	}

	@Override
	protected void onMeasure(int w, int h) {
		// Short heroes (the prototype's compact 150 dp): no badge and no second line, so ⏯ still fits.
		int mode = MeasureSpec.getMode(h);
		boolean small = (mode != MeasureSpec.UNSPECIFIED) && (MeasureSpec.getSize(h) < dp(getContext(), 200));
		if (small != compact) {
			compact = small;
			badge.setVisibility(small ? GONE : VISIBLE);
			sub.setVisibility(small ? GONE : VISIBLE);
			((LayoutParams) timeRow.getLayoutParams()).topMargin = dp(getContext(), small ? 10 : 20);
			int v = dp(getContext(), small ? 10 : 14);
			setPadding(getPaddingLeft(), v, getPaddingRight(), dp(getContext(), small ? 12 : 18));
		}
		super.onMeasure(w, h);
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		attached = true;
		host.addPlaybackListener(changed);
		refresh();
	}

	@Override
	protected void onDetachedFromWindow() {
		attached = false;
		host.removePlaybackListener(changed);
		removeCallbacks(tick);
		animate(false);
		super.onDetachedFromWindow();
	}

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		// No ticking or animating while hidden under another screen; coming back catches up at once.
		if (!isVisible) {
			removeCallbacks(tick);
			pulse.setRunning(false);
			eq.setRunning(false);
		} else if (attached && shown && host.isPlaying()) {
			removeCallbacks(tick);
			postDelayed(tick, TICK_MS);
			post(() -> animate(playing));
		}
	}

	boolean showsPause() {
		return playGlyph.kind == Glyph.PAUSE;
	}

	boolean animating() {
		return eq.running;
	}

	/**
	 * Redraws itself 20 times a second while running; keeps its last frame when stopped. A view given a
	 * {@link #partner} redraws it in the same frame, so the pulse and the equalizer cost one car frame, not two
	 * out of step (they used to redraw 30 times a second each).
	 */
	private abstract static class Animated extends View {
		static final long FRAME_MS = 50;
		final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		final float density;
		boolean running;
		/** Redrawn together with this view; it does not schedule its own redraws. */
		Animated partner;
		private boolean led;
		private long base = SystemClock.uptimeMillis(), frozen;

		Animated(Context c) {
			super(c);
			density = c.getResources().getDisplayMetrics().density;
		}

		void setRunning(boolean on) {
			if (on == running) return;
			long now = SystemClock.uptimeMillis();
			if (on) base = now - frozen;
			else frozen = now - base;
			running = on;
			invalidate();
		}

		/** Seconds of animation so far (stands still while stopped). */
		float seconds() {
			return (running ? SystemClock.uptimeMillis() - base : frozen) / 1000f;
		}

		@Override
		protected final void onDraw(@NonNull Canvas canvas) {
			draw(canvas, seconds());
			if (!running || led) return;
			removeCallbacks(frame);
			postDelayed(frame, FRAME_MS);
		}

		/** One callback for both views, so they land in the same frame. */
		private final Runnable frame = () -> {
			invalidate();
			if (partner != null) partner.invalidate();
		};

		/** Makes {@code p} redraw in step with this view instead of on its own. */
		void lead(Animated p) {
			partner = p;
			p.led = true;
		}

		abstract void draw(Canvas canvas, float t);
	}

	/** The badge's 8 dp orange dot; while playing a 5 dp halo swells and fades every 1.6 s. */
	static final class Pulse extends Animated {
		Pulse(Context c) {
			super(c);
		}

		@Override
		void draw(Canvas canvas, float t) {
			float cx = getWidth() / 2f, cy = getHeight() / 2f, r = 4 * density;
			if (running) {
				float phase = (t % 1.6f) / 1.6f;
				float k = (float) (1 - Math.cos(2 * Math.PI * phase)) / 2f;
				paint.setColor(0x33ff9f43);
				canvas.drawCircle(cx, cy, r + 5 * density * k, paint);
			}
			paint.setColor(ORANGE);
			canvas.drawCircle(cx, cy, r, paint);
		}
	}

	/** .eq: four 3 dp bars, 2 dp apart, bouncing between 18 % and 100 % of 14 dp at their own pace. */
	static final class Equalizer extends Animated {
		private static final float[] DUR = {.9f, .62f, .8f, .7f}, DELAY = {0f, -.2f, -.5f, -.1f};
		private final RectF box = new RectF();

		Equalizer(Context c) {
			super(c);
			paint.setColor(0xffffd2a8);
		}

		@Override
		void draw(Canvas canvas, float t) {
			float w = 3 * density, gap = 2 * density, h = getHeight(), r = density;
			float x = (getWidth() - 4 * w - 3 * gap) / 2f;
			for (int i = 0; i < 4; i++) {
				// CSS "alternate" with ease-in-out: up for one duration, down for the next.
				float p = ((t - DELAY[i]) / DUR[i]) % 2f;
				float tri = p < 1f ? p : 2f - p;
				float eased = (float) (1 - Math.cos(Math.PI * tri)) / 2f;
				float bh = h * (.18f + .82f * eased);
				box.set(x, h - bh, x + w, h);
				canvas.drawRoundRect(box, r, r, paint);
				x += w + gap;
			}
		}
	}

	/** The prototype's ⏵ / ⏸ / ↺10 / ↻10 / › icons (its SVG symbols, 24-unit grid). */
	static final class Glyph extends Drawable {
		static final int PLAY = 0, PAUSE = 1, BACK10 = 2, FWD10 = 3, CHEVRON = 4;
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Path path = new Path();
		private final RectF arc = new RectF();
		int kind;
		float stroke = 1.9f;

		Glyph(int kind, int color) {
			this.kind = kind;
			paint.setColor(color);
			paint.setStrokeCap(Paint.Cap.ROUND);
			paint.setStrokeJoin(Paint.Join.ROUND);
		}

		void setKind(int k) {
			if (k == kind) return;
			kind = k;
			invalidateSelf();
		}

		@Override
		public void draw(@NonNull Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			float s = Math.min(b.width(), b.height()) / 24f;
			int save = canvas.save();
			canvas.translate(b.exactCenterX() - 12 * s, b.exactCenterY() - 12 * s);
			canvas.scale(s, s);
			path.reset();
			switch (kind) {
				case PLAY:
					// M8 5.2v13.6L19 12z
					paint.setStyle(Paint.Style.FILL);
					path.moveTo(8, 5.2f);
					path.lineTo(8, 18.8f);
					path.lineTo(19, 12);
					path.close();
					canvas.drawPath(path, paint);
					break;
				case PAUSE:
					paint.setStyle(Paint.Style.FILL);
					canvas.drawRoundRect(6.5f, 5, 10.5f, 19, 1.2f, 1.2f, paint);
					canvas.drawRoundRect(13.5f, 5, 17.5f, 19, 1.2f, 1.2f, paint);
					break;
				case CHEVRON:
					// M9 5l7 7-7 7
					paint.setStyle(Paint.Style.STROKE);
					paint.setStrokeWidth(stroke);
					path.moveTo(9, 5);
					path.lineTo(16, 12);
					path.lineTo(9, 19);
					canvas.drawPath(path, paint);
					break;
				default:
					// i-rew: M12 3.6a8.4 8.4 0 1 1-8.2 6.6 (clockwise from the top round to the left),
					// arrow M12 3.6 9.4 1.4 M12 3.6 9.4 5.8; i-fwd is its mirror image. Then a bold "10".
					boolean back = kind == BACK10;
					paint.setStyle(Paint.Style.STROKE);
					paint.setStrokeWidth(stroke);
					int mirror = canvas.save();
					if (!back) canvas.scale(-1, 1, 12, 12);
					arc.set(3.6f, 3.6f, 20.4f, 20.4f);
					canvas.drawArc(arc, -90, 282.4f, false, paint);
					path.moveTo(9.4f, 1.4f);
					path.lineTo(12, 3.6f);
					path.lineTo(9.4f, 5.8f);
					canvas.drawPath(path, paint);
					canvas.restoreToCount(mirror);
					paint.setStyle(Paint.Style.FILL);
					paint.setTextSize(7.6f);
					paint.setTextAlign(Paint.Align.CENTER);
					paint.setTypeface(Typeface.DEFAULT_BOLD);
					canvas.drawText("10", back ? 12.4f : 11.6f, 15.6f, paint);
					break;
			}
			canvas.restoreToCount(save);
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(@Nullable ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}
}
