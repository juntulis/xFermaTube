package me.aap.fermata.xf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * xFermaTube: the car screen's own settings (prefs file "xf_projection") as the phone Settings edit them. The
 * same key strings and values as the car side (auto source set: XfProjHost PREF_*, XfMotion.PREF_REDUCE_MOTION,
 * AssistantChoice), copied here because the phone settings live in the main source set and must not import the
 * auto classes. Keep both in step.
 */
public final class XfCarPrefKeys {
	public static final String PREFS = "xf_projection";

	/** "dashboard" (default) or "split". */
	public static final String START_MODE = "start_mode";
	public static final String START_DASHBOARD = "dashboard";
	public static final String START_SPLIT = "split";
	/** The side app's package; default Waze. */
	public static final String SIDE_APP = "split_app";
	public static final String SIDE_APP_DEFAULT = "com.waze";
	/** Our side's share of the width, 0.3–0.8 (float, default 0.5). */
	public static final String SPLIT_FRACTION = "split_fraction";
	public static final int[] SPLIT_PERCENTS = {30, 40, 50, 60, 70, 80};
	/** "driver" (default, the left edge) or "right". */
	public static final String MENU_EDGE = "menu_edge";
	public static final String EDGE_LEFT = "driver";
	public static final String EDGE_RIGHT = "right";
	/** The rail's place along its edge: -1 top, 0 middle (default), 1 bottom (float; hold-and-drag sets between). */
	public static final String MENU_RAIL_Y = "menu_rail_y";
	public static final float[] RAIL_PLACES = {-1f, 0f, 1f};
	/** Menu / Back size in %. */
	public static final String MENU_RAIL_SIZE = "menu_rail_size";
	public static final int[] RAIL_SIZES = {80, 100, 120, 140};
	public static final int RAIL_SIZE_DEFAULT = 100;
	/** Menu / Back opacity in % while untouched (100 = solid). */
	public static final String MENU_RAIL_ALPHA = "menu_rail_alpha";
	public static final int[] RAIL_ALPHAS = {15, 25, 50, 100};
	public static final int RAIL_ALPHA_DEFAULT = 25;
	/** Seconds before an untouched open menu closes. */
	public static final String MENU_TIMEOUT_S = "menu_timeout_s";
	public static final int[] MENU_TIMEOUTS = {4, 6, 10};
	public static final int MENU_TIMEOUT_DEFAULT = 6;
	/** Comma-separated menu item ids in order; missing = all of {@link #MENU_ITEMS}. */
	public static final String MENU_ITEMS_KEY = "menu_items";
	public static final String[] MENU_ITEMS = {"back", "dashboard", "youtube", "web", "history", "bookmarks", "phone",
			"recent", "sync", "settings"};
	/** Reduce motion on the car screen (boolean, default off). */
	public static final String REDUCE_MOTION = "reduce_motion";
	/** The car's voice key: "gemini" (default), "claude", "system" or "off". */
	public static final String ASSISTANT = "assistant";
	public static final String[] ASSISTANTS = {"gemini", "claude", "system", "off"};
	/** Gemini's navigation goes to Waze instead of Google Maps (boolean, default on). */
	public static final String GEMINI_NAV_WAZE = "gemini_nav_waze";

	private XfCarPrefKeys() {
	}

	/** The index of the value closest to v. */
	public static int nearest(int[] values, int v) {
		int best = 0;
		for (int i = 1; i < values.length; i++) {
			if (Math.abs(values[i] - v) < Math.abs(values[best] - v)) best = i;
		}
		return best;
	}

	/** Top (0), middle (1) or bottom (2) for a stored rail place, as the car sheet shows it. */
	public static int railPlaceIndex(float y) {
		return (y < -.33f) ? 0 : (y > .33f) ? 2 : 1;
	}

	public static int assistantIndex(String v) {
		for (int i = 0; i < ASSISTANTS.length; i++) if (ASSISTANTS[i].equals(v)) return i;
		return 0;
	}

	/** Width share (0.3–0.8) to the nearest offered percent. */
	public static int splitPercent(float fraction) {
		return SPLIT_PERCENTS[nearest(SPLIT_PERCENTS, Math.round(fraction * 100))];
	}

	/** The menu group, as the car sheet keeps them (items move only within their group). */
	static int menuGroup(String id) {
		return switch (id) {
			case "back" -> 0;
			case "dashboard" -> 1;
			case "youtube", "web" -> 2;
			case "history", "bookmarks" -> 3;
			case "phone", "recent" -> 4;
			default -> 5;
		};
	}

	/** The items the car menu shows (stored value or null = default). "sync" is never shown there. */
	public static Set<String> enabledMenuItems(String stored) {
		Set<String> on = new LinkedHashSet<>();
		on.add("back");
		List<String> known = Arrays.asList(MENU_ITEMS);
		String csv = (stored == null) ? String.join(",", known) : stored;
		for (String id : csv.split(",")) {
			id = id.trim();
			if (!id.equals("sync") && known.contains(id)) on.add(id);
		}
		return on;
	}

	/**
	 * The stored menu list after turning one item on or off, in the order the car sheet would save it: the stored
	 * order first, the rest in the default order, sorted by group; Back is always in.
	 */
	public static String toggleMenuItem(String stored, String id, boolean on) {
		Set<String> enabled = enabledMenuItems(stored);
		List<String> order = new ArrayList<>(enabled);
		for (String k : MENU_ITEMS) if (!k.equals("sync") && !order.contains(k)) order.add(k);
		order.sort((a, b) -> Integer.compare(menuGroup(a), menuGroup(b)));
		if (!"back".equals(id)) {
			if (on) enabled.add(id);
			else enabled.remove(id);
		}
		order.retainAll(enabled);
		return String.join(",", order);
	}
}
