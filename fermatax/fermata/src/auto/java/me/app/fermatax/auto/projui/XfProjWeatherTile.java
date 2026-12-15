package me.app.fermatax.auto.projui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.TransitionDrawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Date;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

/**
 * The dashboard's weather card. States: a forecast (with "Updated 14:05" once it is older than one
 * refresh, e.g. after a failed refresh in a tunnel), "needs location access", and "couldn't update"
 * (no forecast at all). It stays visible once it has shown anything, so the dashboard doesn't reflow
 * when a refresh fails.
 * <p>
 * Motion (docs/review/animations.claude.md §4.7): new content crossfades (old out with a 6 dp lift in
 * 120 ms, new in from 8 dp below in 220 ms), the current icon settles from -25° and .7, the tint
 * crossfades in 280 ms. The first appearance animates the bottom row's reflow, only when the dashboard
 * is on screen. The temperature isn't counted up (a setText per frame would be a layout per frame).
 * <p>
 * Two palettes, as the dashboard's (setNight): by day a pale tint of the weather (warm for sun, blue for
 * rain or snow, grey for cloud) on an almost white card with dark text; at night the dark tints, dimmed.
 */
final class XfProjWeatherTile extends FrameLayout {
	private static final String DEG = "°";
	private static final int TINT_NONE = 0, TINT_SUN = 1, TINT_WET = 2, TINT_CLOUD = 3;
	/** The night palette's quieter text (wind and rain, the hours). */
	private static final int NIGHT_DIM = 0xff9aa4b2;
	@Nullable private XfWeather forecast;
	@Nullable private XfWeather.Status status;
	private boolean shownStale;
	private boolean hasContent;
	@Nullable private LinearLayout content, hours;
	private int compactWidth;
	private int tint = TINT_NONE;
	/** Dense: the wide layout's third column (mockup .wide3 .wx): less padding, a smaller icon and temperature. */
	private boolean dense, night;
	@Nullable private ImageView nowIcon;
	@Nullable private TextView nowDegrees;

	XfProjWeatherTile(Context c) {
		super(c);
		setPadding(dp(c, 18), dp(c, 14), dp(c, 18), dp(c, 14));
		setBackground(tintDrawable(TINT_NONE));
		setVisibility(GONE);
	}

	/** Shows a forecast (status READY) or the reason there is none. Main thread. */
	void setForecast(@Nullable XfWeather weather, @NonNull XfWeather.Status status) {
		if (weather == null && status == XfWeather.Status.READY) status = XfWeather.Status.UNAVAILABLE;
		if (status != XfWeather.Status.READY) weather = null;
		boolean stale = weather != null && weather.stale();
		if (content != null && forecast == weather && this.status == status && shownStale == stale) return;
		forecast = weather;
		this.status = status;
		shownStale = stale;

		Context c = getContext();
		boolean first = !hasContent;
		boolean animate = !first && isShown();
		boolean reduced = XfMotion.reduced(c);
		LinearLayout old = content;
		ImageView icon = weather == null ? message(status) : forecast(weather, stale);
		int nextTint = tintOf(weather);

		if (first) {
			if (old != null) removeView(old);
			setBackground(tintDrawable(nextTint));
			tint = nextTint;
			hasContent = true;
			ViewGroup parent = (ViewGroup) getParent();
			if (parent != null && parent.isShown()) {
				if (reduced) {
					setAlpha(0f);
					animate().alpha(1f).setDuration(XfMotion.REDUCED_MS).setInterpolator(XfMotion.STANDARD).start();
				} else {
					// The bottom row reflows around the new card: let ChangeBounds move it (once).
					TransitionManager.beginDelayedTransition(parent,
							new AutoTransition().setDuration(220).setInterpolator(XfMotion.STANDARD));
				}
			}
			setVisibility(VISIBLE);
			return;
		}

		if (nextTint != tint) {
			Drawable to = tintDrawable(nextTint);
			if (animate) {
				TransitionDrawable fade = new TransitionDrawable(new Drawable[]{tintDrawable(tint), to});
				fade.setCrossFadeEnabled(true);
				setBackground(fade);
				fade.startTransition((int) XfMotion.dur(c, 280));
			} else {
				setBackground(to);
			}
			tint = nextTint;
		}
		if (old == null) return;
		if (!animate) {
			old.animate().cancel();
			removeView(old);
			return;
		}
		LinearLayout next = content;
		// Old content out (it may itself be mid-entry: the animation starts from where it is).
		old.animate().cancel();
		old.animate().alpha(0f).translationY(reduced ? 0 : -dp(c, 6)).setStartDelay(0)
				.setDuration(XfMotion.dur(c, 120)).setInterpolator(XfMotion.EMPHASIZED_ACCEL).withLayer()
				.withEndAction(() -> removeView(old)).start();
		// New content in, after the old one has gone.
		next.setAlpha(0f);
		next.setTranslationY(reduced ? 0 : dp(c, 8));
		next.animate().alpha(1f).translationY(0).setStartDelay(XfMotion.delay(c, 120))
				.setDuration(XfMotion.dur(c, 220)).setInterpolator(XfMotion.EMPHASIZED_DECEL).withLayer().start();
		if (icon != null && weather != null && !reduced) {
			// The only rotation in the system, and a small one.
			icon.setRotation(-25f);
			icon.setScaleX(.7f);
			icon.setScaleY(.7f);
			icon.animate().rotation(0f).scaleX(1f).scaleY(1f).setStartDelay(120).setDuration(260)
					.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
		}
	}

