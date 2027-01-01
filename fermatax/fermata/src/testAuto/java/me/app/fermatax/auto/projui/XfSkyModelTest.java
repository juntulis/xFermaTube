package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import me.app.fermatax.auto.projui.XfSkyModel.Geo;
import me.app.fermatax.auto.projui.XfSkyModel.Hour;
import me.app.fermatax.auto.projui.XfSkyModel.Icon;
import me.app.fermatax.auto.projui.XfSkyModel.Look;
import me.app.fermatax.auto.projui.XfSkyModel.Mark;
import me.app.fermatax.auto.projui.XfSkyModel.Tick;
import me.app.fermatax.auto.projui.XfSkyModel.Words;

public class XfSkyModelTest {
	private static final Geo FULL = new Geo(1602, 138, 1554, false), NARROW = new Geo(1069, 138, 1040, true);
	private static final LocalDate WINTER = LocalDate.of(2026, 12, 23), SUMMER = LocalDate.of(2026, 6, 21);
	private static final double NONE = Double.NaN;

	/** 48 hours of one weather, 3 degrees; then pairs of hour, code. */
	private static List<Hour> hours(int code, int... changes) {
		List<Hour> out = new ArrayList<>();
		for (int i = 0; i < 48; i++) out.add(new Hour(code, 3, XfSkyModel.cover(code), .25));
		for (int i = 0; i < changes.length; i += 2) {
			int c = changes[i + 1];
			out.set(changes[i], new Hour(c, 3, XfSkyModel.cover(c), .25));
		}
		return out;
	}

	private static XfSkyModel at(LocalDate day, double lat, double lon, int offset, double now, List<Hour> hours, boolean h24) {
		long start = day.toEpochDay() * 86_400_000L - offset * 60_000L;
		return new XfSkyModel(hours, lat, lon, offset, start, start + Math.round(now * 60_000), h24);
	}

	private static XfSkyModel paris(int hour, int minute, List<Hour> hours) {
		return at(WINTER, 48.86, 2.35, 60, hour * 60 + minute, hours, true);
	}

	private static XfSkyFrame frame(XfSkyModel m, Geo g, float k, double probe) {
		XfSkyFrame f = new XfSkyFrame();
		m.fill(f, g, m.look(), k, probe);
		return f;
	}

	private static void words(String big, String small, Words w) {
		assertEquals(big, w.big());
		assertEquals(small, w.small());
	}

	/** Real times; the model is a few minutes off. */
	private static void sunTimes(int rise, int set, XfSkyModel m) {
		assertEquals(rise, m.rise, 5);
		assertEquals(set, m.set, 5);
	}

	@Test
	public void theSunRisesAndSetsWhereThePhoneIs() {
		List<Hour> clear = hours(0);
		sunTimes(8 * 60 + 43, 16 * 60 + 57, paris(12, 0, clear));
		sunTimes(5 * 60 + 47, 21 * 60 + 58, at(SUMMER, 48.86, 2.35, 120, 720, clear, true)); // Paris
		sunTimes(8 * 60 + 40, 15 * 60 + 54, at(WINTER, 54.69, 25.28, 120, 720, clear, true)); // Vilnius
		sunTimes(5 * 60 + 43, 20 * 60 + 5, at(WINTER, -33.87, 151.21, 660, 720, clear, true)); // Sydney
		// Clocks far from the sun's: Kiritimati is at 157 W with the clock of 210 E.
		XfSkyModel far = at(WINTER, 1.87, -157.4, 840, 720, clear, true);
		assertTrue(far.rise > 6 * 60 && far.rise < 7 * 60);
		assertTrue(far.set > 18 * 60 && far.set < 19 * 60);
		assertEquals(18, paris(12, 0, clear).alt(770), .5);
		assertTrue(paris(12, 0, clear).day(720));
		assertFalse(paris(12, 0, clear).day(1200));
	}

