package me.aap.fermata.xf;

/**
 * xFermaTube: the arithmetic of the picture delay of a player engine (local video files). The car
 * plays the sound later than the phone hands it over, by a time the player cannot see, so the
 * picture is shown that much later than its timestamps. The value is the one the web pages use
 * ({@link XfSyncPrefs}: per connection, above zero the picture waits).
 * <p>
 * Plain numbers only (no Android), so it is covered by JVM tests. The engine side is
 * XfDelayedVideoRenderer in the exoplayer module, the values come from {@link XfEngineSync}.
 */
public final class XfPictureDelay {
	public static final String PHONE = "phone";
	public static final String USB = "usb";
	public static final String WIFI = "wifi";
	/**
	 * A changed delay is reached at this share of the real time passed: the picture runs at most
	 * this much faster or slower until it is there. A jump instead would make the renderer drop
	 * every late frame up to the next key frame (shorter delay) or freeze the picture (longer one).
	 */
	static final double SLEW = 0.5;

	private XfPictureDelay() {
	}

	/** True for the connections that have a car screen: only there a delay applies. */
	public static boolean isCar(String conn) {
		return USB.equals(conn) || WIFI.equals(conn) || XfSyncPrefs.PROJ.equals(conn);
	}

	/**
	 * How long the picture waits, in ms (0..{@link XfSyncPrefs#MAX_MS}).
	 *
	 * @param conn    "phone", "usb", "wifi" or "proj"
	 * @param saved   a delay was saved for this connection
	 * @param savedMs that delay; below zero (projection only) the sound waits instead, which the
	 *                projection does itself for all the phone's sound (XfSoundDelay): no picture delay
	 */
	public static int pictureMs(String conn, boolean saved, int savedMs) {
		if (!saved || !isCar(conn)) return 0;
		return Math.max(0, Math.min(XfSyncPrefs.MAX_MS, savedMs));
	}

	/**
	 * The delay as media time, in µs: at double speed a frame 2·D ahead in the video is D away in
	 * real time, and the car's lateness is real time.
	 */
	public static long shiftUs(int pictureMs, float speed) {
		if (pictureMs <= 0) return 0;
		float s = (Float.isNaN(speed) || (speed <= 0f)) ? 1f : speed;
		return Math.round(pictureMs * 1000.0 * s);
	}

	/**
	 * The shift to use now, on the way from the one in use to the wanted one.
	 *
	 * @param elapsedUs real time passed since the last step; below zero counts as none
	 */
	public static long slew(long shiftUs, long targetUs, long elapsedUs) {
		if (shiftUs == targetUs) return targetUs;
		long step = (elapsedUs <= 0) ? 0 : (long) Math.min((double) Long.MAX_VALUE / 2, elapsedUs * SLEW);
		if (shiftUs < targetUs) return Math.min(targetUs, shiftUs + step);
		return Math.max(targetUs, shiftUs - step);
	}

	/** The position the video renderer is given: the player's one, the shift earlier, never below 0. */
	public static long position(long positionUs, long shiftUs) {
		if (shiftUs <= 0) return positionUs;
		return Math.max(0, positionUs - shiftUs);
	}

	/**
	 * A delay moved by deltaMs for a connection: USB and wireless take 0..MAX_MS (only the picture
	 * can wait there), the projection goes below zero too (its sound can wait).
	 */
	public static int adjusted(String conn, int nowMs, int deltaMs) {
		long v = (long) nowMs + deltaMs;
		long min = XfSyncPrefs.PROJ.equals(conn) ? XfSyncPrefs.PROJ_MIN_MS : 0;
		return (int) Math.max(min, Math.min(XfSyncPrefs.MAX_MS, v));
	}
}