	int compactWidth() { return compactWidth; }

	/** It has shown something (a forecast or why there is none): the dashboard may make room for it. */
	boolean hasContent() { return hasContent; }

	/**
	 * The dashboard's palette changed. Night: the dark tints, the whole card through the dashboard's night
	 * filter (brightness .58, saturation .75). Light: the pale tints with dark text. What it shows is built
	 * again in the new colours, at once (no crossfade: the whole screen changes with it).
	 */
	void setNight(boolean night) {
		if (night == this.night) return;
		this.night = night;
		nightFilter(this, night);
		setBackground(tintDrawable(tint));
		LinearLayout old = content;
		XfWeather.Status shown = status;
		if (old == null || shown == null) return;
		old.animate().cancel();
		if (forecast != null) forecast(forecast, shownStale);
		else message(shown);
		removeView(old);
	}

	/** Text and icons on the card; the quieter lines (place, "Updated"); the quietest (wind, hours). */
	private int ink() { return night ? TEXT : LIGHT_TEXT; }

	private int line() { return night ? TEXT : LIGHT_ICON; }

	private int soft() { return night ? MUTED : LIGHT_MUTED; }

	private int dim() { return night ? NIGHT_DIM : LIGHT_MUTED; }

	/** The wide layout's narrower card: 14 / 12 dp padding, a 38 dp icon and 28 sp temperature. */
	void setDense(boolean dense) {
		if (dense == this.dense) return;
		this.dense = dense;
		Context c = getContext();
		setPadding(dp(c, dense ? 14 : 18), dp(c, dense ? 12 : 14), dp(c, dense ? 14 : 18), dp(c, dense ? 12 : 14));
		applyDense();
	}

	private void applyDense() {
		Context c = getContext();
		if (nowIcon != null) {
			ViewGroup.LayoutParams lp = nowIcon.getLayoutParams();
			lp.width = lp.height = dp(c, dense ? 38 : 46);
			nowIcon.setLayoutParams(lp);
		}
		if (nowDegrees != null) nowDegrees.setTextSize(dense ? 28 : T_DISPLAY);
		if (hours != null) hours.setPadding(dp(c, dense ? 0 : 6), dp(c, 10), dp(c, dense ? 0 : 6), 0);
	}

