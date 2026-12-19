package me.aap.utils.pref;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import me.aap.utils.function.IntFunction;

/**
 * xFermaTube: how a list preference is chosen on the phone's Settings. A few short options are buttons in the row
 * itself (one tap, nothing opens); more options, long labels or a row too narrow for the buttons open a bottom sheet.
 * A list shown by an adapter that is not a {@link Host} (every menu, the car screen) keeps the old popup menu.
 * <p>
 * This class is the rule and the store call, without views, so both can be tested; the views are in
 * {@link ListChoiceUi}.
 */
public final class ListChoice {
	/** More options than this never go in the row. */
	public static final int MAX_INLINE = 4;
	/** A label longer than this is not "short": such a list opens the sheet whatever the row's width. */
	public static final int MAX_INLINE_LABEL = 16;

	private ListChoice() {
	}

	/** The adapter of a list that wants the new controls; a null style keeps the old menu. */
	public interface Host {
		@Nullable
		Style listChoiceStyle();
	}

	/** The colours of the buttons and of the sheet, taken from the app's own theme by the host. */
	public static final class Style {
		/** Text of an option, and of the sheet's title. */
		public final int text;
		/** A button that is not chosen. */
		public final int button;
		/** The chosen button, and the text and check mark of the chosen option in the sheet. */
		public final int accent;
		/** Text on the chosen button. */
		public final int onAccent;
		public final int sheet;
		/** An option's card in the sheet. */
		public final int option;
		/** The chosen option's card in the sheet. */
		public final int optionChosen;
		public final int handle;
		public final int ripple;

		private Style(int text, int button, int accent, int onAccent, int sheet, int option, int optionChosen,
				int handle, int ripple) {
			this.text = text;
			this.button = button;
			this.accent = accent;
			this.onAccent = onAccent;
			this.sheet = sheet;
			this.option = option;
			this.optionChosen = optionChosen;
			this.handle = handle;
			this.ripple = ripple;
		}

		/**
		 * @param night  the app's dark look
		 * @param accent the colour of what is switched on (the same as the switches), readable on the page
		 * @param text   the app's primary text colour
		 */
		public static Style of(boolean night, int accent, int text) {
			int soft = (accent & 0x00FFFFFF) | (night ? 0x2E000000 : 0x26000000);
			return night ?
					new Style(text, 0xFF283041, accent, 0xFF04263A, 0xFF1D2330, 0xFF151922, soft, 0x55FFFFFF, 0x22FFFFFF) :
					new Style(text, 0x140F172A, accent, 0xFFFFFFFF, 0xFFF1F5F9, 0xFFFFFFFF, soft, 0x550F172A, 0x1A000000);
		}
	}

	/** One option: what is stored and what is shown. */
	public static final class Entry {
		public final int id;
		public final String label;

		Entry(int id, String label) {
			this.id = id;
			this.label = label;
		}
	}

	/**
	 * The options in the order they are shown, built exactly as the old menu builds them: filtered, mapped to the
	 * stored values, sorted when the list has a comparator, and one entry for a label that comes twice.
	 *
	 * @param text a string resource's text
	 */
	static List<Entry> entries(PreferenceView.ListOpts o, IntFunction<String> text) {
		Map<String, Integer> map = (o.cmp == null) ? new LinkedHashMap<>() : new TreeMap<>(o.cmp);
		if (o.values != null) {
			for (int i = 0; i < o.values.length; i++) {
				if (!o.valuesFilter.apply(i)) continue;
				map.put(text.apply(o.values[i]), (o.valuesMap == null) ? i : o.valuesMap[i]);
			}
		} else if (o.stringValues != null) {
			for (int i = 0; i < o.stringValues.length; i++) {
				if (!o.valuesFilter.apply(i)) continue;
				map.put(o.stringValues[i], (o.valuesMap == null) ? i : o.valuesMap[i]);
			}
		}
		List<Entry> list = new ArrayList<>(map.size());
		for (Map.Entry<String, Integer> e : map.entrySet()) list.add(new Entry(e.getValue(), e.getKey()));
		return list;
	}

	/**
	 * Up to four short one-line options may be buttons in the row. Whether they really fit is known only when the row
	 * is measured ({@link #fits}); a single option is nothing to choose from and stays a plain row.
	 */
	static boolean isInline(List<Entry> entries) {
		int n = entries.size();
		if ((n < 2) || (n > MAX_INLINE)) return false;
		for (Entry e : entries) {
			if ((e.label == null) || e.label.isEmpty() || (e.label.length() > MAX_INLINE_LABEL)) return false;
			if (e.label.indexOf('\n') >= 0) return false;
		}
		return true;
	}

	/** The buttons stay in the row only while every label is shown whole. */
	static boolean fits(int neededWidth, int rowWidth) {
		return (rowWidth > 0) && (neededWidth <= rowWidth);
	}

	/**
	 * Stores the chosen option, as the old menu does: the same call, and none when the option is already the stored
	 * one. The store tells its listeners.
	 *
	 * @return true if the value changed
	 */
	static boolean select(PreferenceView.ListOpts o, int id) {
		if (id == o.store.getIntPref(o.pref)) return false;
		o.store.applyIntPref(o.removeDefault, o.pref, id);
		return true;
	}
}
