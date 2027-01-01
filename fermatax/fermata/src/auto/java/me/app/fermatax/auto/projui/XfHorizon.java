package me.app.fermatax.auto.projui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import me.aap.fermata.ui.glass.nav.NavTurnInfo;

/**
 * The dashboard's sky (docs/design/dashboard-v5.html): the next ten hours from now at the left, drawn by
 * {@link XfSkyGl} from the forecast in {@link XfSkyModel}, with {@link XfSkyWords} on it. A finger on it turns the
 * whole sky into that one moment.
 */
@SuppressLint("ViewConstructor")
final class XfHorizon extends FrameLayout implements XfSkyWords.Listener {
	private static final long DAY_MS = 24 * 3600_000L;
	/** One forecast eases into the next; the moment under the finger stays this long after it. */
	private static final float MIX_MS = 1100, SEEN_MS = 250, ENTER_DELAY_MS = 300, ENTER_MS = 500, FOLLOW_MS = 110;
	private static final long BACK_MS = 1500;
	private static final int GROUND = 0xff0c131c, GROUND_LOW = 0xff070b11;
	private static final Pattern CLOCK = Pattern.compile("(\\d{1,2}):(\\d{2})"),
			HOURS = Pattern.compile("(\\d+)\\s*h"), MINUTES = Pattern.compile("(\\d+)\\s*m");

	private final Runnable openNav;
	private final XfSkyGl gl;
	private final XfSkyWords words;
	private final XfSkyFrame frame = new XfSkyFrame();
	private final Runnable step = this::step, back = this::back;
	/** The plain sky, seen until the drawn one is there (or for good where it can't be drawn). */
	private final Paint plain = new Paint();
	private int plainZenith, plainHorizon;
	private boolean drawn;

	@Nullable private XfDashGeo g;
	private float headTop, headRight;
	@Nullable private XfWeather weather;
	@Nullable private String why;
	@Nullable private NavTurnInfo nav;
	private boolean navHead, showClock, covered;
	private long filmEnds;

	@Nullable private XfSkyModel model;
	/** The picture now, the one it comes from while mix < 1. */
	@Nullable private XfSkyModel.Look look, from;
	private float mix = 1, k = 1, seen = 1, enter = ENTER_DELAY_MS + ENTER_MS;
	/** NaN = no finger, else the moment under it (it stays while the day comes back). */
	private double probe = Double.NaN;
	private boolean finger, running, visible;
	private long last;

