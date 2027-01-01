package me.app.fermatax.auto.projui;

import androidx.annotation.Nullable;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What the dashboard's sky shows and says: where the sun and the moon stand, what the forecast makes of the
 * next ten hours, and the words, the hours and the sun's way on top of it. Arithmetic only: {@link XfSkyGl}
 * draws the picture from the {@link XfSkyFrame} filled here.
 * Times are minutes of the forecast place's local time since its first midnight (1500 is 01:00 of the second
 * day). Lengths are design px: a picture 720 high with the horizon at y {@link #HZ}.
 */
final class XfSkyModel {
	static final int DAY = 1440, SPAN = 600;
	static final float HZ = 432;
	/** Px a degree of the sun's height; the day's highest sun stands at most PEAK above the horizon (Paris in December). */
	private static final double DEGREE = 11.2, PEAK = 206;
	/** Without a forecast: a clear sky. */
	private static final Hour NONE = new Hour(0, Double.NaN, .04, .25);

	/** One hour of the forecast: WMO weather code, degrees, cloud cover 0..1, wind 0..1 (45 km/h). */
	record Hour(int code, double temp, double cloud, double wind) {}

	/** Where the ten hours stand: width of the picture, x of now, x of the last hour, narrow = beside another app. */
	record Geo(float w, float left, float end, boolean narrow) {
		/** Px a minute. */
		float px() {
			return (end - left) / SPAN;
		}
	}

	enum Icon { SUN, MOON, PART_SUN, PART_MOON, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, STORM }

	record Words(String big, String small) {}

	/** Words on the sky: their middle time and x, the y of their top; wet = about rain, snow or a storm. */
	record Mark(double t, float x, float y, String big, String small, boolean wet) {}

	record Tick(double t, float x, boolean label) {}

	/** Hours that fall wet one after another: on = already now, open = goes on past the picture. */
	private record Run(double a, double b, Kind kind, boolean on, boolean open) {}

	// The wet ones last, the stronger the later: a run is named after its strongest hour.
	private enum Kind {
		CLEAR("Clear"), PARTLY("Partly cloudy"), CLOUDY("Cloudy"), FOG("Fog"),
		DRIZZLE("Drizzle"), RAIN("Rain"), SNOW("Snow"), STORM("Storm");

		final String word;

		Kind(String word) { this.word = word; }

		static Kind of(int c) {
			if (c == 0) return CLEAR;
			if (c < 3) return PARTLY;
			if (c == 3) return CLOUDY;
			if (c < 50) return FOG;
			if (c < 60) return DRIZZLE;
			if (c < 70 || (c > 79 && c < 83)) return RAIN;
			if (c < 80 || c == 85 || c == 86) return SNOW;
			return STORM;
		}
	}

	/** Minutes since dayStartMs. */
	final double now;
	/** Minutes of the day (0..1440); NaN when the sun does not rise or set that day or the place is not known. */
	final double rise, set;
	private final Hour[] hours;
	private final List<Run> runs;
	private final long dayStartMs;
	private final boolean h24;
	/** The sun: latitude and declination (radians), noon (minutes of the day), px a degree; the moon's phase. */
	private final double lat, dec, noon, degree, phase;
	private final double sinA, cosA;
	/** Sunrise and sunset around noon (may leave 0..1440); turns = the sun does rise and set that day. */
	private final double up, down;
	private final boolean turns;

	/**
	 * hours: index 0 starts at dayStartMs (local midnight); empty = no forecast (a clear sky by the sun only).
	 * lat, lon may be NaN: the sun is then drawn by the clock's offset, but its times are not told.
	 */
	XfSkyModel(List<Hour> hours, double lat, double lon, int utcOffsetMin, long dayStartMs, long nowMs, boolean h24) {
		this.hours = hours.toArray(new Hour[0]);
		this.dayStartMs = dayStartMs;
		this.h24 = h24;
		now = (nowMs - dayStartMs) / 60_000d;

		boolean placed = Math.abs(lat) <= 90 && Math.abs(lon) <= 180;
		this.lat = Math.toRadians(placed ? lat : 48);
		int n = LocalDate.ofEpochDay(Math.floorDiv(nowMs + utcOffsetMin * 60_000L, DAY * 60_000L)).getDayOfYear();
		double b = 2 * Math.PI * (n - 81) / 364;
		double eot = 9.87 * Math.sin(2 * b) - 7.53 * Math.cos(b) - 1.5 * Math.sin(b);
		dec = Math.toRadians(-23.44) * Math.cos(2 * Math.PI * (n + 10) / 365.25);
		noon = mod(720 + utcOffsetMin - (placed ? lon : utcOffsetMin / 4d) * 4 - eot);
		sinA = Math.sin(this.lat) * Math.sin(dec);
		cosA = Math.cos(this.lat) * Math.cos(dec);
		double days = (nowMs / 864e5 + 2440587.5 - 2451550.1) / 29.530588;
		phase = days - Math.floor(days);

		double top = alt(noon);
		degree = Math.min(DEGREE, PEAK / Math.max(1, top));
		turns = top > 0 && alt(noon - DAY / 2d) <= 0;
		up = turns ? horizon(-1) : noon - DAY / 2d;
		down = turns ? horizon(1) : noon + DAY / 2d;
		rise = turns && placed ? mod(up) : Double.NaN;
		set = turns && placed ? mod(down) : Double.NaN;
		runs = runs();
	}

	/** The first whole minute from noon with the sun down. */
	private double horizon(int step) {
		double m = noon;
		for (int i = 0; i < DAY / 2 && alt(m) > 0; i++) m += step;
		return Math.round(m);
	}

	/** There is a forecast. */
	boolean known() {
		return hours.length > 0;
	}

	/** The sun's height, degrees. */
	double alt(double m) {
		double s = sinA + cosA * Math.cos(Math.toRadians((m - noon) * .25));
		return Math.toDegrees(Math.asin(clamp(s, -1, 1))) + .6;
	}

	boolean day(double m) {
		return alt(m) > 0;
	}

	private Hour at(double t) {
		return hours.length == 0 ? NONE : hours[(int) clamp(Math.floor(t / 60), 0, hours.length - 1)];
	}

	/**
	 * Cloud cover: a number of the full hour, so on its way from one hour's to the next in between, as the degrees
	 * are. While it rains or snows the cloud of that hour stays.
	 */
	private double cloud(double t) {
		Hour a = at(t);
		double v = lerp(a.cloud, at(t + 60).cloud, t / 60 - Math.floor(t / 60));
		return wet(t) ? Math.max(v, a.cloud) : v;
	}

	/** How much of it is fog, 0..1; on its way between the hours as well. */
	private double fog(double t) {
		return lerp(kind(t) == Kind.FOG ? 1 : 0, kind(t + 60) == Kind.FOG ? 1 : 0, t / 60 - Math.floor(t / 60));
	}

	private Kind kind(double t) {
		return Kind.of(at(t).code);
	}

	private boolean wet(double t) {
		return at(t).code > 50;
	}

	/** Without a forecast only the sun or the moon. */
	Icon icon(double t) {
		return switch (kind(t)) {
			case CLEAR -> day(t) ? Icon.SUN : Icon.MOON;
			case PARTLY -> day(t) ? Icon.PART_SUN : Icon.PART_MOON;
			case CLOUDY -> Icon.CLOUDY;
			case FOG -> Icon.FOG;
			case DRIZZLE -> Icon.DRIZZLE;
			case RAIN -> Icon.RAIN;
			case SNOW -> Icon.SNOW;
			case STORM -> Icon.STORM;
		};
	}

	/** "−3°"; empty without a forecast. */
	String temp(double t) {
		if (!known()) return "";
		int i = (int) clamp(Math.floor(t / 60), 0, Math.max(0, hours.length - 2)), j = Math.min(i + 1, hours.length - 1);
		double v = lerp(hours[i].temp, hours[j].temp, clamp(t / 60 - i, 0, 1));
		if (Double.isNaN(v)) return "";
		long r = Math.round(v);
		return (r < 0 ? "\u2212" + -r : String.valueOf(r)) + "\u00b0";
	}

	/** "Clear", "Partly cloudy", ...; empty without a forecast. */
	String word(double t) {
		return known() ? kind(t).word : "";
	}

	/** "07:05" or "7:05 AM". */
	String hm(double m) {
		int all = (int) Math.floor(mod(m)), h = all / 60, min = all % 60;
		return h24 ? String.format(Locale.ROOT, "%02d:%02d", h, min)
				: String.format(Locale.ROOT, "%d:%02d %s", h12(h), min, half(h));
	}

	/** The nearest hour: "16" or "4 PM". */
	String hh(double m) {
		int h = hourOf(m);
		return h24 ? String.valueOf(h) : h12(h) + " " + half(h);
	}

	/** "16–19", "4–7 PM" or "11 AM–2 PM". */
	private String hours(double a, double b) {
		int h = hourOf(a);
		return (!h24 && half(h).equals(half(hourOf(b))) ? String.valueOf(h12(h)) : hh(a)) + "\u2013" + hh(b);
	}

	private static int hourOf(double m) {
		return (int) Math.floorMod(Math.round(m / 60), 24L);
	}

	private static int h12(int h) {
		return h % 12 == 0 ? 12 : h % 12;
	}

	private static String half(int h) {
		return h < 12 ? "AM" : "PM";
	}

	private List<Run> runs() {
		List<Run> out = new ArrayList<>();
		double from = 0, end = now + SPAN + 60;
		Kind worst = null;
		for (double h = Math.floor(now / 60) * 60; ; h += 60) {
			if (h < end && wet(h)) {
				Kind k = kind(h);
				if (worst == null) from = h;
				if (worst == null || k.compareTo(worst) > 0) worst = k;
			} else if (worst != null) {
				out.add(new Run(from, h, worst, from <= now, h > now + SPAN));
				worst = null;
			}
			if (h >= end) return out;
		}
	}

	/** film: "video ends 16:12" or null, joined to the small line with " · ". */
	Words headline(@Nullable String film) {
		if (!known()) return new Words(hm(now), film == null ? "" : film);
		boolean day = day(now);
		String word = word(now), temp = temp(now);
		// Null where the sun stays up or down all day, or when we don't know the place.
		String sun = Double.isNaN(rise) ? null : day ? "Sunset " + hm(set) : "Sunrise " + hm(rise);
		Run cur = null, next = null;
		for (Run r : runs) {
			if (r.on) cur = r;
			else if (next == null) next = r;
		}
		String big, small;
		if (cur != null) {
			big = cur.kind.word + (cur.open ? " for hours" : " until " + hm(cur.b));
			small = sun != null ? sun : temp;
		} else if (next != null) {
			boolean named = next.kind == Kind.SNOW || next.kind == Kind.STORM;
			big = (named ? next.kind.word + " from " : "Dry until ") + hm(next.a);
			small = sun != null ? sun : join(", ", word, temp);
		} else if (kind(now) == Kind.FOG) {
			double e = now;
			while (e < now + SPAN && kind(e) == Kind.FOG) e = Math.floor(e / 60) * 60 + 60;
			big = e < now + SPAN ? "Fog until " + hm(e) : "Fog for hours";
			small = sun != null ? sun : temp;
		} else if (sun != null) {
			big = day ? "Light until " + hm(set) : "Light from " + hm(rise);
			small = join(", ", word, temp);
		} else {
			big = word;
			small = temp;
		}
		return new Words(big, join(" \u00b7 ", small, film));
	}

	/** What the finger's moment is like: "16:40", "Low sun, rain, 3°". */
	Words probe(double t) {
		double a = alt(t);
		String light = a > 5 ? "Daylight" : a > 0 ? "Low sun" : a > -7 ? (sinceNoon(t) < 0 ? "Dawn" : "Dusk") : "Night";
		return new Words(hm(t), join(", ", light, word(t).toLowerCase(Locale.ROOT), temp(t)));
	}

	private static String join(String sep, String... parts) {
		StringBuilder b = new StringBuilder();
		for (String p : parts) {
			if (p == null || p.isEmpty()) continue;
			if (b.length() > 0) b.append(sep);
			b.append(p);
		}
		return b.toString();
	}

	float x(Geo g, double t) {
		return (float) (g.left + (t - now) * g.px());
	}

	/** Kept within the ten hours. */
	double timeAt(Geo g, float x) {
		return clamp(now + (x - g.left) / g.px(), now, now + SPAN);
	}

	/**
	 * Sunset, sunrise and the wet hours, as far as there is room for their words.
	 * arrive: when the "You arrive" chip stands on the sky, NaN = there is none. headEnd: where the headline's words end.
	 */
	List<Mark> marks(Geo g, float headEnd, double arrive) {
		List<Mark> out = new ArrayList<>();
		if (!known()) return out;
		float chip = x(g, arrive);
		if (!Double.isNaN(rise)) {
			sunMark(out, g, next(set), "Sunset", chip);
			sunMark(out, g, next(rise), "Sunrise", chip);
		}
		for (Run r : runs) {
			float a = Math.max(x(g, r.a), g.left), b = Math.min(x(g, r.b), g.end + 30);
			if (b - a < 120) continue;
			float x = (a + b) / 2;
			if (!h24) x = Math.min(x, g.w - 130); // "11 AM–2 PM" is wide
			// Beside the headline there is room high in the cloud, under it only lower down.
			boolean low = x - (h24 ? 95 : 130) < headEnd;
			if (low ? !free(out, x, 0) || onChip(x, chip) : !free(out, x, 142)) continue;
			String big = r.on && r.open ? "All along" : r.on ? "until " + hh(r.b) : r.open ? "from " + hh(r.a) : hours(r.a, r.b);
			out.add(new Mark(now + (x - g.left) / g.px(), x, low ? 250 : 142, big, r.kind.word, true));
		}
		return out;
	}

	private void sunMark(List<Mark> out, Geo g, double t, String name, float chip) {
		float x = x(g, t);
		if (t > now + SPAN || x >= g.end - 20 || x <= g.left + 112 || onChip(x, chip) || !free(out, x, 0)) return;
		if (!h24 && x > g.w - 90) return;
		out.add(new Mark(t, x, 258, hm(t), name, false));
	}

	/** No words near x in the row that starts at y (0 = in any row). */
	private boolean free(List<Mark> marks, float x, float y) {
		for (Mark m : marks) if ((y == 0 || m.y == y) && Math.abs(m.x - x) <= (h24 ? 150 : 250)) return false;
		return true;
	}

	/** chip is NaN when there is none: never on it. */
	private boolean onChip(float x, float chip) {
		int half = h24 ? 70 : 95;
		return x + half > chip - 26 && x - half < chip + (h24 ? 250 : 300);
	}

	/** Every full hour; every other one has room for its icon and temperature, once clear of "Now". */
	List<Tick> ticks(Geo g) {
		List<Tick> out = new ArrayList<>();
		float room = (g.narrow ? 252 : 240) + (h24 ? 0 : 40), end = g.end - (g.narrow ? 66 : 20);
		double first = Double.NaN;
		for (double h = Math.ceil((now + 1) / 60) * 60; h <= now + SPAN; h += 60) {
			float x = x(g, h);
			if (Double.isNaN(first) && x - g.left > room) first = h;
			out.add(new Tick(h, x, (h - first) % 120 == 0 && x < end));
		}
		return out;
	}

	/** The sun's way until it sets (or from the coming sunrise): pieces of x, y, x, y ..., broken by rain and fog. */
	List<float[]> path(Geo g) {
		List<float[]> out = new ArrayList<>();
		double a, b = now + SPAN;
		if (day(now)) {
			a = now + 18;
			// Sunset is a rounded minute: the last seconds of light still belong to it, not to tomorrow's.
			if (turns) b = Math.min(b, from(down, now - 1) - 11);
		} else {
			double r = next(up);
			if (!turns || r > b) return out;
			a = r + 12;
			b = Math.min(b, r + down - up - 11);
		}
		float[] piece = new float[2 * (SPAN / 6 + 1)];
		int n = 0;
		for (double t = a; t <= b; t += 6) {
			if (wet(t) || kind(t) == Kind.FOG) {
				if (n > 2) out.add(Arrays.copyOf(piece, n));
				n = 0;
				continue;
			}
			piece[n++] = x(g, t);
			piece[n++] = (float) y(g, Math.max(0, alt(t)));
		}
		if (n > 2) out.add(Arrays.copyOf(piece, n));
		return out;
	}

	/** Where the sun stands at this height. */
	private double y(Geo g, double alt) {
		return HZ - 15 - alt * degree * (g.narrow ? .75 : 1);
	}

	/** What the forecast makes of the picture; eases from one to the next. */
	static final class Look {
		private final long dayStartMs;
		/** Now; when the moon stands in the sky and how visible it is; from when to when lightning may stand. */
		private final double t0, moonAt, moon, storm0, storm1;
		/** As in {@link XfSkyFrame#wx}, 0..1. */
		private final float[] tex;
		private final byte[] wx;

		private Look(long dayStartMs, double t0, double moonAt, double moon, double storm0, double storm1, float[] tex) {
			this.dayStartMs = dayStartMs;
			this.t0 = t0;
			this.moonAt = moonAt;
			this.moon = moon;
			this.storm0 = storm0;
			this.storm1 = storm1;
			this.tex = tex;
			wx = new byte[tex.length];
			for (int i = 0; i < wx.length; i++) wx[i] = (byte) Math.round(clamp(tex[i], 0, 1) * 255);
		}

		/** k: 0 = from .. 1 = to, already eased. The result is in to's minutes. */
		static Look mix(Look from, Look to, float k) {
			if (k >= 1) return to;
			// A new forecast may begin a day later: the same moment then has another number of minutes.
			double shift = (from.dayStartMs - to.dayStartMs) / 60_000d;
			float[] tex = new float[to.tex.length];
			for (int i = 0; i < tex.length; i++) tex[i] = from.tex[i] + (to.tex[i] - from.tex[i]) * k;
			return new Look(to.dayStartMs, lerp(from.t0 + shift, to.t0, k), lerp(from.moonAt + shift, to.moonAt, k),
					lerp(from.moon, to.moon, k), lerp(from.storm0 + shift, to.storm0, k),
					lerp(from.storm1 + shift, to.storm1, k), tex);
		}
	}

	Look look() {
		final int n = XfSkyFrame.N;
		float[] tex = new float[n * 8];
		double[] s = new double[7];
		double ground = 0;
		for (int i = 0; i < n; i++) {
			double t = now - 60 + 840 * (i + .5) / n, sum = 0;
			Arrays.fill(s, 0);
			// Softened over an hour or so: weather has no hard edges. Clouds and fog come and go slower than rain.
			for (int j = -4; j <= 4; j++) {
				Hour o = at(Math.max(0, t + j * 9));
				Kind k = Kind.of(o.code);
				double w = Math.exp(-j * j / 6d), slow = Math.max(0, t + j * 20);
				sum += w;
				s[0] += w * cloud(slow);
				if (o.code > 50) s[1] += w;
				if (k == Kind.SNOW) s[2] += w;
				s[3] += w * fog(slow);
				if (k == Kind.STORM) s[4] += w;
				s[5] += w * o.wind;
				s[6] += w * force(o.code);
			}
			for (int j = 0; j < s.length; j++) s[j] /= sum;
			ground = clamp(ground + s[2] * .16 - (at(Math.max(0, t)).temp > 2 ? .03 : 0), 0, 1);
			// Snow or rain, and how strong: of the wet part only, so they don't fade at its edges.
			double wet = s[1] == 0 ? 1 : Math.max(.05, s[1]);
			int row0 = i * 4, row1 = (n + i) * 4;
			tex[row0] = (float) s[0];
			tex[row0 + 1] = (float) s[1];
			tex[row0 + 2] = (float) Math.min(1, s[2] / wet);
			tex[row0 + 3] = (float) s[3];
			tex[row1] = (float) s[4];
			tex[row1 + 1] = (float) s[5];
			tex[row1 + 2] = (float) Math.min(1, s[6] / wet);
			tex[row1 + 3] = (float) ground;
		}

		// The moon stands at a dark dry hour: near 23:00, at night soon after now.
		double tod = mod(now), want = tod > 1320 || tod < 360 ? now + 95 : now - tod + 1380;
		double moonAt = Double.NaN, best = Double.MAX_VALUE;
		for (double t = now + 66; t <= now + SPAN - 46; t += 6) {
			if (Math.abs(t - want) >= best || alt(t) > -7 || wet(t) || wet(t - 34) || wet(t + 34)) continue;
			best = Math.abs(t - want);
			moonAt = t;
		}
		boolean moon = !Double.isNaN(moonAt);

		double storm0 = now, storm1 = now;
		boolean storm = false;
		for (double h = Math.floor(now / 60) * 60; h < now + SPAN; h += 60) {
			if (kind(h) != Kind.STORM) continue;
			if (!storm) storm0 = Math.max(now, h) + 24;
			storm1 = Math.min(now + SPAN, h + 60) - 24;
			storm = true;
		}
		return new Look(dayStartMs, now, moon ? moonAt : now + SPAN + 200, moon ? 1 : 0, storm0, storm1, tex);
	}

	/**
	 * Everything of f except f.head and f.labels. k: 1 the whole day .. 0 one moment; probe: the finger's time,
	 * NaN = none. Called for every frame of a moving finger: allocates nothing.
	 */
	void fill(XfSkyFrame f, Geo g, Look look, float k, double probe) {
		double n = look.t0, m = Double.isNaN(probe) ? n : probe, a = alt(m), px = g.px(), w = g.w;
		f.t0 = (float) n;
		f.k = k;
		f.p = (float) m;
		f.px = (float) px;
		f.ww = g.w;
		f.left = g.left;
		f.phase = (float) phase;
		f.lat = (float) lat;
		f.sol[0] = (float) dec;
		f.sol[1] = (float) noon;

		// The whole day: the sun stands at now, at night at the coming noon.
		double st = alt(n) > -1.5 ? n : from(noon, n), stAlt = st == m ? a : alt(st), stX = g.left + (st - n) * px;
		double stSeen = st <= n + SPAN ? clamp((stAlt + 1.5) / 2, 0, 1) : 0;
		// One moment: it crosses the picture from sunrise to sunset.
		double one = sinceNoon(m), oneX = 150 + (w - 300) * clamp((noon + one - up) / (down - up), -.1, 1.1);
		double glow = Math.exp(-Math.pow((a + 1.2) / 5.2, 2));
		f.sun[0] = (float) lerp(oneX, stX, k);
		f.sun[1] = (float) lerp(y(g, a), y(g, stAlt), k);
		f.sun[2] = (float) lerp(clamp((a + .5) / 3, 0, 1), stSeen, k);

		f.moon[0] = (float) lerp(w * .70, g.left + (look.moonAt - n) * px, k);
		f.moon[1] = (float) (g.narrow ? 262 : lerp(214, 228, k));
		f.moon[2] = (float) lerp(wet(m) ? 0 : clamp((-5 - a) / 7, 0, 1), look.moon, k);

		double riseX = turns ? g.left + (from(up, n - 240) - n) * px : oneX;
		double setX = turns ? g.left + (from(down, n - 240) - n) * px : oneX;
		f.gl[0] = (float) lerp(oneX, riseX, k);
		f.gl[1] = (float) lerp(one < 0 ? glow : 0, turns ? edge(riseX, w) : 0, k);
		f.gl[2] = (float) lerp(oneX, setX, k);
		f.gl[3] = (float) lerp(one >= 0 ? glow : 0, turns ? edge(setX, w) : 0, k);

		f.stx[0] = (float) lerp(w * .32, g.left + (look.storm0 - n) * px, k);
		f.stx[1] = (float) lerp(w * .86, g.left + (look.storm1 - n) * px, k);
		System.arraycopy(look.wx, 0, f.wx, 0, f.wx.length);
	}

	/** A sunrise or sunset a little outside the picture still lights its edge. */
	private static double edge(double x, double w) {
		return clamp((w + 430 - x) / 160, 0, 1) * clamp((x + 430) / 160, 0, 1);
	}

	/** Minutes from the sun's noon, -720..720. */
	private double sinceNoon(double t) {
		return mod(t - noon + DAY / 2d) - DAY / 2d;
	}

	/** The first time from t on that has these minutes of the day. */
	private static double from(double m, double t) {
		return m + Math.ceil((t - m) / DAY) * DAY;
	}

	private double next(double m) {
		return from(m, now);
	}

	/**
	 * Sky colours by the sun's height (the shader's pal()): {zenith, horizon} ARGB, for the picture before the
	 * first GL frame.
	 */
	static int[] colors(double alt) {
		double[] zen = {.014, .024, .068}, hor = {.046, .076, .160};
		blend(zen, hor, step(-15, -7, alt), .036, .064, .180, .140, .165, .335);
		blend(zen, hor, step(-8, -.5, alt), .070, .135, .330, .320, .345, .530);
		blend(zen, hor, step(-1, 5, alt), .065, .215, .460, .410, .605, .750);
		blend(zen, hor, step(4, 14, alt), .065, .270, .560, .430, .690, .865);
		return new int[]{argb(zen), argb(hor)};
	}

	private static void blend(double[] zen, double[] hor, double k, double... to) {
		for (int i = 0; i < 3; i++) {
			zen[i] = lerp(zen[i], to[i], k);
			hor[i] = lerp(hor[i], to[i + 3], k);
		}
	}

	private static int argb(double[] c) {
		return 0xff000000 | (int) Math.round(c[0] * 255) << 16 | (int) Math.round(c[1] * 255) << 8
				| (int) Math.round(c[2] * 255);
	}

	/** The cloud cover a weather code stands for, when the forecast has no number of its own. */
	static double cover(int code) {
		return switch (code) {
			case 0 -> .04;
			case 1 -> .22;
			case 2 -> .48;
			case 3 -> .88;
			case 45, 48 -> .45;
			default -> .92;
		};
	}

	/** How hard it falls, 0..1. */
	private static double force(int code) {
		return switch (code) {
			case 51 -> .10;
			case 53 -> .18;
			case 55 -> .28;
			case 56 -> .15;
			case 57 -> .25;
			case 61 -> .35;
			case 63 -> .60;
			case 65 -> 1;
			case 66 -> .4;
			case 67 -> .8;
			case 71 -> .30;
			case 73 -> .60;
			case 75 -> 1;
			case 77 -> .3;
			case 80 -> .40;
			case 81 -> .65;
			case 82 -> 1;
			case 85 -> .4;
			case 86 -> .9;
			case 95 -> .80;
			case 96 -> .95;
			case 99 -> 1;
			default -> 0;
		};
	}

	private static double mod(double m) {
		return m - Math.floor(m / DAY) * DAY;
	}

	private static double clamp(double v, double min, double max) {
		return Math.max(min, Math.min(max, v));
	}

	private static double lerp(double a, double b, double k) {
		return a + (b - a) * k;
	}

	private static double step(double a, double b, double v) {
		double k = clamp((v - a) / (b - a), 0, 1);
		return k * k * (3 - 2 * k);
	}
}
