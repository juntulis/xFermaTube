package me.aap.fermata.xf;

import static android.util.TypedValue.COMPLEX_UNIT_SP;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.widget.TextViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.concurrent.CopyOnWriteArrayList;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.R;
import me.aap.fermata.media.lib.MediaLib.BrowsableItem;
import me.aap.fermata.media.lib.MediaLib.Item;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.view.MediaItemView;
import me.aap.utils.ui.fragment.ActivityFragment;

/**
 * The car screen's look for the local files pages (Files, the other media lists and the folder
 * chooser): the projection UI's one dark look (docs/design/m3-expressive.html, XfProjDashboardViews,
 * XfProjRail) instead of the phone's glass theme. Only styling: the lists, their rows and what a
 * touch does stay the upstream ones. The phone never comes here ({@link #on}).
 */
public final class XfCarFiles {
	// The prototype's palette (the same values as XfProjRail / XfProjDashboardViews in src/auto).
	static final int BG = 0xff0b0d12, SURF = 0xff151922, SURF2 = 0xff1d2330, SURF3 = 0xff283041;
	static final int TEXT = 0xffeef1f6, MUTED = 0xff9aa4b2, PRI = 0xff8fd3ff, PRI_ON = 0xff04263a;
	/** What plays on our side is warm (the dashboard's orange): videos, and the row that plays now. */
	static final int WARM = 0xffffb36b, WARM_FILL = 0xff2a2118, WARM_LINE = 0x99ff9f43;
	static final int PRESSED = 0x33ffffff;
	/** Type scale (sp) and radii (dp) of the projection UI. */
	static final int T_TITLE = 22, T_ROW = 20, T_SUB = 15, R_ROW = 22, R_ICON = 16;
	/** A list row: at least this high (dp); its picture box (dp). */
	public static final int ROW_DP = 76;
	static final int ICON_W_DP = 84, ICON_H_DP = 56;

	private static final CopyOnWriteArrayList<Runnable> insetListeners = new CopyOnWriteArrayList<>();
	private static volatile int leftInset;

	private XfCarFiles() {
	}

	/** The car screen (either car host); never the phone. */
	public static boolean on(@Nullable MainActivityDelegate a) {
		return BuildConfig.AUTO && (a != null) && a.isCarActivity();
	}

	/** The pages that keep clear of the projection's side menu (see {@link #setLeftInset}). */
	public static boolean isFilesPage(@Nullable ActivityFragment f) {
		return (f instanceof me.aap.fermata.ui.fragment.MediaLibFragment) ||
				(f instanceof me.aap.utils.ui.fragment.FilePickerFragment);
	}

	// ------------------------------------------------------------------ the videos on the phone

	/** The permission that lets the app see the videos kept on the phone. */
	public static String videosPermission() {
		return (android.os.Build.VERSION.SDK_INT >= 33) ? "android.permission.READ_MEDIA_VIDEO"
				: android.Manifest.permission.READ_EXTERNAL_STORAGE;
	}

	/** What is asked for: from Android 14 "only the videos I choose" is an answer too, and is told apart. */
	public static String[] videosRequest() {
		return (android.os.Build.VERSION.SDK_INT >= 34)
				? new String[]{videosPermission(), "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"}
				: new String[]{videosPermission()};
	}

	/** All the videos; "only the ones I choose" does not count (the folders would look empty). */
	public static boolean videosAllowed(Context c) {
		return c.checkSelfPermission(videosPermission())
				== android.content.pm.PackageManager.PERMISSION_GRANTED;
	}

	/**
	 * Android's question "let the app see the videos?" on the phone's own screen (the car screen cannot
	 * show it). False: already allowed, nothing was opened.
	 */
	public static boolean askVideos(Context c) {
		if (videosAllowed(c)) return false;
		Context app = c.getApplicationContext();
		try {
			android.content.Intent i = new android.content.Intent()
					.setClassName(app, "me.app.fermatax.auto.XfVideosAccessActivity")
					.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
			app.startActivity(i, android.app.ActivityOptions.makeBasic()
					.setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle());
		} catch (RuntimeException e) {
			XfLog.w("XfFiles", "the question about videos did not open: " + e.getClass().getSimpleName());
		}
		return true;
	}

