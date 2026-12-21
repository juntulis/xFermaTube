package me.app.fermatax.auto.assistant;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.List;

import me.aap.fermata.projection.live.LiveProtocol;
import me.app.fermatax.auto.carapps.server.IntentPolicy;

/**
 * What our own Gemini conversation (see {@link AssistantChoice#LIVE}) may do in the car, and what it is told:
 * the functions, the Waze link of a route, the instruction. Nothing Android here: unit tested on the JVM.
 */
public final class XfLiveTools {
	public static final String NAVIGATE = "navigate_to";
	public static final String MEDIA = "media_control";
	public static final String KIND_HOME = "home", KIND_WORK = "work", KIND_PLACE = "place";
	public static final String PLAY = "play", PAUSE = "pause";
	/** A spoken place or address is never longer. */
	static final int MAX_DESTINATION = 200;

	private XfLiveTools() {
	}

	@NonNull
	public static List<LiveProtocol.Tool> tools() {
		return Arrays.asList(
				new LiveProtocol.Tool(NAVIGATE, "Start a route in the car's navigation app (Waze). Waze searches around "
						+ "the car, so a kind of place (pharmacy, fuel station) leads to the nearest one.", Arrays.asList(
						new LiveProtocol.Param("kind", "home or work: the driver's saved home or work. place: anything else.",
								Arrays.asList(KIND_HOME, KIND_WORK, KIND_PLACE)),
						new LiveProtocol.Param("destination",
								"For place: the place name or address as the driver said it, with the city if they named one, "
										+ "or only the kind of place for the nearest one (\"pharmacy\"). "
										+ "For home and work: the same word.", null))),
				new LiveProtocol.Tool(MEDIA, "Pause the car's music or video, or let it play again.", List.of(
						new LiveProtocol.Param("action", "pause, or play to continue what was playing.", Arrays.asList(PLAY, PAUSE)))));
	}

	/**
	 * The Waze link that starts the route, null when there is nothing to go to. Always a link the car apps
	 * server's {@link IntentPolicy} lets through: waze://, one line, no spaces.
	 */
	@Nullable
	public static String wazeLink(@Nullable String kind, @Nullable String destination) {
		if (KIND_HOME.equals(kind) || KIND_WORK.equals(kind)) return "waze://?favorite=" + kind + "&navigate=yes";
		if (destination == null) return null;
		String d = destination.replaceAll("[\\s\\p{Z}\\p{Cntrl}]+", " ").trim();
		if (d.length() > MAX_DESTINATION) d = d.substring(0, MAX_DESTINATION).trim();
		while (!d.isEmpty()) {
			String link;
			try {
				link = "waze://?q=" + URLEncoder.encode(d, "UTF-8").replace("+", "%20") + "&navigate=yes";
			} catch (UnsupportedEncodingException e) {
				return null;
			}
			if (link.length() <= IntentPolicy.MAX_DATA_LENGTH) return link;
			d = d.substring(0, d.length() * 3 / 4).trim();
		}
		return null;
	}

	/** The setting's values: auto (Gemini follows the driver), or one language it starts and stays in. */
	public static final String LANG_AUTO = "auto", LANG_LT = "lt", LANG_EN = "en";
	public static final String[] LANG_VALUES = {LANG_AUTO, LANG_LT, LANG_EN};

	/** The voices offered, by Google's names; the first (empty) is Gemini's own default. */
	public static final String[] VOICES = {"", "Kore", "Puck", "Charon", "Aoede"};

	/** The setting's place in {@link #VOICES}; anything unknown is the default. */
	public static int voiceIndex(@Nullable String pref) {
		for (int i = 1; i < VOICES.length; i++) {
			if (VOICES[i].equals(pref)) return i;
		}
		return 0;
	}

	/** The voice name the connection's setup gets, null for Gemini's default: only a name from {@link #VOICES}. */
	@Nullable
	public static String voice(@Nullable String pref) {
		int i = voiceIndex(pref);
		return (i == 0) ? null : VOICES[i];
	}

	/** The setting's place in {@link #LANG_VALUES}; anything unknown is auto. */
	public static int langIndex(@Nullable String pref) {
		for (int i = 0; i < LANG_VALUES.length; i++) {
			if (LANG_VALUES[i].equals(pref)) return i;
		}
		return 0;
	}

	/**
	 * The language code the connection's setup gets, null for none. Only a code the server is known to take
	 * (a code it does not know makes it refuse the whole conversation): the others go by the instruction.
	 */
	@Nullable
	public static String languageCode(@Nullable String pref) {
		return LANG_LT.equals(pref) ? "lt" : null;
	}

	/**
	 * What Gemini is told about its job. [lang]: the language setting; [now]: the local date and time, for
	 * "today" and "tomorrow".
	 */
	@NonNull
	public static String instruction(@Nullable String lang, @NonNull String now) {
		String name = LANG_LT.equals(lang) ? "Lithuanian" : LANG_EN.equals(lang) ? "English" : null;
		return "You are the voice assistant of a car's screen. The driver talks to you while driving and hears you "
				+ "over the car's speakers.\n"
				+ ((name == null) ? "- Answer in the language the driver speaks.\n"
				: "- Speak " + name + ", unless the driver clearly speaks to you in another language.\n")
				+ "- Be brief: one or two short sentences, no lists, nothing to read.\n"
				+ "- A route: call " + NAVIGATE + ". Kind home or work for the driver's own home or work, otherwise kind "
				+ "place with the place or address as it was said.\n"
				+ "- The nearest pharmacy, fuel or charging station, café, shop or any place nearby: you don't know where "
				+ "the car is, but Waze does and searches around it. Call " + NAVIGATE + " with kind place and only the "
				+ "kind of place as the destination, in the driver's language (\"vaistinė\", \"pharmacy\"), then say you "
				+ "are leading to the nearest one. Never say that you don't know the location.\n"
				+ "- The car's music or video: call " + MEDIA + ". It is paused while you talk; play means it continues "
				+ "when this conversation ends.\n"
				+ "- You have Google Search: use it for the weather, news, opening hours, results and other current facts, "
				+ "and never say that you cannot look things up.\n"
				+ "- You cannot call, send messages or read the calendar yet: say so in a few words when asked.\n"
				+ "- After a function, confirm in a few words what you did.\n"
				+ "- When the driver says goodbye or thanks you with nothing more to ask, or asked only for a route or "
				+ "for the music and that is done, say a very short goodbye and call "
				+ me.aap.fermata.projection.live.GeminiLiveSession.END_TOOL + ".\n"
				+ "Now: " + now + ".";
	}
}
