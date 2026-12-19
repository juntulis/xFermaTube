package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;

import java.util.function.Consumer;

import me.aap.fermata.R;

/**
 * The car screen's reply composer for a message card: an editable field filled with the car keyboard
 * ("Keyboard") or by dictation ("Voice"), then Send. Nothing is ever sent without Send: a dictation only fills
 * the field (dictating again right after replaces that dictation; after an edit it is added at the end), and
 * Send stays disabled while the field is blank. Over the whole car screen: a dim scrim and the panel at the
 * top centre, where the message cards are; the keyboard opens inside it, over the panel. Cancel or Back
 * closes it (Back closes the keyboard first).
 */
public final class XfProjReplyComposer extends FrameLayout {
	/** The car screen's text input (the app's car keyboard and the speech recognizer); see XfProjHost#replyInput. */
	public interface Input {
		/** Shows the car keyboard for field, full size inside parent; false if it can't. */
		boolean showKeyboard(@NonNull EditText field, @NonNull ViewGroup parent);

		boolean isKeyboardShown(@NonNull EditText field);

		void hideKeyboard(@NonNull EditText field);

		/**
		 * Dictation in the user's voice language (the system language by default). done gets the best transcript,
		 * or null when it ended without one (nothing heard, cancelled, failed), once, on the main thread. False
		 * if dictation can't start.
		 */
		boolean startVoice(@NonNull Consumer<String> done);

		/** Stops a dictation in progress: its done is not called. */
		void cancelVoice();
	}

	/** Sends the reply; false when it can no longer be sent (the sender says so). */
	interface Sender {
		boolean send(@NonNull String text);
	}

	interface Listener {
		/** Closed: sent, or cancelled (Cancel, Back, the reply no longer available). */
		void onClosed(@NonNull XfProjReplyComposer composer, boolean sent);
	}

	/** The message's key (a newer message of the same conversation keeps the composer). */
	final String key;
	/** The sender's name as shown ("Reply to …"). */
	final String to;
	@Nullable
	private final Input input;
	private final Listener listener;
	private Sender sender;
	private final LinearLayout panel;
	final EditText field;
	final TextView keyboard, voice, cancel, send;
	private boolean listening;
	boolean closing;
	/** The field as the last dictation left it, and what was there before it: dictating again redoes it. */
	@Nullable
	private String dictated, beforeDictation;

	XfProjReplyComposer(Context c, @NonNull String key, @NonNull CharSequence to, @Nullable Input input,
			@NonNull Sender sender, @NonNull Listener listener) {
		super(c);
		this.key = key;
		this.to = to.toString();
		this.input = input;
		this.sender = sender;
		this.listener = listener;
		setBackgroundColor(0x9907090d);
		// Taps on the scrim: closes only an empty composer, so a stray tap doesn't lose a reply.
		setOnClickListener(v -> {
			if (isBlank()) cancel();
		});
		setFocusable(true);
		setFocusableInTouchMode(true);
		setClipChildren(false);

		panel = column(c);
		GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{0xff252931, CARD});
		background.setCornerRadius(dp(c, 22));
		background.setStroke(dp(c, 1), 0xff595c65);
		panel.setBackground(background);
		// No elevation: the car keyboard (a sibling added later, Z 0) must draw and take touches above it.
		panel.setClickable(true);
		int pad = dp(c, 16);
		panel.setPadding(pad, dp(c, 12), pad, pad);
		LayoutParams panelLp = new LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
		panelLp.topMargin = pad;
		addView(panel, panelLp);

		TextView title = text(c, to.length() == 0 ? "Reply" : "Reply to " + to, 18, TEXT);
		title.setSingleLine();
		title.setTypeface(Typeface.DEFAULT_BOLD);
		panel.addView(title, FULL, WRAP);

