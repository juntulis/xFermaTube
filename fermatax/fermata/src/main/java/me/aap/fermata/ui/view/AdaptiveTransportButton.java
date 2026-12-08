package me.aap.fermata.ui.view;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import me.aap.fermata.R;
import me.aap.fermata.ui.policy.ControlPanelSizingPolicy;

/**
 * Weighted transport cells keep their full touch/focus area, while the glyph and the primary
 * background are sized from the cell actually allocated by ConstraintLayout. This avoids tiny
 * fixed-padding glyphs on narrow phones and oversized/non-square primary surfaces on wide screens.
 */
public class AdaptiveTransportButton extends me.aap.utils.ui.view.ImageButton {
	@Nullable
	private Drawable baseBackground;
	private boolean constructed;

	public AdaptiveTransportButton(Context context, @Nullable AttributeSet attrs) {
		this(context, attrs, androidx.appcompat.R.attr.imageButtonStyle);
	}

	public AdaptiveTransportButton(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
		constructed = true;
		baseBackground = getBackground();
	}

	@Override
	public void setBackgroundResource(int resId) {
		super.setBackgroundResource(resId);
		if (!constructed) return;
		baseBackground = getBackground();
		applyAdaptiveGeometry(getWidth(), getHeight());
	}

	/** xFermaTube: fonas, kuris išlieka po dydžio pakeitimų (setBackground jo neįsimena). */
	public void setBaseBackground(@Nullable Drawable background) {
		baseBackground = background;
		super.setBackground(background);
		applyAdaptiveGeometry(getWidth(), getHeight());
	}

	@Override
	protected void onSizeChanged(int w, int h, int oldw, int oldh) {
		super.onSizeChanged(w, h, oldw, oldh);
		applyAdaptiveGeometry(w, h);
	}

	@Override
	protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
		super.onLayout(changed, left, top, right, bottom);
		if (getId() != R.id.control_play_pause) return;
		if (!(getParent() instanceof View parent)) return;
		// xFermaTube: centras – tarp ⏮…⏭ ribų (ControlPanelView.xfFitTransport), ne ekrano vidurys:
		// padidinus juostą grupė gali stovėti ne viduryje, ir ⏯ užlįsdavo ant ⏩
		int pw = parent.getWidth();
		float s = guide(parent, R.id.control_panel_transport_start);
		float e = guide(parent, R.id.control_panel_transport_end);
		if ((s >= 0F) && (e > s)) pw = Math.round(pw * (s + e));
		float offset = ControlPanelSizingPolicy.centerOffset(pw, left, right);
		if (getTranslationX() != offset) setTranslationX(offset);
	}

	private static float guide(View parent, int id) {
		View g = parent.findViewById(id);
		if ((g != null) &&
				(g.getLayoutParams() instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams lp))
			return lp.guidePercent;
		return -1F;
	}

	private void applyAdaptiveGeometry(int width, int height) {
		if ((width <= 0) || (height <= 0)) return;
		ControlPanelSizingPolicy.Geometry geometry =
				ControlPanelSizingPolicy.resolve(width, height);
		setPadding(geometry.horizontalPadding(), geometry.verticalPadding(),
				geometry.horizontalPadding(), geometry.verticalPadding());

		if (getId() != R.id.control_play_pause) return;
		Drawable background = baseBackground;
		if (background == null) {
			background = getBackground();
			baseBackground = background;
		}
		if (background == null) return;

		int insetX = geometry.backgroundInsetX();
		int insetY = geometry.backgroundInsetY();
		super.setBackground(new InsetDrawable(background, insetX, insetY, insetX, insetY));
	}
}
