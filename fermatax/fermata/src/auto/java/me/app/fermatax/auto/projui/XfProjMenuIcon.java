package me.app.fermatax.auto.projui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** Projection glyphs on a shared 24-unit grid. */
final class XfProjMenuIcon extends Drawable {
	private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path path = new Path();

	XfProjMenuIcon(String id) {
		this(id, XfProjDashboardViews.TEXT);
	}

	XfProjMenuIcon(String id, int color) {
		paint.setColor(color);
		paint.setStyle(Paint.Style.STROKE);
		paint.setStrokeWidth(2);
		paint.setStrokeCap(Paint.Cap.ROUND);
		paint.setStrokeJoin(Paint.Join.ROUND);
		switch (id) {
			case "equalizer":
				paint.setStrokeWidth(3);
				line(5, 14, 5, 20);
				line(12, 4, 12, 20);
				line(19, 9, 19, 20);
				break;
			case "split":
				path.addRoundRect(2, 4, 22, 20, 3, 3, Path.Direction.CW);
				line(12, 4, 12, 20);
				break;
			case "play":
				paint.setStyle(Paint.Style.FILL);
				line(7, 4, 20, 12, 7, 20);
				path.close();
				break;
			case "edit":
				line(4, 20, 9, 19, 21, 7, 17, 3, 5, 15);
				path.close();
				line(14, 6, 18, 10);
				break;
			case "plus":
				line(12, 5, 12, 19);
				line(5, 12, 19, 12);
				break;
			case "back":
				line(20, 12, 4, 12, 11, 5);
				line(4, 12, 11, 19);
				break;
			case "menu":
				line(4, 6, 20, 6);
				line(4, 12, 20, 12);
				line(4, 18, 14, 18);
				break;
			case "arrow":
				// The rail's Back: a lighter arrow, centred on the grid.
				line(19, 12, 5, 12);
				line(11, 6, 5, 12, 11, 18);
				break;
			case "dashboard":
				line(2, 11, 12, 3, 22, 11);
				line(5, 9, 5, 21, 10, 21, 10, 15, 14, 15, 14, 21, 19, 21, 19, 9);
				break;
			case "youtube":
				path.addRoundRect(2, 5, 22, 19, 4, 4, Path.Direction.CW);
				line(10, 9, 15, 12, 10, 15);
				path.close();
				break;
			case "web":
				path.addCircle(12, 12, 9, Path.Direction.CW);
				path.addOval(8, 3, 16, 21, Path.Direction.CW);
				line(3, 12, 21, 12);
				break;
			case "files":
				line(3, 6, 9, 6, 11, 8, 21, 8, 21, 19, 3, 19);
				path.close();
				break;
			case "history":
				path.addCircle(12, 12, 9, Path.Direction.CW);
				line(12, 6, 12, 12, 16, 14);
				break;
			case "bookmarks":
				line(5, 3, 19, 3, 19, 21, 12, 16, 5, 21);
				path.close();
				break;
			case "phone":
				line(4, 3, 8, 3, 10, 8, 8, 10);
				path.quadTo(10, 14, 14, 16);
				path.lineTo(16, 13);
				path.lineTo(21, 16);
				path.lineTo(20, 21);
				path.cubicTo(11, 22, 2, 12, 3, 5);
				path.close();
				break;
			case "sync":
				path.addCircle(12, 14, 7.5f, Path.Direction.CW);
				line(9, 2, 15, 2);
				line(12, 2, 12, 6);
				line(12, 14, 15, 10);
				break;
			case "gear": {
				// Eight teeth around a hub: reads as "settings" at a glance.
				for (int i = 0; i < 8; i++) {
					double a = Math.toRadians(i * 45);
					float[] pts = {
							gx(7.2f, a - Math.toRadians(17)), gy(7.2f, a - Math.toRadians(17)),
							gx(9.6f, a - Math.toRadians(10)), gy(9.6f, a - Math.toRadians(10)),
							gx(9.6f, a + Math.toRadians(10)), gy(9.6f, a + Math.toRadians(10)),
							gx(7.2f, a + Math.toRadians(17)), gy(7.2f, a + Math.toRadians(17))};
					if (i == 0) path.moveTo(pts[0], pts[1]);
					else path.lineTo(pts[0], pts[1]);
					for (int k = 2; k < pts.length; k += 2) path.lineTo(pts[k], pts[k + 1]);
				}
				path.close();
				path.addCircle(12, 12, 3.2f, Path.Direction.CW);
				break;
			}
			case "settings":
				line(3, 7, 12, 7);
				line(18, 7, 21, 7);
				line(3, 17, 6, 17);
				line(12, 17, 21, 17);
				path.addCircle(15, 7, 3, Path.Direction.CW);
				path.addCircle(9, 17, 3, Path.Direction.CW);
				break;
			default: throw new IllegalArgumentException("Unknown control menu icon");
		}
	}

	private static float gx(float r, double a) {
		return (float) (12 + r * Math.cos(a));
	}

	private static float gy(float r, double a) {
		return (float) (12 + r * Math.sin(a));
	}

	private void line(float... points) {
		path.moveTo(points[0], points[1]);
		for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
	}

	@Override
	public void draw(Canvas canvas) {
		Rect b = getBounds();
		int save = canvas.save();
		canvas.translate(b.left, b.top);
		canvas.scale(b.width() / 24f, b.height() / 24f);
		canvas.drawPath(path, paint);
		canvas.restoreToCount(save);
	}

	@Override
	public void setAlpha(int alpha) {
		paint.setAlpha(alpha);
		invalidateSelf();
	}

	@Override
	public void setColorFilter(ColorFilter filter) {
		paint.setColorFilter(filter);
		invalidateSelf();
	}

	@Override
	public int getOpacity() {
		return PixelFormat.TRANSLUCENT;
	}
}
