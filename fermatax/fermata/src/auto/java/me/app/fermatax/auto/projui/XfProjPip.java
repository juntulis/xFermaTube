package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The floating mini player of the car screen: our playing page (YouTube, the browser) in a small
 * frame over the phone apps that cover our side. The page is not resized while the frame is moved
 * or sized: it is laid out once at a fixed size and drawn scaled down.
 *
 * Dragged anywhere (kept on screen), sized by the top-left corner or by the size button, dropped on
 * the left / right edge for a half screen. A tap opens our page as usual; a tap on a paused one plays.
 * The page gets no touches while it is in the frame.
 */
@SuppressLint("ViewConstructor")
public final class XfProjPip extends FrameLayout {
	/** What the frame asks of the car UI. */
	public interface Host {
		/** A tap on the playing picture: our page as it normally shows. */
		void pipOpen();

		/** The close button: playback stops, the frame goes. */
		void pipClose();

		/** Play / pause. */
		void pipToggle();

		/** Dropped on the left (true) or right edge: our page on that half of the screen. */
		void pipSnap(boolean left);

		/** Pixels at the left edge the frame keeps clear of (the side menu). */
		int pipLeftInset();
	}

	static final String PREF_W = "pip_w";
	static final String PREF_X = "pip_x";
	static final String PREF_Y = "pip_y";
	/** The size button's steps: the frame's share of the screen's width. */
	static final float[] SIZES = {0.22f, 0.30f, 0.40f};
	static final float MIN_W = 0.16f;
	static final float MAX_W = 0.60f;
	/** The pointer this near a side edge (a share of the width) drops the frame as a half screen. */
	static final float SNAP_EDGE = 0.04f;
	private static final int NONE = 0, BODY = 1, GRIP = 2, CLOSE = 3, SIZE = 4, PLAY = 5;

	private final Host host;
	private final SharedPreferences prefs;
	private final FrameLayout slot;
	private final float dp;
	private final int slop;
	private final int margin;
	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path path = new Path();
	private final OnLayoutChangeListener parentLayout = (v, l, t, r, b, ol, ot, or, ob) -> {
		if (((r - l) != (or - ol)) || ((b - t) != (ob - ot))) post(this::place);
	};
	@Nullable private View hint;
	private boolean playing = true;
	private float wFrac;
	private float xFrac;
	private float yFrac;
	// The gesture in progress
	private int zone = NONE;
	private boolean moved;
	private float downRawX, downRawY, downX, downY, downLocalX;
	private int downW;
	private int snap; // -1 left, 1 right, 0 none

