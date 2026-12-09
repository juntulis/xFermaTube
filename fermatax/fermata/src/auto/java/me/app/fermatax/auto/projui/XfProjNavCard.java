package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import me.aap.fermata.ui.glass.nav.AutomotiveNavNotificationService;
import me.aap.fermata.ui.glass.nav.NavTurnInfo;
import me.aap.fermata.ui.glass.nav.NavTurnInfo.TurnDirection;

/**
 * The dashboard's navigation card (the prototype's "Waze card", docs/proto/dashboard-ideas.html):
 * the next maneuver of the phone's navigation app (Waze, Maps…), as its notification tells it.
 * Top: a blue turn tile with a drawn arrow, the distance big, the street on one line and the app's
 * name; bottom: the arrival time with the time left, and a hint that a tap opens the app beside.
 * Gone without active navigation, or when the app hasn't updated it for {@link #STALE_MS} (a
 * notification left behind). A tap opens the navigation app on the side.
 * <p>
 * Nothing it shows is logged (instructions name streets).
 */
public final class XfProjNavCard extends LinearLayout implements AutomotiveNavNotificationService.NavListener {
	static final long STALE_MS = 120_000;
	static final String DEFAULT_NAV_APP = "com.waze";
	// The prototype's colours.
	static final int TILE_HI = 0xff5ad8ff, TILE_LO = 0xff1a8ad8, CARD_TOP = 0xff0f3550, CARD_BOTTOM = 0xff121a26;
	static final int CYAN_EDGE = 0x2633ccff, STREET = 0xffcfe3f5, CLOCK = 0xff7fdcff, ETA_REST = 0xff9fb3cc;
	static final int BESIDE_BG = 0x1f4f8dff, BESIDE_EDGE = 0x444f8dff, BESIDE_TEXT = 0xffa9c6ff;
	/** "18 min", "1 h 5 min", "1 hr 30 mins", "18 minutes": the time left in the app's text. */
	private static final Pattern LEFT = Pattern.compile(
			"(?i)\\b(\\d+\\s*(?:h|hrs?|hours?)\\b(?:\\s*\\d+\\s*min(?:ute)?s?\\b)?|\\d+\\s*min(?:ute)?s?\\b)");
	private final XfProjHost host;
	private final Arrow arrow;
	private final TextView distance, street, app, eta;
	private final LinearLayout appTag, etaRow;
	@Nullable private NavTurnInfo info;
	private final Runnable staleCheck = this::refresh;

	public XfProjNavCard(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		setOrientation(VERTICAL);
		setVisibility(GONE);
		setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
		setBackground(background(c));
		setFocusable(true);
		setClickable(true);
		pressable(this, R_CARD);
		setOnClickListener(v -> open());

		// Top: turn tile, distance and street, the app's name.
		LinearLayout top = new LinearLayout(c);
		top.setGravity(Gravity.CENTER_VERTICAL);
		addView(top, FULL, WRAP);

		FrameLayout tile = new FrameLayout(c);
		tile.setBackground(gradient(c, 17, TILE_HI, TILE_LO));
		tile.setElevation(dp(c, 6));
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			tile.setOutlineAmbientShadowColor(0x551a8ad8);
			tile.setOutlineSpotShadowColor(0x551a8ad8);
		}
		arrow = new Arrow(c);
		FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(dp(c, 38), dp(c, 38), Gravity.CENTER);
		tile.addView(arrow, alp);
		LayoutParams tlp = new LayoutParams(dp(c, 62), dp(c, 62));
		tlp.rightMargin = dp(c, 14);
		top.addView(tile, tlp);

		LinearLayout labels = column(c);
		top.addView(labels, new LayoutParams(0, WRAP, 1));
		distance = text(c, "", 30, TEXT);
		distance.setTypeface(Typeface.DEFAULT_BOLD);
		distance.setSingleLine(true);
		distance.setIncludeFontPadding(false);
		labels.addView(distance, FULL, WRAP);
		street = text(c, "", T_BODY, STREET);
		street.setSingleLine(true);
		LayoutParams slp = new LayoutParams(FULL, WRAP);
		slp.topMargin = dp(c, 2);
		labels.addView(street, slp);

