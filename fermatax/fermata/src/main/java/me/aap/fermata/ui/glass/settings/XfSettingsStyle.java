package me.aap.fermata.ui.glass.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;

import me.aap.fermata.ui.glass.theme.GlassThemeColors;
import me.aap.utils.pref.PreferenceView;
import me.aap.utils.pref.PreferenceViewAdapter;

/**
 * xFermaTube: telefono nustatymų išvaizda (dizainas „A“, kaip automobilio meniu) – eilutės sugrupuotos
 * į korteles (išoriniai kampai apvalūs, tarp eilučių 2dp tarpas), ikonos kvadratėliuose,
 * prislopintos rodyklės, grupių antraštės mažomis didžiosiomis raidėmis.
 */
final class XfSettingsStyle {
	private XfSettingsStyle() {
	}

	static void decorateRow(@NonNull View view, @Nullable PreferenceViewAdapter adapter, int pos,
													boolean night) {
		if (!(view instanceof PreferenceView pv)) return;
		Context ctx = view.getContext();
		GlassThemeColors gc = GlassThemeColors.get(ctx, night);
		boolean first = true, last = true;
		if ((adapter != null) && (pos >= 0)) {
			first = isGroupEdge(adapter, pos, -1);
			last = isGroupEdge(adapter, pos, 1);
		}

		float big = dp(ctx, 22), small = dp(ctx, 5);
		float t = first ? big : small, b = last ? big : small;
		float[] radii = {t, t, t, t, b, b, b, b};
		GradientDrawable card = new GradientDrawable();
		card.setCornerRadii(radii);
		card.setColor(night ? 0x16FFFFFF : 0xFFFFFFFF);
		GradientDrawable mask = new GradientDrawable();
		mask.setCornerRadii(radii);
		mask.setColor(0xFFFFFFFF);
		view.setBackground(new RippleDrawable(ColorStateList.valueOf(night ? 0x22FFFFFF : 0x1A000000),
				card, mask));

		ViewGroup.LayoutParams lp = view.getLayoutParams();
		if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
			int gap = px(ctx, 1);
			mlp.setMargins(0, gap, 0, gap);
			view.setLayoutParams(mlp);
		}
		view.setPadding(px(ctx, 16), px(ctx, 12), px(ctx, 14), px(ctx, 12));
		view.setMinimumHeight(px(ctx, 62));

		int textPrimary = gc.getTextPrimary();
		int muted = gc.getTextSecondary();
		TextView title = view.findViewById(me.aap.utils.R.id.pref_title);
		TextView sub = view.findViewById(me.aap.utils.R.id.pref_subtitle);
		ImageView icon = view.findViewById(me.aap.utils.R.id.pref_icon);
		if (title != null) {
			title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5F);
			title.setTextColor(view.isEnabled() ? textPrimary : gc.getDisabledText());
			title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
			startMargin(title, ctx);
		}
		if (sub != null) {
			sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5F);
			sub.setTextColor(muted);
			sub.setLineSpacing(dp(ctx, 1.5F), 1F);
			startMargin(sub, ctx);
		}
		if ((icon != null) && (icon.getVisibility() == View.VISIBLE)) {
			int box = px(ctx, 38);
			ViewGroup.LayoutParams ilp = icon.getLayoutParams();
			ilp.width = box;
			ilp.height = box;
			icon.setLayoutParams(ilp);
			int in = px(ctx, 8);
			icon.setPadding(in, in, in, in);
			GradientDrawable sq = new GradientDrawable();
			sq.setCornerRadius(dp(ctx, 11));
			sq.setColor(night ? 0x1CFFFFFF : 0x0F0F172A);
			icon.setBackground(sq);
			icon.clearColorFilter();
			icon.setImageTintList(ColorStateList.valueOf(night ? 0xFFE2E8F0 : 0xFF334155));
		}

		PreferenceView.Opts o = pv.getOpts();
		View value = view.findViewById(me.aap.utils.R.id.pref_value);
		if (value instanceof ImageView iv) {
			// Eilutė be veiksmo (pvz. versija): rodyklė tik klaidintų
			if ((o instanceof PreferenceView.ButtonOpts bo) && (bo.onClick == null) &&
					(bo.valueDrawable == null)) {
				iv.setVisibility(View.GONE);
			} else {
				iv.clearColorFilter();
				iv.setImageTintList(ColorStateList.valueOf(muted));
			}
		}
	}

	static void decorateSectionHeader(@NonNull View view, boolean night) {
		Context ctx = view.getContext();
		TextView tv = view.findViewById(me.aap.fermata.R.id.settings_section_header);
		if (tv == null) return;
		tv.setPaddingRelative(px(ctx, 16), px(ctx, 22), px(ctx, 16), px(ctx, 8));
		tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5F);
		tv.setLetterSpacing(0.1F);
		tv.setTextColor(GlassThemeColors.get(ctx, night).getTextSecondary());
	}

	/** Ar eilutė yra grupės pradžia (dir = -1) / pabaiga (dir = 1): kaimynas – antraštė arba sąrašo kraštas. */
	private static boolean isGroupEdge(PreferenceViewAdapter a, int pos, int dir) {
		for (int i = pos + dir, n = a.getItemCount(); (i >= 0) && (i < n); i += dir) {
			PreferenceView.Opts o = a.xfOptsAt(i);
			if ((o == null) || (o instanceof PreferenceView.ViewOpts)) return true;
			if ((o.visibility != null) && !o.visibility.get()) continue;
			return false;
		}
		return true;
	}

	private static void startMargin(View v, Context ctx) {
		if (v.getLayoutParams() instanceof ConstraintLayout.LayoutParams lp) {
			lp.setMarginStart(px(ctx, 14));
			lp.goneStartMargin = 0;
			v.setLayoutParams(lp);
		}
	}

	private static float dp(Context ctx, float v) {
		return v * ctx.getResources().getDisplayMetrics().density;
	}

	private static int px(Context ctx, float v) {
		return Math.round(dp(ctx, v));
	}
}
