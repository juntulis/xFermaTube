package me.aap.fermata.auto;

import java.util.LinkedHashSet;
import java.util.Set;

/** Process-local automotive connection state for phone-facing presentation. */
public final class AutomotiveConnectionState {
	private static final AutomotiveConnectionState INSTANCE = new AutomotiveConnectionState();
	private final Set<Listener> listeners = new LinkedHashSet<>();
	private final Set<RawConnectionListener> rawConnectionListeners = new LinkedHashSet<>();
	private boolean connectionObserved;
	private boolean observedConnected;
	private boolean ownProjection;
	private int ownHolders;
	private boolean connected;
	private Object visibleOwner;
	private long connectionEpoch;
	private State state = State.DISCONNECTED;

	AutomotiveConnectionState() {
	}

	public static AutomotiveConnectionState get() {
		return INSTANCE;
	}

	public synchronized State state() {
		return state;
	}

	public synchronized boolean hasConnectionObservation() {
		return connectionObserved;
	}

	public synchronized boolean isProjectionConnected() {
		return ownProjection || (connectionObserved && connected);
	}

	/** xFermaTube Projection is what shows the car screen (not Android Auto). */
	public synchronized boolean isOwnProjection() {
		return ownProjection;
	}

	public synchronized long connectionEpoch() {
		return connectionEpoch;
	}

	public synchronized void addListener(Listener listener) {
		listeners.add(listener);
	}

	public synchronized void removeListener(Listener listener) {
		listeners.remove(listener);
	}

	public synchronized void addRawConnectionListener(RawConnectionListener listener) {
		rawConnectionListeners.add(listener);
	}

	/** Android Auto's own connection signal (the official projected connection). */
	public void connectionChanged(boolean connected) {
		update(connected, null);
	}

	/**
	 * xFermaTube Projection: the app itself is the projection, Android Auto reports nothing. The car
	 * is connected all the same, for everything that asks (a playback host on the car screen).
	 */
	// Counted: a new car UI can start before the old one's stop arrives (another video configuration)
	public void ownProjectionChanged(boolean projecting) {
		update(null, projecting);
	}

	private void update(Boolean observed, Boolean own) {
		Listener[] notify = null;
		RawConnectionListener[] rawNotify;
		State next;
		long epoch;
		boolean now;
		synchronized (this) {
			// The first observation starts a new epoch, as before; not under a running own projection,
			// whose playback holds a lease on the current one.
			boolean first = (observed != null) && !connectionObserved && !ownProjection && (own == null);
			if (observed != null) {
				connectionObserved = true;
				observedConnected = observed;
			}
			if (own != null) {
				ownHolders = own ? ownHolders + 1 : Math.max(0, ownHolders - 1);
				ownProjection = ownHolders > 0;
			}
			now = observedConnected || ownProjection;
			if (!first && (now == connected)) return;
			connectionEpoch++;
			connected = now;
			epoch = connectionEpoch;
			rawNotify = rawConnectionListeners.toArray(new RawConnectionListener[0]);
			next = resolveState();
			if (next != state) {
				state = next;
				notify = listeners.toArray(new Listener[0]);
			}
		}
		if (notify != null) notifyListeners(notify, next);
		notifyRawConnectionListeners(rawNotify, now, epoch);
	}

	public void appVisibilityChanged(Object owner, boolean visible) {
		if (owner == null) return;
		Listener[] notify;
		State next;
		synchronized (this) {
			if (visible) visibleOwner = owner;
			else if (visibleOwner == owner) visibleOwner = null;
			else return;
			next = resolveState();
			if (next == state) return;
			state = next;
			notify = listeners.toArray(new Listener[0]);
		}
		notifyListeners(notify, next);
	}

	private State resolveState() {
		return (visibleOwner != null) ? State.APP_VISIBLE :
				connected ? State.CONNECTED : State.DISCONNECTED;
	}

	private static void notifyListeners(Listener[] notify, State next) {
		for (Listener listener : notify) listener.onStateChanged(next);
	}

	private static void notifyRawConnectionListeners(RawConnectionListener[] notify,
			boolean connected, long epoch) {
		for (RawConnectionListener listener : notify) {
			listener.onConnectionChanged(connected, epoch);
		}
	}

	public enum State {
		DISCONNECTED,
		CONNECTED,
		APP_VISIBLE
	}

	public interface Listener {
		void onStateChanged(State state);
	}

	public interface RawConnectionListener {
		void onConnectionChanged(boolean connected, long epoch);
	}
}
