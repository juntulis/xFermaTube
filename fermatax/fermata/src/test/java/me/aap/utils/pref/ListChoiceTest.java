package me.aap.utils.pref;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.List;

import me.aap.utils.function.IntSupplier;
import me.aap.utils.pref.PreferenceStore.Pref;

/**
 * The phone's list choices: up to four short options are buttons in the row, anything else opens the sheet; choosing
 * stores the value exactly as the old menu did (one store call, the store tells its listeners, none for the value
 * already stored).
 */
@RunWith(RobolectricTestRunner.class)
public class ListChoiceTest {
	private static final Pref<IntSupplier> PREF = Pref.i("LIST_CHOICE_TEST", 1);

	// The rule: inline or the sheet

	@Test
	public void upToFourShortOptionsAreButtonsInTheRow() {
		assertTrue(ListChoice.isInline(labels("Left", "Right")));
		assertTrue(ListChoice.isInline(labels("Start", "Center", "End")));
		assertTrue(ListChoice.isInline(labels("Small", "Medium", "Large", "Extra large")));
		assertTrue(ListChoice.isInline(labels("Gemini", "Claude", "System default", "Off")));
	}

	@Test
	public void moreOptionsOrLongLabelsOpenTheSheet() {
		assertFalse("five options", ListChoice.isInline(labels("1", "2", "3", "4", "5")));
		assertFalse("a long label", ListChoice.isInline(labels("Short", "A label that is far too long")));
		assertFalse("two lines", ListChoice.isInline(labels("One", "Two\nlines")));
		assertFalse("an empty label", ListChoice.isInline(labels("One", "")));
		assertFalse("nothing to choose from", ListChoice.isInline(labels("Only")));
		assertFalse(ListChoice.isInline(labels()));
		assertEquals(4, ListChoice.MAX_INLINE);
	}

	@Test
	public void buttonsThatDoNotFitTheRowFallBackToTheSheet() {
		assertTrue(ListChoice.fits(300, 300));
		assertTrue(ListChoice.fits(120, 300));
		assertFalse(ListChoice.fits(301, 300));
		assertFalse("a row not measured yet", ListChoice.fits(0, 0));
	}

	// The options: the same as the old menu built

	@Test
	public void entriesFollowTheFilterTheMapAndTheOrder() {
		PreferenceView.ListOpts o = opts(new BasicPreferenceStore(), "Zero", "One", "Two", "Three");
		o.valuesMap = new int[]{10, 11, 12, 13};
		o.valuesFilter = i -> i != 1;
		List<ListChoice.Entry> e = ListChoice.entries(o, id -> "?");
		assertEquals(3, e.size());
		assertEquals("Zero", e.get(0).label);
		assertEquals(10, e.get(0).id);
		assertEquals("Two", e.get(1).label);
		assertEquals(12, e.get(1).id);
		assertEquals(13, e.get(2).id);

		o.cmp = String::compareTo;
		e = ListChoice.entries(o, id -> "?");
		assertEquals("Three", e.get(0).label);
		assertEquals(13, e.get(0).id);
		assertEquals("Zero", e.get(2).label);
	}

	@Test
	public void entriesReadStringResources() {
		PreferenceView.ListOpts o = new PreferenceView.ListOpts();
		o.values = new int[]{7, 8};
		List<ListChoice.Entry> e = ListChoice.entries(o, id -> "res" + id);
		assertEquals("res7", e.get(0).label);
		assertEquals(0, e.get(0).id);
		assertEquals("res8", e.get(1).label);
		assertEquals(1, e.get(1).id);
	}

	// Choosing

	@Test
	public void choosingStoresTheValueAndTellsTheListenersOnce() {
		BasicPreferenceStore store = new BasicPreferenceStore();
		PreferenceView.ListOpts o = opts(store, "A", "B", "C");
		List<Integer> heard = new ArrayList<>();
		PreferenceStore.Listener l = (s, prefs) -> {
			if (prefs.contains(PREF)) heard.add(s.getIntPref(PREF));
		};
		store.addBroadcastListener(l);

		assertTrue(ListChoice.select(o, 2));
		assertEquals(2, store.getIntPref(PREF));
		assertEquals(List.of(2), heard);

		// The option already stored: no store call, as in the old menu
		assertFalse(ListChoice.select(o, 2));
		assertEquals(List.of(2), heard);

		assertTrue(ListChoice.select(o, 0));
		assertEquals(0, store.getIntPref(PREF));
		assertEquals(List.of(2, 0), heard);
	}