	@Test
	public void theHeadlineSaysWhatComesNext() {
		words("Light until 16:57", "Clear, 3°", paris(13, 30, hours(0)).headline(null));
		words("Light until 16:57", "Clear, 3° · video ends 16:12", paris(13, 30, hours(0)).headline("video ends 16:12"));
		words("Light from 08:45", "Partly cloudy, 3°", paris(22, 0, hours(2)).headline(null));
		words("Dry until 18:00", "Sunset 16:57", paris(13, 30, hours(3, 18, 61, 19, 61)).headline(null));
		words("Dry until 18:00", "Sunset 16:57", paris(13, 30, hours(3, 18, 53)).headline(null));
		words("Snow from 18:00", "Sunset 16:57", paris(13, 30, hours(3, 18, 73)).headline(null));
		words("Storm from 03:00", "Sunrise 08:45", paris(22, 0, hours(3, 27, 95)).headline(null));
		words("Rain until 15:00", "Sunset 16:57 · video ends 14:00",
				paris(13, 30, hours(3, 13, 61, 14, 63)).headline("video ends 14:00"));
		words("Rain for hours", "Sunset 16:57", paris(13, 30, hours(65)).headline(null));
		words("Fog until 16:00", "Sunset 16:57", paris(13, 30, hours(0, 13, 45, 14, 45, 15, 48)).headline(null));
		words("Fog for hours", "Sunset 16:57", paris(13, 30, hours(45)).headline(null));
		// The strongest hour names the whole wet stretch.
		words("Storm until 17:00", "Sunset 16:57", paris(13, 30, hours(3, 13, 51, 14, 73, 15, 95, 16, 61)).headline(null));
	}

	@Test
	public void theFingerReadsOneMoment() {
		XfSkyModel m = paris(13, 30, hours(2, 16, 61, 18, 0));
		words("14:00", "Daylight, partly cloudy, 3°", m.probe(14 * 60));
		words("16:40", "Low sun, rain, 3°", m.probe(16 * 60 + 40));
		words("17:20", "Dusk, partly cloudy, 3°", m.probe(17 * 60 + 20));
		words("23:05", "Night, partly cloudy, 3°", m.probe(23 * 60 + 5));
		words("08:20", "Dawn, partly cloudy, 3°", m.probe(32 * 60 + 20));
		assertEquals(13 * 60 + 30, m.timeAt(FULL, 0), .001);
		assertEquals(23 * 60 + 30, m.timeAt(FULL, 1600), .001);
		assertEquals(18 * 60, m.timeAt(FULL, m.x(FULL, 18 * 60)), .001);
	}

	@Test
	public void iconsAndDegrees() {
		XfSkyModel m = paris(13, 30, hours(0, 15, 2, 16, 3, 17, 45, 18, 55, 19, 82, 20, 86, 21, 99, 26, 1));
		Icon[] want = {Icon.SUN, Icon.PART_SUN, Icon.CLOUDY, Icon.FOG, Icon.DRIZZLE, Icon.RAIN, Icon.SNOW, Icon.STORM, Icon.MOON};
		for (int i = 0; i < want.length; i++) assertEquals(want[i], m.icon((14 + i) * 60));
		assertEquals(Icon.PART_MOON, m.icon(26 * 60));
		assertEquals("Drizzle", m.word(18 * 60));

		List<Hour> cold = new ArrayList<>();
		for (int i = 0; i < 24; i++) cold.add(new Hour(0, 12 - i, .04, .25));
		m = paris(13, 30, cold);
		assertEquals("−2°", m.temp(14 * 60));
		assertEquals("0°", m.temp(12 * 60 + 10));
		assertEquals("−11°", m.temp(23 * 60));
		assertEquals("−11°", m.temp(40 * 60)); // past the end: the last hour known
		assertEquals("5°", paris(13, 30, Collections.singletonList(new Hour(0, 5, 0, 0))).temp(14 * 60));
	}

	/** About how wide the mark's words are at 42 and 28 px. */
	private static float width(Mark m) {
		return Math.max(width(m.big()), width(m.small()) * 28 / 42);
	}

	private static float width(String words) {
		float w = 0;
		for (char c : words.toCharArray()) w += " itl:".indexOf(c) >= 0 ? 13 : "AMP".indexOf(c) >= 0 ? 32 : 25;
		return w;
	}

