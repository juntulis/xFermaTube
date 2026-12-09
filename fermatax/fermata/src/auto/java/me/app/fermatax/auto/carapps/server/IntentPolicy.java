package me.app.fermatax.auto.carapps.server;

/**
 * Which intents the app may start on the side display through the shell (startIntentHere): only Waze navigation
 * links into Waze and the voice assistant. The shell can start almost anything, so everything else is refused.
 */
public final class IntentPolicy {

	public static final String ACTION_VIEW = "android.intent.action.VIEW";
	public static final String ACTION_VOICE_COMMAND = "android.intent.action.VOICE_COMMAND";
	public static final String ACTION_ASSIST = "android.intent.action.ASSIST";
	public static final String WAZE_PACKAGE = "com.waze";
	public static final String WAZE_SCHEME = "waze://";
	public static final int MAX_DATA_LENGTH = 600;

	private IntentPolicy() {
	}

	public static boolean allows(String action, String data, String pkg) {
		if (action == null) return false;
		switch (action) {
			case ACTION_VIEW:
				return WAZE_PACKAGE.equals(pkg) && isWazeLink(data);
			case ACTION_VOICE_COMMAND:
			case ACTION_ASSIST:
				return (data == null) && (pkg == null || pkg.isEmpty());
			default:
				return false;
		}
	}

	/** A waze:// link on one line: no spaces or control characters that could split or confuse the am arguments. */
	static boolean isWazeLink(String data) {
		if (data == null || data.length() > MAX_DATA_LENGTH || !data.startsWith(WAZE_SCHEME)) return false;
		for (int i = 0; i < data.length(); i++) {
			char c = data.charAt(i);
			if (Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)) return false;
		}
		return true;
	}
}
