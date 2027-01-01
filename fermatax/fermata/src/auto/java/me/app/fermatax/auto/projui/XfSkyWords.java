package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import me.aap.fermata.ui.glass.nav.NavTurnInfo.TurnDirection;

/**
 * Everything written on the dashboard's sky: the headline (or the next turn), the sun's way, what happens when,
 * the hours along the horizon, and the finger's line. Laid out and drawn in design px ({@link XfDashGeo}); y in
 * the 720 px picture is moved down by {@link XfDashGeo#off}, the headline hangs from the top of the screen.
 */
@SuppressLint("ViewConstructor")
final class XfSkyWords extends View {
	/** The next turn, in place of the headline. */
	record Nav(TurnDirection turn, String big, String small) {}

	interface Listener {
		/** The finger is on this moment of the sky. */
		void onFinger(double time);

		void onFingerUp();

		void onNavTap();
	}

	/** Words standing on the sky: the middle of their box, its top, half its width. */
	private record Label(float x, float y, float half, String big, String small, boolean wet) {}

	/** An hour's words; without a forecast only the hour. */
	private record HourLabel(float x, String hour, @Nullable XfSkyModel.Icon icon, String temp) {}

	private static final int GREEN = 0xff55e796, ICON = 44, GAP = 9;
	private static final float BIG_LH = 1.02f, SMALL_LH = 1.3f, MARK_BIG = 42, MARK_SMALL = 28, HOUR = 31;
	/** The hours' line, their words' top; the finger's line. */
	private static final float HOURS_Y = 448, WORDS_Y = 475, HAND_Y = 196, HAND_H = 262;
	private static final float CHIP_Y = 330, CHIP_H = 62;
	/** Where the finger may take hold of the sky (picture y), a little left of now. */
	private static final float TOUCH_TOP = 128, TOUCH_BOTTOM = 532, TOUCH_LEFT = 34;

	private final Listener listener;
	private final TextPaint bigPaint, smallPaint, markBig, markSmall, chipBig, chipSmall, hourPaint, tempPaint;
	private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final RectF box = new RectF();

	private XfDashGeo g = XfDashGeo.of(1602, 720, 102, 1.5f);
	@Nullable private XfSkyModel model;
	private XfSkyModel.Words words = new XfSkyModel.Words("", "");
	@Nullable private Nav nav;
	private float headTop, headRight;

	private String big = "", small = "";
	private float textX, bigY, smallY, smallMidY, smallHalf, headEnd, headBottom, turnSize, turnY;
	private final Path turn = new Path();
	private final Matrix mirror = new Matrix();

	private final List<Label> labels = new ArrayList<>();
	private final List<HourLabel> hours = new ArrayList<>();
	private float[] dots = new float[0], ticks = new float[0], bold = new float[0];
	@Nullable private String chipTime;
	private float chipX, chipLeft, chipW;

	/** 1 = what stands on the sky is seen, 0 = the finger is on it; how far the words have come in; the finger's x. */
	private float seen = 1, entered = 1, handX;
	private boolean navDown, finger;

	XfSkyWords(Context c, Listener listener) {
		super(c);
		this.listener = listener;
		bigPaint = text(86, 640, 112, 0xffffffff);
		bigPaint.setLetterSpacing(-.022f);
		smallPaint = text(34, 400, 100, 0xffeef3f7);
		markBig = text(MARK_BIG, 660, 108, 0xffffffff);
		markSmall = text(MARK_SMALL, 400, 100, 0xfff4f7fa);
		chipBig = text(32, 660, 100, 0xffffffff);
		chipSmall = text(29, 400, 100, 0xffffffff);
		hourPaint = text(HOUR, 660, 100, 0xffffffff);
		tempPaint = text(HOUR, 400, 100, 0xffdbe3ea);
		line.setStrokeCap(Paint.Cap.ROUND);
		line.setStrokeJoin(Paint.Join.ROUND);
	}