	@Test
	public void wordsOnTheSkyDoNotOverlap() {
		int[] codes = {0, 3, 45, 53, 63, 73, 95};
		Random random = new Random(5);
		int wet = 0, sun = 0;
		for (int i = 0; i < 6000; i++) {
			List<Hour> hours = new ArrayList<>();
			int stretch = 1 + random.nextInt(5), code = 0;
			for (int h = 0; h < 48; h++) {
				if (h % stretch == 0) code = codes[random.nextInt(codes.length)];
				hours.add(new Hour(code, 0, 0, 0));
			}
			Geo g = random.nextBoolean() ? FULL : NARROW;
			// Far north the summer's sunset and sunrise are close together.
			XfSkyModel m = at(random.nextBoolean() ? SUMMER : WINTER, 45 + random.nextInt(24), 2.35, 60,
					random.nextInt(1620), hours, random.nextBoolean());
			float head = 300 + random.nextInt(700);
			double arrive = random.nextBoolean() ? NONE : m.now + random.nextInt(300);
			List<Mark> marks = m.marks(g, head, arrive);
			for (int a = 0; a < marks.size(); a++) {
				Mark p = marks.get(a);
				if (p.wet()) wet++;
				else sun++;
				assertEquals(p.x(), m.x(g, p.t()), .01);
				assertTrue(p.t() >= m.now && p.t() <= m.now + XfSkyModel.SPAN);
				assertTrue(p.y() > 200 || p.x() - width(p) / 2 >= head - 1);
				if (!Double.isNaN(arrive) && p.y() > 200) {
					float chip = m.x(g, arrive) - 26;
					assertTrue(p.x() + 70 <= chip || p.x() - 70 >= chip + 270);
				}
				for (int b = 0; b < a; b++) {
					Mark q = marks.get(b);
					if (Math.abs(p.y() - q.y()) >= 84) continue;
					assertTrue(p + " " + q, Math.abs(p.x() - q.x()) >= (width(p) + width(q)) / 2);
				}
			}
		}
		assertTrue(wet > 2000 && sun > 500);
	}

	@Test
	public void theWetHoursAreNamed() {
		List<Hour> rain = hours(2, 18, 61, 19, 63, 20, 61);
		List<Mark> marks = paris(13, 30, rain).marks(FULL, 760, NONE);
		assertEquals(2, marks.size());
		assertEquals("16:57", marks.get(0).big());
		assertEquals("Sunset", marks.get(0).small());
		assertFalse(marks.get(0).wet());
		Mark wet = marks.get(1);
		assertEquals("18–21", wet.big());
		assertEquals("Rain", wet.small());
		assertEquals(142, wet.y(), 0);
		assertEquals(19.5 * 60, wet.t(), .01);
		// A long headline leaves room only under it.
		assertEquals(250, paris(13, 30, rain).marks(FULL, 960, NONE).get(1).y(), 0);
		// The "You arrive" chip stands over the sunset.
		marks = paris(16, 10, hours(2)).marks(FULL, 760, 16 * 60 + 50);
		assertTrue(marks.isEmpty());

		assertEquals("until 16", paris(13, 30, hours(2, 13, 61, 14, 61, 15, 61)).marks(FULL, 300, NONE).get(1).big());
		assertEquals("from 20", paris(13, 30, hours(73, 13, 2, 14, 2, 15, 2, 16, 2, 17, 2, 18, 2, 19, 2))
				.marks(FULL, 300, NONE).get(1).big());
		assertEquals("All along", paris(13, 30, hours(61)).marks(FULL, 300, NONE).get(1).big());
	}

	@Test
	public void everyOtherHourHasRoomForItsWeather() {
		for (int n = 0; n < 1620; n += 7) {
			for (Geo g : new Geo[]{FULL, NARROW}) {
				List<Tick> ticks = at(WINTER, 48.86, 2.35, 60, n, hours(0), true).ticks(g);
				assertTrue(ticks.size() == 10 || ticks.size() == 9);
				Tick before = null;
				for (Tick t : ticks) {
					assertEquals(0, t.t() % 60, 0);
					if (!t.label()) continue;
					assertTrue(t.x() > g.left() + 240 && t.x() < g.end());
					if (before != null) assertEquals(120, t.t() - before.t(), 0);
					before = t;
				}
				assertTrue(before != null);
			}
		}
	}

