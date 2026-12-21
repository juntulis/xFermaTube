package me.app.fermatax.auto.carapps;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.KeyEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.function.Consumer;

import me.aap.fermata.xf.XfLog;

/**
 * The car wheel's media keys on their way to another phone app's player. Three ways, tried in this order for every
 * press: the app itself hands the key to the player that plays (its notification access shows it the players); the
 * shell server does the same; else Android picks the app. A key's repeats and release go the way its press went.
 * The log says which way, and why not the better one. Main thread.
 */
public final class PhoneMediaKeys {
	private static final String TAG = "XfMediaKeys";
	/** A song change takes a player a moment. */
	private static final long LOOK_AFTER_MS = 1_500;

	enum Way {APP, SERVER, ANDROID}

	/** Hands a key over: one of {@link MediaKeyTarget}'s codes. */
	interface Sender {
		int send(@NonNull KeyEvent e);
	}

	private final Sender app;
	private final Sender server;
	private final Consumer<KeyEvent> android;
	private final MediaKeyTarget target;
	private final Handler main = new Handler(Looper.getMainLooper());
	/** The keys held now and the way each one's press went (two may overlap). */
	private final SparseArray<Way> held = new SparseArray<>();

	public PhoneMediaKeys(@NonNull Context ctx, @NonNull AudioManager am) {
		Context c = ctx.getApplicationContext();
		MediaKeyTarget t = target = new MediaKeyTarget();
		app = e -> t.send(() -> MediaKeyTarget.playersOf(c), c.getPackageName(), e);
		server = e -> CarDisplayClient.get().mediaKeyToPlaying(e);
		android = am::dispatchMediaKeyEvent;
	}

	PhoneMediaKeys(Sender app, Sender server, Consumer<KeyEvent> android) {
		this.app = app;
		this.server = server;
		this.android = android;
		target = null;
	}

	/** Sends the key; for a press the way it went, for the log. Null for repeats and releases. */
	@Nullable
	public String send(@NonNull KeyEvent e) {
		if ((e.getAction() != KeyEvent.ACTION_DOWN) || (e.getRepeatCount() > 0)) {
			follow(e);
			return null;
		}
		int own = app.send(e);
		if (own == MediaKeyTarget.SENT) {
			held.put(e.getKeyCode(), Way.APP);
			watch(e.getKeyCode());
			return "the one playing";
		}
		// (no other player: the server sees the same phone)
		int srv = (own == MediaKeyTarget.NO_PLAYER) ? own : server.send(e);
		if (srv == MediaKeyTarget.SENT) {
			held.put(e.getKeyCode(), Way.SERVER);
			return "the one playing, through the helper; the app: " + reason(own);
		}
		held.put(e.getKeyCode(), Way.ANDROID);
		android.accept(e);
		return "Android's pick; " + ((own == MediaKeyTarget.NO_PLAYER) ? reason(own) :
				"the app: " + reason(own) + ", the helper: " + reason(srv));
	}

	/** A press and its release. */
	@Nullable
	public String click(int keyCode) {
		long now = SystemClock.uptimeMillis();
		String how = send(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
		send(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
		return how;
	}

	private void follow(KeyEvent e) {
		Way way = held.get(e.getKeyCode());
		if (way == null) return; // released already, or its press never came here
		if (e.getAction() == KeyEvent.ACTION_UP) held.remove(e.getKeyCode());
		switch (way) {
			case APP:
				app.send(e);
				break;
			case SERVER:
				server.send(e);
				break;
			default:
				android.accept(e);
		}
	}

	/** Whether the player did anything after the key: tells "it never got it" from "it ignored it". */
	private void watch(int keyCode) {
		if (target == null) return;
		main.removeCallbacksAndMessages(null);
		main.postDelayed(() -> {
			Boolean reacted = target.reacted();
			if (reacted != null) XfLog.i(TAG, "media key " + keyCode + (reacted ? ": the player reacted" : ": the player did nothing"));
		}, LOOK_AFTER_MS);
	}

	static String reason(int code) {
		switch (code) {
			case MediaKeyTarget.SENT:
				return "sent";
			case MediaKeyTarget.NO_PLAYER:
				return "no other app's player";
			case MediaKeyTarget.REFUSED:
				return "refused";
			case MediaKeyTarget.NOT_LISTED:
				return "the players are not listed";
			case MediaKeyTarget.PLAYER_REFUSED:
				return "the player did not take it";
			case MediaKeyTarget.NO_SERVER:
				return "not running";
			default:
				return "failed (" + code + ")";
		}
	}
}
