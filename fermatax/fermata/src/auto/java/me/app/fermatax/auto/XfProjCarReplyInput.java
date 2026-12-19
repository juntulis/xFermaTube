package me.app.fermatax.auto;

import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.annotation.NonNull;

import java.util.Locale;
import java.util.function.Consumer;

import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.app.fermatax.auto.projui.XfProjReplyComposer;

/**
 * The message reply composer's input on the projected car screen: the app's own car keyboard
 * ({@link CarKeyboardOverlay}, shown inside the composer) and the phone's speech recognizer
 * ({@link MainActivityDelegate#startSpeechRecognizer(String, boolean)}, as the car keyboard's own voice key).
 * Dictated text is only handed back; nothing here sends anything. Main thread only.
 */
final class XfProjCarReplyInput implements XfProjReplyComposer.Input {
	private final MainCarActivity activity;
	private final Handler main = new Handler(Looper.getMainLooper());
	/** Bumped by every start and cancel: a late result of an older dictation is dropped. */
	private long voice;
	private boolean listening;

	XfProjCarReplyInput(@NonNull MainCarActivity activity) {
		this.activity = activity;
	}

	@Override
	public boolean showKeyboard(@NonNull EditText field, @NonNull ViewGroup parent) {
		return activity.showOverlayKeyboard(field, parent);
	}

	@Override
	public boolean isKeyboardShown(@NonNull EditText field) {
		return activity.isOverlayKeyboardShown(field);
	}

	@Override
	public void hideKeyboard(@NonNull EditText field) {
		if (activity.isOverlayKeyboardShown(field)) activity.stopInput();
	}

	@Override
	public boolean startVoice(@NonNull Consumer<String> done) {
		MainActivityDelegate d = activity.getActivityDelegate().peek();
		if (d == null) return false;
		long id = ++voice;
		listening = true;
		// The user's voice language (the system language unless changed in the app); given explicitly so the
		// recognizer doesn't narrow it with the app's auto-detect list.
		String lang;
		try {
			lang = d.getPrefs().getVoiceControlLang(d);
		} catch (Throwable t) {
			lang = null;
		}
		if ((lang == null) || lang.isEmpty()) lang = Locale.getDefault().toLanguageTag();
		try {
			d.startSpeechRecognizer(lang, true).onCompletion((results, fail) -> main.post(() -> {
				if (id != voice) return;
				listening = false;
				String text = ((fail == null) && (results != null) && !results.isEmpty()) ? results.get(0) : null;
				done.accept(text);
			}));
		} catch (RuntimeException e) {
			listening = false;
			voice++;
			return false;
		}
		return true;
	}

	@Override
	public void cancelVoice() {
		voice++;
		if (!listening) return;
		listening = false;
		// The microphone off and its listening card closed, even before the card showed; paused playback resumes.
		MainActivityDelegate d = activity.getActivityDelegate().peek();
		if (d != null) d.stopSpeechRecognizer();
	}
}