		field = new EditText(c);
		field.setTextSize(18);
		field.setTextColor(TEXT);
		field.setHintTextColor(MUTED);
		field.setHint("Type or dictate your reply");
		field.setGravity(Gravity.TOP | Gravity.START);
		field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
				| InputType.TYPE_TEXT_FLAG_MULTI_LINE);
		// The car keyboard's action key then reads Done: it closes the keyboard, it never sends.
		field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
		field.setOnEditorActionListener((v, actionId, event) -> true);
		field.setMinLines(1);
		field.setMaxLines(4);
		field.setMinHeight(dp(c, 64));
		field.setBackground(shape(c, GLASS, 16, BORDER));
		field.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
		// Typing goes through the app's car keyboard, never the phone's: a tap opens it.
		field.setShowSoftInputOnFocus(false);
		field.setFocusableInTouchMode(false);
		field.setFocusable(true);
		field.setOnClickListener(v -> openKeyboard());
		field.addTextChangedListener(new TextWatcher() {
			@Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
			@Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
			@Override public void afterTextChanged(Editable s) {
				updateSend();
			}
		});
		LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(FULL, WRAP);
		fieldLp.topMargin = dp(c, 10);
		panel.addView(field, fieldLp);

		LinearLayout row = new LinearLayout(c);
		row.setGravity(Gravity.CENTER_VERTICAL);
		LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(FULL, WRAP);
		rowLp.topMargin = dp(c, 12);
		panel.addView(row, rowLp);
		keyboard = action(c, "Keyboard", R.drawable.keyboard, this::openKeyboard);
		row.addView(keyboard, buttonLp(c, 0));
		voice = action(c, "Voice", R.drawable.record_voice, this::toggleVoice);
		row.addView(voice, buttonLp(c, 8));
		row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));
		cancel = action(c, "Cancel", 0, this::cancel);
		row.addView(cancel, buttonLp(c, 8));
		send = action(c, "Send", 0, this::send);
		send.setTypeface(Typeface.DEFAULT_BOLD);
		send.setTextColor(0xff0b0f14);
		send.setBackground(shape(c, MESSAGE, 16, 0));
		send.setMinWidth(dp(c, 104));
		row.addView(send, buttonLp(c, 8));
		updateSend();
	}

	/** A 56 dp glass button (icon 0 = text only) with ripple, press scale and focus radius. */
	private static TextView action(Context c, String label, int icon, Runnable run) {
		TextView t = text(c, label, T_BODY, TEXT);
		t.setGravity(Gravity.CENTER);
		t.setSingleLine();
		t.setMinHeight(dp(c, 56));
		t.setMinWidth(dp(c, 56));
		t.setPadding(dp(c, 16), 0, dp(c, 16), 0);
		t.setBackground(shape(c, GLASS, 16, BORDER));
		t.setFocusable(true);
		t.setContentDescription(label);
		t.setOnClickListener(v -> run.run());
		if (icon != 0) {
			Drawable d = AppCompatResources.getDrawable(c, icon);
			if (d != null) {
				d = d.mutate();
				d.setTint(TEXT);
				int s = dp(c, 22);
				d.setBounds(0, 0, s, s);
				t.setCompoundDrawablesRelative(d, null, null, null);
				t.setCompoundDrawablePadding(dp(c, 8));
			}
		}
		pressable(t, 16);
		return t;
	}

	private static LinearLayout.LayoutParams buttonLp(Context c, int startDp) {
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, dp(c, 56));
		lp.setMarginStart(dp(c, startDp));
		return lp;
	}

	/** A newer message of the same conversation: replies go through its action. */
	void setSender(@NonNull Sender sender) {
		this.sender = sender;
	}

	/** Fades in, the panel drops in from 16 dp above; takes the keys (Back). */
	void enter() {
		Context c = getContext();
		setAlpha(0f);
		animate().alpha(1f).setDuration(XfMotion.dur(c, 160)).setInterpolator(XfMotion.STANDARD).start();
		if (!XfMotion.reduced(c)) {
			panel.setTranslationY(-dp(c, 16));
			panel.animate().translationY(0f).setDuration(260).setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
		}
		requestFocus();
	}

	private boolean isBlank() {
		return isBlank(field.getText());
	}

	/** Only spaces of any kind (also Unicode ones such as U+2003 or U+00A0), or nothing. */
	static boolean isBlank(@Nullable CharSequence s) {
		if (s == null) return true;
		for (int i = 0; i < s.length(); ) {
			int cp = Character.codePointAt(s, i);
			if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) return false;
			i += Character.charCount(cp);
		}
		return true;
	}

	private void updateSend() {
		boolean ok = !isBlank();
		send.setEnabled(ok);
		send.setAlpha(ok ? 1f : .4f);
	}

	boolean isListening() {
		return listening;
	}

	private void setListening(boolean on) {
		listening = on;
		Context c = getContext();
		voice.setText(on ? "Listening…" : "Voice");
		voice.setContentDescription(on ? "Stop listening" : "Voice");
		voice.setTextColor(on ? MESSAGE : TEXT);
		voice.setBackground(on ? shape(c, 0x22d8fba2, 16, MESSAGE) : shape(c, GLASS, 16, BORDER));
		Drawable[] d = voice.getCompoundDrawablesRelative();
		if (d[0] != null) d[0].setTint(on ? MESSAGE : TEXT);
	}

	private void openKeyboard() {
		if (closing) return;
		stopVoice();
		if ((input == null) || !input.showKeyboard(field, this)) toast("Keyboard isn't available");
	}

	private void toggleVoice() {
		if (closing) return;
		if (listening) {
			stopVoice();
			return;
		}
		if (input == null) {
			toast("Voice input isn't available");
			return;
		}
		input.hideKeyboard(field);
		setListening(true);
		if (!input.startVoice(this::onDictated)) {
			setListening(false);
			toast("Voice input isn't available");
		}
	}

	private void stopVoice() {
		if (!listening) return;
		setListening(false);
		if (input != null) input.cancelVoice();
	}

	/** A dictation ended: its text goes into the field, never sent from here. */
	void onDictated(@Nullable String text) {
		if (closing || !listening) return;
		setListening(false);
		if (isBlank(text)) {
			toast("Didn't catch that");
			return;
		}
		String now = field.getText().toString();
		// Dictating again before any edit redoes the last dictation; otherwise it is added to what's there.
		String base = ((dictated != null) && now.equals(dictated)) ? beforeDictation : now;
		if (isBlank(base)) base = "";
		else if (!Character.isWhitespace(base.charAt(base.length() - 1))) base = base + " ";
		String next = base + text.trim();
		beforeDictation = base;
		dictated = next;
		field.setText(next);
		field.setSelection(next.length());
	}

	private void send() {
		String text = field.getText().toString().trim();
		if (closing || isBlank(text)) return;
		stopVoice();
		boolean sent = sender.send(text);
		close(sent);
	}

	void cancel() {
		close(false);
	}

	private void close(boolean sent) {
		if (closing) return;
		closing = true;
		stopInputs();
		listener.onClosed(this, sent);
		Context c = getContext();
		animate().cancel();
		if (!isAttachedToWindow()) {
			removeSelf();
			return;
		}
		animate().alpha(0f).setDuration(XfMotion.dur(c, 160)).setInterpolator(XfMotion.EMPHASIZED_ACCEL)
				.withEndAction(this::removeSelf).start();
	}

	/**
	 * Leaves (the car screen goes away): nothing is sent. Removed on the next loop, as this may run while the
	 * overlay is detaching its children.
	 */
	void dismissNow() {
		if (!closing) {
			closing = true;
			stopInputs();
			listener.onClosed(this, false);
		}
		animate().cancel();
		new Handler(Looper.getMainLooper()).post(this::removeSelf);
	}

	private void stopInputs() {
		stopVoice();
		if (input != null) input.hideKeyboard(field);
	}

	private void removeSelf() {
		if (getParent() instanceof ViewGroup p) p.removeView(this);
	}

	private void toast(String text) {
		Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show();
	}

	/**
	 * Back from the projection (the rail's Back, the car window's onBackPressed): the open composer's keyboard
	 * first, then the composer. False if none is open. For XfProjectionUi.closeTopOverlay.
	 */
	public static boolean onBackKey(@NonNull ViewGroup root) {
		for (int i = root.getChildCount() - 1; i >= 0; i--) {
			if (root.getChildAt(i) instanceof XfProjReplyComposer c) return c.onBackKey();
		}
		return false;
	}

	/** Back: the keyboard first, then the composer. */
	boolean onBackKey() {
		if (closing) return true;
		if ((input != null) && input.isKeyboardShown(field)) {
			input.hideKeyboard(field);
			requestFocus();
		} else {
			cancel();
		}
		return true;
	}

	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		// Back here, before the car window's own Back (which would go to the screen under the composer).
		if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
			if ((event.getAction() == KeyEvent.ACTION_UP) && !event.isCanceled()) onBackKey();
			return true;
		}
		return super.dispatchKeyEvent(event);
	}

	@Override
	public boolean onInterceptTouchEvent(MotionEvent ev) {
		return closing || super.onInterceptTouchEvent(ev);
	}

	@Override
	public void onViewRemoved(View child) {
		super.onViewRemoved(child);
		// The keyboard closed (Done, its ×): the composer takes the keys again.
		if (!closing && isAttachedToWindow()) requestFocus();
	}

	@Override
	protected void onDetachedFromWindow() {
		if (!closing) {
			closing = true;
			stopInputs();
			listener.onClosed(this, false);
		}
		super.onDetachedFromWindow();
	}

	@Override
	protected void onMeasure(int w, int h) {
		// As wide as the message cards (at least 480 dp for the buttons), inside the screen.
		Context c = getContext();
		int width = dp(c, 600);
		int screen = getResources().getDisplayMetrics().widthPixels;
		if (screen > 0) width = Math.min(width, Math.max(dp(c, 480), screen * 62 / 100));
		if (MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED) {
			width = Math.min(width, Math.max(0, MeasureSpec.getSize(w) - dp(c, 32)));
		}
		panel.getLayoutParams().width = width;
		super.onMeasure(w, h);
	}
}