	/** The forecast's content; returns the current-weather icon. */
	private ImageView forecast(XfWeather weather, boolean stale) {
		Context c = getContext();
		LinearLayout body = begin();
		LinearLayout current = row();
		body.addView(current, FULL, WRAP);
		// Mockup .wx: 46 dp icon, 32 sp temperature, 18 sp condition, 12 dp apart.
		ImageView now = icon(current, weather.kind, weather.day, 46);
		// The temperature and condition next to it say the same.
		now.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		TextView temperature = text(c, weather.degrees + DEG, T_DISPLAY, ink());
		temperature.setTypeface(Typeface.DEFAULT_BOLD);
		temperature.setIncludeFontPadding(false);
		temperature.setPadding(dp(c, 12), 0, 0, 0);
		current.addView(temperature, WRAP, WRAP);
		nowIcon = now;
		nowDegrees = temperature;
		TextView condition = text(c, weather.kind.label, 18, ink());
		condition.setSingleLine(true);
		condition.setPadding(dp(c, 12), 0, 0, 0);
		current.addView(condition, WRAP, WRAP);
		if (weather.place != null) {
			// Where the forecast is for, at the row's end: the phone's town, not the car's address.
			TextView place = text(c, weather.place, T_BODY, soft());
			place.setSingleLine(true);
			place.setEllipsize(TextUtils.TruncateAt.END);
			place.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
			place.setPadding(dp(c, 10), 0, 0, 0);
			current.addView(place, new LinearLayout.LayoutParams(0, WRAP, 1));
		}
		TextView feels = text(c, "Feels like " + weather.feelsLike + DEG + " · Today "
				+ range(weather.todayMax, weather.todayMin), 15.5f, ink());
		feels.setSingleLine(true);
		LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(FULL, WRAP);
		fp.topMargin = dp(c, 6);
		body.addView(feels, fp);
		LinearLayout details = row();
		LinearLayout.LayoutParams dp1 = new LinearLayout.LayoutParams(FULL, WRAP);
		dp1.topMargin = dp(c, 1);
		body.addView(details, dp1);
		TextView wind = text(c, "Wind " + weather.windKmh + " km/h · Rain " + weather.precipitation + "%",
				15.5f, dim());
		wind.setSingleLine(true);
		details.addView(wind, new LinearLayout.LayoutParams(0, WRAP, 1));
		if (stale) {
			TextView updated = text(c, "Updated " + DateFormat.getTimeFormat(c).format(new Date(weather.updatedAt)),
					T_EYEBROW, soft());
			updated.setSingleLine(true);
			updated.setPadding(dp(c, 10), 0, 0, 0);
			details.addView(updated, WRAP, WRAP);
		}

		// Mockup .hours: 14 sp hour, 24 dp icon, 15 sp temperature, 3 dp apart.
		hours = row();
		body.addView(hours, FULL, WRAP);
		for (XfWeather.Hour point : weather.hours) {
			LinearLayout col = column(c);
			col.setGravity(Gravity.CENTER_HORIZONTAL);
			hours.addView(col, new LinearLayout.LayoutParams(0, WRAP, 1));
			col.addView(text(c, point.hour, 14, dim()), WRAP, WRAP);
			ImageView hourIcon = icon(col, point.kind, point.day, 24);
			hourIcon.setContentDescription(point.kind.label);
			((LinearLayout.LayoutParams) hourIcon.getLayoutParams()).setMargins(0, dp(c, 3), 0, dp(c, 3));
			col.addView(text(c, point.degrees + DEG, 15, ink()), WRAP, WRAP);
		}

		LinearLayout tomorrow = row();
		tomorrow.setPadding(0, dp(c, 10), 0, 0);
		body.addView(tomorrow, FULL, WRAP);
		icon(tomorrow, weather.tomorrow.kind, true, 24);
		TextView outlook = text(c, "Tomorrow " + range(weather.tomorrow.max, weather.tomorrow.min)
				+ " " + weather.tomorrow.kind.label, 15.5f, ink());
		outlook.setSingleLine(true);
		outlook.setPadding(dp(c, 8), 0, 0, 0);
		tomorrow.addView(outlook);
		applyDense();
		compactWidth = Math.max(dp(c, 240), getPaddingLeft() + dp(c, 24) + getPaddingRight()
				+ (int) Math.ceil(outlook.getPaint().measureText(outlook.getText().toString())));
		return now;
	}

