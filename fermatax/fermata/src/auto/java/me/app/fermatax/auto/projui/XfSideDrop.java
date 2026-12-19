package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;
import static me.app.fermatax.auto.projui.XfProjHost.*;

public final class XfSideDrop {
	private static Overlay active;
	/** Closed previews still fading out (no longer active): cancel() removes them at once too. */
	private static final List<Overlay> fading = new ArrayList<>(2);

	private XfSideDrop() {}

	/** Install on a clickable tile. Its click listener also serves keyboard/accessibility clicks. */
	public static void bind(XfProjHost host, View tile, @Nullable String pkg, @Nullable Runnable syncApp) {
		tile.setOnTouchListener(new Gesture(host, tile, pkg, syncApp));
	}

	public static void begin(XfProjHost host, View source, float rawX, float rawY,
			@Nullable String pkg, @Nullable Runnable syncApp) {
		if (active != null) active.close();
		if (!source.isAttachedToWindow() || source.getWidth() == 0 || source.getHeight() == 0) return;
		Overlay overlay = new Overlay(host, source, pkg, syncApp);
		active = overlay;
		host.overlayRoot().addView(overlay, new FrameLayout.LayoutParams(FULL, FULL));
		source.addOnAttachStateChangeListener(overlay);
		source.getParent().requestDisallowInterceptTouchEvent(true);
		overlay.point(rawX, rawY);
	}

	/** Drops a drag in progress without opening anything (the projection is going away). */
	public static void cancel() {
		Overlay o = active;
		if (o != null) o.remove();
		for (Overlay f : new ArrayList<>(fading)) f.remove();
		fading.clear();
	}

	public static boolean onTouch(MotionEvent e) {
		Overlay o = active;
		if (o == null) return false;
		int action = e.getActionMasked();
		// A cancel may come while the views are being torn down: no position needed for it.
		if ((action == MotionEvent.ACTION_MOVE) || (action == MotionEvent.ACTION_UP)) o.point(e.getRawX(), e.getRawY());
		switch (action) {
			case MotionEvent.ACTION_UP:
				int side = o.side();
				o.close();
				if (side != SIDE_DEFAULT) {
					if (o.pkg != null) o.host.openSideApp(o.pkg, side);
					else if (o.syncApp != null) {
						o.host.moveOurSide(side);
						o.syncApp.run();
					}
				}
				break;
			case MotionEvent.ACTION_CANCEL:
			case MotionEvent.ACTION_POINTER_DOWN:
				o.close();
				break;
		}
		return true;
	}

	private static final class Gesture implements View.OnTouchListener, View.OnAttachStateChangeListener, Runnable {
		final XfProjHost host;
		final View tile;
		final String pkg;
		final Runnable syncApp;
		final int slop;
		float downX, downY, x, y;
		boolean tracking, dragged, moved;

		Gesture(XfProjHost host, View tile, String pkg, Runnable syncApp) {
			this.host = host;
			this.tile = tile;
			this.pkg = pkg;
			this.syncApp = syncApp;
			slop = dp(tile.getContext(), 10);
		}

		@Override
		public void run() {
			if (!tracking || dragged || !tile.isShown()) return;
			dragged = true;
			tile.setPressed(false);
			begin(host, tile, x, y, pkg, syncApp);
		}

