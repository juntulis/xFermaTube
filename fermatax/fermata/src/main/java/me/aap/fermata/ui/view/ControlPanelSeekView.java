package me.aap.fermata.ui.view;

import android.content.Context;
import android.content.res.Configuration;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatSeekBar;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.constraintlayout.widget.ConstraintSet;

import me.aap.fermata.R;
import me.aap.fermata.ui.policy.ControlPanelGeometryPolicy;

/**
 * @author Andrey Pavlenko
 */
public class ControlPanelSeekView extends AppCompatSeekBar {
	private static final int TRANSPORT_COUNT = 5;
	private static final float DEFAULT_TRANSPORT_START = 0.19F;
	private static final float DEFAULT_TRANSPORT_END = 0.81F;
	private static final int[] TRANSPORT_IDS = {
			R.id.control_prev, R.id.control_rw, R.id.control_play_pause,
			R.id.control_ff, R.id.control_next};
	private ConstraintSet constraints;
	private ConstraintSet constraintsNoSeek;
	private int defaultTransportPadding = -1;
	private int defaultTransportTopMargin = -1;
	/** xFermaTube: skyrių pradžios sekundėmis (žymės ant juostos); null – skyrių nėra. */
	@Nullable
	private double[] xfChapterStarts;
	@Nullable
	private Runnable xfProgressListener;
	private android.graphics.Paint xfTickPaint;

	public ControlPanelSeekView(@NonNull Context context, @Nullable AttributeSet attrs) {
		super(context, attrs);
	}