		app = text(c, "", 12, BLUE_SOFT);
		app.setTypeface(Typeface.DEFAULT_BOLD);
		app.setLetterSpacing(.1f);
		app.setSingleLine(true);
		appTag = new LinearLayout(c);
		appTag.setGravity(Gravity.CENTER_VERTICAL);
		View dot = new View(c);
		dot.setBackground(shape(c, BLUE, 4, 0));
		LayoutParams dlp = new LayoutParams(dp(c, 7), dp(c, 7));
		dlp.rightMargin = dp(c, 7);
		appTag.addView(dot, dlp);
		appTag.addView(app, WRAP, WRAP);
		LayoutParams alp2 = new LayoutParams(WRAP, WRAP);
		alp2.gravity = Gravity.TOP;
		alp2.leftMargin = dp(c, 12);
		top.addView(appTag, alp2);

		// Fills a card taller than its content (the prototype's space-between).
		addView(new View(c), new LayoutParams(FULL, dp(c, 12), 1));

		// Bottom: arrival time · time left, and the "opens beside" hint.
		LinearLayout bottom = new LinearLayout(c);
		bottom.setGravity(Gravity.CENTER_VERTICAL);
		addView(bottom, FULL, WRAP);

		etaRow = new LinearLayout(c);
		etaRow.setGravity(Gravity.CENTER_VERTICAL);
		Glyph clock = new Glyph(c, CLOCK, 1.9f);
		clock.path.addCircle(12, 12, 8.5f, Path.Direction.CW);
		clock.path.moveTo(12, 7.5f);
		clock.path.lineTo(12, 12);
		clock.path.lineTo(15, 14);
		LayoutParams clp = new LayoutParams(dp(c, 20), dp(c, 20));
		clp.rightMargin = dp(c, 8);
		etaRow.addView(clock, clp);
		eta = text(c, "", T_BODY, TEXT);
		eta.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
		eta.setSingleLine(true);
		etaRow.addView(eta, WRAP, WRAP);
		bottom.addView(etaRow, new LayoutParams(0, WRAP, 1));