	XfHorizon(Context c, Runnable openNav) {
		super(c);
		this.openNav = openNav;
		setWillNotDraw(false);
		gl = new XfSkyGl(c);
		gl.setListener(() -> plain(false), () -> plain(true));
		addView(gl, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		words = new XfSkyWords(c, this);
		words.setShade(true);
		addView(words, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
	}

	/** headTop, headRight (design px): where the headline starts and must end, clear of what else is up there. */
	void setFrame(XfDashGeo g, float headTop, float headRight) {
		if (g.equals(this.g) && headTop == this.headTop && headRight == this.headRight) return;
		this.g = g;
		this.headTop = headTop;
		this.headRight = headRight;
		update(false);
	}

	/** why: what to say when there is no forecast, null = nothing yet. */
	void setForecast(@Nullable XfWeather w, @Nullable String why) {
		boolean news = w != weather;
		weather = w;
		this.why = why;
		update(news);
	}

	/** When the video that plays ends (wall clock ms), 0 = nothing to tell. */
	void setFilmEnds(long at) {
		// To the minute: the position jitters a little.
		if (Math.abs(at - filmEnds) < 20_000L) return;
		filmEnds = at;
		say(false);
	}

	/** The next turn (null = no navigation); head: it takes the headline's place (its app is not beside us). */
	void setNav(@Nullable NavTurnInfo nav, boolean head) {
		if (nav == this.nav && head == navHead) return;
		this.nav = nav;
		navHead = head;
		say(true);
	}

	/** Something lies over the whole sky: it need not move. */
	void setCovered(boolean on) {
		if (on == covered) return;
		covered = on;
		live();
	}

	void setShowClock(boolean on) {
		if (on == showClock) return;
		showClock = on;
		say(false);
	}

	/** The clock moved on, or the settings may have changed. */
	void tick() {
		update(true);
	}

	/** The sky may move by itself, parked or driving: it is seen and the user has not turned motion off. */
	private boolean moves() {
		return visible && !covered && !XfMotion.reduced(getContext());
	}

	private void live() {
		gl.setLive(moves());
	}

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		visible = isVisible;
		live();
		if (isVisible) return;
		// Coming back shows the day as it then is.
		removeCallbacks(step);
		removeCallbacks(back);
		running = false;
		settle();
	}

	private void settle() {
		finger = false;
		probe = Double.NaN;
		k = seen = mix = 1;
		from = null;
		enter = ENTER_DELAY_MS + ENTER_MS;
		words.setFinger(false, 0);
		say(false);
	}

	// ------------------------------------------------------------------ what it shows

	private XfSkyModel model() {
		long now = System.currentTimeMillis();
		boolean h24 = DateFormat.is24HourFormat(getContext());
		XfWeather w = weather;
		if (w != null && !w.sky.isEmpty()) {
			return new XfSkyModel(w.sky, w.latitude, w.longitude, w.utcOffsetMin, w.dayStartMs, now, h24);
		}
		long offset = TimeZone.getDefault().getOffset(now);
		return new XfSkyModel(Collections.emptyList(), Double.NaN, Double.NaN, (int) (offset / 60_000L),
				Math.floorDiv(now + offset, DAY_MS) * DAY_MS - offset, now, h24);
	}

	private void update(boolean ease) {
		XfDashGeo g = this.g;
		if (g == null) return;
		XfSkyModel m = model();
		XfSkyModel.Look to = m.look();
		if (ease && look != null && moves()) {
			from = look();
			mix = 0;
		} else {
			from = null;
			mix = 1;
		}
		look = to;
		model = m;
		int[] c = XfSkyModel.colors(m.alt(m.now));
		if (c[0] != plainZenith || c[1] != plainHorizon) {
			plainZenith = c[0];
			plainHorizon = c[1];
			plain.setShader(null);
			invalidate();
		}
		say(ease);
	}

	/** The sky as it is now, also half way from one forecast to the next. */
	private XfSkyModel.Look look() {
		return from == null || mix >= 1 ? look : XfSkyModel.Look.mix(from, look, mix * mix * (3 - 2 * mix));
	}

	/** Writes the words again; ease: new ones on the sky come in gently. */
	private void say(boolean ease) {
		XfSkyModel m = model;
		if (g == null || m == null) return;
		NavTurnInfo i = nav;
		XfSkyWords.Nav turn = null;
		if (i != null && navHead) {
			String dist = i.getDistanceText(), what = XfProjNavCard.street(dist, i.getInstruction());
			turn = new XfSkyWords.Nav(i.getDirection(), dist.isEmpty() ? what : dist, dist.isEmpty() ? "" : what);
		}
		double arrive = i == null ? Double.NaN : arrival(i.getEta(), XfProjNavCard.timeLeft(i.getRemainingInfo(), i.getEta()),
				m.now, DateFormat.is24HourFormat(getContext()));
		boolean other = words.set(g, m, finger ? m.probe(probe) : headline(m), turn, headTop, headRight, arrive, showClock);
		if (other && ease && moves()) enter = 0;
		wake();
	}

	private XfSkyModel.Words headline(XfSkyModel m) {
		long left = filmEnds - System.currentTimeMillis();
		String film = left > 0 ? "video ends " + m.hm(Math.round(m.now + left / 60_000d)) : null;
		XfSkyModel.Words w = m.headline(film);
		return m.known() || film != null || why == null ? w : new XfSkyModel.Words(w.big(), why);
	}

	/**
	 * When navigation gets there, in the sky's minutes; NaN when it doesn't say.
	 *
	 * @param eta  "16:42" (with 12 hours: the next one)
	 * @param left "1 h 5 min"
	 */
	static double arrival(String eta, String left, double now, boolean h24) {
		Matcher at = CLOCK.matcher(eta);
		if (at.find()) {
			int day = h24 ? XfSkyModel.DAY : XfSkyModel.DAY / 2;
			double ahead = Integer.parseInt(at.group(1)) * 60 + Integer.parseInt(at.group(2)) - now;
			return now + ahead - Math.floor(ahead / day) * day;
		}
		Matcher h = HOURS.matcher(left), m = MINUTES.matcher(left);
		boolean hours = h.find(), minutes = m.find();
		if (!hours && !minutes) return Double.NaN;
		return now + (hours ? Integer.parseInt(h.group(1)) * 60 : 0) + (minutes ? Integer.parseInt(m.group(1)) : 0);
	}

	// ------------------------------------------------------------------ the finger

	@Override
	public void onFinger(double time) {
		XfSkyModel m = model;
		if (m == null || g == null) return;
		removeCallbacks(back);
		finger = true;
		probe = time;
		words.setFinger(true, m.x(g.sky(), time));
		words.setHead(m.probe(time));
		wake();
	}

	@Override
	public void onFingerUp() {
		removeCallbacks(back);
		postDelayed(back, BACK_MS);
	}

	private void back() {
		XfSkyModel m = model;
		if (!finger || m == null) return;
		finger = false;
		words.setFinger(false, 0);
		words.setHead(headline(m));
		wake();
	}

	@Override
	public void onNavTap() {
		openNav.run();
	}

	// ------------------------------------------------------------------ frames

	/** Draws once more at the next frame, and then as long as something is on its way. */
	private void wake() {
		if (running) return;
		if (!visible) {
			paint();
			return;
		}
		running = true;
		last = SystemClock.uptimeMillis() - 16;
		postOnAnimation(step);
	}

	private void step() {
		running = false;
		long now = SystemClock.uptimeMillis();
		float dt = Math.min(64, now - last), to = finger ? 0 : 1;
		last = now;
		if (XfMotion.reduced(getContext())) {
			k = seen = to;
			mix = 1;
			enter = ENTER_DELAY_MS + ENTER_MS;
		} else {
			k += (to - k) * (1 - (float) Math.exp(-dt / FOLLOW_MS));
			if (Math.abs(to - k) <= .002f) k = to;
			seen = to > seen ? Math.min(to, seen + dt / SEEN_MS) : Math.max(to, seen - dt / SEEN_MS);
			mix = Math.min(1, mix + dt / MIX_MS);
			enter = Math.min(ENTER_DELAY_MS + ENTER_MS, enter + dt);
		}
		if (mix >= 1) from = null;
		if (k == 1 && !finger) probe = Double.NaN;
		paint();
		if (k == to && seen == to && mix >= 1 && enter >= ENTER_DELAY_MS + ENTER_MS) return;
		running = true;
		postOnAnimation(step);
	}

	private void paint() {
		XfSkyModel m = model;
		XfDashGeo g = this.g;
		if (m == null || g == null || look == null) return;
		words.setAlphas(seen, Math.max(0, enter - ENTER_DELAY_MS) / ENTER_MS);
		m.fill(frame, g.sky(), look(), k, probe);
		words.shade(frame, k);
		gl.show(frame, g.s(), g.off());
	}

	// ------------------------------------------------------------------ the plain sky

	private void plain(boolean on) {
		if (drawn != on) return;
		drawn = !on;
		words.setShade(on);
		invalidate();
	}

	@Override
	protected void onSizeChanged(int w, int h, int oldW, int oldH) {
		super.onSizeChanged(w, h, oldW, oldH);
		plain.setShader(null);
	}

	@Override
	protected void onDetachedFromWindow() {
		// The drawn sky starts from nothing when the view comes back.
		plain(true);
		super.onDetachedFromWindow();
	}

	@Override
	protected void onDraw(@NonNull Canvas canvas) {
		if (drawn || getHeight() == 0) return;
		if (plain.getShader() == null) {
			XfDashGeo g = this.g;
			float at = g == null ? .6f : (g.off() + XfSkyModel.HZ) / g.h();
			plain.setShader(new LinearGradient(0, 0, 0, getHeight(), new int[]{plainZenith, plainHorizon, GROUND, GROUND_LOW},
					new float[]{0, at, at + .002f, 1}, Shader.TileMode.CLAMP));
		}
		canvas.drawPaint(plain);
	}
}
