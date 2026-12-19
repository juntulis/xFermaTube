package me.app.fermatax.auto.carapps.adb;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Finds the 6-digit code in the system "Pair with device" window of Wireless debugging (Settings → Developer
 * options → Wireless debugging → Pair device with pairing code). The window shows "Wi-Fi pairing code", the code and
 * "IP address &amp; Port" with an ip:port line; the labels are localized, so only the shapes are trusted:
 * <ul>
 * <li>a node whose view id is the code view of the dialog ({@code …:id/pairing_code}) and whose text is 6 digits; or
 * <li>exactly one distinct 6-digit node, and only in a window that also shows an ip:port (or has the dialog's
 * {@code …:id/ip_addr} view).
 * </ul>
 * Anything else (no ip:port, two different 6-digit numbers, a number inside a longer text) yields nothing.
 * Pure logic: the accessibility service collects the nodes. The code is never logged or kept here.
 */
public final class PairingCodeReader {
	/** AOSP and Samsung (One UI) both show the dialog from com.android.settings; Samsung's own package is allowed too. */
	private static final String AOSP_SETTINGS = "com.android.settings";
	private static final String SAMSUNG_SETTINGS = "com.samsung.android.settings";
	private static final String ID_CODE = ":id/pairing_code";
	private static final String ID_IP = ":id/ip_addr";
	private static final Pattern CODE = Pattern.compile("[0-9]{6}");
	/** 192.168.1.5:37123 or [fe80::1%wlan0]:37123, also inside a longer text (a label in the same node). */
	private static final Pattern IP_PORT = Pattern.compile(
			"(?:(?<![0-9.])[0-9]{1,3}(?:\\.[0-9]{1,3}){3}|\\[[0-9A-Fa-f:.%\\w]+]):[0-9]{1,5}(?![0-9])");
	/** A bare IPv6 with a port (fe80::1:37123): only as the whole text, it is too loose to look for inside one. */
	private static final Pattern IP6_PORT = Pattern.compile("[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}:[0-9]{1,5}");
	/** A dialog has a few dozen nodes; a bigger window is not the pairing dialog. */
	public static final int MAX_NODES = 400;

	private PairingCodeReader() {
	}

	/** What the accessibility service reports about one node: the view id (may be null) and its text or description. */
	public record Node(@Nullable String viewId, @Nullable CharSequence text) {
	}

	/**
	 * The packages the pairing window can come from: these exact names only, no prefix (any app can pick a package name
	 * such as com.samsung.android.settings.x and show a fake code).
	 */
	public static boolean isSettingsPackage(@Nullable CharSequence pkg) {
		if (pkg == null) return false;
		String p = pkg.toString();
		return p.equals(AOSP_SETTINGS) || p.equals(SAMSUNG_SETTINGS);
	}

	/**
	 * A Settings package that is also a system app: a phone without Samsung's package could have an app installed under
	 * that name. isSystemApp is asked only for the two names (the service caches its answer per package).
	 */
	public static boolean isSystemSettingsPackage(@Nullable CharSequence pkg, Predicate<String> isSystemApp) {
		return isSettingsPackage(pkg) && isSystemApp.test(pkg.toString());
	}

	/** Texts only, no view ids. */
	@Nullable
	public static String findInTexts(List<? extends CharSequence> texts) {
		List<Node> nodes = new ArrayList<>(texts.size());
		for (CharSequence t : texts) nodes.add(new Node(null, t));
		return find(nodes);
	}

	/** The pairing code shown in the window, or null when the window is not (clearly) the pairing dialog. */
	@Nullable
	public static String find(List<Node> nodes) {
		if ((nodes == null) || nodes.isEmpty() || (nodes.size() > MAX_NODES)) return null;
		String byId = null;
		String candidate = null;
		boolean ambiguous = false;
		boolean ipSeen = false;

		for (Node n : nodes) {
			if (n == null) continue;
			String id = n.viewId();
			String text = (n.text() == null) ? null : n.text().toString().trim();
			boolean code = (text != null) && CODE.matcher(text).matches();
			if (id != null) {
				if (id.endsWith(ID_IP)) ipSeen = true;
				if (code && id.endsWith(ID_CODE)) {
					if ((byId != null) && !byId.equals(text)) return null;
					byId = text;
				}
			}
			if (text == null) continue;
			if (code) {
				if (candidate == null) candidate = text;
				else if (!candidate.equals(text)) ambiguous = true;
			} else if (!ipSeen && (IP_PORT.matcher(text).find() || IP6_PORT.matcher(text).matches())) {
				ipSeen = true;
			}
		}

		if (byId != null) return byId;
		return (ipSeen && !ambiguous) ? candidate : null;
	}
}
