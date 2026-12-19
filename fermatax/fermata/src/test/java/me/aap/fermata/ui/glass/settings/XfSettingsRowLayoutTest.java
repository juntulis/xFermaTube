package me.aap.fermata.ui.glass.settings;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.constraintlayout.widget.ConstraintLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import me.aap.utils.pref.PreferenceView;

/**
 * A settings row with a subtitle and no title or chevron (the Check car setup note): the subtitle must keep the
 * row's width. Measured without the fix it got 0 px, wrapped a character a line and drew one tall empty card.
 */
@RunWith(RobolectricTestRunner.class)
public class XfSettingsRowLayoutTest {
	private static final int WIDTH = 1000;

	@Test
	public void subtitleWithChevronAndNoTitleKeepsTheRowWidth() {
		ConstraintLayout row = note();
		row.findViewById(me.aap.utils.R.id.pref_value).setVisibility(View.VISIBLE);
		XfSettingsStyle.fitText(row);
		measure(row);
		View chevron = row.findViewById(me.aap.utils.R.id.pref_value);
		assertTrue("subtitle width " + subtitle(row).getMeasuredWidth(),
				subtitle(row).getMeasuredWidth() > WIDTH / 2);
		assertTrue("chevron at " + chevron.getLeft(), chevron.getRight() >= WIDTH - 1);
	}

	@Test
	public void rowWithNothingToShowIsBlank() {
		PreferenceView.ButtonOpts empty = new PreferenceView.ButtonOpts();
		empty.hideChevron = true;
		assertTrue(XfSettingsStyle.isBlank(empty));
		empty.ctitle = " ";
		assertTrue(XfSettingsStyle.isBlank(empty));

		PreferenceView.ButtonOpts note = new PreferenceView.ButtonOpts();
		note.subtitle = me.aap.fermata.R.string.xf_setup_intro;
		assertFalse(XfSettingsStyle.isBlank(note));
		PreferenceView.ButtonOpts icon = new PreferenceView.ButtonOpts();
		icon.icon = me.aap.fermata.R.drawable.xf_ic_verified;
		assertFalse(XfSettingsStyle.isBlank(icon));
		assertFalse(XfSettingsStyle.isBlank(new PreferenceView.ViewOpts()));
		assertFalse(XfSettingsStyle.isBlank(new PreferenceView.BooleanOpts()));
	}

	@Test
	public void noteWithoutTitleOrChevronKeepsTheRowWidth() {
		ConstraintLayout row = note();
		XfSettingsStyle.fitText(row);
		measure(row);
		assertTrue("subtitle width " + subtitle(row).getMeasuredWidth(),
				subtitle(row).getMeasuredWidth() > WIDTH / 2);
	}

	@Test
	public void titleWithoutChevronKeepsTheRowWidth() {
		ConstraintLayout row = note();
		TextView title = row.findViewById(me.aap.utils.R.id.pref_title);
		title.setVisibility(View.VISIBLE);
		title.setText("Title");
		XfSettingsStyle.fitText(row);
		measure(row);
		assertTrue("title width " + title.getMeasuredWidth(), title.getMeasuredWidth() > WIDTH / 2);
		assertTrue("subtitle width " + subtitle(row).getMeasuredWidth(),
				subtitle(row).getMeasuredWidth() > WIDTH / 2);
	}

	@Test
	public void rowWithChevronLeavesRoomForIt() {
		ConstraintLayout row = note();
		TextView title = row.findViewById(me.aap.utils.R.id.pref_title);
		title.setVisibility(View.VISIBLE);
		title.setText("Title");
		row.findViewById(me.aap.utils.R.id.pref_value).setVisibility(View.VISIBLE);
		XfSettingsStyle.fitText(row);
		measure(row);
		int chevron = row.findViewById(me.aap.utils.R.id.pref_value).getMeasuredWidth();
		assertTrue("subtitle width " + subtitle(row).getMeasuredWidth(),
				subtitle(row).getMeasuredWidth() > WIDTH / 2);
		assertTrue(subtitle(row).getMeasuredWidth() <= WIDTH - chevron);
	}

	private static ConstraintLayout note() {
		Context ctx = RuntimeEnvironment.getApplication();
		ConstraintLayout row = new ConstraintLayout(ctx);
		LayoutInflater.from(ctx).inflate(me.aap.utils.R.layout.set_pref_layout, row, true);
		row.findViewById(me.aap.utils.R.id.pref_icon).setVisibility(View.GONE);
		row.findViewById(me.aap.utils.R.id.pref_title).setVisibility(View.GONE);
		row.findViewById(me.aap.utils.R.id.pref_value).setVisibility(View.GONE);
		TextView sub = subtitle(row);
		sub.setVisibility(View.VISIBLE);
		sub.setText("Green: ready. Amber: optional or not checked. Red: needs a fix. Tap a row to fix it.");
		return row;
	}

	private static TextView subtitle(ConstraintLayout row) {
		return row.findViewById(me.aap.utils.R.id.pref_subtitle);
	}

	private static void measure(View row) {
		row.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
		row.layout(0, 0, WIDTH, row.getMeasuredHeight());
	}
}
