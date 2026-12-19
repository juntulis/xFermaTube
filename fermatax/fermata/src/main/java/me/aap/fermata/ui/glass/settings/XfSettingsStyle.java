package me.aap.fermata.ui.glass.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SwitchCompat;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.graphics.ColorUtils;

import me.aap.fermata.ui.glass.theme.GlassThemeColors;
import me.aap.fermata.xf.XfSettingsMarks;
import me.aap.utils.pref.PreferenceView;
import me.aap.utils.pref.PreferenceViewAdapter;

/**
 * xFermaTube: telefono nustatymų išvaizda (docs/proto/settings-regroup.html) – eilutės sugrupuotos į korteles
 * (išoriniai kampai apvalūs, tarp eilučių 2dp tarpas), ikonos spalvotuose kvadratėliuose (grupės spalva),
 * oranžinės grupių antraštės mažomis didžiosiomis raidėmis, oranžiniai jungikliai, automobilio paruošimo
 * būsenos kortelė viršuje (žalia / geltona / raudona).
 */
final class XfSettingsStyle {
	/** The demo's accent: headers, switches, values. */
	static final int ORANGE = XfSettingsMarks.ORANGE;
	/** The demo's dark palette (docs/design/phone-settings.html): surfaces, muted text, primary and its content. */
	static final int SURF = 0xFF151922, SURF3 = 0xFF283041, MUTED = 0xFF9AA4B2, PRI = 0xFF8FD3FF, PRI_ON = 0xFF04263A;

	private XfSettingsStyle() {
	}

	static void decorateRow(@NonNull View view, @Nullable PreferenceViewAdapter adapter, int pos,
													boolean night) {
		if (!(view instanceof PreferenceView pv)) return;
		Context ctx = view.getContext();
		GlassThemeColors gc = GlassThemeColors.get(ctx, night);
		PreferenceView.Opts o = pv.getOpts();
		if (isBlank(o)) {
			setShown(view, false);
			return;
		}
		XfSettingsMarks.Mark mark = XfSettingsMarks.of(o);
		boolean status = (mark != null) && (mark.kind == XfSettingsMarks.STATUS);
		boolean root = (mark != null) && (mark.kind == XfSettingsMarks.ACCENT);
		boolean first = true, last = true;
		if (!status && (adapter != null) && (pos >= 0)) {
			first = isGroupEdge(adapter, pos, -1);
			last = isGroupEdge(adapter, pos, 1);
		}

		ViewGroup.LayoutParams lp = view.getLayoutParams();
		if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
			int gap = px(ctx, 1.5F);
			mlp.setMargins(0, status ? px(ctx, 10) : gap, 0, status ? px(ctx, 4) : gap);
			view.setLayoutParams(mlp);
		}
		view.setPadding(px(ctx, 16), px(ctx, 12), px(ctx, 14), px(ctx, 12));
		view.setMinimumHeight(px(ctx, status ? 72 : root ? 84 : 68));

		int level = status ? Math.max(0, Math.min(2, mark.value)) : 0;
		int levelColor = (level == 2) ? XfSettingsMarks.RED : (level == 1) ? XfSettingsMarks.AMBER :
				XfSettingsMarks.GREEN;
		if (status) {
			view.setBackground(statusCard(ctx, levelColor, night));
		} else {
			float big = dp(ctx, 24), small = dp(ctx, 8);
			float t = first ? big : small, b = last ? big : small;
			float[] radii = {t, t, t, t, b, b, b, b};
			GradientDrawable card = new GradientDrawable();
			card.setCornerRadii(radii);
			// Dark: the demo's solid surface, no outline (docs/design/phone-settings.html)
			card.setColor(night ? SURF : 0xFFFFFFFF);
			if (!night) card.setStroke(px(ctx, 1), 0x140F172A);
			GradientDrawable mask = new GradientDrawable();
			mask.setCornerRadii(radii);
			mask.setColor(0xFFFFFFFF);
			view.setBackground(new RippleDrawable(ColorStateList.valueOf(night ? 0x22FFFFFF : 0x1A000000),
					card, mask));
		}

