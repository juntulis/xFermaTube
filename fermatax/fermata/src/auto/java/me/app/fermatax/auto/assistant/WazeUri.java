package me.app.fermatax.auto.assistant;

import androidx.annotation.Nullable;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/** Waze's own deep link for "navigate to what was said". Pure. */
public final class WazeUri {
	/**
	 * Longer queries are cut: a spoken destination is short. Encoded (up to 6 characters each for
	 * Lithuanian letters) it stays within the car apps server's 600-character limit.
	 */
	public static final int MAX_QUERY = 80;

	private WazeUri() {
	}

	/** waze://?q=<query>&navigate=yes, or null for an empty query. */
	@Nullable
	public static String navigate(@Nullable String query) {
		if (query == null) return null;
		// One line: control characters (a recognizer's newline) become spaces.
		String q = query.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ").replaceAll("\\s+", " ").trim();
		if (q.isEmpty()) return null;
		if (q.length() > MAX_QUERY) q = q.substring(0, MAX_QUERY).trim();
		try {
			return "waze://?q=" + URLEncoder.encode(q, "UTF-8").replace("+", "%20") + "&navigate=yes";
		} catch (UnsupportedEncodingException e) {
			return null;
		}
	}
}
