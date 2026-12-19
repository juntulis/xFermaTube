package me.app.fermatax.auto.projui;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.LinkedHashSet;

/**
 * The car screen's one palette, type scale and radii (Motion lab prototype docs/proto/animations-claude.html,
 * ux audit's consistency checklist), plus the small view builders the projection UI shares.
 */
final class XfProjDashboardViews {
	// Surfaces.
	static final int BG = 0xff07090d, CARD = 0xff12161d, CARD_HI = 0xff1a1f28, BORDER = 0x17ffffff, GLASS = 0x10ffffff;
	// Text.
	static final int TEXT = 0xfff1f5f9, MUTED = 0xff94a3b8;
	// Accents: orange = plays on our side with synced sound, blue = a phone app beside it.
	static final int ORANGE = 0xffff9f43, ORANGE_SOFT = 0xffffb36b, BLUE = 0xff4f8dff, BLUE_SOFT = 0xff91baff;
	// States.
	static final int MESSAGE = 0xffd8fba2, LIVE = 0xff3ee6a0, ANSWER = 0xff1fbf75, DANGER = 0xffef4444;
	static final int PRESSED = 0x33ffffff, SELECTED = 0xff2b3f66;
	/** Type scale (sp): nothing a driver needs is under 15 sp; 13 sp is for bold caps eyebrows only. */
	static final int T_DISPLAY = 32, T_TITLE = 24, T_ROW = 20, T_BODY = 16, T_EYEBROW = 13;
	/** Radii (dp): small (icons, chips), controls (tiles, buttons, rows), cards (hero, sheet, weather). */
	static final int R_SMALL = 12, R_CONTROL = 18, R_CARD = 24;
	static final int FULL = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

	static int dp(Context c, float n) {
		return Math.round(c.getResources().getDisplayMetrics().density * n);
	}

	/**
	 * Every tappable view: a ripple foreground clipped to radiusDp, the .97 press scale (none with
	 * reduce motion) and the focus ring's corner radius.
	 */
	static void pressable(View v, int radiusDp) {
		Context c = v.getContext();
		v.setForeground(new RippleDrawable(ColorStateList.valueOf(PRESSED), null, shape(c, 0xffffffff, radiusDp, 0)));
		XfMotion.press(v);
		XfFocusRing.setRadius(v, radiusDp);
	}

	/** A 13 sp bold caps section label. */
	static TextView eyebrow(Context c, CharSequence label, int color) {
		TextView t = text(c, label, T_EYEBROW, color);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		t.setLetterSpacing(.08f);
		t.setAllCaps(true);
		return t;
	}

	/**
	 * One icon gradient per destination, the same wherever it is shown: everything that plays on our
	 * side (YouTube, Web, History, Bookmarks) is warm, phone apps are cool.
	 */
	static int[] destinationColors(@Nullable String id) {
		if (id == null) return new int[]{BLUE, 0xff5934a2};
		switch (id) {
			case "youtube": case "web": case "history": case "bookmarks": case "files": case "sync":
				// Dashboard mockup (docs/proto/dashboard-ideas.html) .ic.warm.
				return new int[]{0xffffa95a, 0xffc2410c};
			default:
				return new int[]{BLUE, 0xff5934a2};
		}
	}