	private TextPaint text(float size, int weight, int width, int color) {
		return new TextPaint(XfFlex.paint(getContext(), size, weight, width, color));
	}

	/** Without the drawn sky there is no shade behind the words: they get their own. */
	void setShade(boolean on) {
		for (TextPaint p : new TextPaint[]{bigPaint, smallPaint, markBig, markSmall, hourPaint, tempPaint}) {
			if (on) p.setShadowLayer(9, 0, 2, 0xb0000000);
			else p.clearShadowLayer();
		}
		invalidate();
	}

	/**
	 * What to say and where.
	 *
	 * @param headTop   the headline's top; headRight: where it must end
	 * @param arrive    when navigation gets there (NaN = not told)
	 * @param showClock the first hour is the time itself, not "Now" (there is no clock beside it)
	 * @return the words standing on the sky are not the ones that stood there before
	 */
	boolean set(XfDashGeo g, XfSkyModel m, XfSkyModel.Words head, @Nullable Nav nav, float headTop, float headRight,
			double arrive, boolean showClock) {
		this.g = g;
		model = m;
		this.nav = nav;
		this.headTop = headTop;
		this.headRight = headRight;
		setHead(head);
		String before = said();
		layoutSky(m, arrive);
		layoutHours(m, showClock);
		invalidate();
		return !said().equals(before);
	}

	private String said() {
		StringBuilder b = new StringBuilder(chipTime == null ? "" : "arrive");
		for (Label l : labels) b.append('|').append(l.big).append(' ').append(l.small);
		return b.toString();
	}

	/** Other words in the headline (the finger moves). */
	void setHead(XfSkyModel.Words head) {
		words = head;
		layoutHead();
		setContentDescription(small.isEmpty() ? big : big + ", " + small);
		invalidate();
	}

	private void layoutHead() {
		Nav n = finger ? null : nav;
		float bigSize = g.tiny() ? 60 : g.narrow() ? 64 : 86, smallSize = g.narrow() ? 29 : 34, gap = g.narrow() ? 4 : 8;
		float lines = bigSize * BIG_LH + gap + smallSize * SMALL_LH;
		turnSize = n == null ? 0 : g.narrow() ? 92 : 128;
		textX = g.left() + (n == null ? 0 : turnSize + 26);
		float y = headTop + Math.max(0, (turnSize - lines) / 2);
		turnY = headTop + Math.max(0, (lines - turnSize) / 2);
		big = fit(bigPaint, n == null ? words.big() : n.big, bigSize, headRight - textX, .62f);
		small = fit(smallPaint, n == null ? words.small() : n.small, smallSize, g.w() - g.right() - textX, .8f);
		bigY = XfFlex.baseline(y, bigSize, BIG_LH);
		float smallTop = y + bigSize * BIG_LH + gap;
		smallY = XfFlex.baseline(smallTop, smallSize, SMALL_LH);
		smallMidY = smallTop + smallSize * SMALL_LH / 2;
		smallHalf = smallPaint.measureText(small) / 2;
		headEnd = textX + Math.max(bigPaint.measureText(big), smallHalf * 2);
		headBottom = smallTop + smallSize * SMALL_LH;
		turn.reset();
		if (n == null) return;
		XfProjNavCard.Arrow.build(turn, n.turn);
		if (XfProjNavCard.Arrow.mirrored(n.turn)) {
			mirror.setScale(-1, 1, 12, 12);
			turn.transform(mirror);
		}
	}

	/** The text as it fits into room: smaller first, then cut. Leaves the paint at the size to draw it with. */
	private static String fit(TextPaint p, String s, float size, float room, float least) {
		p.setTextSize(size);
		float w = p.measureText(s);
		if (w <= room) return s;
		p.setTextSize(size * Math.max(least, Math.max(0, room) / w));
		return p.measureText(s) <= room + 1 ? s : TextUtils.ellipsize(s, p, Math.max(0, room), TextUtils.TruncateAt.END).toString();
	}