	@Test
	public void theSunsWayEndsAtSunsetAndStopsForRain() {
		List<float[]> path = paris(13, 30, hours(0)).path(FULL);
		assertEquals(1, path.size());
		float[] p = path.get(0);
		assertEquals(paris(13, 30, hours(0)).x(FULL, 13 * 60 + 48), p[0], .01);
		assertTrue(p[p.length - 2] < paris(13, 30, hours(0)).x(FULL, 16 * 60 + 57));
		assertTrue(p[1] < p[p.length - 1] && p[p.length - 1] <= XfSkyModel.HZ - 15);
		assertEquals(2, paris(13, 30, hours(0, 15, 61)).path(FULL).size());
		assertTrue(paris(13, 30, hours(45)).path(FULL).isEmpty());
		assertTrue(paris(17, 30, hours(0)).path(FULL).isEmpty()); // the next sunrise is too far
		assertEquals(1, paris(24 + 1, 0, hours(0)).path(FULL).size());
		// The last seconds of light are not tomorrow's.
		for (double n = 1015; n < 1019; n += .05) {
			assertTrue(at(WINTER, 48.86, 2.35, 60, n, hours(0), true).path(FULL).isEmpty());
		}
	}

	@Test
	public void aForecastFromBeforeMidnightGivesTheSamePicture() {
		Random random = new Random(3);
		int[] codes = {0, 2, 3, 45, 61, 73, 95};
		for (int i = 0; i < 300; i++) {
			List<Hour> old = new ArrayList<>(), fresh = new ArrayList<>();
			for (int h = 0; h < 72; h++) {
				Hour x = new Hour(codes[random.nextInt(codes.length)], random.nextDouble() * 20 - 8, random.nextDouble(), .3);
				if (h < 48) old.add(x);
				if (h >= 24) fresh.add(x);
			}
			double n = random.nextInt(180);
			double lat = 40 + random.nextInt(30);
			LocalDate day = random.nextBoolean() ? WINTER : SUMMER;
			XfSkyModel a = at(day.minusDays(1), lat, 2.35, 60, n + 1440, old, true), b = at(day, lat, 2.35, 60, n, fresh, true);
			assertEquals(b.headline("x"), a.headline("x"));
			assertEquals(b.rise, a.rise, 0);
			List<Mark> ma = a.marks(FULL, 700, NONE), mb = b.marks(FULL, 700, NONE);
			assertEquals(mb.size(), ma.size());
			for (int j = 0; j < ma.size(); j++) {
				assertEquals(mb.get(j).big(), ma.get(j).big());
				assertEquals(mb.get(j).x(), ma.get(j).x(), .01);
			}
			assertEquals(b.path(FULL).size(), a.path(FULL).size());
			for (float k : new float[]{1, 0, .5f}) {
				XfSkyFrame fa = frame(a, FULL, k, n + 1440 + 200), fb = frame(b, FULL, k, n + 200);
				assertEquals(fb.t0 + 1440, fa.t0, .001);
				assertEquals(fb.p + 1440, fa.p, .001);
				assertArrayEquals(fb.sun, fa.sun, .01f);
				assertArrayEquals(fb.moon, fa.moon, .01f);
				assertArrayEquals(fb.gl, fa.gl, .01f);
				assertArrayEquals(fb.stx, fa.stx, .01f);
				// Only the old forecast still knows the hours before midnight.
				if (n >= 140) assertArrayEquals(fb.wx, fa.wx);
			}

			// The eased way from the old forecast to the new one doesn't run through the whole day.
			XfSkyFrame f = new XfSkyFrame();
			b.fill(f, FULL, Look.mix(a.look(), b.look(), .3f), 1, NONE);
			assertEquals(n, f.t0, .001);
		}
	}

