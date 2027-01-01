package me.app.fermatax.auto.projui;

/**
 * The numbers one picture of the dashboard's sky is drawn from ({@link XfSkyModel} fills them, {@link XfSkyGl}
 * draws them). Lengths are in design px: a picture 720 px high whose horizon is at y 432. On a taller screen
 * the sky goes on above y 0. Times are minutes of local time since the forecast's first midnight.
 */
final class XfSkyFrame {
	/** Columns of the forecast texture: from an hour before now, 840 minutes wide. */
	static final int N = 64;
	/** How many words on the sky get a little shade behind them. */
	static final int LABELS = 6;

	/** Now; 1 = the whole day across the screen, 0 = one moment everywhere; that moment. */
	float t0, k = 1, p;
	/** Design px a minute; the picture's width; where now stands; where the headline ends. */
	float px, ww, left, head;
	/** The moon's phase (0 new, .5 full); the latitude in radians. */
	float phase, lat;
	/** The sun's declination (radians) and its noon (minutes); where lightning may stand (x from, x to). */
	final float[] sol = new float[2], stx = new float[2];
	/** x, y, how visible. */
	final float[] sun = new float[3], moon = new float[3];
	/** Sunrise x and glow, sunset x and glow. */
	final float[] gl = new float[4];
	/** For each word: its middle x, y, half its width, the shade's strength. */
	final float[] labels = new float[LABELS * 4];
	/**
	 * RGBA, two rows of N: cloud, wet, snow, fog; then storm, wind, strength, snow on the ground (0..255).
	 */
	final byte[] wx = new byte[N * 2 * 4];

	/** The texture's column of this moment (its first is an hour before it, and it is 840 minutes wide). */
	private static final int NOW = 60 * N / 840;

	/**
	 * How far the clouds have drifted after this much more time, in the wind of this moment. The wind of each
	 * hour must not carry the clouds over that hour alone: they would run into one another or be drawn out,
	 * further with every minute.
	 */
	double drift(double from, long ms) {
		if (ms <= 0) return from;
		float wind = (wx[(N + NOW) * 4 + 1] & 0xFF) / 255f;
		return from + ms / 1000d * (.013 + .026 * wind);
	}

	void set(XfSkyFrame o) {
		t0 = o.t0;
		k = o.k;
		p = o.p;
		px = o.px;
		ww = o.ww;
		left = o.left;
		head = o.head;
		phase = o.phase;
		lat = o.lat;
		System.arraycopy(o.sol, 0, sol, 0, sol.length);
		System.arraycopy(o.stx, 0, stx, 0, stx.length);
		System.arraycopy(o.sun, 0, sun, 0, sun.length);
		System.arraycopy(o.moon, 0, moon, 0, moon.length);
		System.arraycopy(o.gl, 0, gl, 0, gl.length);
		System.arraycopy(o.labels, 0, labels, 0, labels.length);
		System.arraycopy(o.wx, 0, wx, 0, wx.length);
	}
}
