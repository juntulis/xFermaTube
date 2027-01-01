package me.app.fermatax.auto.projui;

import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * xFermaTube Projection: what the car screen's own controls (the edge menu {@code XfProjMenu}, the
 * dashboard {@code XfProjDashboard}, the settings sheet {@code XfProjSettingsSheet}) may ask of the
 * projection UI. Implemented by {@code XfProjectionUi}; every call on the main thread.
 * <p>
 * "Our side" is our car UI (YouTube, Web, with A/V sync); "the side app" is another phone app
 * (Waze, the dialer…) shown next to it when the split is open.
 */
public interface XfProjHost {
	/** Where to open: the left or right half of the car screen, or wherever it is now. */
	int SIDE_DEFAULT = 0;
	int SIDE_LEFT = 1;
	int SIDE_RIGHT = 2;

	// ------------------------------------------------------------ preferences (xf_projection)

	/** "dashboard" (default): start with the dashboard full screen; "split": dashboard + the side app. */
	String PREF_START_MODE = "start_mode";
	/** The side app opened by default (package name; the existing split_app preference). */
	String PREF_SIDE_APP = "split_app";
	/** Our side's default share of the width, 0.3–0.8 (the existing split_fraction preference). */
	String PREF_SPLIT_FRACTION = "split_fraction";
	/** "driver" (default, the left edge) or "right": where the menu rail sits. */
	String PREF_MENU_EDGE = "menu_edge";
	/** The rail's place along its edge, -1 (top) through 0 (middle, default) to 1 (bottom); also set by hold-and-drag. */
	String PREF_MENU_RAIL_Y = "menu_rail_y";
	/** Menu / Back button size in % of 64 × 80 dp: one of {@link #MENU_RAIL_SIZES}. */
	String PREF_MENU_RAIL_SIZE = "menu_rail_size";
	int[] MENU_RAIL_SIZES = {80, 100, 120, 140};
	int DEFAULT_MENU_RAIL_SIZE = 100;
	/** Menu / Back opacity in % while untouched: one of {@link #MENU_RAIL_ALPHAS} (100 = always solid). */
	String PREF_MENU_RAIL_ALPHA = "menu_rail_alpha";
	int[] MENU_RAIL_ALPHAS = {15, 25, 50, 100};
	int DEFAULT_MENU_RAIL_ALPHA = 50;
	/**
	 * How Menu and Back look: "rail" (default: two buttons on the edge) or "island" (one floating pill at the
	 * top corner of that edge: Back · the sync delay · Menu; Back held goes to the dashboard).
	 */
	String PREF_MENU_STYLE = "menu_style";
	String MENU_STYLE_RAIL = "rail", MENU_STYLE_ISLAND = "island";

	static boolean menuIsland(@Nullable SharedPreferences prefs) {
		return (prefs != null) && !XfProjRail.on(prefs) && MENU_STYLE_ISLAND.equals(prefs.getString(PREF_MENU_STYLE, MENU_STYLE_RAIL));
	}

	/**
	 * Where the menu island is now, in window coordinates (what the dashboard's header keeps clear of), or
	 * null with the side rail.
	 */
	@Nullable
	default android.graphics.Rect menuIslandRect() {
		return null;
	}

	/** The menu island was laid out (moved, resized, turned on or off): the dashboard keeps clear of it. */
	default void menuIslandMoved() {
	}

	/** The size setting, clamped to the offered range. */
	static int railScale(SharedPreferences prefs) {
		return Math.max(50, Math.min(200, prefs.getInt(PREF_MENU_RAIL_SIZE, DEFAULT_MENU_RAIL_SIZE)));
	}

	/** The rest opacity setting, clamped to 5–100 %. */
	static int railAlpha(SharedPreferences prefs) {
		return Math.max(5, Math.min(100, prefs.getInt(PREF_MENU_RAIL_ALPHA, DEFAULT_MENU_RAIL_ALPHA)));
	}

