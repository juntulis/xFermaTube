package me.app.fermatax.auto.carapps.server;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads where a Google Maps navigation intent (the assistant's "navigate to X") goes, so that Waze can go there
 * instead. Understands https://www.google.com/maps/dir/… (the destination is the last place, its coordinates the last
 * !1d&lt;lon&gt;!2d&lt;lat&gt; of the data blob), google.navigation:q=… and geo:lat,lon?q=…; anything else is null.
 */
public final class NavRedirect {

	public static final String MAPS_PACKAGE = "com.google.android.apps.maps";
	public static final String WAZE_PACKAGE = "com.waze";
	static final int MAX_DATA_LENGTH = 8000;
	static final int MAX_QUERY_LENGTH = 300;

	/** A waypoint in Maps' data blob: longitude first. */
	private static final Pattern WAYPOINT = Pattern.compile("!1d(-?\\d{1,3}(?:\\.\\d+)?)!2d(-?\\d{1,2}(?:\\.\\d+)?)");
	private static final Pattern LAT_LON =
			Pattern.compile("^\\s*(-?\\d{1,2}(?:\\.\\d+)?)\\s*,\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*(?:\\(.*\\))?\\s*$");

	private NavRedirect() {
	}

	/** Coordinates, or a place to search for when there are none. */
	public static final class Target {
		public final double lat;
		public final double lon;
		/** Null when the target has coordinates. */
		public final String query;

		private Target(double lat, double lon, String query) {
			this.lat = lat;
			this.lon = lon;
			this.query = query;
		}

		static Target at(double lat, double lon) {
			return new Target(lat, lon, null);
		}

		static Target search(String query) {
			return new Target(Double.NaN, Double.NaN, query);
		}

		public boolean hasCoordinates() {
			return query == null;
		}
	}

	/** Where the navigation goes; null if the data is not navigation (or not understood). */
	public static Target parse(String data) {
		if (data == null || data.isEmpty() || data.length() > MAX_DATA_LENGTH) return null;
		try {
			String lower = data.toLowerCase(Locale.ROOT);
			if (lower.startsWith("google.navigation:")) return parseNavigation(data.substring("google.navigation:".length()));
			if (lower.startsWith("geo:")) return parseGeo(data.substring("geo:".length()));
			if (lower.startsWith("https://") || lower.startsWith("http://")) return parseMapsUrl(data);
		} catch (RuntimeException e) {
			return null;
		}
		return null;
	}

	/** The assistant's own links say so: entry=gemini or utm_source=gemini in the query. */
	public static boolean fromGemini(String data) {
		if (data == null || data.length() > MAX_DATA_LENGTH) return false;
		int q = data.indexOf('?');
		if (q < 0) return false;
		int hash = data.indexOf('#', q);
		String query = (hash < 0) ? data.substring(q + 1) : data.substring(q + 1, hash);
		for (String p : query.split("&")) {
			String lp = p.toLowerCase(Locale.ROOT);
			if (lp.equals("entry=gemini") || lp.equals("utm_source=gemini")) return true;
		}
		return false;
	}

	/** google.navigation: and geo: carry no sign of who sent them. */
	public static boolean isAppScheme(String data) {
		if (data == null) return false;
		String lower = data.toLowerCase(Locale.ROOT);
		return lower.startsWith("google.navigation:") || lower.startsWith("geo:");
	}

	/**
	 * Redirect only the assistant's navigation: its marked links, or an unmarked google.navigation:/geo: while the
	 * assistant is (or just was) running. A map the user opened stays in Maps.
	 */
	public static boolean shouldRedirect(String data, boolean assistantRecent) {
		if (parse(data) == null) return false;
		return fromGemini(data) || (assistantRecent && isAppScheme(data));
	}

	/** A Waze link built only from parsed numbers or an encoded query: navigation starts at once. */
	public static String wazeUrl(Target t) {
		if (t == null) return null;
		if (t.hasCoordinates()) {
			return String.format(Locale.ROOT, "https://waze.com/ul?ll=%.6f,%.6f&navigate=yes", t.lat, t.lon);
		}
		return "https://waze.com/ul?q=" + encode(t.query) + "&navigate=yes";
	}

	private static Target parseNavigation(String rest) {
		// q=<lat,lon or text>[&mode=d…]; older forms put ll= first.
		String q = param(rest, "q");
		if (q == null) q = param(rest, "ll");
		return q == null ? null : coordinatesOrQuery(q);
	}

