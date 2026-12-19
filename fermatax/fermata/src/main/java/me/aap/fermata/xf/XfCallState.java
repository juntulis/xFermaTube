package me.aap.fermata.xf;

import android.app.Notification;
import android.app.PendingIntent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Call controls published by the phone's dialer, shared with the projected display, and whether a
 * call was missed since the driver last looked (the dashboard's missed-call badge).
 * <p>
 * A missed call is a {@link Notification#CATEGORY_MISSED_CALL} notification posted while we listen,
 * or a ringing call that went away without being answered (declining it counts too: the dialer
 * gives no way to tell the two apart). A dialer may show the answered call under a new notification:
 * a call of the same app answered while (or {@link #ANSWER_GRACE_MS} after) it rang means it was
 * answered. Missed-call notifications already there when the listener connects don't count.
 * Everything on the main thread.
 */
public final class XfCallState {
	public interface Listener {
		void onCallChanged(Snapshot call);
	}

	public static final class Snapshot {
		/** pkg: the app showing the call (Samsung: its call screen app, not the dialer). */
		public final String pkg, name, text;
		/** The call notification's key: tells two calls from the same app apart. */
		public final String key;
		public final boolean incoming, chronometer;
		public final long whenMillis;
		public final PendingIntent answer, decline, hangUp, contentIntent;

		private Snapshot(String key, String pkg, Notification n) {
			this.key = (key == null) ? "" : key;
			this.pkg = (pkg == null) ? "" : pkg;
			Bundle b = n.extras == null ? Bundle.EMPTY : n.extras;
			name = b.getCharSequence(Notification.EXTRA_TITLE, "").toString();
			text = b.getCharSequence(Notification.EXTRA_TEXT, "").toString();
			whenMillis = n.when;
			chronometer = b.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER);
			contentIntent = n.contentIntent;
			PendingIntent a = null, d = null, h = null;
			if (Build.VERSION.SDK_INT >= 31) {
				// CallStyle's EXTRA_ANSWER_INTENT, EXTRA_DECLINE_INTENT and EXTRA_HANG_UP_INTENT.
				a = b.getParcelable("android.answerIntent");
				d = b.getParcelable("android.declineIntent");
				h = b.getParcelable("android.hangUpIntent");
			}
			LinkedHashSet<PendingIntent> unknown = new LinkedHashSet<>();
			if (n.actions != null) for (Notification.Action action : n.actions) {
				if (action == null || action.actionIntent == null) continue;
				PendingIntent pi = action.actionIntent;
				if (pi.equals(a) || pi.equals(d) || pi.equals(h)) continue;
				String title = String.valueOf(action.title).toLowerCase(Locale.ROOT);
				if (action.getRemoteInputs() != null || contains(title, "message", "reply")) continue;
				if (contains(title, "decline", "reject", "dismiss", "atmesti")) {
					if (d == null) d = pi;
				} else if (contains(title, "hang up", "hangup", "end call", "disconnect", "baigti")
						|| title.trim().equals("end")) {
					if (h == null) h = pi;
				} else if (contains(title, "answer", "accept", "pick up", "atsiliepti")
						|| (Build.VERSION.SDK_INT >= 28 && action.getSemanticAction() == Notification.Action.SEMANTIC_ACTION_CALL)) {
					if (a == null) a = pi;
				} else if (!contains(title, "mute", "speaker", "keypad", "hold", "bluetooth", "audio")) {
					unknown.add(pi);
				}
			}
			// Legacy incoming notifications conventionally put decline before answer. Don't
			// interpret an ongoing call's mute/speaker pair as incoming call controls.
			if (n.actions != null && n.actions.length == 2 && h == null) {
				if (unknown.size() == 1) {
					if (a != null && d == null) d = unknown.iterator().next();
					else if (d != null && a == null) a = unknown.iterator().next();
				} else if (unknown.size() == 2 && n.fullScreenIntent != null) {
					d = n.actions[0].actionIntent;
					a = n.actions[1].actionIntent;
				}
			} else if (n.actions != null && n.actions.length == 1 && unknown.size() == 1
					&& a == null && d == null && h == null) {
				h = unknown.iterator().next();
			}
			answer = a;
			incoming = a != null;
			decline = d;
			hangUp = h;
		}

		private static boolean contains(String s, String... words) {
			for (String word : words) if (s.contains(word)) return true;
			return false;
		}
	}

	private static final XfCallState INSTANCE = new XfCallState();
	private final Handler main = new Handler(Looper.getMainLooper());
	private final LinkedHashMap<String, Snapshot> calls = new LinkedHashMap<>();
	private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
	private Snapshot current;
	/** Keys of the calls seen answered (ongoing) at least once: these ending isn't a missed call. */
	private final HashSet<String> answered = new HashSet<>();
	/** Missed-call notifications present: key -> its when (an update with the same when isn't news). */
	private final HashMap<String, Long> missedSeen = new HashMap<>();
	/** Missed-call notifications posted since {@link #clearMissed()}. */
	private final HashSet<String> missedNew = new HashSet<>();
	/** A ringing call ended unanswered since {@link #clearMissed()} (and no missed-call notification followed). */
	private boolean unanswered;
	private final CopyOnWriteArraySet<Runnable> missedListeners = new CopyOnWriteArraySet<>();
	/** How long after a ringing call went away an answered call of the same app may still show up. */
	public static final long ANSWER_GRACE_MS = 3000;
	/** Ringing calls: key -> when first seen ringing (elapsedRealtime). */
	private final HashMap<String, Long> ringingSince = new HashMap<>();
	/** Calls seen answered lately: package and when (elapsedRealtime), the last minute's. */
	private final ArrayList<Object[]> recentAnswers = new ArrayList<>();
	/** When the last missed-call notification was posted (elapsedRealtime). */
	private long lastMissedPost = Long.MIN_VALUE;
	/** Flagged missed-call notifications from before the listener disconnected, kept if they are still there. */
	private final HashSet<String> reconcile = new HashSet<>();
	/** Drops the pending unanswered-call checks (the listener disconnected). */
	private int gen;

	private XfCallState() {
	}

	public static XfCallState get() {
		return INSTANCE;
	}

	public void addListener(Listener l) {
		onMain(() -> {
			if (listeners.add(l)) l.onCallChanged(current);
		});
	}

	public void removeListener(Listener l) {
		onMain(() -> listeners.remove(l));
	}

	public void set(String key, String pkg, Notification n) {
		String channel = Build.VERSION.SDK_INT >= 26 ? n.getChannelId() : null;
		if (isAssistantLive(pkg, channel)) {
			// Gemini Live shows itself as a call: it drives the assistant card, not the call card.
			PendingIntent end = assistantEnd(n);
			onMain(() -> {
				if (calls.remove(key) != null) update();
				assistantKey = key;
				assistantEnd = end;
				for (AssistantListener l : assistantListeners) l.onAssistantLiveChanged(true, end);
			});
			return;
		}
		Snapshot snapshot = new Snapshot(key, pkg, n);
		onMain(() -> {
			calls.remove(key);
			calls.put(key, snapshot);
			long now = SystemClock.elapsedRealtime();
			if (snapshot.incoming) {
				if (!ringingSince.containsKey(key)) ringingSince.put(key, now);
			} else if (answered.add(key)) {
				recentAnswers.removeIf(a -> now - (long) a[1] > 60_000);
				recentAnswers.add(new Object[]{snapshot.pkg, now});
			}
			update();
		});
	}

	public void remove(String key) {
		onMain(() -> {
			if (key != null && key.equals(assistantKey)) {
				assistantKey = null;
				assistantEnd = null;
				for (AssistantListener l : assistantListeners) l.onAssistantLiveChanged(false, null);
				return;
			}
			Snapshot gone = calls.remove(key);
			boolean wasAnswered = answered.remove(key);
			Long rang = ringingSince.remove(key);
			if (gone == null) return;
			update();
			if (!gone.incoming || wasAnswered) return;
			// Rang and went away without being answered: missed, unless its answered form shows up under another
			// key, or the dialer posts its own missed-call notification (then that one counts).
			long since = (rang == null) ? SystemClock.elapsedRealtime() : rang;
			String pkg = gone.pkg;
			int g = gen;
			main.postDelayed(() -> {
				if (g != gen || unanswered || lastMissedPost >= since) return;
				for (Object[] a : recentAnswers) if (pkg.equals(a[0]) && (long) a[1] >= since) return;
				unanswered = true;
				missedChanged();
			}, ANSWER_GRACE_MS);
		});
	}

	/**
	 * The listener disconnected: the calls are forgotten (not missed). An unanswered call stays until
	 * cleared; a missed-call notification stays only if it is still there when the listener reconnects.
	 */
	public void clear() {
		onMain(() -> {
			gen++;
			if (assistantKey != null) {
				assistantKey = null;
				assistantEnd = null;
				for (AssistantListener l : assistantListeners) l.onAssistantLiveChanged(false, null);
			}
			calls.clear();
			answered.clear();
			ringingSince.clear();
			recentAnswers.clear();
			lastMissedPost = Long.MIN_VALUE;
			missedSeen.clear();
			update();
			if (missedNew.isEmpty()) return;
			reconcile.addAll(missedNew);
			missedNew.clear();
			missedChanged();
		});
	}

	// ------------------------------------------------------------ assistant (Gemini Live)

	/** Gemini Live's ongoing notification came or went. Main thread. */
	public interface AssistantListener {
		/** [end]: the notification's own end/hang-up action, when it has one. */
		void onAssistantLiveChanged(boolean live, PendingIntent end);
	}

	/** The packages that post Gemini Live's notification, and its channel. */
	/** The car's voice assistant (Gemini Live) was started and not stopped yet: the microphone is all its. */
	private static volatile boolean assistantListening;
	/** Until when (elapsedRealtime) the microphone stays left alone after the assistant ended. */
	private static volatile long assistantQuietUntil;
	private static final long ASSISTANT_AFTER_MS = 8_000;

	/** From the car UI's assistant: started (true) or stopped (false). */
	public static void setAssistantListening(boolean on) {
		assistantListening = on;
		if (!on) assistantQuietUntil = android.os.SystemClock.elapsedRealtime() + ASSISTANT_AFTER_MS;
	}

	/**
	 * The assistant listens now or ended moments ago: auto sync's microphone measurements wait
	 * (2026-12-10: a measurement during Gemini Live, and Gemini did not hear the driver).
	 */
	public static boolean assistantNear() {
		return assistantListening || assistantLiveShown
				|| (android.os.SystemClock.elapsedRealtime() < assistantQuietUntil);
	}

	/** Gemini Live's own notification is up: it still listens, whatever our start/stop said. */
	private static volatile boolean assistantLiveShown;

	/** From the car UI's assistant: Live's notification came (true) or went (false). */
	public static void setAssistantLiveShown(boolean on) {
		if (assistantLiveShown && !on) assistantQuietUntil = android.os.SystemClock.elapsedRealtime() + ASSISTANT_AFTER_MS;
		assistantLiveShown = on;
	}

	public static final String GSA_PKG = "com.google.android.googlequicksearchbox";
	public static final String BARD_PKG = "com.google.android.apps.bard";
	public static final String LIVE_CHANNEL = "convmode_notification_channel_id";

	private final CopyOnWriteArraySet<AssistantListener> assistantListeners = new CopyOnWriteArraySet<>();
	private String assistantKey;
	private PendingIntent assistantEnd;

	/**
	 * Whether a call-like notification is Gemini Live rather than a phone call: posted by the Google
	 * app or Gemini (neither places phone calls), on Live's channel or with no other channel to tell.
	 */
	public static boolean isAssistantLive(String pkg, String channelId) {
		if (!GSA_PKG.equals(pkg) && !BARD_PKG.equals(pkg)) return false;
		if (channelId == null || channelId.isEmpty()) return true;
		String c = channelId.toLowerCase(Locale.ROOT);
		return c.equals(LIVE_CHANNEL) || c.contains("convmode") || c.contains("live")
				|| !c.contains("call");
	}

	/**
	 * Live's end action: CallStyle's own hang-up, else an action titled end/stop (English, Lithuanian);
	 * null rather than a guess (the call card's heuristics could pick another action).
	 */
	private static PendingIntent assistantEnd(Notification n) {
		if (Build.VERSION.SDK_INT >= 31 && n.extras != null) {
			PendingIntent h = n.extras.getParcelable("android.hangUpIntent");
			if (h != null) return h;
		}
		if (n.actions != null) for (Notification.Action a : n.actions) {
			if (a == null || a.actionIntent == null) continue;
			if (isEndTitle(String.valueOf(a.title))) return a.actionIntent;
		}
		return null;
	}

	/** An action title that ends a session: "End", "Stop", "Hang up", "Baigti", "Sustabdyti". */
	public static boolean isEndTitle(String title) {
		String t = title == null ? "" : title.trim().toLowerCase(Locale.ROOT);
		return t.equals("end") || t.startsWith("end ") || t.equals("stop") || t.startsWith("stop ")
				|| t.contains("hang up") || t.startsWith("baigti") || t.startsWith("sustabdyti");
	}

	public void addAssistantListener(AssistantListener l) {
		onMain(() -> {
			if (assistantListeners.add(l)) l.onAssistantLiveChanged(assistantKey != null, assistantEnd);
		});
	}

	public void removeAssistantListener(AssistantListener l) {
		onMain(() -> assistantListeners.remove(l));
	}

	/** Gemini Live's notification is there. Main thread. */
	public boolean isAssistantLive() {
		return assistantKey != null;
	}

	// ------------------------------------------------------------ missed calls

	/**
	 * A {@link Notification#CATEGORY_MISSED_CALL} notification was posted (replay: it was already there
	 * when the listener connected, so it is only remembered).
	 */
	public void missedPosted(String key, long when, boolean replay) {
		if (key == null) return;
		onMain(() -> {
			Long before = missedSeen.put(key, when);
			if (replay) {
				// Flagged before the listener disconnected and still there: still missed.
				if (reconcile.remove(key) && missedNew.add(key)) missedChanged();
				return;
			}
			if (before != null && before == when) return;
			// The dialer's own record of the call that just stopped ringing: one missed call, not two.
			lastMissedPost = SystemClock.elapsedRealtime();
			reconcile.remove(key);
			unanswered = false;
			missedNew.add(key);
			missedChanged();
		});
	}

	/** The listener replayed every notification present on connecting: the flagged ones not among them are gone. */
	public void replayDone() {
		onMain(reconcile::clear);
	}

	/** A missed-call notification went away (seen on the phone): it no longer counts. */
	public void missedRemoved(String key) {
		if (key == null) return;
		onMain(() -> {
			missedSeen.remove(key);
			reconcile.remove(key);
			if (missedNew.remove(key)) missedChanged();
		});
	}

	/** A call was missed since the last {@link #clearMissed()}. Main thread. */
	public boolean hasMissedCall() {
		return unanswered || !missedNew.isEmpty();
	}

	/** The driver has seen it (opened the dialer, tapped the badge). */
	public void clearMissed() {
		onMain(() -> {
			reconcile.clear();
			// A ring that just ended is part of what the driver has seen.
			gen++;
			if (!hasMissedCall()) return;
			unanswered = false;
			missedNew.clear();
			missedChanged();
		});
	}

	/** Runs (main thread) whenever {@link #hasMissedCall()} may have changed or another call was missed. */
	public void addMissedListener(Runnable l) {
		if (l != null) missedListeners.add(l);
	}

	public void removeMissedListener(Runnable l) {
		missedListeners.remove(l);
	}

	private void missedChanged() {
		for (Runnable l : missedListeners) l.run();
	}

	private void update() {
		Snapshot next = null;
		for (Snapshot call : calls.values()) {
			if (next == null || !next.incoming || call.incoming) next = call;
		}
		if (current == next) return;
		current = next;
		for (Listener l : listeners) l.onCallChanged(next);
	}

	private void onMain(Runnable r) {
		if (Looper.myLooper() == main.getLooper()) r.run();
		else main.post(r);
	}
}
