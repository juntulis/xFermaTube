package me.aap.fermata.xf;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.HashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Publishes new messages on the main thread, without replaying old notifications, and counts the
 * message notifications present now, per app (the dashboard's unread badges). A messaging app's
 * group summary isn't counted: one notification is one conversation with something unread.
 */
public final class XfNotifState {
	public interface Listener {
		void onMessage(Message m);
		void onMessageRemoved(String key);

		/** {@link #unreadCount(String)} / {@link #unreadTotal()} changed (main thread). */
		default void onCountsChanged() {
		}
	}

	public static final class Message {
		public final String key, pkg, title, text;
		public final long when;
		public final PendingIntent contentIntent;
		public final Notification.Action replyAction;

		private Message(StatusBarNotification sbn, String title, String text, Notification.Action reply) {
			key = sbn.getKey();
			pkg = sbn.getPackageName();
			this.title = title;
			this.text = text;
			when = sbn.getNotification().when;
			contentIntent = sbn.getNotification().contentIntent;
			replyAction = reply;
		}
	}

	private static final XfNotifState INSTANCE = new XfNotifState();
	private final Handler main = new Handler(Looper.getMainLooper());
	private final HashMap<String, String> lastText = new HashMap<>();
	/** The message notifications present now, by key (main thread). Memory only, gone with the notification. */
	private final HashMap<String, Message> present = new HashMap<>();
	private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();

	private XfNotifState() {
	}

	public static XfNotifState get() {
		return INSTANCE;
	}

	public void addListener(Listener l) {
		onMain(() -> listeners.add(l));
	}

	public void removeListener(Listener l) {
		onMain(() -> listeners.remove(l));
	}

	/** Unread message notifications of pkg present now. Main thread. */
	public int unreadCount(String pkg) {
		if (pkg == null) return 0;
		int n = 0;
		for (Message m : present.values()) if (pkg.equals(m.pkg)) n++;
		return n;
	}

	/** The unread message notifications present now, the newest first. Main thread. */
	public java.util.List<Message> unread() {
		java.util.ArrayList<Message> l = new java.util.ArrayList<>(present.values());
		l.sort((a, b) -> Long.compare(b.when, a.when));
		return l;
	}

	/** All unread message notifications present now. Main thread. */
	public int unreadTotal() {
		return present.size();
	}

	/** A notification was posted: a new message goes to the listeners, and it is counted. */
	public void posted(StatusBarNotification sbn, String ownPackage) {
		handle(sbn, ownPackage, true);
	}

	/**
	 * A notification already there when the listener connected: counted (and remembered, so an
	 * update in place doesn't show it as new), but no {@link Listener#onMessage} for it.
	 */
	public void present(StatusBarNotification sbn, String ownPackage) {
		handle(sbn, ownPackage, false);
	}

	private void handle(StatusBarNotification sbn, String ownPackage, boolean announce) {
		Notification n = sbn.getNotification();
		String key = sbn.getKey();
		if (sbn.getPackageName().equals(ownPackage)
				|| (n.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_GROUP_SUMMARY)) != 0
				|| Notification.CATEGORY_CALL.equals(n.category)) {
			uncount(key);
			return;
		}

		Bundle b = n.extras == null ? Bundle.EMPTY : n.extras;
		String template = b.getString(Notification.EXTRA_TEMPLATE);
		if ("android.app.Notification$CallStyle".equals(template)) {
			uncount(key);
			return;
		}
		boolean messaging = "android.app.Notification$MessagingStyle".equals(template);
		Notification.Action reply = null;
		if (n.actions != null) for (Notification.Action action : n.actions) {
			if (action == null || action.actionIntent == null) continue;
			RemoteInput[] inputs = action.getRemoteInputs();
			if (inputs != null && inputs.length > 0 && inputs[0] != null) {
				reply = action;
				break;
			}
		}
		if (!messaging && reply == null && !Notification.CATEGORY_MESSAGE.equals(n.category)) {
			uncount(key);
			return;
		}

		CharSequence title = b.getCharSequence(Notification.EXTRA_TITLE);
		CharSequence text = b.getCharSequence(Notification.EXTRA_TEXT);
		// BigTextStyle apps put a shortened preview in EXTRA_TEXT and the whole message in EXTRA_BIG_TEXT.
		CharSequence big = b.getCharSequence(Notification.EXTRA_BIG_TEXT);
		if (!TextUtils.isEmpty(big) && (text == null || big.length() > text.length())) text = big;
		Parcelable[] messages = messaging ? b.getParcelableArray(Notification.EXTRA_MESSAGES) : null;
		if (messages != null && messages.length > 0 && messages[messages.length - 1] instanceof Bundle last) {
			CharSequence sender = last.getCharSequence("sender");
			if (TextUtils.isEmpty(sender) && last.get("sender_person") instanceof Person person) {
				sender = person.getName();
			}
			if (!TextUtils.isEmpty(sender)) title = sender;
			if (last.getCharSequence("text") != null) text = last.getCharSequence("text");
		}
		if (TextUtils.isEmpty(title) && TextUtils.isEmpty(text)) {
			uncount(key);
			return;
		}
		Message m = new Message(sbn, title == null ? "" : title.toString(),
				text == null ? "" : text.toString(), reply);
		// The same message reposted (an update in place) shows once; a new "OK" after an "OK" has a new time.
		// Only a fingerprint is kept, not the text.
		String seen = m.when + ":" + m.text.hashCode();
		String pkg = m.pkg;
		onMain(() -> {
			Message old = present.put(key, m);
			boolean same = seen.equals(lastText.put(key, seen));
			if ((old == null) || !pkg.equals(old.pkg)) countsChanged();
			if (same || !announce) return;
			for (Listener l : listeners) l.onMessage(m);
		});
	}

	/** A notification that is (no longer) a message, e.g. updated in place into something else. */
	private void uncount(String key) {
		if (key == null) return;
		onMain(() -> {
			if (present.remove(key) != null) countsChanged();
		});
	}

	private void countsChanged() {
		for (Listener l : listeners) l.onCountsChanged();
	}

	/** The listener disconnected: removals may be missed, start over. */
	public void clear() {
		onMain(() -> {
			lastText.clear();
			if (present.isEmpty()) return;
			present.clear();
			countsChanged();
		});
	}

	public void removed(String key) {
		onMain(() -> {
			if (present.remove(key) != null) countsChanged();
			if (lastText.remove(key) != null) for (Listener l : listeners) l.onMessageRemoved(key);
		});
	}

	private void onMain(Runnable r) {
		if (Looper.myLooper() == main.getLooper()) r.run();
		else main.post(r);
	}
}