	/** Seconds before an untouched open menu closes: 4, 6 (default) or 10. */
	String PREF_MENU_TIMEOUT_S = "menu_timeout_s";
	/**
	 * The car screen's colours: "auto" (default: the car's day / night signal, else the app's look), "day" or
	 * "night" (always; the app's own day / night setting is set with it).
	 */
	String PREF_COLOURS = "car_colours";
	String COLOURS_AUTO = "auto", COLOURS_DAY = "day", COLOURS_NIGHT = "night";
	/** Comma-separated menu item ids in order, see {@link #MENU_ITEMS}; missing = the default order. */
	String PREF_MENU_ITEMS = "menu_items";
	/** Comma-separated phone app packages on the dashboard's "Phone apps" row; missing = side app + dialer. */
	String PREF_DASH_APPS = "dash_apps";
	/** Comma-separated recently opened side app packages, newest first (kept by the host, max 4). */
	String PREF_RECENT_APPS = "recent_apps";

	/** Menu item ids, in the default order. Back is always visible in the footer. */
	String[] MENU_ITEMS = {"back", "dashboard", "youtube", "web", "history", "bookmarks", "phone", "recent",
			"sync", "settings"};

	@NonNull
	SharedPreferences prefs();

	// ------------------------------------------------------------ our side

	/**
	 * One Back: closes the topmost layer (edge menu, settings sheet, app picker); else Back in the pane
	 * touched last (falls through to our side when the side app doesn't take it); else the dashboard.
	 */
	void back();

	/** Same rule as {@link #back()}. */
	void backActive();

	void showDashboard();

	boolean isDashboardShown();

	boolean backToDashboard();

	@Nullable String ourSection();

	@Nullable String nowPlayingTitle();

	/** The picture (https) of what plays or pauses now, or null. */
	@Nullable
	default String nowPlayingArt() {
		return null;
	}

	boolean isPlaying();

	@Nullable String webSiteHost();

	/** These open on our side and hide the dashboard. */
	void openYoutube();

	void openWeb();

	/** Video files kept on the phone, played with the same sound sync (2026-12-19). */
	default void openFiles() {
	}

	/**
	 * Our side (YouTube / Web as it is) comes into view: the dashboard goes, nothing is reset or reloaded.
	 * For callers that then load a page themselves (Continue watching's resume).
	 */
	void showOurSide();

	/** YouTube on our side as it is (no reset to its home page); opened first when another page shows. */
	default void showYoutube() {
		openYoutube();
	}

	void openYoutubeHistory();

	void openWebBookmarks();

	/**
	 * The car's Settings sheet ({@code XfProjSettingsSheet}) over what shows now, on tab (one of its TAB_ ids; null:
	 * the first, Sync). Back closes it to the same screen.
	 */
	void showSettings(@Nullable String tab);

	/** The app's settings in the car: the same Settings sheet (the phone's Settings page stays on the phone). */
	default void openAppSettings() {
		showSettings(null);
	}

	/** The current sync delay for the menu chip, e.g. "−140 ms", or null if unknown. */
	@Nullable
	String syncLabel();

	/**
	 * Moves the projection's audio delay by deltaMs (clamped by the sync settings); the live audio path
	 * picks it up. Returns the new delay in ms.
	 */
	int adjustSync(int deltaMs);

	/** Which link the delay is for: "USB", "Wi‑Fi", or null when the car didn't say. */
	@Nullable
	String syncProfile();

	// ------------------------------------------------------------ playback (the dashboard's mini player)

	/** Play / pause what plays now (nothing if nothing does). */
	void togglePlay();

	/** Plays what is paused; never pauses (a toggle can, when the player is between states). */
	default void resumePlay() {
		if (!isPlaying()) togglePlay();
	}

	/** Seeks what plays now by deltaMs (negative = back), within the item. */
	void seekBy(long deltaMs);

	/** {positionMs, durationMs} of what plays now (duration 0 if unknown), or null when nothing plays or pauses. */
	@Nullable
	long[] playbackPosition();

	/** Runs r on the main thread when the play state, the item's metadata or its timeline change. */
	void addPlaybackListener(@NonNull Runnable r);

	void removePlaybackListener(@NonNull Runnable r);

	/** Moves our side to {@code side} (swapping the split); opens the default side app if the split is closed. */
	void moveOurSide(int side);

	// ------------------------------------------------------------ the side app

	/** Opens a phone app next to our UI, on {@code side} (swaps if needed), and opens the split. */
	void openSideApp(@NonNull String pkg, int side);

	/**
	 * A call: its own screen (pkg's, e.g. Samsung's call screen) moves from the phone to the side, as the phone
	 * shows it. shown gets true once it's there, false if not (the call card then stays).
	 */
	void showCallScreen(@NonNull String pkg, @Nullable android.app.PendingIntent content,
			@NonNull java.util.function.Consumer<Boolean> shown);