	@Test
	public void twelveHourClock() {
		XfSkyModel m = at(WINTER, 48.86, 2.35, 60, 13 * 60 + 30, hours(2, 18, 61, 19, 63, 20, 61), false);
		words("Dry until 6:00 PM", "Sunset 4:57 PM", m.headline(null));
		assertEquals("12:05 AM", m.hm(1445));
		assertEquals("7:05 AM", m.hm(425));
		assertEquals("12 PM", m.hh(720));
		assertEquals("12 AM", m.hh(1440));
		assertEquals("6–9 PM", m.marks(FULL, 760, NONE).get(1).big());
		m = at(WINTER, 48.86, 2.35, 60, 7 * 60 + 30, hours(2, 11, 61, 12, 63, 13, 61), false);
		assertEquals("4:57 PM", m.marks(FULL, 300, NONE).get(0).big());
		assertEquals("11 AM–2 PM", m.marks(FULL, 300, NONE).get(2).big());
		XfSkyModel h24 = at(WINTER, 48.86, 2.35, 60, 430, hours(0), true), h12 = at(WINTER, 48.86, 2.35, 60, 430, hours(0), false);
		assertTrue(firstLabel(h24.ticks(FULL)) > 138 + 240);
		assertTrue(firstLabel(h12.ticks(FULL)) > 138 + 280);
		assertEquals("07:05", h24.hm(425));
		assertEquals("16", h24.hh(16 * 60));
	}

	private static float firstLabel(List<Tick> ticks) {
		for (Tick t : ticks) if (t.label()) return t.x();
		throw new AssertionError();
	}

	@Test
	public void polarNightAndDayHaveNoSunset() {
		List<Hour> clear = hours(0);
		for (double lat : new double[]{78.2, 90, -90, -78.2}) {
			for (LocalDate day : new LocalDate[]{WINTER, SUMMER}) {
				boolean light = lat > 0 == (day == SUMMER);
				for (int n = 0; n < 1440; n += 60) {
					XfSkyModel m = at(day, lat, 15.6, 60, n, clear, true);
					assertTrue(Double.isNaN(m.rise) && Double.isNaN(m.set));
					assertEquals(light, m.day(m.now));
					words("Clear", "3° · x", m.headline("x"));
					assertTrue(m.marks(FULL, 700, NONE).isEmpty());
					assertEquals(light ? 1 : 0, m.path(FULL).size());
					check(m, FULL);
				}
			}
		}
		XfSkyModel m = at(WINTER, 78.2, 15.6, 60, 720, hours(3, 14, 61), true);
		words("Dry until 14:00", "Cloudy, 3°", m.headline(null));
		words("Rain until 13:00", "3°", at(WINTER, 78.2, 15.6, 60, 720, hours(3, 12, 61), true).headline(null));
	}

	@Test
	public void withoutAForecastOnlyTheSunAndTheClock() {
		XfSkyModel m = paris(13, 30, Collections.emptyList());
		assertFalse(m.known());
		words("13:30", "", m.headline(null));
		words("13:30", "video ends 16:12", m.headline("video ends 16:12"));
		words("14:00", "Daylight", m.probe(840));
		assertEquals("", m.temp(840));
		assertEquals("", m.word(840));
		assertEquals(Icon.SUN, m.icon(840));
		assertTrue(m.marks(FULL, 700, NONE).isEmpty());
		assertEquals(10, m.ticks(FULL).size());
		check(m, FULL);
		assertEquals(1, frame(m, FULL, 1, NONE).sun[2], 0);
	}

	@Test
	public void anUnknownPlaceTellsNoSunTimes() {
		XfSkyModel m = at(WINTER, NONE, NONE, 60, 810, hours(0), true);
		assertTrue(Double.isNaN(m.rise) && Double.isNaN(m.set));
		words("Clear", "3°", m.headline(null));
		words("Dry until 18:00", "Clear, 3°", at(WINTER, NONE, NONE, 60, 810, hours(0, 18, 61), true).headline(null));
		assertTrue(m.marks(FULL, 300, NONE).isEmpty());
		assertTrue(m.day(810));
		assertFalse(m.day(1320));
		assertEquals(1, frame(m, FULL, 1, NONE).sun[2], 0);
		check(m, FULL);
	}