		int textPrimary = gc.getTextPrimary();
		int muted = gc.getTextSecondary();
		TextView title = view.findViewById(me.aap.utils.R.id.pref_title);
		TextView sub = view.findViewById(me.aap.utils.R.id.pref_subtitle);
		ImageView icon = view.findViewById(me.aap.utils.R.id.pref_icon);
		if (title != null) {
			title.setTextSize(TypedValue.COMPLEX_UNIT_SP, status ? 17.5F : root ? 18F : 16F);
			title.setTextColor(view.isEnabled() ? textPrimary : gc.getDisabledText());
			title.setTypeface(status ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
			startMargin(title, ctx);
		}
		if (sub != null) {
			sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13F);
			sub.setTextColor(status ? (night ? ColorUtils.blendARGB(levelColor, 0xFFFFFFFF, .45F) :
					ColorUtils.blendARGB(levelColor, 0xFF000000, .45F)) : muted);
			sub.setLineSpacing(dp(ctx, 1.5F), 1F);
			startMargin(sub, ctx);
		}
		int accent = status ? levelColor : accent(adapter, pos);
		// A section's row on the main page carries its own colour
		if ((mark != null) && (mark.kind == XfSettingsMarks.ACCENT)) accent = mark.value;
		if ((icon != null) && (icon.getVisibility() == View.VISIBLE)) styleIcon(icon, accent, night, root);

