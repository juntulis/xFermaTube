package me.app.fermatax.auto.projui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.PathParser;

import java.util.EnumMap;
import java.util.Map;

/** The dashboard's icons, on a 24-unit grid: filled shapes and round strokes, each with its own colour. */
final class XfSkyIcons {
	private static final int CLOUD = 0xffc4d2de, SUN = 0xffffd469, MOON = 0xffdfe5ff, RAIN = 0xff86c3ff, SNOW = 0xffffffff;
	private static final String WET = "M7 14.5h10a3.7 3.7 0 0 0 .6-7.35A5.6 5.6 0 0 0 6.8 7.5 3.55 3.55 0 0 0 7 14.5z",
			PART = "M6.2 19.2h9.6a3.7 3.7 0 0 0 .6-7.35A5.5 5.5 0 0 0 5.9 12.3a3.48 3.48 0 0 0 .3 6.9z";
	static final String REPLY = "M9.5 14.5 4.5 9.5l5-5M4.5 9.5h9a6 6 0 0 1 6 6v3.5",
			PLAY = "M8 5.2c0-.9 1-1.5 1.8-1l10 6.3c.8.5.8 1.6 0 2.1l-10 6.3c-.8.5-1.8-.1-1.8-1z",
			PAUSE = "M7.4 4.5h1.5a1.4 1.4 0 0 1 1.4 1.4v12.2a1.4 1.4 0 0 1-1.4 1.4h-1.5a1.4 1.4 0 0 1-1.4-1.4v-12.2a1.4 1.4 0 0 1 1.4-1.4z"
					+ "M15.1 4.5h1.5a1.4 1.4 0 0 1 1.4 1.4v12.2a1.4 1.4 0 0 1-1.4 1.4h-1.5a1.4 1.4 0 0 1-1.4-1.4v-12.2a1.4 1.4 0 0 1 1.4-1.4z",
			MIC = "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3zM5.5 11a6.5 6.5 0 0 0 13 0M12 17.5V21",
			SETTINGS = "M4 7h9M18 7h2M4 17h2M11 17h9M13.1 7a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0-4.8 0M6.1 17a2.4 2.4 0 1 0 4.8 0a2.4 2.4 0 1 0-4.8 0";

	/** One shape; stroke 0 = filled. */
	private record Part(Path path, int color, float stroke) {
		Part(String data, int color, float stroke) {
			this(PathParser.createPathFromPathData(data), color, stroke);
		}
	}

	private static final Map<XfSkyModel.Icon, Part[]> ICONS = new EnumMap<>(XfSkyModel.Icon.class);

	private XfSkyIcons() {
	}

	private static Part[] parts(XfSkyModel.Icon icon) {
		return switch (icon) {
			case SUN -> new Part[]{new Part("M7.4 12a4.6 4.6 0 1 0 9.2 0a4.6 4.6 0 1 0-9.2 0z", SUN, 0),
					new Part("M12 2.8v2M12 19.2v2M2.8 12h2M19.2 12h2M5.5 5.5l1.4 1.4M17.1 17.1l1.4 1.4M18.5 5.5l-1.4 1.4M6.9 17.1l-1.4 1.4", SUN, 1.9f)};
			case MOON -> new Part[]{new Part("M20 14.3A8.3 8.3 0 0 1 9.7 4a8.3 8.3 0 1 0 10.3 10.3z", MOON, 0)};
			case PART_SUN -> new Part[]{new Part("M11.8 7.6a4.4 4.4 0 1 0 8.8 0a4.4 4.4 0 1 0-8.8 0z", SUN, 0), new Part(PART, CLOUD, 0)};
			case PART_MOON -> new Part[]{new Part("M21.5 8.9a5.2 5.2 0 0 1-6.5-6.5 5.2 5.2 0 1 0 6.5 6.5z", MOON, 0), new Part(PART, CLOUD, 0)};
			case CLOUDY -> new Part[]{new Part("M7 18.5h10a4 4 0 0 0 .7-7.95A6 6 0 0 0 6.2 10.8 3.9 3.9 0 0 0 7 18.5z", CLOUD, 0)};
			case FOG -> new Part[]{new Part("M4 8.5h13M7 12.5h13M4 16.5h11", CLOUD, 1.9f)};
			case DRIZZLE -> new Part[]{new Part(WET, CLOUD, 0), new Part("M9.5 18l-.7 1.8M14.5 18l-.7 1.8", RAIN, 1.9f)};
			case RAIN -> new Part[]{new Part(WET, CLOUD, 0), new Part("M8.5 17.5l-1.1 3M12.5 17.5l-1.1 3M16.5 17.5l-1.1 3", RAIN, 1.9f)};
			case SNOW -> new Part[]{new Part(WET, CLOUD, 0), new Part("M8 18.2h.01M12 20.7h.01M16 18.2h.01", SNOW, 3)};
			case STORM -> new Part[]{new Part(WET, CLOUD, 0), new Part("M12.8 15.2h-3l-1.1 4h2.3L10 23l4.8-5.3h-2.7z", SUN, 0)};
		};
	}

	/** Main thread. x, y: the icon's top left corner. */
	static void draw(Canvas canvas, XfSkyModel.Icon icon, float x, float y, float size, Paint paint) {
		Part[] parts = ICONS.computeIfAbsent(icon, XfSkyIcons::parts);
		int save = canvas.save(), alpha = paint.getAlpha();
		canvas.translate(x, y);
		canvas.scale(size / 24, size / 24);
		for (Part p : parts) {
			paint.setColor(p.color);
			paint.setAlpha(alpha);
			paint.setStyle(p.stroke == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
			paint.setStrokeWidth(p.stroke);
			canvas.drawPath(p.path, paint);
		}
		canvas.restoreToCount(save);
	}

	/** One of the filled icons above, for a button. */
	static final class Filled extends Drawable {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final Path path;

		Filled(String data, int color) {
			path = PathParser.createPathFromPathData(data);
			paint.setColor(color);
		}

		@Override
		public void draw(@NonNull Canvas canvas) {
			Rect b = getBounds();
			float s = Math.min(b.width(), b.height()) / 24f;
			int save = canvas.save();
			canvas.translate(b.exactCenterX() - 12 * s, b.exactCenterY() - 12 * s);
			canvas.scale(s, s);
			canvas.drawPath(path, paint);
			canvas.restoreToCount(save);
		}

		@Override
		public void setAlpha(int alpha) {
			paint.setAlpha(alpha);
		}

		@Override
		public void setColorFilter(@Nullable ColorFilter filter) {
			paint.setColorFilter(filter);
		}

		@Override
		public int getOpacity() {
			return PixelFormat.TRANSLUCENT;
		}
	}
}