	/** Every number is a number, every visibility 0..1, and a sun one sees is in the picture. */
	private static void check(XfSkyModel m, Geo g) {
		XfSkyFrame f = new XfSkyFrame();
		f.head = 5;
		f.labels[0] = 6;
		Look look = m.look();
		for (double probe : new double[]{NONE, m.now, m.now + 200, m.now + XfSkyModel.SPAN}) {
			for (float k : new float[]{1, .6f, 0}) {
				m.fill(f, g, look, k, probe);
				for (float[] part : new float[][]{f.sun, f.moon, f.gl, f.stx, f.sol, {f.t0, f.k, f.p, f.px, f.phase, f.lat}}) {
					for (float v : part) assertTrue(Float.isFinite(v));
				}
				for (float v : new float[]{f.sun[2], f.moon[2], f.gl[1], f.gl[3], f.phase}) assertTrue(v >= 0 && v <= 1);
				if (f.sun[2] > 0) assertTrue("sun at " + f.sun[1], f.sun[1] >= 205);
				// Between the whole day and one moment of the night it may pass behind the land.
				if (f.sun[2] > 0 && (k == 0 || k == 1)) assertTrue("sun at " + f.sun[1], f.sun[1] <= XfSkyModel.HZ + 2);
				if (k == 0) assertTrue(f.sun[0] >= 0 && f.sun[0] <= g.w());
			}
		}
		assertEquals(5, f.head, 0);
		assertEquals(6, f.labels[0], 0);
		assertEquals(g.w(), f.ww, 0);
		assertEquals(g.left(), f.left, 0);
	}

	@Test
	public void thePictureStaysInBoundsEverywhere() {
		Random random = new Random(9);
		int[] codes = {0, 1, 2, 3, 45, 55, 65, 75, 86, 99, 100, -1};
		for (int i = 0; i < 3000; i++) {
			List<Hour> hours = new ArrayList<>();
			for (int h = random.nextInt(48); h >= 0; h--) {
				hours.add(new Hour(codes[random.nextInt(codes.length)], random.nextInt(50) - 20, random.nextDouble(), random.nextDouble()));
			}
			XfSkyModel m = at(LocalDate.of(2027, 1, 1).plusDays(random.nextInt(365)), random.nextInt(181) - 90,
					random.nextInt(361) - 180, random.nextInt(27) * 60 - 720, random.nextInt(3200) - 60, hours, random.nextBoolean());
			Geo g = random.nextBoolean() ? FULL : NARROW;
			check(m, g);
			assertFalse(m.headline(null).big().isEmpty());
			m.marks(g, 700, NONE);
			for (float[] p : m.path(g)) for (int j = 1; j < p.length; j += 2) assertTrue(p[j] >= 205 && p[j] <= XfSkyModel.HZ);
		}
	}

	@Test
	public void theLookEasesFromOneForecastToTheNext() {
		XfSkyModel dry = paris(13, 30, hours(0)), wet = paris(13, 30, hours(75));
		Look a = dry.look(), b = wet.look();
		assertSame(b, Look.mix(a, b, 1));
		XfSkyFrame from = new XfSkyFrame(), half = new XfSkyFrame(), to = new XfSkyFrame();
		wet.fill(from, FULL, Look.mix(a, b, 0), 1, NONE);
		wet.fill(half, FULL, Look.mix(a, b, .5f), 1, NONE);
		wet.fill(to, FULL, b, 1, NONE);
		assertArrayEquals(frame(dry, FULL, 1, NONE).wx, from.wx);
		for (int i = 0; i < to.wx.length; i++) {
			assertEquals(((from.wx[i] & 255) + (to.wx[i] & 255)) / 2f, half.wx[i] & 255, 1);
		}
		int last = (XfSkyFrame.N - 1) * 4, row = XfSkyFrame.N * 4;
		assertEquals(255, to.wx[last + 1] & 255); // wet
		assertEquals(255, to.wx[last + 2] & 255); // and all of it snow
		assertEquals(255, to.wx[row + last + 2] & 255); // as strong as it gets
		assertTrue((to.wx[row + last + 3] & 255) > (to.wx[row + 3] & 255) || (to.wx[row + 3] & 255) > 0); // it stays on the ground
		assertEquals(0, from.wx[last + 1]);
	}

	/** The most one column of the picture (13 minutes) differs from the next, 0..255. */
	private static int steepest(XfSkyFrame f, int channel) {
		int most = 0;
		for (int i = 1; i < XfSkyFrame.N; i++) {
			most = Math.max(most, Math.abs((f.wx[i * 4 + channel] & 255) - (f.wx[i * 4 - 4 + channel] & 255)));
		}
		return most;
	}