		@SuppressLint("ClickableViewAccessibility")
		@Override
		public boolean onTouch(View v, MotionEvent e) {
			x = e.getRawX();
			y = e.getRawY();
			int a = e.getActionMasked();
			if (a == MotionEvent.ACTION_DOWN) {
				tracking = true;
				dragged = moved = false;
				downX = x;
				downY = y;
				v.setPressed(true);
				// The parent may still take a vertical move (scrolling the grid); a long press or a
				// sideways move starts the drag, which then keeps the gesture (begin()).
				v.addOnAttachStateChangeListener(this);
				v.postDelayed(this, 300);
				return true;
			}
			if (!tracking) return true;
			boolean wasMoved = moved;
			moved |= Math.hypot(x - downX, y - downY) > slop;
			if (a == MotionEvent.ACTION_MOVE && moved && !dragged) {
				// Mostly vertical: a scroll, not a drag (the scrolling parent takes it over).
				if (!wasMoved && (Math.abs(y - downY) > Math.abs(x - downX))) {
					end();
					return false;
				}
				run();
			}
			if (a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_DOWN ||
					a == MotionEvent.ACTION_UP) {
				boolean click = !dragged && a == MotionEvent.ACTION_UP && !moved;
				if (dragged && active != null && active.source == tile) {
					// A stationary hold previews the choices, but doesn't commit to a side.
					if (a == MotionEvent.ACTION_UP && !moved) active.close();
					else XfSideDrop.onTouch(e);
				}
				end();
				if (click) v.performClick();
			} else if (dragged && active != null && active.source == tile) {
				XfSideDrop.onTouch(e);
			}
			return true;
		}

		private void end() {
			tracking = false;
			tile.removeCallbacks(this);
			tile.removeOnAttachStateChangeListener(this);
			tile.setPressed(false);
			if (tile.getParent() != null) tile.getParent().requestDisallowInterceptTouchEvent(false);
		}

		@Override public void onViewAttachedToWindow(View v) {}
		@Override public void onViewDetachedFromWindow(View v) { end(); }
	}

	private static final class Overlay extends View implements View.OnAttachStateChangeListener {
		final XfProjHost host;
		final FrameLayout root;
		final View source;
		final String pkg;
		final Runnable syncApp;
		final Bitmap ghost;
		final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
		final RectF box = new RectF();
		final int[] origin = new int[2];
		final float density, share;
		final DashPathEffect dashed;
		float x, y;
		int width, height;
		boolean closed;

		Overlay(XfProjHost host, View source, String pkg, Runnable syncApp) {
			super(host.overlayRoot().getContext());
			root = host.overlayRoot();
			this.host = host;
			this.source = source;
			this.pkg = pkg;
			this.syncApp = syncApp;
			density = getResources().getDisplayMetrics().density;
			share = Math.max(.3f, Math.min(.8f, host.prefs().getFloat(PREF_SPLIT_FRACTION, .5f)));
			dashed = new DashPathEffect(new float[]{8*density, 6*density}, 0);
			ghost = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
			source.draw(new Canvas(ghost));
			setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		}

		void point(float rawX, float rawY) {
			// A quick release may precede the added child's first layout.
			FrameLayout root = this.root;
			if (isLaidOut()) {
				getLocationOnScreen(origin);
				width = getWidth();
				height = getHeight();
			} else {
				root.getLocationOnScreen(origin);
				origin[0] += root.getPaddingLeft();
				origin[1] += root.getPaddingTop();
				width = root.getWidth() - root.getPaddingLeft() - root.getPaddingRight();
				height = root.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
			}
			x = rawX - origin[0];
			y = rawY - origin[1];
			invalidate();
		}

		private void bounds(int side) {
			float mid = width / 2f, pad = 8 * density;
			box.set(side == SIDE_LEFT ? pad : mid + pad, pad,
					side == SIDE_LEFT ? mid - pad : width - pad, height - pad);
		}

		int side() {
			int side = x < width / 2f ? SIDE_LEFT : SIDE_RIGHT;
			bounds(side);
			return box.contains(x, y) ? side : SIDE_DEFAULT;
		}