		View value = view.findViewById(me.aap.utils.R.id.pref_value);
		if (value instanceof ImageView iv) {
			// Eilutė be veiksmo (pvz. versija): rodyklė tik klaidintų
			if ((o instanceof PreferenceView.ButtonOpts bo) && (bo.onClick == null) &&
					(bo.valueDrawable == null)) {
				iv.setVisibility(View.GONE);
			} else {
				iv.clearColorFilter();
				iv.setImageTintList(ColorStateList.valueOf(status ? levelColor : muted));
			}
		}
		fitText(view);
		tintSwitches(view, night);
	}

	/** The coloured icon tile: the group's accent, faint behind and full on the glyph. */
	static void styleIcon(ImageView icon, int accent, boolean night) {
		styleIcon(icon, accent, night, false);
	}

	static void styleIcon(ImageView icon, int accent, boolean night, boolean root) {
		Context ctx = icon.getContext();
		int box = px(ctx, root ? 52 : 44);
		ViewGroup.LayoutParams ilp = icon.getLayoutParams();
		if (ilp != null) {
			ilp.width = box;
			ilp.height = box;
			icon.setLayoutParams(ilp);
		}
		int in = px(ctx, root ? 13 : 11);
		icon.setPadding(in, in, in, in);
		GradientDrawable sq = new GradientDrawable();
		sq.setCornerRadius(dp(ctx, root ? 20 : 16));
		int glyph;
		if (accent == 0) {
			sq.setColor(night ? 0x1CFFFFFF : 0x0F0F172A);
			glyph = night ? 0xFFE2E8F0 : 0xFF334155;
		} else {
			sq.setColor(ColorUtils.setAlphaComponent(accent, night ? 0x29 : 0x26));
			glyph = night ? accent : ColorUtils.blendARGB(accent, 0xFF000000, .3F);
		}
		icon.setBackground(sq);
		icon.clearColorFilter();
		icon.setImageTintList(ColorStateList.valueOf(glyph));
	}

	static void decorateSectionHeader(@NonNull View view, boolean night) {
		Context ctx = view.getContext();
		if (!(view.findViewById(me.aap.fermata.R.id.settings_section_header) instanceof TextView tv)) return;
		tv.setPaddingRelative(px(ctx, 14), px(ctx, 18), px(ctx, 14), px(ctx, 8));
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12F);
		tv.setLetterSpacing(0.07F);
		tv.setAllCaps(true);
		tv.setTypeface(Typeface.DEFAULT_BOLD);
		tv.setTextColor(night ? MUTED : 0xFFC2410C);
	}

	/** The accent of the row's group: its section header's, or the page's (the section it was opened from). */
	private static int accent(@Nullable PreferenceViewAdapter a, int pos) {
		if (a == null) return 0;
		for (int i = pos - 1; i >= 0; i--) {
			PreferenceView.Opts o = a.xfOptsAt(i);
			if ((o instanceof PreferenceView.ViewOpts) && !XfSettingsMarks.is(o, XfSettingsMarks.ROW)) {
				XfSettingsMarks.Mark m = XfSettingsMarks.of(o);
				if ((m != null) && (m.kind == XfSettingsMarks.HEADER) && (m.value != 0)) return m.value;
				break;
			}
		}
		return XfSettingsMarks.accentOf(a.getPreferenceSet());
	}

	private static GradientDrawable statusCard(Context ctx, int color, boolean night) {
		GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, night ?
				new int[]{ColorUtils.blendARGB(0xFF0B0E13, color, .22F), ColorUtils.blendARGB(0xFF0B0E13, color, .09F)} :
				new int[]{ColorUtils.blendARGB(0xFFFFFFFF, color, .16F), ColorUtils.blendARGB(0xFFFFFFFF, color, .06F)});
		d.setCornerRadius(dp(ctx, 18));
		d.setStroke(px(ctx, 1), ColorUtils.setAlphaComponent(color, 0x40));
		return d;
	}

	/** Switches in the accent colour, as in the demo. */
	private static void tintSwitches(View v, boolean night) {
		if (v instanceof SwitchCompat sc) {
			int[][] states = {{android.R.attr.state_checked}, {}};
			sc.setThumbTintList(new ColorStateList(states, night ? new int[]{PRI_ON, MUTED} : new int[]{0xFFFFFFFF, 0xFFFFFFFF}));
			sc.setTrackTintList(new ColorStateList(states, night ? new int[]{PRI, SURF3} : new int[]{ORANGE, 0xFFCBD5E1}));
		} else if (v instanceof CompoundButton cb) {
			int[][] states = {{android.R.attr.state_checked}, {}};
			cb.setButtonTintList(new ColorStateList(states, new int[]{night ? PRI : ORANGE, night ? 0xFF6B7483 : 0xFF94A3B8}));
		} else if (v instanceof ViewGroup g) {
			for (int i = 0, n = g.getChildCount(); i < n; i++) tintSwitches(g.getChildAt(i), night);
		}
	}

	/**
	 * Ar eilutė yra grupės pradžia (dir = -1) / pabaiga (dir = 1): kaimynas – antraštė, būsenos kortelė arba sąrašo
	 * kraštas.
	 */
	private static boolean isGroupEdge(PreferenceViewAdapter a, int pos, int dir) {
		for (int i = pos + dir, n = a.getItemCount(); (i >= 0) && (i < n); i += dir) {
			PreferenceView.Opts o = a.xfOptsAt(i);
			if ((o == null) || XfSettingsMarks.is(o, XfSettingsMarks.STATUS)) return true;
			if ((o instanceof PreferenceView.ViewOpts) && !XfSettingsMarks.is(o, XfSettingsMarks.ROW)) return true;
			if (!isShown(o)) continue;
			return false;
		}
		return true;
	}

	/**
	 * The title and subtitle span the row up to the chevron, or to the row's end without one. In set_pref_layout
	 * they end at the chevron, which starts at the title's end: with the title and the chevron both gone (a note, as
	 * on Check car setup) that chain collapsed to the row's start, the subtitle got 0 px, wrapped one character a line
	 * and the row became one tall empty card.
	 */
	static void fitText(View row) {
		View value = row.findViewById(me.aap.utils.R.id.pref_value);
		View title = row.findViewById(me.aap.utils.R.id.pref_title);
		View sub = row.findViewById(me.aap.utils.R.id.pref_subtitle);
		boolean chevron = (value != null) && (value.getVisibility() != View.GONE) && (value.getParent() == row);
		boolean titleShown = (title != null) && (title.getVisibility() != View.GONE);
		if (chevron && !titleShown && (value.getLayoutParams() instanceof ConstraintLayout.LayoutParams vlp)) {
			// Its start is the gone title's end: kept at the row's end by its own end constraint
			vlp.startToEnd = ConstraintLayout.LayoutParams.UNSET;
			vlp.validate();
			value.setLayoutParams(vlp);
		}
		for (View v : new View[]{title, sub}) {
			if ((v == null) || !(v.getLayoutParams() instanceof ConstraintLayout.LayoutParams lp)) continue;
			if (chevron) {
				lp.endToEnd = ConstraintLayout.LayoutParams.UNSET;
				lp.endToStart = value.getId();
			} else {
				lp.endToStart = ConstraintLayout.LayoutParams.UNSET;
				lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
			}
			lp.validate();
			v.setLayoutParams(lp);
		}
	}

	/** A row with nothing to show (no title, subtitle or icon): drawn as no card at all. */
	static boolean isBlank(@Nullable PreferenceView.Opts o) {
		if ((o == null) || (o instanceof PreferenceView.ViewOpts) || (o instanceof PreferenceView.PrefOpts<?>))
			return false;
		return isEmpty(o.ctitle) && (o.title == 0) && isEmpty(o.csubtitle) && (o.subtitle == 0) && (o.icon == 0);
	}

	/**
	 * A section header whose rows are all hidden (or none): hidden too, so no header stands over nothing. A header
	 * hidden by its own condition stays hidden; one whose rows come back is shown again (rows re-decorate their
	 * neighbours on every change, PreferenceViewAdapter.xfRowReconfigured).
	 */
	static void hideEmptySection(@NonNull View view, @Nullable PreferenceViewAdapter a, int pos) {
		if (!(view instanceof PreferenceView pv) || (a == null) || (pos < 0)) return;
		PreferenceView.Opts o = pv.getOpts();
		if (!XfSettingsMarks.is(o, XfSettingsMarks.HEADER)) return;
		boolean own = (o.visibility == null) || o.visibility.get();
		setShown(view, own && hasVisibleRow(a, pos));
	}

	private static boolean hasVisibleRow(PreferenceViewAdapter a, int header) {
		for (int i = header + 1, n = a.getItemCount(); i < n; i++) {
			PreferenceView.Opts o = a.xfOptsAt(i);
			if (o == null) continue;
			if ((o instanceof PreferenceView.ViewOpts) && !XfSettingsMarks.is(o, XfSettingsMarks.ROW)) {
				// The next header ends the section; any other custom view is content
				return !XfSettingsMarks.is(o, XfSettingsMarks.HEADER);
			}
			if (isShown(o)) return true;
		}
		return false;
	}

	private static boolean isShown(PreferenceView.Opts o) {
		return ((o.visibility == null) || o.visibility.get()) && !isBlank(o);
	}

	private static void setShown(View view, boolean shown) {
		ViewGroup.LayoutParams lp = view.getLayoutParams();
		if (shown) {
			if (view.getVisibility() == View.VISIBLE) return;
			view.setVisibility(View.VISIBLE);
			if (lp != null) lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
		} else {
			view.setVisibility(View.GONE);
			view.setBackground(null);
			view.setMinimumHeight(0);
			if (lp instanceof ViewGroup.MarginLayoutParams mlp) mlp.setMargins(0, 0, 0, 0);
			if (lp != null) lp.height = 0;
		}
		if (lp != null) view.setLayoutParams(lp);
	}

	private static boolean isEmpty(@Nullable CharSequence s) {
		return (s == null) || (s.toString().trim().isEmpty());
	}

	private static void startMargin(View v, Context ctx) {
		if (v.getLayoutParams() instanceof ConstraintLayout.LayoutParams lp) {
			lp.setMarginStart(px(ctx, 14));
			lp.goneStartMargin = 0;
			v.setLayoutParams(lp);
		}
	}

	static float dp(Context ctx, float v) {
		return v * ctx.getResources().getDisplayMetrics().density;
	}

	static int px(Context ctx, float v) {
		return Math.round(dp(ctx, v));
	}
}