	public ControlPanelSeekView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
	}

	/** A larger thumb, so the position is readable while driving; it must fit the seek bar touch band. */
	void enlargeForCar() {
		float d = getResources().getDisplayMetrics().density;
		android.graphics.drawable.GradientDrawable thumb = new android.graphics.drawable.GradientDrawable();
		thumb.setShape(android.graphics.drawable.GradientDrawable.OVAL);
		thumb.setColor(0xFFFFFFFF);
		thumb.setSize(Math.round(20 * d), Math.round(20 * d));
		android.content.res.ColorStateList tint = getThumbTintList();
		setThumb(thumb);
		if (tint != null) setThumbTintList(tint);
	}

	void setXfChapters(@Nullable double[] starts) {
		xfChapterStarts = starts;
		invalidate();
	}

	void setXfProgressListener(@Nullable Runnable l) {
		xfProgressListener = l;
	}

	@Override
	public synchronized void setProgress(int progress) {
		super.setProgress(progress);
		Runnable l = xfProgressListener;
		if (l != null) l.run();
	}

	@Override
	public synchronized void setMax(int max) {
		super.setMax(max);
		invalidate();
	}

	@Override
	protected synchronized void onDraw(android.graphics.Canvas canvas) {
		super.onDraw(canvas);
		double[] starts = xfChapterStarts;
		int max = getMax();
		if ((starts == null) || (max <= 0)) return;
		float d = getResources().getDisplayMetrics().density;
		if (xfTickPaint == null) {
			xfTickPaint = new android.graphics.Paint();
			xfTickPaint.setColor(0xE6101316);
		}
		// Žymė – tamsus tarpas per takelį (kaip YouTube), 3dp pločio.
		int left = getPaddingLeft();
		int width = getWidth() - left - getPaddingRight();
		float cy = getHeight() / 2F;
		float half = 1.5F * d, hh = 5F * d;
		float thumbX = left + width * (float) getProgress() / max;
		for (double t : starts) {
			if ((t <= 0) || (t >= max)) continue;
			float x = left + (float) (width * t / max);
			if (Math.abs(x - thumbX) < 11F * d) continue; // ne per rankenėlę
			canvas.drawRect(x - half, cy - hh, x + half, cy + hh, xfTickPaint);
		}
	}

	@Override
	public void setEnabled(boolean enabled) {
		if (isEnabled() == enabled) return;
		applyConstraints(enabled);
		super.setEnabled(enabled);
		ControlPanelView panel = getPanel();
		panel.computeSize();
		post(this::reflowTransportGeometry);
	}

	@Override
	protected void onConfigurationChanged(Configuration newConfig) {
		super.onConfigurationChanged(newConfig);
		// Do not re-apply a full ConstraintSet here: it also carries default visibility and can
		// overwrite live playback state. Drop resource-derived caches for the next seek-state change
		// and only reconcile geometry for the current configuration.
		constraints = null;
		constraintsNoSeek = null;
		post(() -> {
			if (getParent() instanceof ControlPanelView panel) reflowAfterConfigurationChange(panel);
		});
	}

	@Override
	protected void onSizeChanged(int w, int h, int oldw, int oldh) {
		super.onSizeChanged(w, h, oldw, oldh);
		if (w != oldw) post(this::reflowTransportGeometry);
	}

	static void reflowAfterConfigurationChange(ControlPanelView panel) {
		panel.computeSize();
		ControlPanelSeekView seek = panel.findViewById(R.id.seek_bar);
		if (seek != null) seek.reflowTransportGeometry();
	}

	void reflowTransportGeometry() {
		if (!(getParent() instanceof ControlPanelView panel)) return;
		View play = panel.findViewById(R.id.control_play_pause);
		if (!(play.getLayoutParams() instanceof ConstraintLayout.LayoutParams playParams)) return;
		if (defaultTransportPadding < 0) defaultTransportPadding = play.getPaddingLeft();
		if (defaultTransportTopMargin < 0) defaultTransportTopMargin = playParams.topMargin;

		float startPercent = guidePercent(panel, R.id.control_panel_transport_start,
				DEFAULT_TRANSPORT_START);
		float endPercent = guidePercent(panel, R.id.control_panel_transport_end,
				DEFAULT_TRANSPORT_END);
		int defaultSize = getResources().getDimensionPixelSize(R.dimen.control_panel_transport_height);
		// xFermaTube: gairės – juostos (panel) pločio dalys, ne laiko juostos (ji siauresnė, tad
		// mygtukai gaudavo per mažą aukštį)
		int width = panel.getWidth();
		if (width <= 0) width = getWidth();
		int buttonSize = ControlPanelGeometryPolicy.getTransportButtonSize(width,
				startPercent, endPercent, defaultSize, TRANSPORT_COUNT);
		// xFermaTube: siauroje juostoje ⏮⏪⏯⏩⏭ savo eilėje – pilno aukščio, nesitraukia
		if (panel.xfTransportOwnRow()) buttonSize = panel.xfTransportOwnRowHeight();
		int padding = ControlPanelGeometryPolicy.getTransportPadding(
				buttonSize, defaultTransportPadding);
		int topMargin = ControlPanelGeometryPolicy.getTransportTopMargin(
				buttonSize, defaultSize, defaultTransportTopMargin);

		for (int id : TRANSPORT_IDS) {
			View button = panel.findViewById(id);
			if (!(button.getLayoutParams() instanceof ConstraintLayout.LayoutParams params)) continue;
			params.height = buttonSize;
			params.topMargin = topMargin;
			button.setLayoutParams(params);
			// xFermaTube: AdaptiveTransportButton paraštes skaičiuoja pats pagal savo dydį; čia jas
			// perrašius ikonų dydis priklausydavo nuo to, kas suveikė paskutinis (110 % – mažos, 120 % – didelės)
			if (!(button instanceof AdaptiveTransportButton))
				button.setPadding(padding, padding, padding, padding);
		}
	}

	private void applyConstraints(boolean enabled) {
		ControlPanelView panel = getPanel();
		View showHide = panel.findViewById(R.id.show_hide_bars);
		View menu = panel.findViewById(R.id.control_menu_button);
		View prev = panel.findViewById(R.id.control_prev);
		View next = panel.findViewById(R.id.control_next);
		View favorite = panel.findViewById(R.id.control_favorite);

		if (enabled) {
			if (constraints == null) constraints = load(R.layout.control_panel_view);
			constraints.applyTo(panel);
			prev.setNextFocusLeftId(R.id.control_next);
			showHide.setNextFocusLeftId(R.id.control_menu_button);
			next.setNextFocusRightId(R.id.control_prev);
			favorite.setNextFocusRightId(R.id.control_menu_button);
			menu.setNextFocusRightId(R.id.show_hide_bars);
		} else {
			if (constraintsNoSeek == null) constraintsNoSeek = load(R.layout.control_panel_view2);
			constraintsNoSeek.applyTo(panel);
			prev.setNextFocusLeftId(R.id.show_hide_bars);
			showHide.setNextFocusLeftId(R.id.control_menu_button);
			next.setNextFocusRightId(R.id.control_prev);
			favorite.setNextFocusRightId(R.id.control_menu_button);
			menu.setNextFocusRightId(R.id.show_hide_bars);
		}
	}

	private float guidePercent(ControlPanelView panel, int id, float fallback) {
		View guide = panel.findViewById(id);
		if (guide.getLayoutParams() instanceof ConstraintLayout.LayoutParams params) {
			float percent = params.guidePercent;
			if ((percent >= 0F) && (percent <= 1F)) return percent;
		}
		return fallback;
	}

	private ConstraintSet load(@LayoutRes int layout) {
		Context ctx = getContext();
		ConstraintLayout l = new ConstraintLayout(ctx);
		inflate(ctx, layout, l);
		ConstraintSet cs = new ConstraintSet();
		cs.clone(l);
		return cs;
	}

	private ControlPanelView getPanel() {
		return (ControlPanelView) getParent();
	}
}