	@Test
	public void tappingAButtonPicksItsOptionAndShowsItChosen() {
		Context ctx = RuntimeEnvironment.getApplication();
		BasicPreferenceStore store = new BasicPreferenceStore();
		PreferenceView.ListOpts o = opts(store, "A", "B", "C");
		List<ListChoice.Entry> entries = ListChoice.entries(o, id -> "?");
		ListChoiceUi.Group[] g = new ListChoiceUi.Group[1];
		g[0] = new ListChoiceUi.Group(ctx, ListChoice.Style.of(true, 0xFFFF9F43, 0xFFFFFFFF), "Title", entries, id -> {
			ListChoice.select(o, id);
			g[0].setValue(store.getIntPref(PREF));
		});
		assertNull("nothing chosen before the stored value is shown", g[0].getValue());
		g[0].setValue(store.getIntPref(PREF));
		assertEquals(Integer.valueOf(1), g[0].getValue());
		assertTrue(g[0].button(1).isSelected());
		assertFalse(g[0].button(0).isSelected());

		assertTrue(g[0].button(2).performClick());
		assertEquals(2, store.getIntPref(PREF));
		assertEquals(Integer.valueOf(2), g[0].getValue());
		assertTrue(g[0].button(2).isSelected());
		assertFalse(g[0].button(1).isSelected());

		// Every button can be focused and tapped, and names itself; the group names the row
		for (int i = 0; i < 3; i++) {
			assertTrue(g[0].button(i).isFocusable());
			assertTrue(g[0].button(i).isClickable());
			assertEquals(entries.get(i).label, g[0].button(i).getText().toString());
		}
		assertEquals("Title", g[0].getContentDescription().toString());
		assertTrue(g[0].neededWidth() > 0);
	}

	@Test
	public void chosenButtonKeepsItsTextColourWhenTheRowIsStyled() {
		Context ctx = RuntimeEnvironment.getApplication();
		ListChoice.Style style = ListChoice.Style.of(false, 0xFFC2410C, 0xFF0F172A);
		ListChoiceUi.Group g = new ListChoiceUi.Group(ctx, style, "Title", labels("A", "B"), id -> {
		});
		g.setValue(0);
		// What the settings decorator does to every text of a row
		g.button(0).setTextColor(0xFF0F172A);
		assertEquals(style.onAccent, g.button(0).getCurrentTextColor());
		assertEquals(style.text, g.button(1).getCurrentTextColor());
	}

	@Test
	public void sheetListsEveryOptionMarksTheChosenAndPicks() {
		Context ctx = RuntimeEnvironment.getApplication();
		List<ListChoice.Entry> entries = labels("One", "Two", "Three", "Four", "Five");
		int[] picked = {-1};
		View sheet = ListChoiceUi.sheetView(ctx, ListChoice.Style.of(true, 0xFFFF9F43, 0xFFFFFFFF), "Our side", entries,
				3, id -> picked[0] = id);
		assertNotNull("the row's title is the sheet's", find(sheet, "Our side"));
		List<View> selected = new ArrayList<>();
		for (ListChoice.Entry e : entries) {
			TextView label = find(sheet, e.label);
			assertNotNull(e.label, label);
			View row = clickable(label);
			assertNotNull(e.label, row);
			assertTrue(row.isFocusable());
			if (row.isSelected()) selected.add(row);
		}
		assertEquals("one option is the chosen one", 1, selected.size());
		assertEquals(clickable(find(sheet, "Four")), selected.get(0));

		assertTrue(clickable(find(sheet, "Two")).performClick());
		assertEquals(1, picked[0]);
	}

	// The row with the buttons in it, laid out by the real ConstraintLayout

	@Test
	public void buttonsSitUnderTheRowsTextsAndFillItsWidth() {
		Context ctx = RuntimeEnvironment.getApplication();
		androidx.constraintlayout.widget.ConstraintLayout row = listRow(ctx, "Size", "How big the menu is drawn");
		ListChoiceUi.Group g = group(ctx, "Small", "Medium", "Large", "Extra large");
		ListChoiceUi.attach(row, g);
		ListChoiceUi.arrange(row, g, true, false);
		measure(row, 1000);

		View title = row.findViewById(me.aap.utils.R.id.pref_title);
		View sub = row.findViewById(me.aap.utils.R.id.pref_subtitle);
		View icon = row.findViewById(me.aap.utils.R.id.pref_icon);
		View arrow = row.findViewById(me.aap.utils.R.id.pref_value);
		String where = "title " + title.getTop() + ".." + title.getBottom() + " sub " + sub.getTop() + ".." +
				sub.getBottom() + " icon " + icon.getTop() + ".." + icon.getBottom() + " group " + g.getTop() + ".." +
				g.getBottom() + " row " + row.getMeasuredHeight();
		assertEquals(where, 20, title.getTop());
		assertTrue(where, sub.getTop() >= title.getBottom());
		assertTrue(where, g.getTop() > sub.getBottom());
		assertTrue(where, g.getTop() >= icon.getBottom());
		assertTrue(where, icon.getTop() >= title.getTop());
		assertEquals(where, row.getMeasuredHeight() - 20, g.getBottom());
		assertEquals("the buttons take the row's whole width", 1000 - 2 * 30, g.getWidth());
		assertTrue(g.getHeight() > 0);
		assertEquals("no arrow beside the buttons", View.INVISIBLE, arrow.getVisibility());
		assertTrue("the labels fit this row", ListChoice.fits(g.neededWidth(), 1000 - 2 * 30));
		for (int i = 0; i < 4; i++) {
			TextView b = g.button(i);
			assertTrue("button " + i + " shows its whole label",
					b.getWidth() - b.getPaddingLeft() - b.getPaddingRight() >= b.getPaint().measureText(b.getText().toString()));
		}
		int withButtons = row.getMeasuredHeight();

		// Too narrow for the labels: the plain row with the arrow, which opens the sheet
		ListChoiceUi.arrange(row, g, false, false);
		measure(row, 1000);
		assertEquals(View.GONE, g.getVisibility());
		assertEquals(View.VISIBLE, arrow.getVisibility());
		assertTrue(row.getMeasuredHeight() < withButtons);
		assertFalse(ListChoice.fits(g.neededWidth(), g.neededWidth() - 1));
	}

