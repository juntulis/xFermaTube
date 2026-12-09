package me.app.fermatax.auto.assistant;

import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** The car's voice assistant, chosen in the car settings sheet (xf_projection preferences). */
public final class AssistantChoice {
	/** "gemini" (default), "claude", "system" or "off". */
	public static final String PREF_ASSISTANT = "assistant";
	/** Gemini's navigation goes to Waze instead of Google Maps (default on). */
	public static final String PREF_GEMINI_NAV_WAZE = "gemini_nav_waze";

	public static final String GEMINI = "gemini";
	public static final String CLAUDE = "claude";
	public static final String SYSTEM = "system";
	public static final String OFF = "off";

	/** In the settings sheet's order, with their labels. */
	public static final String[] VALUES = {GEMINI, CLAUDE, SYSTEM, OFF};
	public static final String[] LABELS = {"Gemini", "Claude", "System default", "Off"};

	public static final String CLAUDE_PKG = "com.anthropic.claude";
	public static final String WAZE_PKG = "com.waze";

	private AssistantChoice() {
	}

	/** A stored value, or the default for anything unknown. */
	@NonNull
	public static String normalize(@Nullable String v) {
		for (String c : VALUES) if (c.equals(v)) return c;
		return GEMINI;
	}

	@NonNull
	public static String of(@NonNull SharedPreferences prefs) {
		return normalize(prefs.getString(PREF_ASSISTANT, GEMINI));
	}

	public static int indexOf(@Nullable String v) {
		String n = normalize(v);
		for (int i = 0; i < VALUES.length; i++) if (VALUES[i].equals(n)) return i;
		return 0;
	}

	/** The name the car card shows. */
	@NonNull
	public static String label(@Nullable String v) {
		return LABELS[indexOf(v)];
	}

	public static boolean navToWaze(@NonNull SharedPreferences prefs) {
		return prefs.getBoolean(PREF_GEMINI_NAV_WAZE, true);
	}
}
