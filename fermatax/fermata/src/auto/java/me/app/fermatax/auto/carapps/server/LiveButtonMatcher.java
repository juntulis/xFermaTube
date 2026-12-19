package me.app.fermatax.auto.carapps.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Recognises Gemini's "Live" button from what accessibility reports about a node. The exact view ids are not known
 * and change between Gemini versions, so it looks for the word "live" as a whole word (never inside "Deliver",
 * "Olive", "Liverpool") in the view id or the label, and refuses anything that ends or stops (an "End Live" button
 * must never be tapped) or is another "live" feature (Live captions).
 */
public final class LiveButtonMatcher {

	/** Whole labels (or the start of one, followed by another word) that open Live. Lower case, single spaces. */
	static final String[] PHRASES = {
			"live", "gemini live", "start live", "go live", "talk live", "start gemini live", "open gemini live",
			"talk to gemini live", "live su gemini", "tiesiogiai", "pradėti live", "pradėti gemini live", "open live",
			"atidaryti live", "atidaryti gemini live"};
	/** Words naming Live in a longer, short label ("Pradėti „Gemini Live“"). */
	private static final Set<String> LIVE_WORDS = new HashSet<>(Arrays.asList("live", "tiesiogiai"));
	/** Whole words that mean leaving or stopping. */
	private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
			"end", "stop", "exit", "close", "leave", "pause", "mute", "hangup", "cancel", "dismiss"));
	/** Word beginnings of other features or of stopping (English and Lithuanian). */
	private static final String[] STOP_PREFIXES = {"caption", "subtit", "transcri", "translat", "photo", "wallpaper",
			"baig", "užbaig", "sustabd", "pristabd", "išeit", "uždar", "atšauk"};
	/** A longer label is a sentence (a chat message), not a button. */
	private static final int MAX_LABEL_WORDS = 4;

	private LiveButtonMatcher() {
	}

	/**
	 * 0 if the node is not the Live button, otherwise the higher the surer: an id with the word live, a label that is
	 * (or starts with) a Live phrase, a short label with the word; a clickable node scores one more.
	 */
	public static int score(String viewId, String contentDescription, String text, boolean clickable) {
		List<String> id = idWords(viewId);
		List<String> desc = words(contentDescription);
		List<String> txt = words(text);
		if (refused(id) || refused(desc) || refused(txt)) return 0;

		int s = idScore(id) + Math.max(labelScore(desc, clickable), labelScore(txt, clickable));
		return (s == 0) ? 0 : s + (clickable ? 1 : 0);
	}

	/** Words that end Live ("Baigti „Live“ režimą", "End Live"): whole words or word beginnings. */
	private static final Set<String> END_WORDS = new HashSet<>(Arrays.asList("end", "stop", "exit", "leave", "hangup"));
	private static final String[] END_PREFIXES = {"baig", "užbaig", "sustabd", "išeit"};
	/** Other features next to End (captions, camera, microphone…), never the End button. */
	private static final String[] OTHER_FEATURES = {"caption", "subtit", "transcri", "translat", "photo", "camera",
			"fotoapar", "mikrofon", "microphone", "mic", "mute", "pause", "hold"};

	/**
	 * 0 if the node is not Live's own End button, otherwise the higher the surer: a short label (or id) with a word
	 * that ends and the word live ("Baigti „Live“ režimą", 2026-12-10, no view id); a clickable node scores one more.
	 * Never a caption, camera or microphone toggle.
	 */
	public static int endScore(String viewId, String contentDescription, String text, boolean clickable) {
		int best = 0;
		for (List<String> w : Arrays.asList(idWords(viewId), words(contentDescription), words(text))) {
			if (w.isEmpty() || w.size() > MAX_LABEL_WORDS) continue;
			boolean end = false, live = false, other = false;
			for (String x : w) {
				if (END_WORDS.contains(x)) end = true;
				for (String p : END_PREFIXES) if (x.startsWith(p)) end = true;
				if (LIVE_WORDS.contains(x)) live = true;
				for (String p : OTHER_FEATURES) if (x.startsWith(p)) other = true;
			}
			if (end && live && !other) best = 3;
		}
		return (best == 0) ? 0 : best + (clickable ? 1 : 0);
	}

	public static boolean matches(String viewId, String contentDescription, String text, boolean clickable) {
		return score(viewId, contentDescription, text, clickable) > 0;
	}

	private static int idScore(List<String> id) {
		// "geminilive_button": the brand written as one word.
		return (id.contains("live") || String.join("", id).contains("geminilive")) ? 2 : 0;
	}

	private static int labelScore(List<String> words, boolean clickable) {
		if (words.isEmpty()) return 0;
		String label = String.join(" ", words);
		for (String p : PHRASES) {
			if (label.equals(p)) return 3;
		}
		for (String p : PHRASES) {
			if (label.startsWith(p + " ") && words.size() <= MAX_LABEL_WORDS) return 2;
		}
		if (words.size() > MAX_LABEL_WORDS) return 0;
		// The brand name in a short label ("Atidaryti „Gemini Live“"): Gemini's Compose button is not marked clickable.
		for (int i = 0; i + 1 < words.size(); i++) {
			if (words.get(i).equals("gemini") && words.get(i + 1).equals("live")) return 2;
		}
		// A mention in a short label counts only on something tappable, never in plain text (a chat message).
		if (clickable) {
			for (String w : words) {
				if (LIVE_WORDS.contains(w)) return 1;
			}
		}
		return 0;
	}

	private static boolean refused(List<String> words) {
		for (String w : words) {
			if (STOP_WORDS.contains(w)) return true;
			for (String p : STOP_PREFIXES) {
				if (w.startsWith(p)) return true;
			}
		}
		return false;
	}

	/** Lower-case words of a label: letters and digits, everything else (quotes, punctuation) separates. */
	static List<String> words(String s) {
		List<String> out = new ArrayList<>();
		if (s == null) return out;
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (Character.isLetterOrDigit(c)) {
				b.append(Character.toLowerCase(c));
			} else if (b.length() > 0) {
				out.add(b.toString());
				b.setLength(0);
			}
		}
		if (b.length() > 0) out.add(b.toString());
		return out;
	}

	/** Words of the entry name of a view id ("pkg:id/startLive_button" gives start, live, button). */
	static List<String> idWords(String viewId) {
		if (viewId == null) return new ArrayList<>();
		String entry = viewId.substring(viewId.lastIndexOf('/') + 1);
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < entry.length(); i++) {
			char c = entry.charAt(i);
			if (i > 0 && Character.isUpperCase(c) && Character.isLowerCase(entry.charAt(i - 1))) b.append(' ');
			b.append(c);
		}
		return words(b.toString().toLowerCase(Locale.ROOT));
	}
}