	private static int cloudAt(XfSkyFrame f, XfSkyModel m, double t) {
		return f.wx[(int) ((t - m.now + 60) / 840 * XfSkyFrame.N) * 4] & 255;
	}

	/** Clear at 21, overcast from 22 on: a wall stood in the sky at 22 (car, 2027-01-01). */
	@Test
	public void cloudsAndFogComeAndGoWithoutAWall() {
		List<Hour> clouding = new ArrayList<>(), clearing = new ArrayList<>();
		for (int h = 0; h < 48; h++) {
			clouding.add(new Hour(h < 22 ? 0 : 3, 2, h < 22 ? 0 : 1, .25));
			clearing.add(new Hour(h < 22 ? 3 : 0, 2, h < 22 ? 1 : 0, .25));
		}
		for (List<Hour> hours : List.of(clouding, clearing)) {
			XfSkyModel m = paris(19, 40, hours);
			XfSkyFrame f = frame(m, FULL, 1, NONE);
			assertTrue("cloud " + steepest(f, 0), steepest(f, 0) <= 48);
			// What the icons say at 20 and at 24 is what the sky shows there; between 21 and 22 it is on its way
			int before = hours == clouding ? 0 : 255;
			assertEquals(before, cloudAt(f, m, 20 * 60 - 60), 8);
			assertEquals(255 - before, cloudAt(f, m, 24 * 60), 8);
			assertEquals(128, cloudAt(f, m, 21 * 60 + 30), 40);
		}
		XfSkyFrame fog = frame(paris(19, 40, hours(0, 22, 45, 23, 45, 24, 45, 25, 45)), FULL, 1, NONE);
		assertTrue("fog " + steepest(fog, 3), steepest(fog, 3) > 0 && steepest(fog, 3) <= 48);
	}

	/** An hour of rain has its cloud all along, whatever comes after it. */
	@Test
	public void theCloudStaysWhileItRains() {
		XfSkyModel m = paris(19, 40, hours(0, 22, 61, 23, 61));
		XfSkyFrame f = frame(m, FULL, 1, NONE);
		for (int t = 22 * 60 + 10; t <= 23 * 60 + 30; t += 10) assertTrue("at " + t, cloudAt(f, m, t) > 180);
		assertTrue(cloudAt(f, m, 26 * 60) < 20);
	}

	/** One number for the whole sky, in the wind of now: hours with a wind of their own would squeeze the clouds. */
	@Test
	public void theCloudsDriftTogetherInTheWindOfNow() {
		List<Hour> hours = new ArrayList<>();
		for (int h = 0; h < 48; h++) hours.add(new Hour(2, 10, 0, h < 16 ? 0 : 1));
		XfSkyFrame still = frame(paris(13, 30, hours), FULL, 1, NONE), windy = frame(paris(20, 30, hours), FULL, 1, NONE);
		// The storm of the evening is in the picture, but it does not blow yet
		assertTrue((still.wx[(2 * XfSkyFrame.N - 1) * 4 + 1] & 255) > 0);
		assertEquals(5 + 60 * .013, still.drift(5, 60_000), 1e-9);
		assertTrue(windy.drift(5, 60_000) > 5 + 60 * .014);
		assertTrue(windy.drift(5, 60_000) <= 5 + 60 * .0391);
		// In as many steps as one likes, and never back
		double d = 0;
		for (int i = 0; i < 1000; i++) d = windy.drift(d, 45);
		assertEquals(windy.drift(0, 45_000), d, 1e-9);
		assertEquals(7, windy.drift(7, 0), 0);
		assertEquals(7, windy.drift(7, -500), 0);
	}

	@Test
	public void theSkyColourFollowsTheSun() {
		assertArrayEquals(new int[]{0xff040611, 0xff0c1329}, XfSkyModel.colors(-40));
		assertArrayEquals(new int[]{0xff11458f, 0xff6eb0dd}, XfSkyModel.colors(30));
		int[] dusk = XfSkyModel.colors(-3);
		assertTrue((dusk[1] & 255) > 0x29 && (dusk[1] & 255) < 0xdd);
	}
}
