package me.aap.utils.pref;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.constraintlayout.widget.Barrier;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.List;

import me.aap.utils.R;
import me.aap.utils.function.IntConsumer;
import me.aap.utils.log.Log;
import me.aap.utils.pref.ListChoice.Entry;
import me.aap.utils.pref.ListChoice.Style;

/**
 * xFermaTube: the two controls of {@link ListChoice}: the connected buttons inside a row and the bottom sheet. Own
 * small views in the app's colours (the host's {@link Style}), so they look the same in the dark and the light look;
 * the sheet itself is Material's BottomSheetDialog, which brings the scrim, the drag down, Back and the system bars.
 */
final class ListChoiceUi {
	private ListChoiceUi() {
	}

	/** Connected buttons: the outer ends round, the joints nearly square, the chosen one a filled pill. */
	@SuppressLint("ViewConstructor")
	static final class Group extends LinearLayout {
		private final Style style;
		private final List<Entry> entries;
		private final TextView[] buttons;
		private final int gap;
		private boolean chosen;
		private int value;

		Group(Context ctx, Style style, CharSequence title, List<Entry> entries, IntConsumer pick) {
			super(ctx);
			this.style = style;
			this.entries = entries;
			gap = px(ctx, 3);
			setOrientation(HORIZONTAL);
			setContentDescription(title);
			int n = entries.size();
			buttons = new TextView[n];
			for (int i = 0; i < n; i++) {
				Entry e = entries.get(i);
				TextView b = new Label(ctx);
				b.setText(e.label);
				// sp: follows the system font size; labels that no longer fit send the row to the sheet
				b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14F);
				b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
				b.setGravity(Gravity.CENTER);
				b.setMaxLines(1);
				b.setEllipsize(TextUtils.TruncateAt.END);
				b.setMinHeight(px(ctx, 44));
				b.setFocusable(true);
				b.setClickable(true);
				b.setOnClickListener(v -> pick.accept(e.id));
				asRadioButton(b);
				// Every button as wide as its label, what is left of the row shared between them
				LayoutParams lp = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1F);
				if (i > 0) lp.setMarginStart(gap);
				addView(b, lp);
				buttons[i] = b;
			}
			ViewCompat.setAccessibilityDelegate(this, new AccessibilityDelegateCompat() {
				@Override
				public void onInitializeAccessibilityNodeInfo(@NonNull View host,
						@NonNull AccessibilityNodeInfoCompat info) {
					super.onInitializeAccessibilityNodeInfo(host, info);
					info.setClassName("android.widget.RadioGroup");
					info.setCollectionInfo(AccessibilityNodeInfoCompat.CollectionInfoCompat.obtain(1, buttons.length,
							false, AccessibilityNodeInfoCompat.CollectionInfoCompat.SELECTION_MODE_SINGLE));
				}
			});
			look();
		}

		/** Shows this stored value as the chosen one (none of the buttons if it is not among the options). */
		void setValue(int id) {
			if (chosen && (value == id)) return;
			chosen = true;
			value = id;
			look();
		}

		/** The id of the chosen button, or null. */
		Integer getValue() {
			if (!chosen) return null;
			for (Entry e : entries) if (e.id == value) return value;
			return null;
		}

		TextView button(int index) {
			return buttons[index];
		}

		/** The width at which every label is shown whole. */
		int neededWidth() {
			int w = getPaddingLeft() + getPaddingRight() + gap * (buttons.length - 1);
			for (TextView b : buttons) {
				w += (int) Math.ceil(b.getPaint().measureText(b.getText().toString())) +
						b.getPaddingLeft() + b.getPaddingRight();
			}
			return w;
		}

		private void look() {
			Context ctx = getContext();
			boolean rtl = ctx.getResources().getConfiguration().getLayoutDirection() == LAYOUT_DIRECTION_RTL;
			float big = dp(ctx, 22), small = dp(ctx, 8);
			int padH = px(ctx, 10), padV = px(ctx, 6);
			for (int i = 0, n = buttons.length; i < n; i++) {
				TextView b = buttons[i];
				boolean on = chosen && (entries.get(i).id == value);
				boolean leftEnd = rtl ? (i == n - 1) : (i == 0), rightEnd = rtl ? (i == 0) : (i == n - 1);
				float l = (on || leftEnd) ? big : small, r = (on || rightEnd) ? big : small;
				boolean changed = b.isSelected() != on;
				b.setBackground(card(new float[]{l, l, r, r, r, r, l, l}, on ? style.accent : style.button, style.ripple));
				b.setPadding(padH, padV, padH, padV);
				b.setTextColor(ColorStateList.valueOf(on ? style.onAccent : style.text));
				b.setSelected(on);
				// Tells a screen reader that this button is now (not) the chosen one
				if (changed) b.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
			}
		}
	}

	/** Puts the buttons into a list row (list_pref_layout), under its icon and texts, whichever ends lower. */
	static void attach(ConstraintLayout row, Group g) {
		Context ctx = row.getContext();
		g.setId(View.generateViewId());
		Barrier below = new Barrier(ctx);
		below.setId(View.generateViewId());
		below.setType(Barrier.BOTTOM);
		below.setReferencedIds(new int[]{R.id.pref_icon, R.id.pref_title, R.id.pref_subtitle});
		row.addView(below);
		ConstraintLayout.LayoutParams lp = new ConstraintLayout.LayoutParams(0, WRAP_CONTENT);
		lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
		lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
		lp.topToBottom = below.getId();
		lp.topMargin = px(ctx, 10);
		row.addView(g, lp);
	}

	/**
	 * Switches a list row between its buttons and the plain row that opens the sheet.
	 *
	 * @param valueSubtitle the subtitle only repeats the chosen value: not shown beside the buttons
	 */
	static void arrange(ConstraintLayout row, Group g, boolean shown, boolean valueSubtitle) {
		g.setVisibility(shown ? View.VISIBLE : View.GONE);
		// Hidden, not gone: the texts keep ending where the arrow starts, whichever way the row is shown
		View arrow = row.findViewById(R.id.pref_value);
		if (arrow != null) arrow.setVisibility(shown ? View.INVISIBLE : View.VISIBLE);
		View icon = row.findViewById(R.id.pref_icon);
		View title = row.findViewById(R.id.pref_title);
		View sub = row.findViewById(R.id.pref_subtitle);
		if ((icon == null) || (title == null) || (sub == null)) return;
		if (valueSubtitle) {
			sub.setVisibility(shown ? View.GONE : View.VISIBLE);
			// A title alone gets the padding of a row without a subtitle (PreferenceView.setPreference)
			int pad = shown ? px(row.getContext(), 8) : 0;
			title.setPadding(0, pad, 0, pad);
		}
		// With the buttons below, the icon stays beside the texts, not in the middle of the taller row
		if (icon.getLayoutParams() instanceof ConstraintLayout.LayoutParams lp) {
			lp.topToTop = shown ? title.getId() : ConstraintLayout.LayoutParams.PARENT_ID;
			lp.bottomToBottom = shown ? sub.getId() : ConstraintLayout.LayoutParams.PARENT_ID;
			icon.setLayoutParams(lp);
		}
	}

	/**
	 * A button's text keeps the colour the group gives it: whoever styles the whole row afterwards (the settings
	 * decorator paints every text of a row in the page's text colour) would make the chosen button unreadable.
	 */
	private static final class Label extends AppCompatTextView {
		Label(Context ctx) {
			super(ctx);
		}

		@Override
		public void setTextColor(int color) {
			// Only the group's own setTextColor(ColorStateList) counts
		}
	}

	/**
	 * The sheet: a drag handle, the row's title, the options with a check mark on the chosen one. It closes when an
	 * option is picked, on a tap beside it, on Back and when dragged down.
	 *
	 * @return false if it could not be shown here (the caller then shows the old menu)
	 */
	static boolean showSheet(Context ctx, Style style, CharSequence title, List<Entry> entries, int current,
			IntConsumer pick) {
		try {
			BottomSheetDialog d = new BottomSheetDialog(ctx);
			View content = sheetView(ctx, style, title, entries, current, id -> {
				d.dismiss();
				pick.accept(id);
			});
			d.setContentView(content);
			// The whole list at once (it scrolls inside when it is taller than the screen), no half-open state
			BottomSheetBehavior<?> b = d.getBehavior();
			b.setSkipCollapsed(true);
			b.setState(BottomSheetBehavior.STATE_EXPANDED);
			if (content.getParent() instanceof View box) {
				// The theme's own sheet card would show its corners behind ours: same colour until it is laid out (the
				// behaviour sets it then), none after
				ViewCompat.setBackgroundTintList(box, ColorStateList.valueOf(style.sheet));
				d.setOnShowListener(x -> box.setBackground(null));
			}
			d.show();
			return true;
		} catch (RuntimeException ex) {
			// No window to attach to, or a theme the dialog cannot use
			Log.e(ex, "List choice sheet failed");
			return false;
		}
	}

	static View sheetView(Context ctx, Style style, CharSequence title, List<Entry> entries, int current,
			IntConsumer pick) {
		LinearLayout root = new LinearLayout(ctx);
		root.setOrientation(LinearLayout.VERTICAL);
		float top = dp(ctx, 28);
		GradientDrawable bg = new GradientDrawable();
		bg.setCornerRadii(new float[]{top, top, top, top, 0, 0, 0, 0});
		bg.setColor(style.sheet);
		root.setBackground(bg);
		// The dialog keeps the sheet above the system bars; this is only air under the last option
		root.setPadding(px(ctx, 8), 0, px(ctx, 8), px(ctx, 16));

		View handle = new View(ctx);
		GradientDrawable bar = new GradientDrawable();
		bar.setCornerRadius(dp(ctx, 2));
		bar.setColor(style.handle);
		handle.setBackground(bar);
		handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
		LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(px(ctx, 36), px(ctx, 4));
		hlp.gravity = Gravity.CENTER_HORIZONTAL;
		hlp.topMargin = px(ctx, 10);
		hlp.bottomMargin = px(ctx, 14);
		root.addView(handle, hlp);

		TextView head = new TextView(ctx);
		head.setText(title);
		head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20F);
		head.setTypeface(Typeface.DEFAULT_BOLD);
		head.setTextColor(style.text);
		head.setPadding(px(ctx, 16), 0, px(ctx, 16), px(ctx, 12));
		ViewCompat.setAccessibilityHeading(head, true);
		root.addView(head, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		LinearLayout list = new LinearLayout(ctx);
		list.setOrientation(LinearLayout.VERTICAL);
		float big = dp(ctx, 22), small = dp(ctx, 8);
		View chosen = null;
		for (int i = 0, n = entries.size(); i < n; i++) {
			Entry e = entries.get(i);
			boolean on = e.id == current;
			float t = (on || (i == 0)) ? big : small, b = (on || (i == n - 1)) ? big : small;

			LinearLayout row = new LinearLayout(ctx);
			row.setOrientation(LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setMinimumHeight(px(ctx, 56));
			row.setBackground(card(new float[]{t, t, t, t, b, b, b, b}, on ? style.optionChosen : style.option,
					style.ripple));
			row.setPadding(px(ctx, 18), px(ctx, 8), px(ctx, 14), px(ctx, 8));
			row.setFocusable(true);
			row.setClickable(true);
			row.setSelected(on);
			row.setContentDescription(e.label);
			row.setOnClickListener(v -> pick.accept(e.id));
			asRadioButton(row);

			TextView label = new TextView(ctx);
			label.setText(e.label);
			label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16F);
			label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
			label.setTextColor(on ? style.accent : style.text);
			row.addView(label, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1F));

			ImageView check = new ImageView(ctx);
			check.setImageResource(R.drawable.check);
			check.setImageTintList(ColorStateList.valueOf(style.accent));
			check.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
			LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(px(ctx, 24), px(ctx, 24));
			clp.setMarginStart(px(ctx, 12));
			row.addView(check, clp);

			LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
			if (i > 0) rlp.topMargin = px(ctx, 3);
			list.addView(row, rlp);
			if (on) chosen = row;
		}

		// Scrolls inside the sheet and hands the drag over to it at the top
		NestedScrollView scroll = new NestedScrollView(ctx);
		scroll.addView(list, new NestedScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
		// Weight: a list taller than the screen is cut to what is left under the title, not the other way round
		root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1F));
		if (chosen != null) {
			View c = chosen;
			// A long list opens with the chosen option in sight
			scroll.post(() -> scroll.scrollTo(0, Math.max(0, c.getTop() - c.getHeight())));
		}
		return root;
	}

	/** Read out as one of a set, with "checked" on the chosen one (View.isSelected()). */
	private static void asRadioButton(View v) {
		ViewCompat.setAccessibilityDelegate(v, new AccessibilityDelegateCompat() {
			@Override
			public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
				super.onInitializeAccessibilityNodeInfo(host, info);
				info.setClassName("android.widget.RadioButton");
				info.setCheckable(true);
				info.setChecked(host.isSelected());
				// "Checked" says it; "selected" as well would be read twice
				info.setSelected(false);
			}
		});
	}

	private static Drawable card(float[] radii, int color, int ripple) {
		GradientDrawable shape = new GradientDrawable();
		shape.setCornerRadii(radii);
		shape.setColor(color);
		GradientDrawable mask = new GradientDrawable();
		mask.setCornerRadii(radii);
		mask.setColor(0xFFFFFFFF);
		return new RippleDrawable(ColorStateList.valueOf(ripple), shape, mask);
	}

	private static float dp(Context ctx, float v) {
		return v * ctx.getResources().getDisplayMetrics().density;
	}

	private static int px(Context ctx, float v) {
		return Math.round(dp(ctx, v));
	}
}