	/**
	 * A tapped message notification: its conversation (content, or pkg's start screen without it) opens on the
	 * side, beside our app, which keeps playing on its side.
	 */
	void openMessage(@NonNull String pkg, @Nullable android.app.PendingIntent content);

	/** The message that just came is seen on the dashboard, so it needs no card at the top. */
	default boolean dashboardShows(@NonNull me.aap.fermata.xf.XfNotifState.Message m) {
		return false;
	}

	/** Opens the reply (keyboard or voice, then Send) to a message. */
	default void replyTo(@NonNull me.aap.fermata.xf.XfNotifState.Message m) {
	}

	/** The call ended: the side gets back what it showed before the call. */
	void callScreenEnded();

	/**
	 * A phone app opened by any path (the app list, the menu, the dashboard, the wheel's keys, the call card):
	 * on side, or with SIDE_DEFAULT on its own place ({@link #appPlace}) and width. The side app beside our side:
	 * the new app takes our side's place (the side app moves over when the new one's side is its side). Two apps
	 * open: it replaces the one on its side. Where the phone can't show two, it replaces the side app.
	 */
	default void openAppAt(@NonNull String pkg, int side) {
		openSideApp(pkg, side);
	}

	/** The side app closed itself (or by Back): the split closes, or a second app beside it stays. */
	default void sideAppClosed() {
		closeSplit();
	}

	/** A phone app over the whole screen. */
	default void openAppFull(@NonNull String pkg) {
		openSideApp(pkg, SIDE_DEFAULT);
	}

	/** The new side menu folded or unfolded: the home screen keeps clear of it. */
	default void railInsetChanged() {
	}

	/**
	 * + the app's key: its own place ("l", "r", "f" = the whole screen), set in Settings' "App place and width"
	 * or the app list's question; it opens there every time (never moved by where it was last).
	 */
	String PREF_APP_PLACE = "app_place:";
	/** + the app's key: its window's share of the width (float), set with its place. */
	String PREF_APP_SHARE = "app_share:";
	/** The phone app's place and width until the user sets them: on the left, 40 %. */
	String DIALER_PLACE = "l";
	float DIALER_SHARE = 0.4f;

	/** pkg's own place: "l", "r", "f", or "" when none is set (the phone app: on the left until set). */
	@NonNull
	default String appPlace(@NonNull String pkg) {
		String at = prefs().getString(PREF_APP_PLACE + pkg, "");
		if ((at == null) || at.isEmpty()) return pkg.equals(dialerApp()) ? DIALER_PLACE : "";
		return at;
	}

	/** pkg's own width (its share of the screen, 0.2–0.8), or 0 when none is set (the phone app: 40 % until set). */
	default float appShare(@NonNull String pkg) {
		float s = XfProjPlan.share(prefs().getFloat(PREF_APP_SHARE + pkg, 0f));
		if ((s == 0f) && pkg.equals(dialerApp())) return DIALER_SHARE;
		return s;
	}

	/** Our side's share of the width, with the split open. */
	default void setOurShare(float share) {
	}

	/** The package shown on the side, or null. */
	@Nullable
	String sideApp();

	/** The default dialer's package (for "Phone"), or null. */
	@Nullable
	String dialerApp();

	boolean isSplitOpen();

	/** True when our UI is on the right and the side app on the left. */
	boolean isSwapped();

	void closeSplit();

	/** Called by the settings sheet after it changed a preference, so the UI applies it. */
	void onSettingsChanged();

	/**
	 * The whole car screen's top-level FrameLayout (above both sides): menus, sheets and drag
	 * overlays are added here as MATCH_PARENT children and removed when done.
	 */
	@NonNull
	android.widget.FrameLayout overlayRoot();

	/**
	 * The dashboard's mic: the same as the car's voice key, the voice assistant chosen in the settings (Gemini Live
	 * by default; a second press stops it). With the assistant Off, "Where to?": listens for a destination, shows it
	 * with Cancel for a moment, then navigates there with Waze on the side.
	 */
	default void startVoiceAssistant() {
	}

	/** The car keyboard and dictation for the message reply composer; null if not available (yet). */
	@Nullable
	default XfProjReplyComposer.Input replyInput() {
		return null;
	}
}