	public XfProjPip(@NonNull Context ctx, @NonNull SharedPreferences prefs, @NonNull Host host) {
		super(ctx);
		this.host = host;
		this.prefs = prefs;
		dp = ctx.getResources().getDisplayMetrics().density;
		slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
		margin = Math.round(16 * dp);
		wFrac = clampW(prefs.getFloat(PREF_W, SIZES[1]));
		xFrac = clamp01(prefs.getFloat(PREF_X, 1f));
		yFrac = clamp01(prefs.getFloat(PREF_Y, 1f));
		setBackgroundColor(0xFF000000);
		// No elevation: the call card, the banners and the menus (added after it) stay above it.
		setClipToOutline(true);
		setOutlineProvider(new ViewOutlineProvider() {
			@Override
			public void getOutline(View view, Outline outline) {
				outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 14 * view.getResources().getDisplayMetrics().density);
			}
		});
		setWillNotDraw(false);
		slot = new FrameLayout(ctx);
		slot.setPivotX(0f);
		slot.setPivotY(0f);
		addView(slot, new LayoutParams(1, 1));
	}

	// ------------------------------------------------------------------ geometry (plain numbers)

	static float clamp01(float v) {
		return Float.isNaN(v) ? 1f : Math.max(0f, Math.min(1f, v));
	}

	static float clampW(float v) {
		return Float.isNaN(v) ? SIZES[1] : Math.max(MIN_W, Math.min(MAX_W, v));
	}

	/** The size after [w] in the button's cycle: the next bigger step, or the smallest after the biggest. */
	static float nextSize(float w) {
		for (float s : SIZES) {
			if (s > w + 0.005f) return s;
		}
		return SIZES[0];
	}

	/** The frame's height for its width: 16:9, never taller than the screen allows. */
	static int heightFor(int w, int maxH) {
		return Math.max(1, Math.min(Math.round(w * 9f / 16f), maxH));
	}

	/** A position (0 = left/top … 1 = right/bottom of the free room) as pixels within [min, max]. */
	static int pos(float frac, int min, int max) {
		return (max <= min) ? min : Math.round(min + clamp01(frac) * (max - min));
	}

	/** The reverse of {@link #pos}. */
	static float frac(float px, int min, int max) {
		return (max <= min) ? 1f : clamp01((px - min) / (max - min));
	}

	/** -1 / 1 when the pointer is at the left / right edge of a screen [areaW] wide, else 0. */
	static int snapSide(float pointerX, int areaW) {
		if (areaW <= 0) return 0;
		if (pointerX <= areaW * SNAP_EDGE) return -1;
		if (pointerX >= areaW * (1f - SNAP_EDGE)) return 1;
		return 0;
	}

	// ------------------------------------------------------------------ content

	/** Our page's container goes into the frame (it must have no parent). */
	public void setContent(@NonNull View content) {
		slot.removeAllViews();
		slot.addView(content, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
	}

	/** Lets the page's container go (before it returns to its own place) and drops the edge hint. */
	public void release() {
		slot.removeAllViews();
		dropHint();
	}

	public void setPlaying(boolean on) {
		if (on == playing) return;
		playing = on;
		invalidate();
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		if (getParent() instanceof View p) p.addOnLayoutChangeListener(parentLayout);
		place();
	}

	@Override
	protected void onDetachedFromWindow() {
		if (getParent() instanceof View p) p.removeOnLayoutChangeListener(parentLayout);
		dropHint();
		super.onDetachedFromWindow();
	}

	private int areaW() {
		return (getParent() instanceof View p) ? p.getWidth() - p.getPaddingLeft() - p.getPaddingRight() : 0;
	}

	private int areaH() {
		return (getParent() instanceof View p) ? p.getHeight() - p.getPaddingTop() - p.getPaddingBottom() : 0;
	}

	private int minX() {
		return Math.max(0, host.pipLeftInset()) + margin;
	}

	/** Size and place from the kept shares; the page inside keeps its own fixed size, drawn scaled. */
	void place() {
		int aw = areaW(), ah = areaH();
		if ((aw <= 0) || (ah <= 0)) return;
		int w = Math.max(1, Math.round(aw * wFrac));
		int h = heightFor(w, ah - 2 * margin);
		// The page is laid out for the biggest frame, whatever the frame's size now.
		int vw = Math.max(1, Math.round(aw * MAX_W));
		// 16:9 whatever the frame's rounding; only a frame cut short by a low screen changes it.
		int vh = Math.max(1, (h == Math.round(w * 9f / 16f)) ? Math.round(vw * 9f / 16f) : Math.round(vw * (float) h / w));
		LayoutParams sl = (LayoutParams) slot.getLayoutParams();
		if ((sl.width != vw) || (sl.height != vh)) {
			sl.width = vw;
			sl.height = vh;
			slot.setLayoutParams(sl);
		}
		float scale = (float) w / vw;
		slot.setScaleX(scale);
		slot.setScaleY(scale);
		ViewGroup.LayoutParams lp = getLayoutParams();
		if ((lp != null) && ((lp.width != w) || (lp.height != h))) {
			lp.width = w;
			lp.height = h;
			setLayoutParams(lp);
		}
		setTranslationX(pos(xFrac, minX(), aw - margin - w));
		setTranslationY(pos(yFrac, margin, ah - margin - h));
		invalidateOutline();
	}

	private void save() {
		prefs.edit().putFloat(PREF_W, wFrac).putFloat(PREF_X, xFrac).putFloat(PREF_Y, yFrac).apply();
	}

	// ------------------------------------------------------------------ touch

	private float btn() {
		return 44 * dp;
	}

	private int zoneAt(float x, float y) {
		float b = btn() + 8 * dp;
		int w = getWidth(), h = getHeight();
		if ((y <= b) && (x >= w - b)) return CLOSE;
		if ((y <= b) && (x >= w - 2 * b) && (w >= 4 * b)) return SIZE;
		if ((y <= b) && (x <= b)) return GRIP;
		if ((y >= h - b) && (x <= b)) return PLAY;
		return BODY;
	}

	@Override
	public boolean onInterceptTouchEvent(MotionEvent ev) {
		return true; // the page inside gets no touches
	}

	@SuppressLint("ClickableViewAccessibility")
	@Override
	public boolean onTouchEvent(MotionEvent e) {
		switch (e.getActionMasked()) {
			case MotionEvent.ACTION_DOWN -> {
				zone = zoneAt(e.getX(), e.getY());
				moved = false;
				snap = 0;
				downRawX = e.getRawX();
				downRawY = e.getRawY();
				downX = getTranslationX();
				downY = getTranslationY();
				downW = getWidth();
				downLocalX = e.getX();
				getParent().requestDisallowInterceptTouchEvent(true);
				return true;
			}
			case MotionEvent.ACTION_POINTER_UP -> {
				// The first finger went (the other one's place is not this gesture's): it ends here.
				if ((e.getActionIndex() == 0) && (zone != NONE)) {
					zone = NONE;
					snap = 0;
					dropHint();
					if (moved) save();
				}
				return true;
			}
			case MotionEvent.ACTION_MOVE -> {
				if (zone == NONE) return true;
				float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
				if (!moved && (Math.hypot(dx, dy) < slop)) return true;
				moved = true;
				if (zone == GRIP) resizeBy(dx, dy);
				else dragTo(downX + dx, downY + dy, downX + downLocalX + dx);
				return true;
			}
			case MotionEvent.ACTION_UP -> {
				if (zone == NONE) return true;
				if (moved) {
					// Where the finger left, not where the last move was.
					float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
					if (zone == GRIP) resizeBy(dx, dy);
					else dragTo(downX + dx, downY + dy, downX + downLocalX + dx);
				}
				int z = zone, s = snap;
				zone = NONE;
				snap = 0;
				dropHint();
				if (moved) {
					save();
					if ((z != GRIP) && (s != 0)) host.pipSnap(s < 0);
				} else if (z == CLOSE) host.pipClose();
				else if (z == SIZE) {
					wFrac = nextSize(wFrac);
					place();
					save();
				} else if ((z == PLAY) || !playing) host.pipToggle();
				else if (z == BODY) host.pipOpen();
				return true;
			}
			case MotionEvent.ACTION_CANCEL -> {
				zone = NONE;
				snap = 0;
				dropHint();
				if (moved) save();
				return true;
			}
			default -> {
				return true;
			}
		}
	}

	private void dragTo(float x, float y, float pointerX) {
		int aw = areaW(), ah = areaH();
		int w = getWidth(), h = getHeight();
		int minX = minX(), maxX = aw - margin - w, minY = margin, maxY = ah - margin - h;
		xFrac = frac(x, minX, maxX);
		yFrac = frac(y, minY, maxY);
		setTranslationX(pos(xFrac, minX, maxX));
		setTranslationY(pos(yFrac, minY, maxY));
		// The pointer's place on the screen (not the frame's: that one is kept inside).
		int s = snapSide(pointerX, aw);
		if (s != snap) {
			snap = s;
			showHint(s, aw, ah);
		}
	}

	/** The top-left corner follows the finger; the bottom-right one stays. */
	private void resizeBy(float dx, float dy) {
		int aw = areaW(), ah = areaH();
		if ((aw <= 0) || (ah <= 0)) return;
		int right = Math.round(downX) + downW;
		int bottom = Math.round(downY) + heightFor(downW, ah - 2 * margin);
		// The bigger of the two moves decides (the shape stays 16:9).
		float gx = -dx, gy = -dy * 16f / 9f;
		float grow = (Math.abs(gx) >= Math.abs(gy)) ? gx : gy;
		float maxByRoom = Math.min(right - minX(), (bottom - margin) * 16f / 9f);
		float wPx = Math.max(aw * MIN_W, Math.min(Math.min(aw * MAX_W, maxByRoom), downW + grow));
		wFrac = clampW(wPx / aw);
		int w = Math.max(1, Math.round(aw * wFrac));
		int h = heightFor(w, ah - 2 * margin);
		xFrac = frac(right - w, minX(), aw - margin - w);
		yFrac = frac(bottom - h, margin, ah - margin - h);
		place();
	}

	private void showHint(int side, int aw, int ah) {
		dropHint();
		if ((side == 0) || !(getParent() instanceof FrameLayout p)) return;
		if ((aw / 2 <= 2 * margin) || (ah <= 2 * margin)) return;
		View v = new View(getContext());
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(0x333B82F6);
		bg.setStroke(Math.round(2 * dp), 0xCC60A5FA);
		bg.setCornerRadius(18 * dp);
		v.setBackground(bg);
		LayoutParams lp = new LayoutParams(aw / 2 - 2 * margin, ah - 2 * margin);
		lp.leftMargin = (side < 0) ? margin : aw / 2 + margin;
		lp.topMargin = margin;
		p.addView(v, Math.max(0, p.indexOfChild(this)), lp);
		hint = v;
	}

	private void dropHint() {
		View v = hint;
		hint = null;
		if ((v != null) && (v.getParent() instanceof ViewGroup g)) g.removeView(v);
	}

	// ------------------------------------------------------------------ the buttons (drawn over the page)

	@Override
	protected void dispatchDraw(@NonNull Canvas c) {
		super.dispatchDraw(c);
		int w = getWidth(), h = getHeight();
		float b = btn(), r = b / 2f, pad = 6 * dp;
		if (!playing) {
			paint.setStyle(Paint.Style.FILL);
			paint.setColor(0x80000000);
			c.drawRect(0, 0, w, h, paint);
			float big = Math.min(w, h) * 0.2f;
			disc(c, w / 2f, h / 2f, big);
			play(c, w / 2f, h / 2f, big * 0.5f);
		}
		// Close (top right)
		float cx = w - pad - r, cy = pad + r;
		disc(c, cx, cy, r);
		stroke(2.5f);
		float k = r * 0.36f;
		c.drawLine(cx - k, cy - k, cx + k, cy + k, paint);
		c.drawLine(cx - k, cy + k, cx + k, cy - k, paint);
		// Size (left of it), only where there is room for it
		if (w >= 4 * (b + 8 * dp)) {
			cx -= b + pad;
			disc(c, cx, cy, r);
			stroke(2.5f);
			float a = r * 0.42f, t = r * 0.3f;
			c.drawLine(cx - a, cy + a, cx + a, cy - a, paint);
			c.drawLine(cx + a - t, cy - a, cx + a, cy - a, paint);
			c.drawLine(cx + a, cy - a, cx + a, cy - a + t, paint);
			c.drawLine(cx - a + t, cy + a, cx - a, cy + a, paint);
			c.drawLine(cx - a, cy + a, cx - a, cy + a - t, paint);
		}
		// The corner to pull (top left)
		cx = pad + r;
		disc(c, cx, cy, r);
		stroke(2.5f);
		float g = r * 0.42f;
		c.drawLine(cx - g, cy + g * 0.2f, cx - g, cy - g, paint);
		c.drawLine(cx - g, cy - g, cx + g * 0.2f, cy - g, paint);
		c.drawLine(cx - g, cy - g, cx + g, cy + g, paint);
		// Pause (bottom left); paused, the one big play mark in the middle is the button
		if (playing) {
			cy = h - pad - r;
			disc(c, cx, cy, r);
			paint.setStyle(Paint.Style.FILL);
			paint.setColor(0xFFFFFFFF);
			float bw = r * 0.2f, bh = r * 0.42f, gap = r * 0.16f;
			c.drawRect(cx - gap - bw, cy - bh, cx - gap, cy + bh, paint);
			c.drawRect(cx + gap, cy - bh, cx + gap + bw, cy + bh, paint);
		}
	}

	private void disc(Canvas c, float cx, float cy, float r) {
		paint.setStyle(Paint.Style.FILL);
		paint.setColor(0xB3101826);
		c.drawCircle(cx, cy, r, paint);
	}

	private void stroke(float widthDp) {
		paint.setStyle(Paint.Style.STROKE);
		paint.setStrokeCap(Paint.Cap.ROUND);
		paint.setStrokeWidth(widthDp * dp);
		paint.setColor(0xFFFFFFFF);
	}

	private void play(Canvas c, float cx, float cy, float s) {
		paint.setStyle(Paint.Style.FILL);
		paint.setColor(0xFFFFFFFF);
		path.rewind();
		path.moveTo(cx - s * 0.7f, cy - s);
		path.lineTo(cx + s, cy);
		path.lineTo(cx - s * 0.7f, cy + s);
		path.close();
		c.drawPath(path, paint);
	}
}