	// ------------------------------------------------------------------ the side menu's edge

	/**
	 * How much of the left edge the projection's side menu covers over our page, px (0: nothing, e.g.
	 * the classic Android Auto host). Set by the projection host on the main thread; the files pages
	 * and their top bar keep their content clear of it.
	 */
	public static void setLeftInset(int px) {
		px = Math.max(0, px);
		if (px == leftInset) return;
		leftInset = px;
		for (Runnable r : insetListeners) r.run();
	}

	public static int leftInset() {
		return leftInset;
	}

	/** Runs apply now and on every inset change while the view is attached. */
	public static void followInset(View v, Runnable apply) {
		if (v.getTag(R.id.xf_files_inset) != null) {
			apply.run();
			return;
		}
		v.setTag(R.id.xf_files_inset, apply);
		v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
			@Override
			public void onViewAttachedToWindow(@NonNull View view) {
				if (!insetListeners.contains(apply)) insetListeners.add(apply);
				apply.run();
			}

			@Override
			public void onViewDetachedFromWindow(@NonNull View view) {
				insetListeners.remove(apply);
			}
		});
		if (v.isAttachedToWindow()) insetListeners.add(apply);
		apply.run();
	}

	private static void padLeft(View v) {
		int px = leftInset;
		if (v.getPaddingLeft() != px) v.setPadding(px, v.getPaddingTop(), v.getPaddingRight(), v.getPaddingBottom());
	}

	// ------------------------------------------------------------------ the page

	/** A media list page: the dark background, the list's margins, clear of the side menu. */
	public static void page(View root, RecyclerView list) {
		Context c = root.getContext();
		root.setBackgroundColor(BG);
		list.setClipToPadding(false);
		list.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 16));
		followInset(root, () -> padLeft(root));
	}

	/** The page's "loading / nothing here / failed" panel: plain text and one filled button. */
	public static void statePanel(View root, boolean empty, boolean addFolder) {
		Context c = root.getContext();
		View panel = root.findViewById(R.id.media_items_state_panel);
		if (panel != null) panel.setBackground(null);
		View icon = root.findViewById(R.id.media_items_state_icon);
		if (icon instanceof ImageView i) {
			i.setVisibility(addFolder ? View.VISIBLE : View.GONE);
			i.setBackground(shape(c, SURF2, 24));
			i.setImageTintList(ColorStateList.valueOf(PRI));
		}
		if (root.findViewById(R.id.media_items_state_progress) instanceof ProgressBar p) {
			p.setIndeterminateTintList(ColorStateList.valueOf(PRI));
		}
		TextView message = root.findViewById(R.id.media_items_state_message);
		if (message != null) {
			message.setTextColor(empty ? TEXT : MUTED);
			message.setTextSize(COMPLEX_UNIT_SP, T_ROW);
		}
		Button action = root.findViewById(R.id.media_items_state_action);
		if ((action != null) && !(action.getBackground() instanceof Filled)) {
			action.setBackground(new Filled(c));
			action.setTextColor(PRI_ON);
			action.setAllCaps(false);
			action.setTextSize(COMPLEX_UNIT_SP, 17);
			action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
			action.setLetterSpacing(0f);
			action.setMinHeight(dp(c, 56));
			action.setMinimumHeight(dp(c, 56));
			action.setMinWidth(dp(c, 200));
			action.setMinimumWidth(dp(c, 200));
			action.setPadding(dp(c, 28), 0, dp(c, 28), 0);
			action.setStateListAnimator(null);
			action.setFocusable(true);
		}
	}

	// ------------------------------------------------------------------ a media row

	/** A row's sizes: called whenever the upstream code has (re)applied its own text styles. */
	public static void rowSize(MediaItemView v, boolean grid, float scale) {
		Context c = v.getContext();
		TextView title = v.getTitle(), sub = v.getSubtitle();
		title.setTextSize(COMPLEX_UNIT_SP, (grid ? 17 : T_ROW) * scale);
		sub.setTextSize(COMPLEX_UNIT_SP, T_SUB * scale);
		rowColors(v, v.isActivated());
		ImageView icon = v.getIcon();
		if (grid) {
			v.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
			icon.setBackground(null);
			icon.setClipToOutline(false);
		} else {
			v.setPadding(dp(c, 6), 0, dp(c, 14), 0);
			ViewGroup.LayoutParams lp = icon.getLayoutParams();
			int w = Math.round(dp(c, ICON_W_DP) * scale), h = Math.round(dp(c, ICON_H_DP) * scale);
			if ((lp.width != w) || (lp.height != h)) {
				lp.width = w;
				lp.height = h;
				if (lp instanceof ConstraintLayout.LayoutParams clp) clp.dimensionRatio = null;
				icon.setLayoutParams(lp);
			}
			if (title.getLayoutParams() instanceof ViewGroup.MarginLayoutParams m) m.setMarginStart(dp(c, 16));
			if (sub.getLayoutParams() instanceof ViewGroup.MarginLayoutParams m) m.setMarginStart(dp(c, 16));
			if (!(icon.getBackground() instanceof GradientDrawable)) {
				icon.setBackground(shape(c, SURF2, R_ICON));
				icon.setClipToOutline(true);   // a thumbnail gets the box's round corners
			}
		}
		rowIcon(v);
		MaterialCheckBox cb = v.getCheckBox();
		if (cb != null) cb.setButtonTintList(ColorStateList.valueOf(PRI));
	}

	/** A row's surface: one rounded card with our ripple, focus line and "plays now" tint. */
	public static void rowBackground(MediaItemView v) {
		if (v.getBackground() instanceof Row) return;
		v.setBackground(new Row(v.getContext()));
		v.setElevation(0f);
	}

	/** A row's colours for its state (activated: the item that plays now, or the last one played). */
	public static void rowColors(MediaItemView v, boolean activated) {
		v.getTitle().setTextColor(activated ? WARM : TEXT);
		v.getSubtitle().setTextColor(MUTED);
		LinearProgressIndicator p = v.getProgress();
		if (p != null) {
			p.setIndicatorColor(PRI);
			p.setTrackColor(PRESSED);
		}
	}

	/** After the row's picture changed: a thumbnail fills its box, a symbol sits in the middle of it. */
	public static void rowIcon(MediaItemView v) {
		ImageView icon = v.getIcon();
		if (icon == null) return;
		boolean list = icon.getBackground() instanceof GradientDrawable;
		boolean picture = icon.getDrawable() instanceof BitmapDrawable;
		int pad = (list && !picture) ? dp(v.getContext(), 12) : 0;
		if (icon.getPaddingLeft() != pad) icon.setPadding(pad, pad, pad, pad);
		ImageView.ScaleType type = (list && picture) ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER;
		if (icon.getScaleType() != type) icon.setScaleType(type);
	}

	/** A symbol's colour: folders in the primary blue, what plays in the warm one. */
	public static ColorStateList iconTint(@Nullable Item item) {
		return ColorStateList.valueOf((item instanceof BrowsableItem) ? PRI : WARM);
	}

	// ------------------------------------------------------------------ the folder chooser

	/**
	 * The file system's folder chooser shown on the car screen ("Add folder"): the same page and rows.
	 * Its rows are the upstream text rows; they are styled as they come on screen.
	 */
	public static void picker(@Nullable MainActivityDelegate a, @Nullable ActivityFragment picker) {
		if (!on(a) || (picker == null)) return;
		if (!(picker.getView() instanceof RecyclerView list)) return;
		Context c = list.getContext();
		list.setBackgroundColor(BG);
		list.setClipToPadding(false);
		followInset(list, () -> {
			int left = leftInset + dp(c, 12);
			if (list.getPaddingLeft() != left) list.setPadding(left, dp(c, 4), dp(c, 12), dp(c, 16));
		});
		if (list.getTag(R.id.xf_files_style) != null) return;
		list.setTag(R.id.xf_files_style, Boolean.TRUE);
		// The rows are cards with a gap: no divider lines between them.
		while (list.getItemDecorationCount() > 0) list.removeItemDecorationAt(0);
		list.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
			@Override
			public void onChildViewAttachedToWindow(@NonNull View row) {
				pickerRow(row);
			}

			@Override
			public void onChildViewDetachedFromWindow(@NonNull View row) {
			}
		});
		for (int i = 0, n = list.getChildCount(); i < n; i++) pickerRow(list.getChildAt(i));
	}

	private static void pickerRow(View row) {
		if (row.getBackground() instanceof Row) return;
		Context c = row.getContext();
		row.setBackground(new Row(c));
		row.setMinimumHeight(dp(c, ROW_DP - 4));
		if (row.getLayoutParams() instanceof ViewGroup.MarginLayoutParams m) {
			int gap = dp(c, 4);
			m.setMargins(gap, gap, gap, gap);
		}
		if (row instanceof TextView t) {
			t.setTextSize(COMPLEX_UNIT_SP, T_ROW);
			t.setTextColor(TEXT);
			t.setGravity(Gravity.CENTER_VERTICAL);
			t.setMaxLines(1);
			t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
			t.setPadding(dp(c, 22), dp(c, 12), dp(c, 20), dp(c, 12));
			t.setCompoundDrawablePadding(dp(c, 18));
			TextViewCompat.setCompoundDrawableTintList(t, ColorStateList.valueOf(PRI));
		}
	}

	// ------------------------------------------------------------------ drawables

	static int dp(Context c, float n) {
		return Math.round(c.getResources().getDisplayMetrics().density * n);
	}

	private static GradientDrawable shape(Context c, int color, float radiusDp) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(dp(c, radiusDp));
		return d;
	}

	private static GradientDrawable shape(Context c, int color, float radiusDp, float strokeDp, int stroke) {
		GradientDrawable d = shape(c, color, radiusDp);
		d.setStroke(dp(c, strokeDp), stroke);
		return d;
	}

	/** A row's card: focused (rotary / d-pad) a primary line, playing now a warm tint, pressed a ripple. */
	private static final class Row extends RippleDrawable {
		Row(Context c) {
			super(ColorStateList.valueOf(PRESSED), states(c), shape(c, 0xffffffff, R_ROW));
		}

		private static Drawable states(Context c) {
			StateListDrawable s = new StateListDrawable();
			s.addState(new int[]{android.R.attr.state_focused}, shape(c, SURF3, R_ROW, 2, PRI));
			s.addState(new int[]{android.R.attr.state_activated}, shape(c, WARM_FILL, R_ROW, 1.5f, WARM_LINE));
			s.addState(new int[]{android.R.attr.state_selected}, shape(c, WARM_FILL, R_ROW, 1.5f, WARM_LINE));
			s.addState(new int[]{}, shape(c, SURF, R_ROW));
			return s;
		}
	}

	/** The filled primary button (the prototype's .pill.pri), 56 dp high. */
	private static final class Filled extends RippleDrawable {
		Filled(Context c) {
			super(ColorStateList.valueOf(0x33000000), states(c), shape(c, 0xffffffff, 28));
		}

		private static Drawable states(Context c) {
			StateListDrawable s = new StateListDrawable();
			s.addState(new int[]{android.R.attr.state_focused}, shape(c, PRI, 28, 3, TEXT));
			s.addState(new int[]{}, shape(c, PRI, 28));
			return s;
		}
	}
}
