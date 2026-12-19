package me.aap.fermata.location;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import me.aap.fermata.diagnostics.android.AndroidDiagnosticsRuntime;

/**
 * Shared in-process location hub multiplexing a single GNSS request across multiple consumers.
 */
public final class LocationHub {
    public interface Listener {
        void onLocation(@NonNull Location location);
        default void onLocation(@NonNull Location location, @NonNull LocationSource source) { onLocation(location); }
    }

    private static final String TAG = "LocationHub";
    private static final long INTERVAL_MS = 1_000;
    // A provider can stop delivering without an error (stuck GNSS driver). Register again, but back off:
    // a cold GNSS start can legitimately take longer than the first window.
    private static final long WATCHDOG_CHECK_MS = 5_000;
    private static final long WATCHDOG_FIRST_MS = 20_000;
    private static final long WATCHDOG_MAX_MS = 120_000;
    private static final long GAP_MS = 8_000;
    private static volatile LocationHub INSTANCE;
    static final BiConsumer<String, Map<String, Object>> DEFAULT_DIAGNOSTICS =
            (name, a) -> AndroidDiagnosticsRuntime.get().recordDetailed("location", name, a);
    @VisibleForTesting
    static volatile BiConsumer<String, Map<String, Object>> diagnostics = DEFAULT_DIAGNOSTICS;

    private final Context context;
    private final LocationManager locationManager;
    private final HandlerThread thread;
    private final Handler handler;
    private final Map<String, Listener> consumers = new LinkedHashMap<>();
    @VisibleForTesting static volatile GoogleFusedSource.Factory googleFactory = GoogleFusedSource.DEFAULT;
    private final Map<LocationSource, LocationListener> sourceListeners = new LinkedHashMap<>();
    private GoogleFusedSource googleSource;
    private final LocationSourceSelector selector = new LocationSourceSelector((from, to, reason) ->
            record("location_source_changed", "from", from == null ? "none" : from.id(), "to", to.id(), "reason", reason));

    private volatile Location latestLocation;
    private boolean registered;
    /** Set by the watchdog after a stall: register every source, not only the preferred one. */
    private boolean allSources;
    private volatile long lastDeliveryAt;
    private long watchdogMs = WATCHDOG_FIRST_MS;
    private int reRegistrations;
    private boolean inGap;
    private long gapStartedAt;
    private final Runnable watchdog = () -> checkWatchdog(SystemClock.elapsedRealtime());
    /** Registration found nothing to register while consumers wait: try again, 5 s doubling up to WATCHDOG_MAX_MS. */
    private static final long RETRY_FIRST_MS = 5_000;
    private long retryMs = RETRY_FIRST_MS;
    private int retries;
    private final Runnable retry = this::retryRegistration;

