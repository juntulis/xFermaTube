package me.app.fermatax.auto.assistant;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import me.aap.fermata.xf.XfLog;

/**
 * The phone screen where the owner types (or pastes) their own Gemini API key: never on the car screen, never
 * shown again once saved, kept out of screenshots and the recent apps picture. Opened from the car settings
 * (Voice and apps, Gemini key).
 */
public final class XfLiveKeyActivity extends Activity {
	private static final String TAG = "XfLiveKey";
	private static final int BG = 0xff0b0f14, CARD = 0xff141a24, TEXT = 0xfff1f5f9, SUB = 0xff9aa4b2;
	private static final int ACCENT = 0xffff9f43, DANGER = 0xffef4444, LINE = 0x33ffffff;
	private EditText field;
	private TextView status;

	/** Opens it on the phone's own screen (the caller may be the car screen's UI). False: it could not start. */
	public static boolean open(@NonNull Context c) {
		Context app = c.getApplicationContext();
		Intent i = new Intent(app, XfLiveKeyActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		try {
			app.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
			return true;
		} catch (RuntimeException e) {
			XfLog.w(TAG, "the key screen did not open: " + e.getClass().getSimpleName());
			return false;
		}
	}

	@Override
	protected void onCreate(@Nullable Bundle state) {
		super.onCreate(state);
		getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
		// A key is typed on the phone's own screen only, wherever Android was asked to put this window.
		if (getWindowManager().getDefaultDisplay().getDisplayId() != Display.DEFAULT_DISPLAY) {
			XfLog.w(TAG, "not on the phone's screen: closed");
			finish();
			return;
		}
		setTitle("Gemini key");
		// A dark phone lights up (to its lock screen when locked: the key screen is behind it, never over it).
		setTurnScreenOn(true);

		LinearLayout box = new LinearLayout(this);
		box.setOrientation(LinearLayout.VERTICAL);
		int p = dp(22);
		box.setPadding(p, dp(48), p, p);

		box.addView(text("Gemini key", 24, TEXT, true));
		box.addView(gap(10));
		box.addView(text("The car's voice key can talk to Gemini through your own key: Gemini listens at once, answers "
				+ "over the car's speakers and sets Waze routes, with the phone locked.", 15, SUB, false));
		box.addView(gap(10));
		box.addView(text("Get a key at aistudio.google.com (Get API key) and paste it here. It is kept on this phone "
				+ "only, encrypted, and is sent to Google alone.", 15, SUB, false));
		box.addView(gap(10));
		box.addView(text("With a free key Google may use what is said to improve its products, and allows a limited "
				+ "number of conversations a day.", 15, SUB, false));
		box.addView(gap(18));

		field = new EditText(this);
		field.setHint("Paste the key");
		field.setHintTextColor(SUB);
		field.setTextColor(TEXT);
		field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
		field.setSingleLine(true);
		field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
				| InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
		field.setSaveEnabled(false);
		field.setBackground(shape(CARD, 14, LINE));
		field.setPadding(dp(16), dp(14), dp(16), dp(14));
		box.addView(field, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
		box.addView(gap(10));

		status = text("", 14, SUB, false);
		box.addView(status);
		box.addView(gap(18));

		box.addView(button("Save", ACCENT, 0xff111111, this::save));
		box.addView(gap(10));
		box.addView(button("Remove the saved key", CARD, DANGER, this::remove));
		box.addView(gap(10));
		box.addView(button("Close", CARD, TEXT, this::finish));

		ScrollView scroll = new ScrollView(this);
		scroll.setBackgroundColor(BG);
		scroll.setFillViewport(true);
		scroll.addView(box);
		setContentView(scroll);
		showState(null);
	}

	private void showState(@Nullable String note) {
		String s = XfLiveKey.has(this) ? "A key is saved. Saving a new one replaces it." : "No key saved yet.";
		status.setText((note == null) ? s : note);
	}

	private void save() {
		String k = field.getText().toString().trim();
		if (!XfLiveKey.plausible(k)) {
			showState("That does not look like a key: one long word of letters and digits.");
			return;
		}
		field.setText("");
		store(k, "Saved. Choose Gemini API for the voice key in the car's settings.");
	}

	private void remove() {
		field.setText("");
		store(null, "The key was removed from this phone.");
	}

	/** One at a time and in the order they were asked: a Save and a Remove tapped together end as tapped. */
	private static final java.util.concurrent.Executor IO = new java.util.concurrent.ThreadPoolExecutor(0, 1, 10,
			java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(),
			r -> new Thread(r, "xf-live-key"));

	/** The encrypted file is slow to open: off the main thread. */
	private void store(@Nullable String key, String done) {
		Context app = getApplicationContext();
		status.setText("…");
		IO.execute(() -> {
			boolean ok = XfLiveKey.set(app, key);
			runOnUiThread(() -> {
				if (!isFinishing() && !isDestroyed()) showState(ok ? done : "The key could not be stored on this phone.");
			});
		});
	}

	private TextView text(String s, float sp, int color, boolean bold) {
		TextView t = new TextView(this);
		t.setText(s);
		t.setTextColor(color);
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
		if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
		t.setLineSpacing(dp(2), 1f);
		return t;
	}

	private View gap(int dp) {
		View v = new View(this);
		v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(dp)));
		return v;
	}

	private TextView button(String label, int bg, int fg, Runnable action) {
		TextView b = text(label, 16, fg, true);
		b.setGravity(Gravity.CENTER);
		b.setBackground(shape(bg, 26, bg == CARD ? LINE : 0));
		b.setMinHeight(dp(52));
		b.setFocusable(true);
		b.setClickable(true);
		b.setOnClickListener(v -> action.run());
		b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
		return b;
	}

	private GradientDrawable shape(int color, int radiusDp, int stroke) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(dp(radiusDp));
		if (stroke != 0) d.setStroke(dp(1), stroke);
		return d;
	}

	private int dp(float n) {
		return Math.round(n * getResources().getDisplayMetrics().density);
	}
}