	private static Target parseGeo(String rest) {
		int qm = rest.indexOf('?');
		String path = (qm < 0) ? rest : rest.substring(0, qm);
		int semi = path.indexOf(';');
		if (semi >= 0) path = path.substring(0, semi); // ;u=uncertainty
		String q = (qm < 0) ? null : param(rest.substring(qm + 1), "q");
		if (q != null && !q.trim().isEmpty()) return coordinatesOrQuery(q);
		Target at = coordinates(path);
		// geo:0,0 without a q only opens the map.
		return (at != null && !(at.lat == 0 && at.lon == 0)) ? at : null;
	}

	private static Target parseMapsUrl(String data) {
		// By hand rather than java.net.URI, which refuses the spaces and odd characters apps put in such links.
		String rest = data.substring(data.indexOf("://") + 3);
		int hash = rest.indexOf('#');
		if (hash >= 0) rest = rest.substring(0, hash);
		int qm = rest.indexOf('?');
		String rawQuery = (qm < 0) ? null : rest.substring(qm + 1);
		if (qm >= 0) rest = rest.substring(0, qm);
		int slash = rest.indexOf('/');
		String host = ((slash < 0) ? rest : rest.substring(0, slash)).toLowerCase(Locale.ROOT);
		String path = (slash < 0) ? "" : rest.substring(slash);
		if (host.contains("@")) return null; // user@host: not Google's host
		int port = host.indexOf(':');
		if (port >= 0) host = host.substring(0, port);
		if (!isGoogleMapsHost(host)) return null;

		String dir;
		if (path.startsWith("/maps/dir/")) dir = path.substring("/maps/dir/".length());
		else if (host.equals("maps.google.com") && path.startsWith("/dir/")) dir = path.substring("/dir/".length());
		else if (path.equals("/maps/dir")) dir = "";
		else return null;

		// Maps URLs API: /maps/dir/?api=1&destination=…
		String destination = (rawQuery == null) ? null : param(rawQuery, "destination");
		if (destination != null && !destination.trim().isEmpty()) return coordinatesOrQuery(destination);

		// Places: origin (empty: here), stops, destination last; then @camera and data=… segments.
		List<String> places = new ArrayList<>();
		String blob = null;
		for (String seg : dir.split("/", -1)) {
			if (seg.startsWith("data=")) {
				blob = decode(seg.substring("data=".length()));
				break;
			}
			if (seg.startsWith("@")) continue;
			places.add(seg);
		}
		if (blob != null) {
			Target last = null;
			Matcher m = WAYPOINT.matcher(blob);
			while (m.find()) {
				Target t = valid(Double.parseDouble(m.group(2)), Double.parseDouble(m.group(1)));
				if (t != null) last = t;
			}
			if (last != null) return last;
		}
		for (int i = places.size() - 1; i >= 0; i--) {
			String place = decode(places.get(i)).trim();
			if (!place.isEmpty()) return coordinatesOrQuery(place);
		}
		return null;
	}

	/** google.com, www.google.com, maps.google.com and Google's country domains (google.lt, google.co.uk…). */
	static boolean isGoogleMapsHost(String host) {
		String h = host.startsWith("www.") ? host.substring(4) : host;
		if (h.startsWith("maps.")) h = h.substring(5);
		if (!h.startsWith("google.")) return false;
		String tld = h.substring("google.".length());
		return tld.matches("com|[a-z]{2}|(co|com)\\.[a-z]{2}");
	}

	private static Target coordinatesOrQuery(String s) {
		Target at = coordinates(s);
		if (at != null) return at;
		String q = s.trim();
		if (q.isEmpty() || q.length() > MAX_QUERY_LENGTH) return null;
		for (int i = 0; i < q.length(); i++) {
			if (Character.isISOControl(q.charAt(i))) return null;
		}
		return Target.search(q);
	}

	private static Target coordinates(String s) {
		Matcher m = LAT_LON.matcher(s);
		if (!m.matches()) return null;
		return valid(Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)));
	}

	private static Target valid(double lat, double lon) {
		if (Double.isNaN(lat) || Double.isNaN(lon) || lat < -90 || lat > 90 || lon < -180 || lon > 180) return null;
		return Target.at(lat, lon);
	}

	/** The decoded value of name in an a=1&b=2 query, null if absent. */
	private static String param(String query, String name) {
		for (String p : query.split("&")) {
			int eq = p.indexOf('=');
			if (eq > 0 && p.substring(0, eq).equalsIgnoreCase(name)) return decode(p.substring(eq + 1));
		}
		return null;
	}

	private static String decode(String s) {
		try {
			return URLDecoder.decode(s, "UTF-8");
		} catch (UnsupportedEncodingException | IllegalArgumentException e) {
			return s;
		}
	}

	private static String encode(String s) {
		try {
			return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
		} catch (UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}
}