	private void layoutSky(XfSkyModel m, double arrive) {
		XfSkyModel.Geo sky = g.sky();
		// The chip with the arrival: its dot stands on the moment, its words go where there is room.
		chipX = m.x(sky, arrive);
		chipTime = arrive > m.now && arrive <= m.now + XfSkyModel.SPAN ? m.hm(arrive) : null;
		if (chipTime != null) {
			chipW = 48 + chipBig.measureText(chipTime) + 12 + chipSmall.measureText("You arrive") + 24;
			chipLeft = chipX - 26;
			if (chipLeft + chipW > g.w() - 14) chipLeft = chipX + 26 - chipW;
		}
		labels.clear();
		// More sky above the picture: the headline is out of the way of everything on it.
		float head = headBottom + 12 < 142 + g.off() ? 0 : headEnd;
		for (XfSkyModel.Mark mark : m.marks(sky, head, chipTime == null ? Double.NaN : arrive)) {
			float half = Math.max(markBig.measureText(mark.big()), markSmall.measureText(mark.small())) / 2;
			float x = Math.max(g.left() + half, Math.min(g.w() - 14 - half, mark.x()));
			if (free(x, mark.y(), half) && labels.size() < XfSkyFrame.LABELS - 1) {
				labels.add(new Label(x, mark.y(), half, mark.big(), mark.small(), mark.wet()));
			}
		}

		// The sun's way, a dot every 12 px.
		float[] out = new float[1024];
		int n = 0;
		for (float[] piece : m.path(sky)) {
			float ahead = 0;
			for (int i = 2; i + 1 < piece.length; i += 2) {
				float x0 = piece[i - 2], y0 = piece[i - 1], dx = piece[i] - x0, dy = piece[i + 1] - y0;
				float len = (float) Math.hypot(dx, dy);
				for (; ahead < len && n + 1 < out.length; ahead += 12.1f) {
					out[n++] = x0 + dx * ahead / len;
					out[n++] = y0 + dy * ahead / len;
				}
				ahead -= len;
			}
		}
		dots = Arrays.copyOf(out, n);
	}

	private boolean free(float x, float y, float half) {
		if (chipTime != null && y + 90 > CHIP_Y && y < CHIP_Y + CHIP_H + 10
				&& x + half + 14 > chipLeft && x - half - 14 < chipLeft + chipW) return false;
		for (Label l : labels) if (Math.abs(l.y - y) < 90 && Math.abs(l.x - x) < l.half + half + 22) return false;
		return true;
	}

	private void layoutHours(XfSkyModel m, boolean showClock) {
		XfSkyModel.Geo sky = g.sky();
		hours.clear();
		hours.add(hour(m, m.now, g.left(), showClock ? m.hm(m.now) : "Now"));
		List<XfSkyModel.Tick> all = m.ticks(sky);
		float[] thin = new float[all.size() * 2], thick = new float[all.size() * 2 + 2];
		int a = 0, b = 0;
		thick[b++] = g.left();
		float widest = 0;
		for (XfSkyModel.Tick t : all) {
			if (!t.label()) {
				thin[a++] = t.x();
				continue;
			}
			thick[b++] = t.x();
			HourLabel h = hour(m, t.t(), t.x(), m.hh(t.t()));
			widest = Math.max(widest, width(h));
			hours.add(h);
		}
		ticks = Arrays.copyOf(thin, a);
		bold = Arrays.copyOf(thick, b);
		// "11 PM" with its icon and "−12°" is too wide beside another app: the icon goes, then the degrees.
		float room = 120 * sky.px() - 14;
		if (widest <= room) return;
		boolean degrees = widest - ICON - GAP <= room;
		for (int i = 1; i < hours.size(); i++) {
			HourLabel h = hours.get(i);
			hours.set(i, new HourLabel(h.x, h.hour, null, degrees ? h.temp : ""));
		}
	}

