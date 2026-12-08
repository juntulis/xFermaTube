package me.aap.utils.ui.menu;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * xFermaTube: meniu išvaizda automobilyje (dizainas „A“) – tamsi panelė dešinėje per visą aukštį,
 * antraštė su ✕ / ‹, grupės, ikonos kvadratėliuose, jungikliai, skyrių eilutės su laiku ir progresu.
 */
final class XfCarMenuStyle {
	static final int BG = 0xEB101316;
	static final int HEADER_BG = 0xFF101316; // nepermatoma: slenkami punktai neprasišviečia
	static final int TEXT = 0xFFF2F4F6;
	static final int MUTED = 0xFF9AA3AD;
	static final int ICON = 0xFFFFFFFF;
	static final int LINE = 0x1FFFFFFF;
	static final String GROUP_TAG = "xfMenuGroup";

	private XfCarMenuStyle() {
	}

	static float dp(Context ctx, float v) {
		return v * ctx.getResources().getDisplayMetrics().density;
	}

	static int px(Context ctx, float v) {
		return Math.round(dp(ctx, v));
	}

	static Drawable panelBackground(Context ctx) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(BG);
		d.setStroke(Math.max(1, px(ctx, 1)), LINE);
		return d;
	}

	static Drawable rounded(Context ctx, int color, float radiusDp, int stroke) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(dp(ctx, radiusDp));
		if (stroke != 0) d.setStroke(Math.max(1, px(ctx, 1)), stroke);
		return d;
	}

	/** Mygtukas antraštėje (✕, ‹, ⏮ ⏭): pusiau permatomas, paspaudus šviesesnis. */
	static Drawable buttonBackground(Context ctx, boolean outlined) {
		StateListDrawable s = new StateListDrawable();
		s.addState(new int[]{android.R.attr.state_pressed},
				rounded(ctx, 0x30FFFFFF, 10, outlined ? 0x22FFFFFF : 0));
		s.addState(new int[]{android.R.attr.state_focused},
				rounded(ctx, 0x30FFFFFF, 10, outlined ? 0x22FFFFFF : 0));
		s.addState(new int[0], rounded(ctx, 0x12FFFFFF, 10, outlined ? 0x22FFFFFF : 0));
		return s;
	}

	/** Ikona kvadratėlyje (34dp, apvalinti kampai), pati ikona 22dp centre. */
	static Drawable iconSquare(Context ctx, Drawable icon) {
		Drawable i = icon.mutate();
		paint(i, ICON);
		int box = px(ctx, 34), in = px(ctx, 6);
		GradientDrawable bg = (GradientDrawable) rounded(ctx, 0x14FFFFFF, 8, 0);
		bg.setSize(box, box);
		LayerDrawable l = new LayerDrawable(new Drawable[]{bg, new Locked(i)});
		l.setLayerInset(1, in, in, in, in);
		l.setBounds(0, 0, box, box);
		return l;
	}

	/** Vienoda spalva bet kuriai ikonai (kai kurios vektoriuose juodos, kai kurios – baltos). */
	private static void paint(Drawable d, int color) {
		d.setTintList(null);
		d.setColorFilter(new android.graphics.PorterDuffColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN));
	}

	static Drawable tinted(Context ctx, Drawable d, int color, float sizeDp) {
		Drawable t = d.mutate();
		paint(t, color);
		Drawable l = new Locked(t);
		int s = px(ctx, sizeDp);
		l.setBounds(0, 0, s, s);
		return l;
	}

	/**
	 * Apvalkalas, kuris nebeleidžia perdažyti ikonos: AppCompatTextView kiekvieną kartą, kai keičiamos
	 * eilutės ikonos, kviečia clearColorFilter() (nes eilutės tint = null) ir nuima mūsų baltą filtrą.
	 */
	static final class Locked extends Drawable {
		private final Drawable d;

		Locked(Drawable d) {
			this.d = d;
		}

		@Override
		public void draw(@androidx.annotation.NonNull android.graphics.Canvas c) {
			d.draw(c);
		}

		@Override
		protected void onBoundsChange(@androidx.annotation.NonNull android.graphics.Rect b) {
			d.setBounds(b);
		}

		@Override
		public int getIntrinsicWidth() {
			return d.getIntrinsicWidth();
		}

		@Override
		public int getIntrinsicHeight() {
			return d.getIntrinsicHeight();
		}

		@Override
		public void setAlpha(int alpha) {
			d.setAlpha(alpha);
		}

		@Override
		public void setColorFilter(android.graphics.ColorFilter cf) {
		}

		@Override
		public void setTintList(android.content.res.ColorStateList tint) {
		}

		@Override
		public void setTintMode(android.graphics.PorterDuff.Mode mode) {
		}

		@Override
		public void setTintBlendMode(android.graphics.BlendMode mode) {
		}

		@Override
		@SuppressWarnings("deprecation")
		public int getOpacity() {
			return android.graphics.PixelFormat.TRANSLUCENT;
		}
	}

	static Drawable toggle(Context ctx, boolean on, int accent) {
		return new Switch(ctx, on, accent);
	}

	/** Jungiklis 46×26dp. */
	static final class Switch extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final boolean on;
		private final int accent;
		private final int w, h;

		Switch(Context ctx, boolean on, int accent) {
			this.on = on;
			this.accent = accent;
			w = px(ctx, 46);
			h = px(ctx, 26);
			setBounds(0, 0, w, h);
		}

		@Override
		public void draw(@NonNull Canvas c) {
			Rect b = getBounds();
			float r = b.height() / 2F;
			paint.setColor(on ? accent : 0x40FFFFFF);
			c.drawRoundRect(b.left, b.top, b.right, b.bottom, r, r, paint);
			float knob = r - b.height() * 0.14F;
			float cx = on ? (b.right - r) : (b.left + r);
			paint.setColor(on ? 0xFF04191A : 0xFFCFD6DC);
			c.drawCircle(cx, b.exactCenterY(), knob, paint);
		}

		@Override
		public int getIntrinsicWidth() {
			return w;
		}

		@Override
		public int getIntrinsicHeight() {
			return h;
		}

		@Override
		public void setAlpha(int alpha) {
		}

		@Override
		public void setColorFilter(@Nullable ColorFilter cf) {
		}

		@Override
		public int getOpacity() {
			return PixelFormat.TRANSLUCENT;
		}
	}

	/**
	 * Eilutės fonas: fokusas / paspaudimas – šviesesnis fonas ir akcento juosta kairėje;
	 * dabartinis pasirinkimas – akcento atspalvis ir juosta; skyriui – progreso linija apačioje.
	 */
	static final class Row extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final int accent;
		private final float bar, line, lineInset, lineStart, lineEnd;
		boolean current;
		float progress = -1F;
		float progressStart;
		/** Skyriaus laikas kairiajame stulpelyje (lygiuojamas dešinėje iki timeRight). */
		@Nullable
		String time;
		int timeColor;
		float timeRight, timeSize, baseline;
		private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private boolean focused;

		Row(Context ctx, int accent) {
			this.accent = accent;
			bar = dp(ctx, 4);
			line = dp(ctx, 3);
			lineInset = dp(ctx, 6);
			lineStart = dp(ctx, 18);
			lineEnd = dp(ctx, 16);
		}

		@Override
		public boolean isStateful() {
			return true;
		}

		@Override
		protected boolean onStateChange(@NonNull int[] state) {
			boolean f = false;
			for (int s : state) {
				if ((s == android.R.attr.state_focused) || (s == android.R.attr.state_pressed)) {
					f = true;
					break;
				}
			}
			if (f == focused) return false;
			focused = f;
			invalidateSelf();
			return true;
		}

		@Override
		public void draw(@NonNull Canvas c) {
			Rect b = getBounds();
			if (current || focused) {
				paint.setColor(focused ? 0x1AFFFFFF : ((accent & 0x00FFFFFF) | 0x17000000));
				c.drawRect(b, paint);
				paint.setColor(accent);
				c.drawRect(b.left, b.top, b.left + bar, b.bottom, paint);
			}
			if (time != null) {
				textPaint.setColor(timeColor);
				textPaint.setTextSize(timeSize);
				textPaint.setTextAlign(Paint.Align.RIGHT);
				c.drawText(time, b.left + timeRight, b.top + baseline, textPaint);
			}
			if (progress >= 0F) {
				float x0 = b.left + lineStart + progressStart, x1 = b.right - lineEnd;
				float y = b.bottom - lineInset;
				float r = line / 2F;
				paint.setColor(0x22FFFFFF);
				c.drawRoundRect(x0, y - line, x1, y, r, r, paint);
				paint.setColor(accent);
				c.drawRoundRect(x0, y - line, x0 + (x1 - x0) * Math.min(1F, progress), y, r, r, paint);
			}
		}

		@Override
		public void setAlpha(int alpha) {
		}

		@Override
		public void setColorFilter(@Nullable ColorFilter cf) {
		}

		@Override
		public int getOpacity() {
			return PixelFormat.TRANSLUCENT;
		}
	}

}
