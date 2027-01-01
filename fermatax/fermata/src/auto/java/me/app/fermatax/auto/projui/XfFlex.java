package me.app.fermatax.auto.projui;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.fonts.Font;
import android.graphics.fonts.FontFamily;
import android.graphics.fonts.FontStyle;
import android.os.Build;

import androidx.annotation.RequiresApi;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import me.aap.fermata.R;
import me.aap.fermata.xf.XfLog;

/**
 * The dashboard's typeface: Roboto Flex (OFL, see the licences page), cut down to the letters of the Latin
 * languages. Its digits all have one width, so a running clock does not jump. Letters it lacks (Greek, Cyrillic,
 * emoji) come from the phone's own font.
 */
final class XfFlex {
	/** Of the font size: the letters' box above and below the baseline (the font's own hhea numbers). */
	private static final float ASCENT = 1900f / 2048, DESCENT = 500f / 2048;
	private static final Map<Integer, Typeface> CACHE = new ConcurrentHashMap<>();

	private XfFlex() {
	}

	/**
	 * weight 400..700, width 90..115 (100 = normal), size: how large it is shown, in design px (its drawing
	 * is finer at large sizes).
	 */
	static Typeface face(Context c, int weight, int width, int size) {
		int optical = Math.max(20, Math.min(96, size));
		return CACHE.computeIfAbsent(weight * 100_000 + width * 100 + optical, k -> {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				try {
					return load(c.getApplicationContext().getResources(), weight, width, optical);
				} catch (IOException | RuntimeException broken) {
					XfLog.w("XfFlex", "the dashboard's font: " + broken.getClass().getSimpleName());
				}
			}
			return Typeface.create(Typeface.DEFAULT, weight, false);
		});
	}

	@RequiresApi(Build.VERSION_CODES.Q)
	private static Typeface load(Resources r, int weight, int width, int optical) throws IOException {
		String axes = "'wght' " + weight + ",'wdth' " + width + ",'opsz' " + optical;
		return new Typeface.CustomFallbackBuilder(family(r, R.font.xf_flex, axes, weight))
				.addCustomFallback(family(r, R.font.xf_flex_ext, axes, weight))
				.setSystemFallback("sans-serif")
				.setStyle(new FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
				.build();
	}

	@RequiresApi(Build.VERSION_CODES.Q)
	private static FontFamily family(Resources r, int font, String axes, int weight) throws IOException {
		return new FontFamily.Builder(new Font.Builder(r, font).setFontVariationSettings(axes).setWeight(weight).build()).build();
	}

	static Paint paint(Context c, float size, int weight, int width, int color) {
		Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
		p.setTypeface(face(c, weight, width, Math.round(size)));
		p.setTextSize(size);
		p.setColor(color);
		return p;
	}

	/** The baseline of a line whose box begins at top and is lineHeight font sizes high. */
	static float baseline(float top, float size, float lineHeight) {
		return top + size * ((lineHeight - ASCENT - DESCENT) / 2 + ASCENT);
	}
}
