package me.app.fermatax.auto.carapps;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.util.SparseArray;
import android.view.KeyEvent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A media key straight to another app's player: the one that plays now, else the one paused last. Its repeats and its
 * release follow the press. Android's own choice (AudioManager.dispatchMediaKeyEvent) was not always the app that
 * plays (the owner, 2026-12-20 and 12-21: the wheel did nothing to YouTube Music until its player on the phone was touched).
 * <p>
 * Used by the app (its notification access lets it list the players) and by the shell server. Never logs which app.
 */
public final class MediaKeyTarget {
	/** The key was handed to the player. */
	public static final int SENT = 1;
	/** No other app plays or is paused (or nothing was pressed: a stray release). */
	public static final int NO_PLAYER = 0;
	public static final int FAILED = -1;
	/** The server refuses the caller or the key. */
	public static final int REFUSED = -2;
	/** Android did not give the list of players (no notification access; the server: its service call failed). */
	public static final int NOT_LISTED = -3;
	/** The player's session did not take the key. */
	public static final int PLAYER_REFUSED = -4;
	/** The app has no shell server now. */
	public static final int NO_SERVER = -10;

	/** One app's player. */
	public interface Player {
		@Nullable
		String app();

		/** {@link PlaybackState}'s STATE_… */
		int state();

		boolean send(@NonNull KeyEvent e);

		/** Something that differs after the player did anything (its state, song or place); never logged. */
		@NonNull
		String look();
	}

	/** The players now, the most recent first. */
	public interface Players {
		@NonNull
		List<Player> list() throws Exception;
	}

	/** The keys held now and where each one's press went (two may overlap). */
	private final SparseArray<Player> held = new SparseArray<>();
	/** The player the last press went to, and its {@link Player#look()} just before it. */
	@Nullable
	private Player last;
	@Nullable
	private String lookBefore;

	/** Any thread; see the codes above. */
	public synchronized int send(@NonNull Players players, @Nullable String ownApp, @NonNull KeyEvent e) {
		int code = e.getKeyCode();
		Player to;
		if ((e.getAction() == KeyEvent.ACTION_DOWN) && (e.getRepeatCount() == 0)) {
			held.remove(code);
			last = null;
			lookBefore = null;
			List<Player> all;
			try {
				all = players.list();
			} catch (Exception | LinkageError ex) {
				return NOT_LISTED;
			}
			try {
				to = pick(all, ownApp);
			} catch (RuntimeException ex) {
				return FAILED; // that app died meanwhile
			}
			if (to == null) return NO_PLAYER;
			held.put(code, to);
			last = to;
			lookBefore = look(to);
		} else {
			to = held.get(code);
			if (to == null) return NO_PLAYER;
			if (e.getAction() == KeyEvent.ACTION_UP) held.remove(code);
		}
		try {
			return to.send(e) ? SENT : PLAYER_REFUSED;
		} catch (RuntimeException ex) {
			return FAILED;
		}
	}

	/** Whether the last press's player did anything since; null when that is not known. */
	@Nullable
	synchronized Boolean reacted() {
		String now = (last == null) ? null : look(last);
		return ((now == null) || (lookBefore == null)) ? null : !now.equals(lookBefore);
	}

	@Nullable
	private static String look(Player p) {
		try {
			return p.look();
		} catch (RuntimeException gone) {
			return null;
		}
	}

	/** Another app's player that plays now, else the one paused last; null if none. */
	@Nullable
	static Player pick(@NonNull List<Player> players, @Nullable String ownApp) {
		Player paused = null;
		for (Player p : players) {
			if ((ownApp != null) && ownApp.equals(p.app())) continue;
			switch (p.state()) {
				case PlaybackState.STATE_PLAYING:
				case PlaybackState.STATE_BUFFERING:
				case PlaybackState.STATE_FAST_FORWARDING:
				case PlaybackState.STATE_REWINDING:
				case PlaybackState.STATE_SKIPPING_TO_NEXT:
				case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
				case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
					return p;
				case PlaybackState.STATE_PAUSED:
					if (paused == null) paused = p;
					break;
				default:
			}
		}
		return paused;
	}

	public static boolean isMediaKey(int code) {
		switch (code) {
			case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
			case KeyEvent.KEYCODE_MEDIA_PLAY:
			case KeyEvent.KEYCODE_MEDIA_PAUSE:
			case KeyEvent.KEYCODE_MEDIA_STOP:
			case KeyEvent.KEYCODE_MEDIA_NEXT:
			case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
			case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
			case KeyEvent.KEYCODE_MEDIA_REWIND:
				return true;
			default:
				return false;
		}
	}

	/** Android's controllers as players. */
	@NonNull
	public static List<Player> players(@NonNull List<MediaController> controllers) {
		List<Player> l = new ArrayList<>(controllers.size());
		for (MediaController c : controllers) l.add(new SessionPlayer(c));
		return l;
	}

	/** The players as the app itself sees them: needs its notification access (a SecurityException without it). */
	@NonNull
	static List<Player> playersOf(@NonNull Context app) {
		android.media.session.MediaSessionManager m = app.getSystemService(android.media.session.MediaSessionManager.class);
		if (m == null) throw new IllegalStateException("no media session service");
		return players(m.getActiveSessions(new android.content.ComponentName(app,
				me.aap.fermata.ui.glass.nav.AutomotiveNavNotificationService.class)));
	}

	private static final class SessionPlayer implements Player {
		private final MediaController c;

		SessionPlayer(MediaController c) {
			this.c = c;
		}

		@Override
		public String app() {
			return c.getPackageName();
		}

		@Override
		public int state() {
			PlaybackState s = c.getPlaybackState();
			return (s == null) ? PlaybackState.STATE_NONE : s.getState();
		}

		@Override
		public boolean send(@NonNull KeyEvent e) {
			return c.dispatchMediaButtonEvent(e);
		}

		@NonNull
		@Override
		public String look() {
			PlaybackState s = c.getPlaybackState();
			MediaMetadata m = c.getMetadata();
			String look = (s == null) ? "-" : s.getState() + "/" + s.getActiveQueueItemId() + "/" + s.getPosition();
			if (m == null) return look;
			return look + "/" + m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID) + "/" +
					m.getString(MediaMetadata.METADATA_KEY_TITLE) + "/" + m.getLong(MediaMetadata.METADATA_KEY_DURATION);
		}
	}
}
