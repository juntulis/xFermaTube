package me.app.fermatax.auto.assistant;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import me.aap.fermata.R;
import me.app.fermatax.auto.assistant.AssistantController.Card;
import me.app.fermatax.auto.projui.XfMotion;

/**
 * The car screen's assistant pill, top centre: "Gemini is listening…" with a pulsing dot and End,
 * "Unlock the phone…", and "Where to?" with Cancel. A dark glass pill in the dashboard's delay chip
 * colours (docs/proto/dashboard-ideas.html: .chip.ed). Main thread.
 */
public final class XfProjAssistantCard extends LinearLayout {
	static final int BG = 0xff141a24, LINE = 0x553ee6a0, TEXT = 0xfff1f5f9;
	static final int LIVE = 0xff3ee6a0, MUTED = 0xff9aa4b2, WARN = 0xffff9f43, DANGER = 0xffef4444;
	private final View dot;
	private final TextView label;
	private final TextView button;
	@Nullable private ValueAnimator pulse;
	@Nullable private Runnable action;
	private boolean shown;

	public XfProjAssistantCard(@NonNull Context c) {
		super(c);
		setOrientation(HORIZONTAL);
		setGravity(Gravity.CENTER_VERTICAL);
		int h = dp(18), v = dp(10);
		setPadding(h, v, dp(10), v);
		setMinimumHeight(dp(64));
		GradientDrawable bg = new GradientDrawable();
		bg.setColor(BG);
		bg.setCornerRadius(dp(32));
		bg.setStroke(dp(1), LINE);
		setBackground(bg);
		setElevation(dp(8));
		setClickable(true);
		setVisibility(GONE);

		dot = new View(c);
		GradientDrawable d = new GradientDrawable();
		d.setShape(GradientDrawable.OVAL);
		d.setColor(LIVE);
		dot.setBackground(d);
		LayoutParams dlp = new LayoutParams(dp(12), dp(12));
		dlp.setMarginEnd(dp(14));
		addView(dot, dlp);

		label = new TextView(c);
		label.setTextColor(TEXT);
		label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
		label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
		label.setMaxLines(2);
		label.setEllipsize(TextUtils.TruncateAt.END);
		// The pill wraps its content: the label is capped instead of weighted.
		label.setMaxWidth(dp(440));
		addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

		button = new TextView(c);
		button.setTextColor(TEXT);
		button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
		button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
		button.setGravity(Gravity.CENTER);
		button.setPadding(dp(22), 0, dp(22), 0);
		button.setMinWidth(dp(96));
		button.setFocusable(true);
		button.setOnClickListener(b -> {
			XfMotion.press(b);
			Runnable a = action;
			if (a != null) a.run();
		});
		LayoutParams blp = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(48));
		blp.setMarginStart(dp(16));
		addView(button, blp);
	}

	/** What the card shows; [onButton] runs for End / Cancel. */
	public void show(@NonNull Card card, @Nullable String assistant, @Nullable String text,
			@NonNull Runnable onButton) {
		Context c = getContext();
		String who = (assistant == null) ? "Gemini" : assistant;
		String msg;
		int dotColor = LIVE;
		boolean pulsing = false;
		int buttonText = 0;
		boolean endButton = false;
		switch (card) {
			case HIDDEN:
				hide();
				return;
			case UNLOCK:
				msg = c.getString(R.string.xf_assistant_unlock, who);
				dotColor = WARN;
				buttonText = R.string.xf_assistant_cancel;
				break;
			case STARTING:
				msg = c.getString(R.string.xf_assistant_starting, who);
				dotColor = MUTED;
				pulsing = true;
				buttonText = R.string.xf_assistant_end;
				endButton = true;
				break;
			case LISTENING:
				msg = c.getString(R.string.xf_assistant_listening, who);
				pulsing = true;
				buttonText = R.string.xf_assistant_end;
				endButton = true;
				break;
			case FAILED:
				msg = c.getString(R.string.xf_assistant_failed, who);
				dotColor = DANGER;
				break;
			case WHERE_TO:
				msg = c.getString(R.string.xf_where_to_listening);
				pulsing = true;
				buttonText = R.string.xf_assistant_cancel;
				break;
			case WHERE_TO_CONFIRM:
				msg = c.getString(R.string.xf_where_to_navigating, text == null ? "" : text);
				buttonText = R.string.xf_assistant_cancel;
				break;
			case WHERE_TO_NOTHING:
				msg = c.getString(R.string.xf_where_to_nothing);
				dotColor = MUTED;
				break;
			case NAV_FAILED:
			default:
				msg = c.getString(R.string.xf_where_to_failed);
				dotColor = DANGER;
		}
		label.setText(msg);
		((GradientDrawable) dot.getBackground()).setColor(dotColor);
		action = onButton;
		if (buttonText == 0) {
			button.setVisibility(GONE);
		} else {
			button.setVisibility(VISIBLE);
			button.setText(buttonText);
			GradientDrawable b = new GradientDrawable();
			b.setCornerRadius(dp(24));
			b.setColor(endButton ? DANGER : 0x12ffffff);
			if (!endButton) b.setStroke(dp(1), 0x17ffffff);
			button.setBackground(b);
		}
		setPulse(pulsing);
		if (!shown) {
			shown = true;
			setVisibility(VISIBLE);
			XfMotion.enter(this, -dp(28));
		}
	}

	public void hide() {
		action = null;
		setPulse(false);
		if (!shown) return;
		shown = false;
		XfMotion.exit(this, -dp(28), () -> {
			if (!shown) setVisibility(GONE);
		});
	}

	public boolean isCardShown() {
		return shown;
	}

	private void setPulse(boolean on) {
		ValueAnimator p = pulse;
		if (on == (p != null)) return;
		if (p != null) {
			p.cancel();
			pulse = null;
			dot.setAlpha(1f);
			dot.setScaleX(1f);
			dot.setScaleY(1f);
			return;
		}
		ValueAnimator a = pulse = ValueAnimator.ofFloat(0f, 1f);
		a.setDuration(1100);
		a.setRepeatCount(ValueAnimator.INFINITE);
		a.setRepeatMode(ValueAnimator.REVERSE);
		a.addUpdateListener(an -> {
			float f = (float) an.getAnimatedValue();
			dot.setAlpha(0.45f + 0.55f * f);
			dot.setScaleX(0.8f + 0.35f * f);
			dot.setScaleY(0.8f + 0.35f * f);
		});
		a.start();
	}

	@Override
	protected void onDetachedFromWindow() {
		super.onDetachedFromWindow();
		setPulse(false);
	}

	private int dp(float n) {
		return Math.round(n * getResources().getDisplayMetrics().density);
	}
}
