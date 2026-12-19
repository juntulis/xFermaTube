package me.aap.fermata.ui.view;

import static android.util.TypedValue.COMPLEX_UNIT_SP;
import static me.aap.fermata.BuildConfig.AUTO;
import static me.aap.utils.ui.activity.ActivityListener.ACTIVITY_DESTROY;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import me.aap.fermata.R;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.utils.ui.UiUtils;
import me.aap.utils.ui.activity.ActivityDelegate;
import me.aap.utils.ui.fragment.ActivityFragment;
import me.aap.utils.ui.view.ToolBarView;

public class FermataToolBarView extends ToolBarView {
	public FermataToolBarView(@NonNull Context context, @Nullable AttributeSet attrs) {
		super(context, attrs);
	}

	public FermataToolBarView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		applyGlassThemeIfNeeded();
		if (isCarInterface()) me.aap.fermata.xf.XfCarFiles.followInset(this, this::applyCarInset);
		// Base construction may attach a fragment mediator before MainActivityDelegate stores this view.
		// Reconcile canonical Back/title state once the real toolbar is attached to the activity tree.
		post(this::refreshCanonicalTopBar);
	}

	public void applyGlassThemeIfNeeded() {
		MainActivityDelegate a = MainActivityDelegate.get(getContext());
		if (isCarInterface()) {
			styleCarBar();   // xFermaTube: the car screen has the dashboard's look, glass or not
		} else if (a.getPrefs().isGlassTheme(a.isCarActivity())) {
			Context ctx = getContext();
			boolean isNight = a.getPrefs().isGlassNightMode();
			int tbBg = isNight ? 0xF00E141D : 0xF4FFFFFF;
			float density = ctx.getResources().getDisplayMetrics().density;
			android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
			gd.setColor(tbBg);
			gd.setStroke(Math.max(1, (int) (1.0f * density)), isNight ? 0x18FFFFFF : 0x14000000);
			setBackground(gd);
			me.aap.fermata.ui.glass.theme.GlassThemeColors colors =
					me.aap.fermata.ui.glass.theme.GlassThemeColors.get(ctx, isNight);
			styleToolbarChildren(this, colors, ctx, isNight);
		}
	}

	private static void styleToolbarChildren(ViewGroup parent, me.aap.fermata.ui.glass.theme.GlassThemeColors colors, Context ctx, boolean isNight) {
		for (int i = 0, count = parent.getChildCount(); i < count; i++) {
			View child = parent.getChildAt(i);
			if (child instanceof android.widget.EditText et) {
				et.setTextColor(colors.getInputText());
				et.setHintTextColor(colors.getInputHint());
			} else if (child instanceof TextView text) {
				text.setTextColor(colors.getTextPrimary());
				text.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
			} else if (child instanceof android.widget.ImageView iv) {
				iv.setColorFilter(colors.getTextPrimary());
				iv.setBackground(me.aap.fermata.ui.glass.theme.GlassDrawables.createGlassItemHighlightDrawable(ctx, isNight));
			} else if (child instanceof ViewGroup vg) {
				styleToolbarChildren(vg, colors, ctx, isNight);
			}
		}
	}

	@Override
	public void onViewAdded(View child) {
		super.onViewAdded(child);
		applyGlassThemeIfNeeded();
	}

	/** xFermaTube: the car top bar's height (dp) – room for 64 dp round buttons (≈14 mm in the Taycan). */
	private static final int CAR_BAR_DP = 76;
	private static final int CAR_GLASS = 0x10FFFFFF, CAR_BORDER = 0x17FFFFFF, CAR_PRESSED = 0x33FFFFFF;

	/**
	 * xFermaTube: the car dashboard's look for the top bar (XfProjDashboardViews): round glass buttons,
	 * a rounded "pill" text field, the dashboard's dark warm-to-cool background.
	 */
	private void styleCarChild(View child) {
		Context ctx = getContext();
		int in = UiUtils.toIntPx(ctx, 5);
		if (child instanceof android.widget.EditText et) {
			android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
			pill.setCornerRadius(UiUtils.toPx(ctx, 32));
			pill.setColor(CAR_GLASS);
			pill.setStroke(Math.max(1, UiUtils.toIntPx(ctx, 1)), CAR_BORDER);
			et.setBackground(new android.graphics.drawable.InsetDrawable(pill, UiUtils.toIntPx(ctx, 6), in,
					UiUtils.toIntPx(ctx, 6), in));
			int padH = UiUtils.toIntPx(ctx, 26), padV = UiUtils.toIntPx(ctx, 14);
			et.setPadding(padH, padV, padH, padV);
			et.setTextColor(0xFFF1F5F9);
			et.setHintTextColor(0xFF94A3B8);
		} else if (child instanceof ImageButton b) {
			b.setBackground(carRound(ctx, null, 0, in));
			b.setColorFilter(0xFFF1F5F9);
			b.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
			carSize(b);
			int pad = (UiUtils.toIntPx(ctx, CAR_BTN_DP) - UiUtils.toIntPx(ctx, carIconDp(b))) / 2;
			b.setPadding(pad, pad, pad, pad);
		} else if ((child instanceof TextView t) && (t.getId() == me.aap.utils.R.id.tool_bar_title)) {
			// The page's title is plain text over the bar. (It is clickable – a touch is Back – and so it
			// was taken for a text button below: a 72 dp round glass with the title cut to "Fold…".)
			t.setTextColor(0xFFF1F5F9);
			t.setTextSize(COMPLEX_UNIT_SP, CAR_TITLE_SP);
			t.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
			if (t.getPaddingRight() != in) t.setPadding(t.getPaddingLeft(), t.getPaddingTop(), in, t.getPaddingBottom());
		} else if ((child instanceof TextView t) && t.isClickable() &&
				!((t.getBackground() instanceof android.graphics.drawable.InsetDrawable d) &&
						(d.getDrawable() instanceof android.graphics.drawable.RippleDrawable))) {
			// A text button (the web browser's [N] open pages): the same round glass as the icons, with a
			// small rounded box around the text in its centre.
			android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
			box.setCornerRadius(UiUtils.toPx(ctx, 5));
			box.setStroke(UiUtils.toIntPx(ctx, 2), 0xFFF1F5F9);
			t.setBackground(carRound(ctx, box, UiUtils.toIntPx(ctx, 26), in));
			t.setTextColor(0xFFF1F5F9);
			t.setTextSize(COMPLEX_UNIT_SP, 15);
			t.setPadding(0, 0, 0, 0);
			t.setGravity(android.view.Gravity.CENTER);
			carSize(t);
		}
	}

	/** The car top bar's title (sp): the projection UI's page title size. */
	private static final int CAR_TITLE_SP = 22;
	/** Our left padding before the side menu's inset was added; -1: not added. */
	private int carPadLeft = -1;

	/**
	 * xFermaTube: on the files pages the bar starts right of the projection's side menu, which lies over
	 * the page's left edge (XfCarFiles.setLeftInset). Every other page keeps its bar as it was.
	 */
	private void applyCarInset() {
		// The side menu can move after the car screen was closed: then there is no activity to ask.
		if (ActivityDelegate.getActivityDelegate(getContext()).peek() == null) return;
		if (!isCarInterface()) return;
		int inset = me.aap.fermata.xf.XfCarFiles.isFilesPage(getActiveFragment())
				? me.aap.fermata.xf.XfCarFiles.leftInset() : 0;
		int left;
		if (inset > 0) {
			if (carPadLeft < 0) carPadLeft = getPaddingLeft();
			left = Math.max(carPadLeft, inset);
		} else if (carPadLeft >= 0) {
			left = carPadLeft;
			carPadLeft = -1;
		} else {
			return;
		}
		if (getPaddingLeft() != left) setPadding(left, getPaddingTop(), getPaddingRight(), getPaddingBottom());
	}

	/** The cell of a car top bar button (dp); the round glass is this minus 5 dp on each side. */
	private static final int CAR_BTN_DP = 72;

	/** Every button the same size, so the round glasses line up (the [N] button was taller). */
	private void carSize(View v) {
		ViewGroup.LayoutParams lp = v.getLayoutParams();
		if (lp == null) return;
		int s = UiUtils.toIntPx(getContext(), CAR_BTN_DP);
		if ((lp.width == s) && (lp.height == s)) return;
		lp.width = s;
		lp.height = s;
		v.setLayoutParams(lp);
	}

	/**
	 * The icon box (dp) that gives every icon about the same visible size (~18 dp): the drawables fill
	 * their boxes differently (the car's Back arrow uses half of its box, Home most of it).
	 */
	private int carIconDp(View b) {
		String name = "";
		try {
			if (b.getId() != NO_ID) name = getResources().getResourceEntryName(b.getId());
		} catch (Exception ignore) {
		}
		switch (name) {
			case "tool_bar_back_button":
				return 40;
			case "fullscreen":
				return 34;
			case "browser_home":
				return 24;
			case "bookmarks":
				return 26;
			default:
				return 30;
		}
	}

	private static android.graphics.drawable.Drawable carRound(Context ctx,
			@Nullable android.graphics.drawable.Drawable top, int topSize, int inset) {
		android.graphics.drawable.GradientDrawable c = new android.graphics.drawable.GradientDrawable();
		c.setShape(android.graphics.drawable.GradientDrawable.OVAL);
		c.setColor(CAR_GLASS);
		c.setStroke(Math.max(1, UiUtils.toIntPx(ctx, 1)), CAR_BORDER);
		android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
		mask.setShape(android.graphics.drawable.GradientDrawable.OVAL);
		mask.setColor(0xFFFFFFFF);
		android.graphics.drawable.Drawable base = c;
		if (top != null) {
			android.graphics.drawable.LayerDrawable ld =
					new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{c, top});
			ld.setLayerGravity(1, android.view.Gravity.CENTER);
			ld.setLayerSize(1, topSize, topSize);
			base = ld;
		}
		android.graphics.drawable.RippleDrawable r = new android.graphics.drawable.RippleDrawable(
				android.content.res.ColorStateList.valueOf(CAR_PRESSED), base, mask);
		return new android.graphics.drawable.InsetDrawable(r, inset);
	}

	private void styleCarBar() {
		// The dashboard's background: dark, warm on the left (YouTube), cool on the right (Web).
		android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
				android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
				new int[]{0xFF1A120E, 0xFF0B0D12, 0xFF0B0D12, 0xFF0D1626});
		setBackground(bg);
		for (int i = 0, n = getChildCount(); i < n; i++) styleCarChild(getChildAt(i));
	}

	@Override
	public void onActivityEvent(ActivityDelegate activity, long event) {
		super.onActivityEvent(activity, event);
		if (event != ACTIVITY_DESTROY) refreshCanonicalTopBar();
	}

	private void refreshCanonicalTopBar() {
		// xFermaTube: the posted refresh can run after the car screen was closed or recreated. Its context
		// then has no activity, and getActiveFragment() threw IllegalArgumentException, crashing the app.
		if (ActivityDelegate.getActivityDelegate(getContext()).peek() == null) return;
		ActivityFragment fragment = getActiveFragment();
		Mediator mediator = getMediator();
		if ((fragment == null) || (mediator == null)) return;
		if ((mediator instanceof Mediator.BackTitle) &&
				((findViewById(me.aap.utils.R.id.tool_bar_back_button) == null) ||
						(findViewById(me.aap.utils.R.id.tool_bar_title) == null))) {
			// A retained mediator can survive a host-view recreation after its children were removed.
			// Re-enable the complete mediator so fragment actions are restored with Back/title.
			mediator.disable(this);
			mediator.enable(this, fragment);
		}
		if (findViewById(me.aap.utils.R.id.tool_bar_back_button) == null)
			TopBarMediatorSupport.installBackButton(this, mediator);
		MainActivityDelegate activity = MainActivityDelegate.get(getContext());
		if (!activity.isBarsHidden()) refreshMediatorVisibility();
		TopBarController.refresh(MainActivityDelegate.get(getContext()), fragment);
		applyCarInset();
	}

	@Override
	public void refreshMediatorVisibility() {
		super.refreshMediatorVisibility();
		ActivityFragment fragment = getActiveFragment();
		if (fragment != null) TopBarController.applyVisibility(this, fragment);
	}

	@Override
	protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
		super.onLayout(changed, left, top, right, bottom);
		// No theme styling here: setBackground() requests layout again, looping every frame.
		if (!(getParent() instanceof ViewGroup parent)) return;
		View[] buttons = new View[getChildCount()];
		int count = 0;
		for (int i = 0; i < getChildCount(); i++) {
			View child = getChildAt(i);
			if (child instanceof ImageButton) buttons[count++] = child;
		}
		if (count != 0)
			MinimumTouchTargetDelegate.install(parent,
					java.util.Arrays.copyOf(buttons, count));
	}

	@Override
	public void setSize(float scale) {
		super.setSize(scale);
		MainActivityDelegate a = MainActivityDelegate.get(getContext());
		boolean isGlass = a.getPrefs().isGlassTheme(a.isCarActivity());
		if (isGlass && !isCarInterface()) {
			Context ctx = getContext();
			boolean isNight = a.getPrefs().isGlassNightMode();
			setBackground(me.aap.fermata.ui.glass.theme.GlassDrawables.createGlassCardDrawable(ctx, 0f, isNight));
			int horizontalPadding = UiUtils.toIntPx(ctx, 14);
			setPadding(horizontalPadding, 0, horizontalPadding, 0);
		} else if (isCarInterface()) {
			styleCarBar();
			int horizontalPadding = UiUtils.toIntPx(getContext(), 14);
			setPadding(horizontalPadding, 0, horizontalPadding, 0);
			carPadLeft = -1;
			applyCarInset();
			ViewGroup.LayoutParams blp = getLayoutParams();
			int min = UiUtils.toIntPx(getContext(), CAR_BAR_DP);
			if ((blp.height > 0) && (blp.height < min)) {
				blp.height = min;
				setLayoutParams(blp);
			}
		} else {
			return;
		}

		int height = getLayoutParams().height;
		float heightDp = height / getResources().getDisplayMetrics().density;
		float titleSize = (heightDp < 46F) ? 18F : ((heightDp >= 51F) ? 21F : 20F);
		int buttonSize = Math.max(0, height - UiUtils.toIntPx(getContext(), 4));

		for (int i = 0, count = getChildCount(); i < count; i++) {
			View child = getChildAt(i);
			if (isCarInterface() && ((child instanceof ImageButton) ||
					((child instanceof TextView t) && t.isClickable() && !(child instanceof android.widget.EditText)))) {
				continue;   // sized and padded by styleCarChild(): equal round buttons, icons of one visible size
			}
			if (child instanceof TextView text) {
				text.setTextSize(COMPLEX_UNIT_SP, titleSize);
			} else if (child instanceof ImageButton button) {
				boolean dashboardSettings = button.getId() == R.id.dashboard_settings;
				int childSize = dashboardSettings ?
						Math.max(0, height - UiUtils.toIntPx(getContext(), 8)) : buttonSize;
				int iconSize = UiUtils.toIntPx(getContext(), (dashboardSettings || isCarInterface()) ? 28 : 30);
				int iconPadding = Math.max(0, (childSize - iconSize) / 2);
				ViewGroup.LayoutParams lp = button.getLayoutParams();
				lp.width = childSize;
				lp.height = childSize;
				button.setLayoutParams(lp);
				button.setPadding(iconPadding, iconPadding, iconPadding, iconPadding);
			}
		}
	}

	private boolean isCarInterface() {
		return AUTO && MainActivityDelegate.get(getContext()).isCarActivity();
	}
}