	@Test
	public void subtitleThatOnlyRepeatsTheValueIsNotShownBesideTheButtons() {
		Context ctx = RuntimeEnvironment.getApplication();
		androidx.constraintlayout.widget.ConstraintLayout row = listRow(ctx, "Edge", "Left");
		ListChoiceUi.Group g = group(ctx, "Left", "Right");
		ListChoiceUi.attach(row, g);
		ListChoiceUi.arrange(row, g, true, true);
		measure(row, 1000);
		View title = row.findViewById(me.aap.utils.R.id.pref_title);
		View sub = row.findViewById(me.aap.utils.R.id.pref_subtitle);
		assertEquals(View.GONE, sub.getVisibility());
		assertTrue("group " + g.getTop() + " title " + title.getBottom(), g.getTop() > title.getBottom());
		assertEquals(row.getMeasuredHeight() - 20, g.getBottom());

		ListChoiceUi.arrange(row, g, false, true);
		measure(row, 1000);
		assertEquals("the plain row says the value again", View.VISIBLE, sub.getVisibility());
		assertTrue(sub.getHeight() > 0);
	}

	private static androidx.constraintlayout.widget.ConstraintLayout listRow(Context ctx, String title, String sub) {
		androidx.constraintlayout.widget.ConstraintLayout row = new androidx.constraintlayout.widget.ConstraintLayout(ctx);
		android.view.LayoutInflater.from(ctx).inflate(me.aap.utils.R.layout.list_pref_layout, row, true);
		row.setPadding(30, 20, 30, 20);
		((TextView) row.findViewById(me.aap.utils.R.id.pref_title)).setText(title);
		((TextView) row.findViewById(me.aap.utils.R.id.pref_subtitle)).setText(sub);
		return row;
	}

	private static ListChoiceUi.Group group(Context ctx, String... labels) {
		ListChoiceUi.Group g = new ListChoiceUi.Group(ctx, ListChoice.Style.of(true, 0xFFFF9F43, 0xFFFFFFFF), "Title",
				labels(labels), id -> {
		});
		g.setValue(0);
		return g;
	}

	private static void measure(View row, int width) {
		row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		row.layout(0, 0, width, row.getMeasuredHeight());
	}

	// Only the phone's Settings ask for it

	@Test
	public void onlyAHostAdapterChangesTheListAndTheMenuCodeIsKept() throws Exception {
		String view = source("me/aap/utils/pref/PreferenceView.java");
		assertTrue(view.contains("(adapter instanceof ListChoice.Host h) ? h.listChoiceStyle() : null"));
		assertTrue(view.contains("if ((style != null) && showListSheet(o, style, changed)) return;"));
		// The old popup menu is still what any other list (and the car screen) gets
		int click = view.indexOf("showListSheet(o, style, changed)) return;");
		assertTrue(view.indexOf("OverlayMenu menu = a.createMenu(this);", click) > click);
		assertTrue(view.indexOf("o.store.applyIntPref(o.removeDefault, o.pref, id);", click) > click);
	}

	private static PreferenceView.ListOpts opts(PreferenceStore store, String... labels) {
		PreferenceView.ListOpts o = new PreferenceView.ListOpts();
		o.store = store;
		o.pref = PREF;
		o.stringValues = labels;
		return o;
	}

	private static List<ListChoice.Entry> labels(String... labels) {
		PreferenceView.ListOpts o = new PreferenceView.ListOpts();
		o.stringValues = labels;
		return ListChoice.entries(o, id -> "?");
	}

	private static TextView find(View v, String text) {
		if ((v instanceof TextView t) && text.contentEquals(t.getText())) return t;
		if (v instanceof ViewGroup g) {
			for (int i = 0, n = g.getChildCount(); i < n; i++) {
				TextView t = find(g.getChildAt(i), text);
				if (t != null) return t;
			}
		}
		return null;
	}

	/** The option's row: the label itself or the nearest parent that takes the tap. */
	private static View clickable(View v) {
		for (View p = v; p != null; p = (p.getParent() instanceof View pv) ? pv : null) {
			if (p.isClickable()) return p;
		}
		return null;
	}

	private static String source(String path) throws Exception {
		java.nio.file.Path root = java.nio.file.Path.of(System.getProperty("user.dir"));
		java.nio.file.Path file = root.resolve("depends/utils/src/main/java").resolve(path);
		if (!java.nio.file.Files.isRegularFile(file)) file = root.resolve("../depends/utils/src/main/java").resolve(path);
		return new String(java.nio.file.Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8);
	}
}