	private static HourLabel hour(XfSkyModel m, double t, float x, String name) {
		return new HourLabel(x, name, m.known() ? m.icon(t) : null, m.temp(t));
	}

	private float width(HourLabel h) {
		return hourPaint.measureText(h.hour) + (h.icon == null ? 0 : GAP + ICON)
				+ (h.temp.isEmpty() ? 0 : GAP + tempPaint.measureText(h.temp));
	}

	/** Where the headline ends (design px). */
	float headEnd() {
		return headEnd;
	}

	/** The shades the sky puts behind the words. k: as in {@link XfSkyFrame#k}. */
	void shade(XfSkyFrame f, float k) {
		f.head = headEnd;
		Arrays.fill(f.labels, 0);
		for (int i = 0; i < XfSkyFrame.LABELS; i++) f.labels[i * 4 + 2] = 1;
		if (!small.isEmpty()) put(f, 0, textX + smallHalf, smallMidY - g.off(), smallHalf + 40, .30f);
		for (int i = 0; i < labels.size(); i++) {
			Label l = labels.get(i);
			put(f, i + 1, l.x, l.y + 40, l.half + 52, (l.wet ? .56f : .45f) * k * entered);
		}
	}

	private static void put(XfSkyFrame f, int i, float x, float y, float half, float strength) {
		f.labels[i * 4] = x;
		f.labels[i * 4 + 1] = y;
		f.labels[i * 4 + 2] = half;
		f.labels[i * 4 + 3] = strength;
	}

	void setAlphas(float seen, float entered) {
		this.seen = seen;
		this.entered = entered;
		invalidate();
	}

	/** The finger is on the sky at this x; the headline is then its moment, never the next turn. */
	void setFinger(boolean on, float x) {
		finger = on;
		if (on) handX = x;
	}

	@Override
	protected void onDraw(@NonNull Canvas canvas) {
		if (model == null) return;
		int save = canvas.save();
		canvas.scale(g.s(), g.s());
		float off = g.off();
		canvas.translate(0, off);
		if (seen > 0) drawSky(canvas);
		drawHours(canvas);
		if (seen < 1) {
			fill.setColor(0xffffffff);
			fill.setAlpha(Math.round(255 * (1 - seen)));
			box.set(handX - 2, HAND_Y, handX + 2, HAND_Y + HAND_H);
			canvas.drawRoundRect(box, 2, 2, fill);
			canvas.drawCircle(handX, HAND_Y + HAND_H, 14, fill);
		}
		canvas.translate(0, -off);
		if (!turn.isEmpty()) {
			int in = canvas.save();
			canvas.translate(g.left(), turnY);
			canvas.scale(turnSize / 24, turnSize / 24);
			line.setStyle(Paint.Style.STROKE);
			line.setStrokeWidth(2.9f);
			line.setColor(GREEN);
			canvas.drawPath(turn, line);
			canvas.restoreToCount(in);
		}
		canvas.drawText(big, textX, bigY, bigPaint);
		canvas.drawText(small, textX, smallY, smallPaint);
		canvas.restoreToCount(save);
	}

