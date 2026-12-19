package me.aap.fermata.xf;

import android.text.SpannableString;
import android.text.Spanned;

import androidx.annotation.Nullable;

import java.util.Map;
import java.util.WeakHashMap;

import me.aap.utils.pref.PreferenceSet;
import me.aap.utils.pref.PreferenceView;

/**
 * xFermaTube: what the phone Settings tell the glass decorator about a row, carried as an invisible span on the row's
 * title (Opts.ctitle), so the generic preference framework needs no new fields: a section header's accent colour, a
 * custom row that is a card row and not a header, and the car setup status card with its level. Pages opened from a
 * section get the section's accent through {@link #setAccent}.
 */
public final class XfSettingsMarks {
	public static final int ORANGE = 0xFFFF9F43;
	public static final int RED = 0xFFFF4E45;
	public static final int BLUE = 0xFF6EA8FF;
	public static final int VIOLET = 0xFFB48CFF;
	public static final int TEAL = 0xFF4FD6D6;
	public static final int GRAY = 0xFF8892A0;
	public static final int GREEN = 0xFF3EE6A0;
	public static final int AMBER = 0xFFF5B942;

	public static final int HEADER = 0;
	/** A custom view row (ViewOpts) drawn as a card row, not as a section header. */
	public static final int ROW = 1;
	/** The car setup status card; the value is 0 all set, 1 something to check, 2 something to fix. */
	public static final int STATUS = 2;
	/** A row with its own accent (a section's row on the main page), whatever the group it stands in. */
	public static final int ACCENT = 3;

	private static final Map<PreferenceSet, Integer> accents = new WeakHashMap<>();

	private XfSettingsMarks() {
	}

	public static final class Mark {
		public final int kind;
		public final int value;

		Mark(int kind, int value) {
			this.kind = kind;
			this.value = value;
		}
	}

	public static CharSequence header(CharSequence text, int accent) {
		return mark(text, HEADER, accent);
	}

	public static CharSequence row(CharSequence text) {
		return mark(text, ROW, 0);
	}

	public static CharSequence status(CharSequence text, int level) {
		return mark(text, STATUS, level);
	}

	public static CharSequence accent(CharSequence text, int accent) {
		return mark(text, ACCENT, accent);
	}

	private static CharSequence mark(CharSequence text, int kind, int value) {
		SpannableString s = new SpannableString((text == null) ? "" : text);
		s.setSpan(new Mark(kind, value), 0, s.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
		return s;
	}

	@Nullable
	public static Mark of(@Nullable PreferenceView.Opts o) {
		if ((o == null) || !(o.ctitle instanceof Spanned s)) return null;
		Mark[] m = s.getSpans(0, s.length(), Mark.class);
		return (m.length == 0) ? null : m[0];
	}

	public static boolean is(@Nullable PreferenceView.Opts o, int kind) {
		Mark m = of(o);
		return (m != null) && (m.kind == kind);
	}

	/** The accent of a page and of the pages opened from it. */
	public static void setAccent(PreferenceSet set, int accent) {
		synchronized (accents) {
			accents.put(set, accent);
		}
	}

	/** The accent of this page or of the nearest page it was opened from; 0 when none. */
	public static int accentOf(@Nullable PreferenceSet set) {
		synchronized (accents) {
			for (PreferenceSet s = set; s != null; s = s.getParent()) {
				Integer a = accents.get(s);
				if (a != null) return a;
			}
		}
		return 0;
	}
}
