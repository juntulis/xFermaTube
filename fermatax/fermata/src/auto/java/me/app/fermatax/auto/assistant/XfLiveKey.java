package me.app.fermatax.auto.assistant;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import java.io.IOException;
import java.security.GeneralSecurityException;

import me.aap.fermata.xf.XfLog;

/**
 * The owner's own Gemini API key, for our own conversation with Gemini (see {@link AssistantChoice#LIVE}).
 * Typed on the phone ({@link XfLiveKeyActivity}), kept there encrypted (Android Keystore), read only to open
 * the connection. Never logged, never shown again, not in any backup or export: the file is this class's own
 * (not a SecurePreferenceStore, whose stores the settings export writes out decrypted).
 */
public final class XfLiveKey {
	private static final String TAG = "XfLiveKey";
	private static final String SECRET_FILE = "xf_live_secret";
	private static final String SECRET = "k";
	/** Plain: only whether a key is stored, for the settings (reading the encrypted file takes a while). */
	private static final String STATE_FILE = "xf_live";
	private static final String HAS_KEY = "has_key";
	/** Plain too: a time, nothing of the key. */
	private static final String USED_UP_UNTIL = "newest_used_up_until";
	private static final String SPARE = "spare_model";

	private XfLiveKey() {
	}

	/**
	 * Until when (the clock's ms) this key's daily limit with the newest model is used up, 0: not known to be
	 * (see LiveModels). A new key starts with nothing known.
	 */
	public static long usedUpUntil(@NonNull Context c) {
		return c.getApplicationContext().getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE).getLong(USED_UP_UNTIL, 0);
	}

	/** The model that took a conversation after the newest one's limit was used up, null: none is known. */
	@Nullable
	public static String spare(@NonNull Context c) {
		return c.getApplicationContext().getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE).getString(SPARE, null);
	}

	public static void setSpare(@NonNull Context c, @NonNull String model, long untilMs) {
		c.getApplicationContext().getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE).edit()
				.putString(SPARE, model).putLong(USED_UP_UNTIL, untilMs).apply();
	}

	/** A key is stored (the settings row's "Saved"). */
	public static boolean has(@NonNull Context c) {
		return c.getApplicationContext().getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE).getBoolean(HAS_KEY, false);
	}

	/** The stored key, null when there is none or it can't be read. */
	@Nullable
	@WorkerThread
	public static synchronized String get(@NonNull Context c) {
		try {
			String k = store(c).getString(SECRET, null);
			return plausible(k) ? k : null;
		} catch (GeneralSecurityException | IOException | RuntimeException e) {
			XfLog.w(TAG, "the key can't be read: " + e.getClass().getSimpleName());
			return null;
		}
	}

	/** Stores the key, or removes it (null). False: not stored. */
	@WorkerThread
	public static synchronized boolean set(@NonNull Context c, @Nullable String key) {
		if (key != null && !plausible(key)) return false;
		Context app = c.getApplicationContext();
		try {
			SharedPreferences.Editor e = store(app).edit();
			if (key == null) e.remove(SECRET);
			else e.putString(SECRET, key);
			if (!e.commit()) return false;
			app.getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE).edit().putBoolean(HAS_KEY, key != null)
					.remove(USED_UP_UNTIL).remove(SPARE).apply();
			XfLog.i(TAG, (key == null) ? "the key was removed" : "a key was saved");
			return true;
		} catch (GeneralSecurityException | IOException | RuntimeException e) {
			XfLog.w(TAG, "the key can't be stored: " + e.getClass().getSimpleName());
			return false;
		}
	}

	/** Looks like an API key: one word of letters, digits, - and _ (so nothing else typed by mistake is kept or sent). */
	static boolean plausible(@Nullable String k) {
		if (k == null || k.length() < 20 || k.length() > 200) return false;
		for (int i = 0; i < k.length(); i++) {
			char ch = k.charAt(i);
			boolean ok = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_';
			if (!ok) return false;
		}
		return true;
	}

	private static SharedPreferences store(Context c) throws GeneralSecurityException, IOException {
		Context app = c.getApplicationContext();
		MasterKey master = new MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
		return EncryptedSharedPreferences.create(app, SECRET_FILE, master,
				EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
				EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
	}
}