		LinearLayout beside = new LinearLayout(c);
		beside.setGravity(Gravity.CENTER_VERTICAL);
		beside.setPadding(dp(c, 12), 0, dp(c, 12), 0);
		beside.setBackground(shape(c, BESIDE_BG, 15, BESIDE_EDGE));
		Glyph split = new Glyph(c, BESIDE_TEXT, 1.9f);
		split.path.addRoundRect(3, 5, 21, 19, 2.5f, 2.5f, Path.Direction.CW);
		split.path.moveTo(12, 5);
		split.path.lineTo(12, 19);
		split.path.moveTo(14.5f, 8.5f);
		split.path.lineTo(18.5f, 8.5f);
		split.path.moveTo(14.5f, 12);
		split.path.lineTo(18.5f, 12);
		LayoutParams splp = new LayoutParams(dp(c, 17), dp(c, 17));
		splp.rightMargin = dp(c, 7);
		beside.addView(split, splp);
		TextView hint = text(c, "Tap · opens beside", 13, BESIDE_TEXT);
		hint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
		hint.setSingleLine(true);
		beside.addView(hint, WRAP, WRAP);
		LayoutParams blp = new LayoutParams(WRAP, dp(c, 30));
		blp.leftMargin = dp(c, 12);
		bottom.addView(beside, blp);
	}

	/** The prototype's card: a cyan glow top-left over a deep blue to card fade, a faint cyan edge. */
	private static Drawable background(Context c) {
		GradientDrawable fade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{CARD_TOP, 0xff11273d, CARD_BOTTOM, CARD_BOTTOM});
		fade.setCornerRadius(dp(c, R_CARD));
		GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
				new int[]{CYAN_EDGE, 0x0033ccff});
		glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
		glow.setGradientCenter(0, 0);
		glow.setGradientRadius(dp(c, 280));
		glow.setCornerRadius(dp(c, R_CARD));
		return new LayerDrawable(new Drawable[]{fade, glow, shape(c, 0, R_CARD, CYAN_EDGE)});
	}

	/** Shows the navigation app's latest maneuver again (also re-checks staleness). Main thread. */
	public void refresh() {
		bind(AutomotiveNavNotificationService.getCurrentInfo());
	}

	@Override
	public void onNavTurnUpdated(@NonNull NavTurnInfo info) {
		bind(info);
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		// Calls back at once with the current maneuver.
		AutomotiveNavNotificationService.registerListener(this);
	}

	@Override
	protected void onDetachedFromWindow() {
		AutomotiveNavNotificationService.unregisterListener(this);
		removeCallbacks(staleCheck);
		super.onDetachedFromWindow();
	}

	/** Active navigation, updated within {@link #STALE_MS} of now. */
	static boolean showable(@Nullable NavTurnInfo i, long now) {
		if (i == null || !i.isActive()) return false;
		long age = now - i.getTimestamp();
		return age < STALE_MS && (!i.getDistanceText().isEmpty() || !i.getInstruction().isEmpty()
				|| !i.getEta().isEmpty());
	}

	/** The instruction without the distance it may start with (the big line shows that). */
	static String street(String dist, String what) {
		if (dist.isEmpty() || !what.regionMatches(true, 0, dist, 0, dist.length())) return what.trim();
		return what.substring(dist.length()).replaceFirst("^[\\s,·:\\-–—]+", "").trim();
	}

	/** The time left ("18 min") in the app's text, or "" (also when it's just the arrival time again). */
	static String timeLeft(String text, String eta) {
		Matcher m = LEFT.matcher(text);
		if (!m.find()) return "";
		String left = m.group(1).trim();
		return left.equals(eta) ? "" : left;
	}

	/** The app's name on the tag: WAZE, MAPS or the installed app's label; "" if unknown. */
	static String appName(Context c, String pkg) {
		if (pkg.isEmpty()) return "";
		if (pkg.equals("com.waze")) return "WAZE";
		if (pkg.equals("com.google.android.apps.maps")) return "MAPS";
		App a = installed(c, pkg);
		return (a == null || a.label == null) ? "" : a.label.toString().toUpperCase(Locale.ROOT);
	}

	private void bind(@Nullable NavTurnInfo i) {
		info = i;
		removeCallbacks(staleCheck);
		long now = System.currentTimeMillis();
		if (!showable(i, now)) {
			setVisibility(GONE);
			return;
		}
		arrow.setDirection(i.getDirection());
		String dist = i.getDistanceText();
		String what = street(dist, i.getInstruction());
		// No distance: the instruction takes the big line.
		distance.setText(dist.isEmpty() ? what : dist);
		street.setText(dist.isEmpty() ? "" : what);
		street.setVisibility(dist.isEmpty() || what.isEmpty() ? GONE : VISIBLE);
		String name = appName(getContext(), i.getPackageName());
		app.setText(name);
		appTag.setVisibility(name.isEmpty() ? GONE : VISIBLE);
		String at = i.getEta();
		String left = timeLeft(i.getRemainingInfo(), at);
		SpannableStringBuilder s = new SpannableStringBuilder(at);
		if (!left.isEmpty()) {
			int from = s.length();
			s.append(at.isEmpty() ? left : " · " + left);
			s.setSpan(new ForegroundColorSpan(ETA_REST), from, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
			s.setSpan(new TypefaceSpan("sans-serif"), from, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
		}
		eta.setText(s);
		etaRow.setVisibility(s.length() == 0 ? INVISIBLE : VISIBLE);
		setContentDescription("Navigation: " + (dist.isEmpty() ? what : dist + ", " + what)
				+ (at.isEmpty() ? "" : ", arrival " + at));
		setVisibility(VISIBLE);
		// Hide by itself once nothing new came for STALE_MS.
		postDelayed(staleCheck, Math.max(1000, i.getTimestamp() + STALE_MS - now + 50));
	}

	private void open() {
		NavTurnInfo i = info;
		String pkg = (i == null || i.getPackageName().isEmpty()) ? DEFAULT_NAV_APP : i.getPackageName();
		host.openSideApp(pkg, XfProjHost.SIDE_DEFAULT);
	}

	@Nullable
	NavTurnInfo shownInfo() {
		return getVisibility() == VISIBLE ? info : null;
	}

	TurnDirection shownDirection() {
		return arrow.direction;
	}

	CharSequence shownText() {
		return distance.getText() + "|" + (street.getVisibility() == VISIBLE ? street.getText() : "") + "|"
				+ (appTag.getVisibility() == VISIBLE ? app.getText() : "") + "|" + eta.getText();
	}

	/** Round strokes on a 24-unit grid (the prototype's icons), scaled to the view. */
	static class Glyph extends View {
		final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		final Path path = new Path();

		Glyph(Context c, int color, float stroke) {
			super(c);
			paint.setColor(color);
			paint.setStyle(Paint.Style.STROKE);
			paint.setStrokeWidth(stroke);
			paint.setStrokeCap(Paint.Cap.ROUND);
			paint.setStrokeJoin(Paint.Join.ROUND);
			setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		}

		@Override
		protected void onDraw(Canvas canvas) {
			int w = getWidth() - getPaddingLeft() - getPaddingRight();
			int h = getHeight() - getPaddingTop() - getPaddingBottom();
			if (w <= 0 || h <= 0) return;
			float size = Math.min(w, h);
			int save = canvas.save();
			canvas.translate(getPaddingLeft() + (w - size) / 2f, getPaddingTop() + (h - size) / 2f);
			canvas.scale(size / 24f, size / 24f);
			canvas.drawPath(path, paint);
			canvas.restoreToCount(save);
		}
	}

	/** The maneuver arrow (the prototype's turn icon, stroke 2.6): white; left = mirrored right. */
	static final class Arrow extends Glyph {
		private final Matrix matrix = new Matrix();
		TurnDirection direction = TurnDirection.STRAIGHT;

		Arrow(Context c) {
			super(c, 0xffffffff, 2.6f);
			setDirection(TurnDirection.STRAIGHT);
		}

		void setDirection(@Nullable TurnDirection d) {
			if (d == null) d = TurnDirection.STRAIGHT;
			if (d == direction && !path.isEmpty()) return;
			direction = d;
			path.reset();
			build(path, d);
			if (mirrored(d)) {
				matrix.setScale(-1, 1, 12, 12);
				path.transform(matrix);
			}
			invalidate();
		}

		static boolean mirrored(TurnDirection d) {
			return d == TurnDirection.TURN_LEFT || d == TurnDirection.SLIGHT_LEFT || d == TurnDirection.SHARP_LEFT;
		}

		/** The right-hand form of each maneuver (left ones are mirrored); heads are the prototype's 4-unit chevrons. */
		static void build(Path p, TurnDirection d) {
			switch (d) {
				case TURN_LEFT:
				case TURN_RIGHT:
					// The prototype's i-turn: M7 21v-6.5A5.5 5.5 0 0 1 12.5 9H19, M15 5l4 4-4 4.
					p.moveTo(7, 21);
					p.lineTo(7, 14.5f);
					p.arcTo(7, 9, 18, 20, 180, 90, false);
					p.lineTo(19, 9);
					head(p, 15, 5, 19, 9, 15, 13);
					break;
				case SLIGHT_LEFT:
				case SLIGHT_RIGHT:
					p.moveTo(9, 21);
					p.lineTo(9, 14);
					p.lineTo(17, 6);
					head(p, 11.5f, 6, 17, 6, 17, 11.5f);
					break;
				case SHARP_LEFT:
				case SHARP_RIGHT:
					p.moveTo(8, 21);
					p.lineTo(8, 6);
					p.lineTo(17, 15);
					head(p, 17, 9.5f, 17, 15, 11.5f, 15);
					break;
				case U_TURN:
					// Up on the right, round the top, down on the left (right-hand traffic).
					p.moveTo(16, 21);
					p.lineTo(16, 10);
					p.arcTo(8, 6, 16, 14, 0, -180, false);
					p.lineTo(8, 17);
					head(p, 4, 13, 8, 17, 12, 13);
					break;
				case ROUNDABOUT:
					p.addCircle(12, 11, 4.5f, Path.Direction.CW);
					p.moveTo(12, 21);
					p.lineTo(12, 15.5f);
					p.moveTo(15.2f, 7.8f);
					p.lineTo(19, 4);
					head(p, 14.5f, 4, 19, 4, 19, 8.5f);
					break;
				case DESTINATION:
					// A flag on a pole.
					p.moveTo(6, 21);
					p.lineTo(6, 3);
					p.moveTo(6, 4);
					p.lineTo(18, 4);
					p.lineTo(15, 8);
					p.lineTo(18, 12);
					p.lineTo(6, 12);
					break;
				case STRAIGHT:
				default:
					p.moveTo(12, 21);
					p.lineTo(12, 4);
					head(p, 8, 8, 12, 4, 16, 8);
					break;
			}
		}

		private static void head(Path p, float x1, float y1, float x2, float y2, float x3, float y3) {
			p.moveTo(x1, y1);
			p.lineTo(x2, y2);
			p.lineTo(x3, y3);
		}
	}
}