		@Override
		protected void onDraw(Canvas c) {
			c.drawColor(0xcc040507);
			int over = side();
			for (int side = SIDE_LEFT; side <= SIDE_RIGHT; side++) {
				bounds(side);
				boolean hot = side == over;
				int accent = pkg != null ? BLUE : ORANGE;
				box.inset((hot ? 5 : 2)*density, (hot ? 5 : 2)*density);
				p.setColor(hot ? (accent & 0x00ffffff) | 0x29000000 : 0x0affffff);
				c.drawRoundRect(box, 24*density, 24*density, p);
				p.setStyle(Paint.Style.STROKE);
				p.setStrokeWidth(3*density);
				p.setPathEffect(hot ? null : dashed);
				p.setColor(hot ? accent : 0x50ffffff);
				c.drawRoundRect(box, 24*density, 24*density, p);
				p.setStyle(Paint.Style.FILL);
				p.setPathEffect(null);
				float cx = box.centerX(), cy = box.centerY();
				p.setColor(TEXT);
				p.setTypeface(Typeface.DEFAULT_BOLD);
				p.setTextSize(26 * getResources().getDisplayMetrics().scaledDensity);
				p.setTextAlign(Paint.Align.CENTER);
				c.drawText(side == SIDE_LEFT ? "Open here · left" : "Open here · right", cx, cy - 82*density, p);
				boolean ourLeft = (side == SIDE_LEFT) == (pkg == null);
				float half = Math.min(116*density, box.width() * .43f);
				float split = cx-half + 2*half*(ourLeft ? share : 1-share);
				previewPane(c, cx-half, split-2*density, cy, ourLeft, side == SIDE_LEFT);
				previewPane(c, split+2*density, cx+half, cy, !ourLeft, side == SIDE_RIGHT);
				p.setColor(MUTED);
				p.setTypeface(Typeface.DEFAULT);
				p.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
				c.drawText(ourLeft ? "Projection left · phone app right" : "Phone app left · projection right",
						cx, cy+91*density, p);
			}
			float scale = Math.min(100*density/ghost.getWidth(), 104*density/ghost.getHeight());
			float w = ghost.getWidth()*scale/2, h = ghost.getHeight()*scale/2;
			c.save();
			c.rotate(-3, x, y);
			box.set(x-w, y-h, x+w, y+h);
			p.setColor(0xff20242c);
			c.drawRoundRect(box, 18*density, 18*density, p);
			p.setColor(0xf5ffffff);
			c.drawBitmap(ghost, null, box, p);
			c.restore();
		}

		private void previewPane(Canvas c, float left, float right, float cy, boolean ours, boolean target) {
			box.set(left, cy-64*density, right, cy+64*density);
			p.setColor(ours ? 0xff89441f : 0xff324d76);
			c.drawRoundRect(box, 12*density, 12*density, p);
			p.setStyle(Paint.Style.STROKE);
			p.setStrokeWidth((target ? 3 : 1)*density);
			p.setColor(target ? TEXT : 0x44ffffff);
			c.drawRoundRect(box, 12*density, 12*density, p);
			p.setStyle(Paint.Style.FILL);
			p.setColor(TEXT);
			String label = ours ? "Projection" : "Phone app";
			p.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
			if (p.measureText(label) > box.width()-8*density) label = ours ? "Here" : "App";
			c.drawText(label, box.centerX(), cy+4*density, p);
		}

		/**
		 * Ends the drag at once (no more points), then fades the preview out over 120 ms on a layer (the
		 * full-screen drawing is composited, not redrawn, per frame) and removes it. It takes no touches
		 * while it fades: it isn't clickable.
		 */
		void close() {
			if (!release()) return;
			if (getParent() == null) return;
			fading.add(this);
			animate().cancel();
			animate().alpha(0f).setDuration(XfMotion.REDUCED_MS).setInterpolator(XfMotion.EMPHASIZED_ACCEL)
					.withLayer().withEndAction(this::detach);
		}

		/** Ends the drag and removes the preview at once (the projection is going away). */
		void remove() {
			release();
			animate().cancel();
			detach();
		}

		/** @return false when already closed */
		private boolean release() {
			if (closed) return false;
			closed = true;
			if (active == this) active = null;
			source.removeOnAttachStateChangeListener(this);
			if (source.getParent() != null) source.getParent().requestDisallowInterceptTouchEvent(false);
			return true;
		}

		private void detach() {
			fading.remove(this);
			if (getParent() != null) ((FrameLayout) getParent()).removeView(this);
		}

		@Override
		protected void onDetachedFromWindow() {
			release();
			// Taken away by someone else mid-fade (e.g. the overlay root cleared): forget it.
			fading.remove(this);
			super.onDetachedFromWindow();
		}

		@Override public void onViewAttachedToWindow(View v) {}
		@Override public void onViewDetachedFromWindow(View v) { close(); }
	}
}