    public static LocationHub get(@NonNull Context context) {
        if (INSTANCE == null) {
            synchronized (LocationHub.class) {
                if (INSTANCE == null) {
                    INSTANCE = new LocationHub(context.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private LocationHub(Context context) {
        this.context = context;
        this.locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        this.thread = new HandlerThread("LocationHub");
        this.thread.start();
        this.handler = new Handler(this.thread.getLooper());
    }

    private void accept(Location location, LocationSource source) {
        List<Listener> targets;
        synchronized (this) {
            if (consumers.isEmpty() || (source == LocationSource.GPS && !location.hasAccuracy())) return;
            long now = SystemClock.elapsedRealtime();
            long fixTime = location.getElapsedRealtimeNanos() / 1_000_000L;
            if (fixTime > now || now - fixTime > 2000) return;
            if (!selector.offer(source, fixTime, now)) return;
            latestLocation = location;
            lastDeliveryAt = now;
            watchdogMs = WATCHDOG_FIRST_MS;
            if (inGap) {
                inGap = false;
                record("location_gap_ended", "duration_ms", now - gapStartedAt);
            }
            targets = new ArrayList<>(consumers.values());
        }
        for (Listener listener : targets) {
            try { listener.onLocation(location, source); }
            catch (Throwable t) { Log.w(TAG, "Consumer threw exception in onLocation", t); }
        }
    }

    public synchronized void acquire(@NonNull String tag, @NonNull Listener l) {
        consumers.put(tag, l);
        if (!registered) {
            register();
        }
    }

    public synchronized void release(@NonNull String tag) {
        consumers.remove(tag);
        if (consumers.isEmpty()) {
            allSources = false;
            handler.removeCallbacks(retry);
            retryMs = RETRY_FIRST_MS;
            if (registered) unregister();
        }
    }

    @Nullable
    public Location latest() {
        return latestLocation;
    }

    /**
     * getLastKnownLocation of FUSED (API>=31, if present) and GPS; newest whose age by
     * elapsedRealtimeNanos is <= maxAgeMs, else null. Requires FINE or COARSE permission.
     */
    @Nullable
    @SuppressLint("MissingPermission")
    public Location freshSystemLocation(long maxAgeMs) {
        if (!hasPermission()) return null;
        if (locationManager == null) return null;

        Location newest = null;
        long nowNanos = SystemClock.elapsedRealtimeNanos();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (locationManager.getProvider(LocationManager.FUSED_PROVIDER) != null) {
                    Location fused = locationManager.getLastKnownLocation(LocationManager.FUSED_PROVIDER);
                    if (fused != null) {
                        long ageMs = getAgeMs(fused, nowNanos);
                        if (ageMs >= 0 && ageMs <= maxAgeMs) {
                            newest = fused;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        try {
            Location gps = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (gps != null) {
                long ageMs = getAgeMs(gps, nowNanos);
                if (ageMs >= 0 && ageMs <= maxAgeMs) {
                    if (newest == null || getAgeNanos(gps, nowNanos) < getAgeNanos(newest, nowNanos)) {
                        newest = gps;
                    }
                }
            }
        } catch (Throwable ignored) {}

        return newest;
    }

    @VisibleForTesting
    public Looper getLooperForTesting() {
        return thread.getLooper();
    }

    @VisibleForTesting
    public synchronized boolean isRegisteredForTesting() {
        return registered;
    }

    @VisibleForTesting
    public synchronized int consumerCountForTesting() {
        return consumers.size();
    }

    @VisibleForTesting
    synchronized void checkWatchdogForTesting(long now) {
        checkWatchdog(now);
    }

    @VisibleForTesting
    synchronized int reRegistrationsForTesting() {
        return reRegistrations;
    }

    /** Fused at high accuracy: the legacy request defaults to balanced power, which often has no Doppler speed. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    static android.location.LocationRequest highAccuracyRequest() {
        return new android.location.LocationRequest.Builder(INTERVAL_MS)
                .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                .setMinUpdateDistanceMeters(0f)
                .build();
    }

    private synchronized void checkWatchdog(long now) {
        if (!registered) return;
        if (!inGap && now - lastDeliveryAt > GAP_MS) {
            inGap = true;
            gapStartedAt = lastDeliveryAt;
            record("location_gap_started", "stalled_for_ms", now - lastDeliveryAt);
        }
        if (now - lastDeliveryAt > watchdogMs) {
            Log.w(TAG, "No location for " + (now - lastDeliveryAt) + " ms, registering again");
            record("location_watchdog", "stalled_for_ms", now - lastDeliveryAt, "attempt", reRegistrations + 1);
            unregister();
            allSources = true;
            register();
            reRegistrations++;
            watchdogMs = Math.min(watchdogMs * 2, WATCHDOG_MAX_MS);
        } else {
            handler.removeCallbacks(watchdog);
            handler.postDelayed(watchdog, WATCHDOG_CHECK_MS);
        }
    }

    @VisibleForTesting
    public static synchronized void resetForTesting() {
        if (INSTANCE != null) {
            synchronized (INSTANCE) {
                INSTANCE.consumers.clear();
                INSTANCE.handler.removeCallbacks(INSTANCE.retry);
                INSTANCE.unregister();
                INSTANCE.latestLocation = null;
                INSTANCE.thread.quitSafely();
            }
            INSTANCE = null;
        }
    }

    /**
     * One source at 1 Hz: Google fused when Play services has it, else raw GPS (needs the fine permission), else the
     * platform fused provider. Every extra source cost a binder delivery and a wakeup per second for fixes the
     * selector then dropped. Only after the watchdog found the stream stalled are all of them registered together,
     * so that one live source is enough; that lasts until the last consumer leaves.
     */
    private void register() {
        handler.removeCallbacks(retry);
        // Leftovers of a failed attempt (a Google source whose start threw) are stopped first
        if (googleSource != null || !sourceListeners.isEmpty()) unregister();
        registerSources();
        if (registered) {
            retryMs = RETRY_FIRST_MS;
            lastDeliveryAt = SystemClock.elapsedRealtime();
            handler.removeCallbacks(watchdog);
            handler.postDelayed(watchdog, WATCHDOG_CHECK_MS);
        } else if (!consumers.isEmpty()) {
            // Nothing could be registered (no permission, location off, every provider failed): consumers are still
            // waiting, so try again later, backing off up to the watchdog's maximum.
            handler.postDelayed(retry, retryMs);
            retryMs = Math.min(retryMs * 2, WATCHDOG_MAX_MS);
        }
    }

    private synchronized void retryRegistration() {
        if (registered || consumers.isEmpty()) return;
        record("location_retry", "attempt", ++retries);
        register();
    }

    @SuppressLint("MissingPermission")
    private void registerSources() {
        if (!hasPermission()) {
            record("location_registered", "reason", "no_permission");
            return;
        }
        if (!isLocationEnabled() || locationManager == null) {
            record("location_registered", "reason", "location_off");
            return;
        }
        boolean all = allSources;
        if (all) registerPlatform(LocationSource.GPS, LocationManager.GPS_PROVIDER);
        try {
            googleSource = googleFactory.create(context, thread.getLooper(), l -> accept(l, LocationSource.GOOGLE_FUSED));
            if (googleSource == null) record("location_registered", "provider", "google_fused", "reason", "no_google_services");
            else {
                googleSource.start();
                registered = true;
                record("location_registered", "provider", "google_fused", "reason", "ok");
            }
        } catch (Throwable t) { recordGoogleFailure(t); } // the others below are tried at once
        if (!all && !registered) {
            if (hasFinePermission()) registerPlatform(LocationSource.GPS, LocationManager.GPS_PROVIDER);
            else record("location_registered", "provider", "gps", "reason", "no_fine_permission");
        }
        if (all || !registered) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) registerPlatform(LocationSource.PLATFORM_FUSED, LocationManager.FUSED_PROVIDER);
            else record("location_registered", "provider", "platform_fused", "reason", "unavailable");
        }
    }

    @SuppressLint("MissingPermission")
    private void registerPlatform(LocationSource source, String provider) {
        try {
            if (locationManager.getProvider(provider) == null) {
                record("location_registered", "provider", source.id(), "reason", "unavailable");
                return;
            }
            LocationListener listener = location -> accept(location, source);
            sourceListeners.put(source, listener);
            if (source == LocationSource.PLATFORM_FUSED && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                locationManager.requestLocationUpdates(provider, highAccuracyRequest(), handler::post, listener);
            else locationManager.requestLocationUpdates(provider, INTERVAL_MS, 0f, listener, thread.getLooper());
            registered = true;
            record("location_registered", "provider", source.id(), "reason", "ok");
        } catch (Throwable t) {
            record("location_registered", "provider", source.id(), "reason", "failed", "error_class", t.getClass().getSimpleName());
        }
    }

    private static void recordGoogleFailure(Throwable t) {
        record("location_registered", "provider", "google_fused", "reason", "failed", "error_class", t.getClass().getSimpleName());
    }

    /** Play services refused the request of this source, after it was made (GoogleFusedSource.start is asynchronous). */
    static void googleRegistrationFailed(@NonNull GoogleFusedSource source, Throwable t) {
        recordGoogleFailure(t);
        LocationHub hub = INSTANCE;
        if (hub != null) hub.handler.post(() -> hub.fallBackFromGoogle(source));
    }

    /** Google fused was the only source and its request failed: add the others. */
    private synchronized void fallBackFromGoogle(GoogleFusedSource source) {
        // A late answer for a request that was already replaced must not touch the current one
        if (source != googleSource) {
            record("location_stale_failure_ignored", "provider", "google_fused");
            return;
        }
        if (!registered || allSources || consumers.isEmpty() || !sourceListeners.isEmpty()) return;
        unregister();
        allSources = true;
        register();
    }

    private void unregister() {
        handler.removeCallbacks(watchdog);
        inGap = false;
        gapStartedAt = 0;
        if (registered) record("location_unregistered");
        if (locationManager != null) for (LocationListener listener : sourceListeners.values()) {
            try { locationManager.removeUpdates(listener); } catch (Throwable ignored) {}
        }
        sourceListeners.clear();
        if (googleSource != null) {
            try { googleSource.stop(); } catch (Throwable ignored) {}
            googleSource = null;
        }
        selector.reset();
        registered = false;
    }

    private static void record(String name, Object... keyValues) {
        Map<String, Object> a = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) a.put((String) keyValues[i], keyValues[i + 1]);
        try {
            diagnostics.accept(name, a);
        } catch (Throwable ignored) {
            // Diagnostics must never break location delivery.
        }
    }

    private boolean hasFinePermission() {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasPermission() {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean isLocationEnabled() {
        if (locationManager == null) return false;
        try {
            if (!locationManager.isLocationEnabled()) return false;
            return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (Throwable e) {
            return false;
        }
    }

    private static long getAgeNanos(@NonNull Location loc, long nowNanos) {
        long elapsed = loc.getElapsedRealtimeNanos();
        if (elapsed > 0) {
            return nowNanos - elapsed;
        }
        return Math.max(0, (System.currentTimeMillis() - loc.getTime()) * 1_000_000L);
    }

    private static long getAgeMs(@NonNull Location loc, long nowNanos) {
        return getAgeNanos(loc, nowNanos) / 1_000_000L;
    }
}
