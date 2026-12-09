package me.aap.fermata.ui.glass.nav;

import android.app.Notification;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import androidx.annotation.NonNull;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfNotifState;

/**
 * Android NotificationListenerService capturing turn-by-turn maneuvers from Google Maps, Waze, etc.
 */
public class AutomotiveNavNotificationService extends NotificationListenerService {

    public interface NavListener {
        void onNavTurnUpdated(@NonNull NavTurnInfo info);
    }

    private static final Set<String> NAV_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.apps.maps",
            "com.waze",
            "com.here.app.maps",
            "net.osmand",
            "com.tomtom.speedcams.android.map",
            "com.sygic.aura"
    ));

    private static final CopyOnWriteArraySet<NavListener> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile NavTurnInfo currentInfo = NavTurnInfo.inactive();
    // Key of the notification currently shown; nav apps post several notifications at once.
    private static volatile String activeNavKey = null;

    public static void registerListener(@NonNull NavListener listener) {
        LISTENERS.add(listener);
        listener.onNavTurnUpdated(currentInfo);
    }

    public static void unregisterListener(@NonNull NavListener listener) {
        LISTENERS.remove(listener);
    }

    @NonNull
    public static NavTurnInfo getCurrentInfo() {
        return currentInfo;
    }

    @Override
    public void onListenerConnected() {
        // Navigation may already be running when access is granted; its notification is not re-posted.
        try {
            StatusBarNotification[] active = getActiveNotifications();
            // Not onNotificationPosted: the old messages stay out of the car's message banner (they are
            // only counted), old missed calls don't light the missed-call badge.
            if (active != null) for (StatusBarNotification sbn : active) {
                handlePosted(sbn, true);
                if (sbn != null && sbn.getNotification() != null) {
                    try {
                        XfNotifState.get().present(sbn, getPackageName());
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        // Missed calls flagged before a disconnect and not replayed above are gone.
        XfCallState.get().replayDone();
    }

    @Override
    public void onListenerDisconnected() {
		XfCallState.get().clear();
		XfNotifState.get().clear();
        clear();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        handlePosted(sbn);
        // A new message: the car's message banner (projection). Its content isn't logged anywhere.
        if (sbn != null && sbn.getNotification() != null) {
            try {
                XfNotifState.get().posted(sbn, getPackageName());
            } catch (RuntimeException ignored) {
                // An app's malformed extras must not stop the listener.
            }
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null) {
            handleRemoved(sbn.getKey());
            XfNotifState.get().removed(sbn.getKey());
        }
    }

    static void handlePosted(StatusBarNotification sbn) {
        handlePosted(sbn, false);
    }

    /** replay: the notification was already there when the listener connected. */
    static void handlePosted(StatusBarNotification sbn, boolean replay) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        Notification n = sbn.getNotification();
        if (n == null) return;

		if (Notification.CATEGORY_CALL.equals(n.category) || (n.extras != null &&
				"android.app.Notification$CallStyle".equals(n.extras.getString(Notification.EXTRA_TEMPLATE)))) {
			XfCallState.get().set(sbn.getKey(), pkg, n);
		} else {
			XfCallState.get().remove(sbn.getKey());
			if (Notification.CATEGORY_MISSED_CALL.equals(n.category)) {
				XfCallState.get().missedPosted(sbn.getKey(), n.when, replay);
			} else {
				XfCallState.get().missedRemoved(sbn.getKey());
			}
		}

        boolean isNavCategory = Notification.CATEGORY_NAVIGATION.equals(n.category);
        if (!isNavCategory && !NAV_PACKAGES.contains(pkg)) {
            return;
        }

        NavTurnInfo info = NavTurnInfo.fromNotification(pkg, n.extras, n);
        // Nav apps keep other ongoing notifications (background service, Maps free drive after Exit,
        // even with category navigation); only a turn carries a distance, an ETA or an exit action.
        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
        boolean isTurn = info.isActive() && ongoing && (!info.getDistanceText().isEmpty()
                || !info.getEta().isEmpty() || info.hasExitAction());
        if (isTurn) {
            activeNavKey = sbn.getKey();
            currentInfo = info;
            dispatchUpdate(info);
        } else if (sbn.getKey().equals(activeNavKey)) {
            // The turn notification was updated in place when navigation ended.
            clear();
        }
    }

    static void handleRemoved(String key) {
		XfCallState.get().remove(key);
		XfCallState.get().missedRemoved(key);
        if (key != null && key.equals(activeNavKey)) clear();
    }

    private static void clear() {
        activeNavKey = null;
        currentInfo = NavTurnInfo.inactive();
        dispatchUpdate(currentInfo);
    }

    private static void dispatchUpdate(NavTurnInfo info) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            for (NavListener l : LISTENERS) {
                l.onNavTurnUpdated(info);
            }
        } else {
            MAIN_HANDLER.post(() -> {
                for (NavListener l : LISTENERS) {
                    l.onNavTurnUpdated(info);
                }
            });
        }
    }
}