	/** A single 56 dp row saying why there is no forecast. Returns null (no icon to settle). */
	@Nullable
	private ImageView message(XfWeather.Status status) {
		Context c = getContext();
		hours = null;
		nowIcon = null;
		nowDegrees = null;
		LinearLayout body = begin();
		LinearLayout line = row();
		line.setMinimumHeight(dp(c, 56));
		body.addView(line, FULL, WRAP);
		icon(line, XfWeather.Kind.CLOUDY, true, 28, soft()).setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
		String label = status == XfWeather.Status.NO_PERMISSION ? "Weather needs location access"
				: "Weather couldn't update";
		TextView text = text(c, label, T_BODY, soft());
		text.setPadding(dp(c, 12), 0, 0, 0);
		text.setMaxLines(2);
		line.addView(text, new LinearLayout.LayoutParams(0, WRAP, 1));
		compactWidth = getPaddingLeft() + dp(c, 28 + 12 + 8) + getPaddingRight()
				+ (int) Math.ceil(text.getPaint().measureText(label));
		return null;
	}

	private LinearLayout begin() {
		content = column(getContext());
		addView(content, new LayoutParams(FULL, WRAP));
		return content;
	}

	private static String range(long max, long min) {
		return max + DEG + "/" + min + DEG;
	}

	private LinearLayout row() {
		LinearLayout row = new LinearLayout(getContext());
		row.setGravity(Gravity.CENTER_VERTICAL);
		return row;
	}

	private ImageView icon(LinearLayout parent, XfWeather.Kind kind, boolean day, int size) {
		return icon(parent, kind, day, size, line());
	}

	private ImageView icon(LinearLayout parent, XfWeather.Kind kind, boolean day, int size, int color) {
		ImageView image = new ImageView(getContext());
		image.setImageDrawable(new XfWeather.Icon(kind, day, color));
		int px = dp(getContext(), size);
		parent.addView(image, px, px);
		return image;
	}

	private static int tintOf(@Nullable XfWeather w) {
		if (w == null) return TINT_NONE;
		switch (w.kind) {
			case CLEAR: case PARTLY_CLOUDY: return w.day ? TINT_SUN : TINT_CLOUD;
			case DRIZZLE: case RAIN: case SHOWERS: case SNOW: case THUNDER: return TINT_WET;
			default: return TINT_CLOUD;
		}
	}

	/**
	 * The card's tint (prototype .t-sun / .t-snow / .t-cloud), a new instance each time: the dark ones at
	 * night; by day their pale versions fading into the light card, behind its hairline.
	 */
	private Drawable tintDrawable(int tint) {
		int[] colors;
		if (true) { // one look (2026-12-14): the dark tints always, the pale ones below are not used
			switch (tint) {
				case TINT_SUN: colors = new int[]{0xff7a4a14, 0xff2a1f14, CARD}; break;
				case TINT_WET: colors = new int[]{0xff19446d, 0xff15253a, CARD}; break;
				// Mockup .wx: linear-gradient(155deg, #334155, #171c26 85%).
				case TINT_CLOUD: colors = new int[]{0xff334155, 0xff252e3d, 0xff171c26}; break;
				default: colors = new int[]{CARD_HI, CARD}; break;
			}
		} else {
			switch (tint) {
				case TINT_SUN: colors = new int[]{0xffffe9c4, 0xfffff4df, LIGHT_CARD}; break;
				case TINT_WET: colors = new int[]{0xffcfe5fb, 0xffe6f1fc, LIGHT_CARD}; break;
				case TINT_CLOUD: colors = new int[]{0xffdde3ec, 0xffeaeef4, LIGHT_CARD}; break;
				default: colors = new int[]{0xffffffff, LIGHT_CARD}; break;
			}
		}
		GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
		d.setCornerRadius(dp(getContext(), R_CARD));
		return d;
	}

	@Override
	protected void onMeasure(int w, int h) {
		if (hours != null) hours.setVisibility(MeasureSpec.getSize(w) >= dp(getContext(), 300) ? VISIBLE : GONE);
		super.onMeasure(w, h);
	}
}