	private void drawSky(Canvas canvas) {
		line.setStyle(Paint.Style.STROKE);
		line.setStrokeWidth(3.4f);
		line.setColor(0xffffeccb);
		line.setAlpha(Math.round(255 * .7f * seen));
		canvas.drawPoints(dots, line);

		int alpha = Math.round(255 * seen * entered);
		if (alpha == 0) return;
		markBig.setAlpha(alpha);
		markSmall.setAlpha(alpha);
		for (Label l : labels) {
			float top = l.y + MARK_BIG * 1.05f;
			canvas.drawText(l.big, l.x - markBig.measureText(l.big) / 2, XfFlex.baseline(l.y, MARK_BIG, 1.05f), markBig);
			canvas.drawText(l.small, l.x - markSmall.measureText(l.small) / 2, XfFlex.baseline(top, MARK_SMALL, 1.3f), markSmall);
		}
		if (chipTime == null) return;
		boolean flipped = chipLeft < chipX - 27;
		fill.setColor(0xff070d15);
		fill.setAlpha(Math.round(alpha * .72f));
		box.set(chipLeft, CHIP_Y, chipLeft + chipW, CHIP_Y + CHIP_H);
		canvas.drawRoundRect(box, CHIP_H / 2, CHIP_H / 2, fill);
		fill.setColor(GREEN);
		fill.setAlpha(alpha);
		canvas.drawCircle(chipX, CHIP_Y + CHIP_H / 2, 9, fill);
		box.set(chipX - 1.5f, CHIP_Y + CHIP_H, chipX + 1.5f, CHIP_Y + CHIP_H + 54);
		canvas.drawRoundRect(box, 1.5f, 1.5f, fill);
		chipBig.setAlpha(alpha);
		chipSmall.setAlpha(alpha);
		float x = chipLeft + (flipped ? 24 : 48), y = XfFlex.baseline(CHIP_Y, 32, CHIP_H / 32);
		canvas.drawText(chipTime, x, y, chipBig);
		canvas.drawText("You arrive", x + chipBig.measureText(chipTime) + 12, y, chipSmall);
	}

	private void drawHours(Canvas canvas) {
		fill.setColor(0x61ffffff);
		for (float x : ticks) mark(canvas, x, 12);
		fill.setColor(0xffffffff);
		for (float x : bold) mark(canvas, x, 20);
		float y = XfFlex.baseline(WORDS_Y + (ICON - HOUR * 1.3f) / 2, HOUR, 1.3f);
		for (int i = 0; i < hours.size(); i++) {
			HourLabel h = hours.get(i);
			// "Now" starts at its line, the others stand under theirs.
			float x = i == 0 ? h.x : h.x - width(h) / 2;
			canvas.drawText(h.hour, x, y, hourPaint);
			x += hourPaint.measureText(h.hour) + GAP;
			if (h.icon != null) {
				line.setAlpha(255);
				XfSkyIcons.draw(canvas, h.icon, x, WORDS_Y, ICON, line);
				x += ICON + GAP;
			}
			canvas.drawText(h.temp, x, y, tempPaint);
		}
	}

	private void mark(Canvas canvas, float x, float high) {
		box.set(x - 1.5f, HOURS_Y, x + 1.5f, HOURS_Y + high);
		canvas.drawRoundRect(box, 1.5f, 1.5f, fill);
	}

	@SuppressLint("ClickableViewAccessibility")
	@Override
	public boolean onTouchEvent(MotionEvent e) {
		XfSkyModel m = model;
		if (m == null) return false;
		float x = e.getX() / g.s(), y = e.getY() / g.s();
		switch (e.getActionMasked()) {
			case MotionEvent.ACTION_DOWN:
				navDown = nav != null && onNav(x, y);
				if (navDown) return true;
				// Without a forecast there is nothing to look up.
				float py = y - g.off();
				if (!m.known() || x < g.left() - TOUCH_LEFT || py < TOUCH_TOP || py > TOUCH_BOTTOM) return false;
				getParent().requestDisallowInterceptTouchEvent(true);
				listener.onFinger(m.timeAt(g.sky(), x));
				return true;
			case MotionEvent.ACTION_MOVE:
				if (!navDown) listener.onFinger(m.timeAt(g.sky(), x));
				return true;
			case MotionEvent.ACTION_UP:
				if (navDown && onNav(x, y)) listener.onNavTap();
				// fall through
			case MotionEvent.ACTION_CANCEL:
				if (!navDown) listener.onFingerUp();
				navDown = false;
				return true;
			default:
				return true;
		}
	}

	private boolean onNav(float x, float y) {
		return x > g.left() - 20 && x < headEnd + 30 && y > headTop - 20 && y < Math.max(headBottom, turnY + turnSize) + 14;
	}
}
