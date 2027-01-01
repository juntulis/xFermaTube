package me.app.fermatax.auto.projui;

/**
 * How the dashboard stands on a screen of any size. Everything on it is given in design px: a picture 720 px high
 * with the horizon at y 432, the Taycan's screen (1602 x 720) as it is. A taller screen shows more sky above the
 * picture. Arithmetic only.
 *
 * @param s      view px a design px
 * @param w      the screen in design px
 * @param h      at least 720
 * @param left   where now stands, and everything that starts at the left: clear of the side menu
 * @param right  the margin at the other side
 * @param narrow beside another app, or a small screen: smaller words, no unfinished videos
 * @param tiny   less than that: Library is a button above, the player alone below
 */
record XfDashGeo(float s, float w, float h, float left, float right, boolean narrow, boolean tiny) {
	/** At most this much of the density (a design px is .9 dp then), so nothing grows huge on a large screen. */
	private static final float DENSE = .9f;
	private static final float MAX_H = 900, NARROW_W = 1240, TINY_W = 900;

	/** inset: px at the left taken by the side menu (0 = none). */
	static XfDashGeo of(int width, int height, int inset, float density) {
		float w = Math.max(1, width), h = Math.max(1, height);
		float s = Math.max(Math.min(h / 720, density * DENSE), h / MAX_H);
		// A thin window: a little smaller, and more sky.
		if (w / s < TINY_W) s = Math.max(w / TINY_W, s * .8f);
		float dw = w / s;
		boolean narrow = dw < NARROW_W;
		float right = narrow ? 29 : 48;
		return new XfDashGeo(s, dw, h / s, inset > 0 ? Math.max(right, inset / s + 36) : right, right, narrow, dw < TINY_W - 1);
	}

	/** The sky above the 720 px picture. */
	float off() {
		return h - 720;
	}

	/** Between the margins. */
	float avail() {
		return w - left - right;
	}

	XfSkyModel.Geo sky() {
		return new XfSkyModel.Geo(w, left, w - right, narrow);
	}
}