	static GradientDrawable shape(Context c, int color, int radius, int stroke) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(dp(c, radius));
		if (stroke != 0) d.setStroke(dp(c, 1), stroke);
		return d;
	}

	static LinearLayout column(Context c) {
		LinearLayout l = new LinearLayout(c);
		l.setOrientation(LinearLayout.VERTICAL);
		return l;
	}

	static GradientDrawable gradient(Context c, int radius, int... colors) {
		GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
		d.setCornerRadius(dp(c, radius));
		return d;
	}

	private static GradientDrawable glow(Context c, float x, float y, int radius, int color) {
		GradientDrawable d = gradient(c, 0, color, color & 0x00ffffff);
		d.setGradientType(GradientDrawable.RADIAL_GRADIENT);
		d.setGradientCenter(x, y);
		d.setGradientRadius(dp(c, radius));
		return d;
	}

	/**
	 * The dashboard's palette. owner 2026-12-14: the white daytime palette (tried 12-12/13) was not wanted
	 * and the dimmed night one neither, so the dashboard has one look again, the dark "day" one from before:
	 * the LIGHT_* names hold those colours and the night palette below is never chosen
	 * (XfProjDashboard.isNight).
	 */
	static final int LIGHT_BG = 0xff0b0d12, LIGHT_CARD = 0x0dffffff, LIGHT_LINE = BORDER;
	static final int LIGHT_GLASS = 0x0dffffff, LIGHT_PRESSED = PRESSED;
	static final int LIGHT_TEXT = TEXT, LIGHT_MUTED = 0xff9aa4b2, LIGHT_STATUS = 0xffc9d1dc;
	static final int LIGHT_ICON = 0xffe6ebf2;
	static final int LIGHT_SYNC_LABEL = ORANGE_SOFT, LIGHT_PHONE_LABEL = BLUE_SOFT;
	static final int LIGHT_LIVE = LIVE, LIGHT_DANGER = DANGER, LIGHT_BADGE = 0xffff4d5e;
	/** Night (mockup .scr.night): near black, the text and the accents dimmed. Not used since 2026-12-14. */
	static final int NIGHT_BG = 0xff040507, NIGHT_GLASS = 0x09ffffff, NIGHT_LINE = 0x0effffff;
	static final int NIGHT_TEXT = 0xffbcc3cd, NIGHT_MUTED = 0xff6c7585, NIGHT_STATUS = 0xff9aa3b0;
	static final int NIGHT_ICON = 0xffe6ebf2;
	static final int NIGHT_SYNC_LABEL = 0xffb88452, NIGHT_PHONE_LABEL = 0xff6f8cbd;
	static final int NIGHT_LIVE = 0xff2fa978, NIGHT_BADGE = 0xffc23848;

	/**
	 * The dashboard's background: a warm glow top-left and a cool one top-right. On the light palette they
	 * are a faint tint; at night the background is near black and the glows at 4 %, so the corners stay dark.
	 */
	static Drawable ambient(Context c, boolean night) {
		int warm = night ? 0x0b000000 : 0x24000000, cool = night ? 0x0b000000 : 0x26000000;
		return new LayerDrawable(new Drawable[]{new ColorDrawable(night ? NIGHT_BG : LIGHT_BG),
				glow(c, .04f, 0f, 460, warm | 0xff9f43), glow(c, 1f, 0f, 420, cool | 0x4f8dff)});
	}

	/** The press ripple of a {@link #pressable} view: dark on the light palette, white on the dark ones. */
	static void rippleOn(View v, boolean light) {
		Drawable fg = v.getForeground();
		if (fg instanceof RippleDrawable) {
			((RippleDrawable) fg).setColor(ColorStateList.valueOf(light ? LIGHT_PRESSED : PRESSED));
		}
	}

	/** The mockup's night filter for bright surfaces (artwork, cards, app icons): brightness .58, saturation .75. */
	private static final Paint NIGHT_PAINT = new Paint();

	static {
		android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
		m.setSaturation(.75f);
		android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix();
		dim.setScale(.58f, .58f, .58f, 1f);
		m.postConcat(dim);
		NIGHT_PAINT.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
	}

	/** Puts the night filter on a view (and all it draws) or takes it off. */
	static void nightFilter(View v, boolean night) {
		if (night) v.setLayerType(View.LAYER_TYPE_HARDWARE, NIGHT_PAINT);
		else if (v.getLayerType() != View.LAYER_TYPE_NONE) v.setLayerType(View.LAYER_TYPE_NONE, null);
	}

	/**
	 * A hero card's height: its share of the space left after everything else on the dashboard,
	 * within [min, max] (below min the dashboard scrolls instead).
	 */
	static int heroHeight(int space, int count, int min, int max) {
		int each = count > 0 ? space / count : max;
		return Math.max(min, Math.min(max, each));
	}

	/** Unread count as shown in a tile's bubble: 1–99, then "99+"; empty for none. */
	static String unreadLabel(int count) {
		return count <= 0 ? "" : count > 99 ? "99+" : Integer.toString(count);
	}

	/**
	 * A hero card's artwork: a diagonal gradient, a soft highlight behind the play disc, the thin
	 * decorative rings and a dark fade under the title. A new instance per call (a drawable can't be
	 * shared between two views, e.g. a card and its shared-element shell).
	 */
	static Drawable artwork(Context c, boolean web) {
		GradientDrawable base = web ? gradient(c, R_CARD, 0xff15538a, 0xff3b82f6, 0xff4c1d95)
				: gradient(c, R_CARD, 0xff9a3412, 0xffea580c, 0xff851f29);
		// Mockup: linear-gradient(#0000 40%, #00000059), as even stops.
		GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{0, 0, 0x27000000, 0x59000000});
		return new LayerDrawable(new Drawable[]{base,
				glow(c, web ? .78f : .70f, .18f, 200, web ? 0x669bb9ff : 0x66ffb36b), new HeroRings(c, web), fade});
	}

	/**
	 * The mockup's hero decoration (.hero:before): a ring (YouTube) or a rounded square tilted 36° (Web),
	 * 70 % of the card wide, with faint bands (box-shadow spreads 30, 66, 106 dp).
	 */
	private static final class HeroRings extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF box = new RectF();
		private final boolean web;
		private final float density;

		HeroRings(Context c, boolean web) {
			this.web = web;
			density = c.getResources().getDisplayMetrics().density;
			paint.setStyle(Paint.Style.STROKE);
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			float size = b.width() * .70f, r = size / 2;
			// right: -6 % (Web -14 %), top: -28 %.
			float cx = b.left + b.width() * (web ? .79f : .71f), cy = b.top - b.height() * .28f + r;
			int save = canvas.save();
			canvas.clipRect(b);
			if (web) canvas.rotate(36, cx, cy);
			// Bands outward (they stack like the box-shadows: 106 dp at 2 %, 66 at 2.7 %, 30 at 3 % white),
			// then the 1 px line itself.
			band(canvas, cx, cy, r, 106, 0x05ffffff);
			band(canvas, cx, cy, r, 66, 0x07ffffff);
			band(canvas, cx, cy, r, 30, 0x08ffffff);
			paint.setStrokeWidth(density);
			paint.setColor(0x30ffffff);
			outline(canvas, cx, cy, r, 0);
			canvas.restoreToCount(save);
		}

		private void band(Canvas canvas, float cx, float cy, float r, float spreadDp, int color) {
			float w = spreadDp * density;
			paint.setStrokeWidth(w);
			paint.setColor(color);
			outline(canvas, cx, cy, r, w / 2);
		}

		private void outline(Canvas canvas, float cx, float cy, float r, float out) {
			box.set(cx - r - out, cy - r - out, cx + r + out, cy + r + out);
			float corner = web ? r * .52f + out : r + out;
			canvas.drawRoundRect(box, corner, corner, paint);
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}

	static ImageView glyph(Context c, String id, int color, int padding) {
		ImageView image = new ImageView(c);
		image.setImageDrawable(new XfProjMenuIcon(id, color));
		int p = dp(c, padding);
		image.setPadding(p, p, p, p);
		return image;
	}

	/** The mockup's line icons that XfProjMenuIcon doesn't have (24-unit grid, SVG path data). */
	static final String MOON = "M19.5,14.5A8,8 0 1 1 9.5,4.5a6.3,6.3 0 0 0 10,10z";
	static final String SUN = "M8,12a4,4 0 1 0 8,0a4,4 0 1 0 -8,0M12 2.5v2M12 19.5v2M2.5 12h2M19.5 12h2"
			+ "M5.3 5.3l1.4 1.4M17.3 17.3l1.4 1.4M5.3 18.7l1.4-1.4M17.3 6.7l1.4-1.4";
	static final String TUNE = "M8 10l4-4 4 4M8 14l4 4 4-4";
	/** The voice assistant: a microphone. */
	static final String MIC = "M9,5.5a3,3 0 0 1 6,0v5.5a3,3 0 0 1 -6,0zM5.5,11a6.5,6.5 0 0 0 13,0M12 17.5v3M9 20.5h6";

	/** A stroked line icon from SVG path data on a 24-unit grid (the mockup's .ico: 1.9 wide, round ends). */
	static final class LineIcon extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final android.graphics.Path source;

		LineIcon(String data, int color) {
			this(data, color, 1.9f);
		}

		LineIcon(String data, int color, float stroke) {
			source = androidx.core.graphics.PathParser.createPathFromPathData(data);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeCap(Paint.Cap.ROUND);
			paint.setStrokeJoin(Paint.Join.ROUND);
			paint.setStrokeWidth(stroke);
			paint.setColor(color);
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			float s = Math.min(b.width(), b.height()) / 24f;
			int save = canvas.save();
			canvas.translate(b.exactCenterX() - 12 * s, b.exactCenterY() - 12 * s);
			canvas.scale(s, s);
			canvas.drawPath(source, paint);
			canvas.restoreToCount(save);
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}

	/** The status line's battery (mockup i-battery, 26 x 14): the fill follows the level (0–100). */
	static final class BatteryIcon extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF r = new RectF();
		private int level = 100;

		BatteryIcon(int color) {
			paint.setColor(color);
			paint.setStrokeCap(Paint.Cap.ROUND);
		}

		void setColor(int color) {
			paint.setColor(color);
			invalidateSelf();
		}

		@Override
		protected boolean onLevelChange(int level) {
			this.level = Math.max(0, Math.min(100, level));
			return true;
		}

		@Override
		public void draw(Canvas canvas) {
			Rect b = getBounds();
			if (b.isEmpty()) return;
			float s = Math.min(b.width() / 26f, b.height() / 14f);
			int save = canvas.save();
			canvas.translate(b.exactCenterX() - 13 * s, b.exactCenterY() - 7 * s);
			canvas.scale(s, s);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeWidth(1.6f);
			r.set(1, 1.5f, 21.5f, 12.5f);
			canvas.drawRoundRect(r, 3, 3, paint);
			paint.setStrokeWidth(2);
			canvas.drawLine(24, 5.2f, 24, 8.8f, paint);
			paint.setStyle(Paint.Style.FILL);
			r.set(3.2f, 3.7f, 3.2f + 16.1f * Math.max(.08f, level / 100f), 10.3f);
			canvas.drawRoundRect(r, 1.4f, 1.4f, paint);
			canvas.restoreToCount(save);
		}

		@Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
		@Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
		@Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
	}

	static LinearLayout dotLabel(Context c, TextView label, int color) {
		return dotLabel(c, label, color, 8, 8);
	}

	/** A dot (size dp, round) gap dp before a label; the dot is child 0, the label child 1. */
	static LinearLayout dotLabel(Context c, TextView label, int color, int size, int gap) {
		LinearLayout row = new LinearLayout(c);
		row.setGravity(Gravity.CENTER_VERTICAL);
		View dot = new View(c);
		GradientDrawable round = new GradientDrawable();
		round.setShape(GradientDrawable.OVAL);
		round.setColor(color);
		dot.setBackground(round);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, size), dp(c, size));
		lp.rightMargin = dp(c, gap);
		row.addView(dot, lp);
		row.addView(label, WRAP, WRAP);
		return row;
	}

	static TextView text(Context c, CharSequence label, float size, int color) {
		TextView t = new TextView(c);
		t.setText(label);
		t.setTextSize(size);
		t.setTextColor(color);
		t.setGravity(Gravity.CENTER_VERTICAL);
		t.setEllipsize(TextUtils.TruncateAt.END);
		return t;
	}

	/** A 56 dp text button with ripple, press scale and focus radius. */
	static TextView button(Context c, CharSequence label, Runnable action) {
		TextView t = text(c, label, T_BODY, TEXT);
		t.setGravity(Gravity.CENTER);
		t.setPadding(dp(c, 12), 0, dp(c, 12), 0);
		t.setMinHeight(dp(c, 56));
		t.setBackground(shape(c, CARD_HI, R_CONTROL, BORDER));
		t.setFocusable(true);
		t.setOnClickListener(v -> action.run());
		pressable(t, R_CONTROL);
		return t;
	}

	static LinkedHashSet<String> dashApps(XfProjHost host) {
		String csv = host.prefs().getString(XfProjHost.PREF_DASH_APPS, null);
		LinkedHashSet<String> apps = new LinkedHashSet<>();
		if (csv == null) {
			apps.add(host.prefs().getString(XfProjHost.PREF_SIDE_APP, "com.waze"));
			apps.add(host.dialerApp());
			apps.remove(null);
			apps.remove("");
		} else {
			for (String id : csv.split(",")) if (!id.trim().isEmpty()) apps.add(id.trim());
		}
		return apps;
	}

	static final class App {
		final String pkg;
		final CharSequence label;
		final Drawable icon;

		App(String pkg, CharSequence label, Drawable icon) {
			this.pkg = pkg;
			this.label = label;
			this.icon = icon;
		}
	}

	@Nullable
	static App installed(Context c, String pkg) {
		PackageManager pm = c.getPackageManager();
		try {
			ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
			return new App(pkg, pm.getApplicationLabel(info), pm.getApplicationIcon(info));
		} catch (PackageManager.NameNotFoundException removed) {
			return null;
		}
	}

	/** Reflow in place when the divider moves; keep the children and their gesture state. */
	static final class Tiles extends ViewGroup {
		private final int target, height, gap;
		private int columns, cell;

		Tiles(Context c, int targetWidth, int tileHeight) {
			super(c);
			target = dp(c, targetWidth);
			height = dp(c, tileHeight);
			gap = dp(c, 8);
		}

		@Override
		protected void onMeasure(int w, int h) {
			int width = MeasureSpec.getSize(w);
			columns = Math.max(1, (width + gap) / (target + gap));
			cell = Math.min(width, target);
			int visible = 0;
			for (int i = 0; i < getChildCount(); i++) {
				if (getChildAt(i).getVisibility() == GONE) continue;
				visible++;
				getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
						MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
			}
			int rows = (visible + columns - 1) / columns;
			setMeasuredDimension(width, Math.max(0, rows * (height + gap) - gap));
		}

		@Override
		protected void onLayout(boolean changed, int l, int t, int r, int b) {
			for (int i = 0, index = 0; i < getChildCount(); i++) {
				if (getChildAt(i).getVisibility() == GONE) continue;
				int x = (index % columns) * (cell + gap), y = (index / columns) * (height + gap);
				getChildAt(i).layout(x, y, x + cell, y + height);
				index++;
			}
		}
	}
}
