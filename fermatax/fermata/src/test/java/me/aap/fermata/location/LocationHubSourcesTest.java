package me.aap.fermata.location;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.SystemClock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSystemClock;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LocationHubSourcesTest {
 private Application ctx;
 private LocationManager lm;
 private final List<Map<String,Object>> registrations = new ArrayList<>();
 private final List<LocationSource> received = new ArrayList<>();
 private Consumer<Location> googleSink;

 @Before public void setup() {
  LocationHub.resetForTesting();
  ctx = RuntimeEnvironment.getApplication();
  shadowOf(ctx).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
  lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
  shadowOf(lm).setLocationEnabled(true);
  shadowOf(lm).setProviderEnabled("gps", true);
  if (android.os.Build.VERSION.SDK_INT >= 31) {
   shadowOf(lm).setProviderProperties("fused", new org.robolectric.shadows.ShadowLocationManager.ProviderProperties(false, false, false, false, true, true, true, 3, 1));
   shadowOf(lm).setProviderEnabled("fused", true);
  }
  ShadowSystemClock.advanceBy(Duration.ofMinutes(30));
  LocationHub.googleFactory = (c,l,s) -> null;
  LocationHub.diagnostics = (n,a) -> { if (n.equals("location_registered")) registrations.add(a); };
 }
 @After public void cleanup() {
  LocationHub.resetForTesting();
  LocationHub.googleFactory = GoogleFusedSource.DEFAULT;
  LocationHub.diagnostics = LocationHub.DEFAULT_DIAGNOSTICS;
 }
 private LocationHub acquire() {
  LocationHub hub = LocationHub.get(ctx);
  hub.acquire("test", new LocationHub.Listener() {
   public void onLocation(Location l) { fail("must deliver source"); }
   public void onLocation(Location l, LocationSource s) { received.add(s); }
  });
  return hub;
 }
 private Location fix(String provider) {
  Location l = new Location(provider);
  l.setAccuracy(5);
  l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
  return l;
 }
 private void send(String provider) {
  shadowOf(lm).simulateLocation(fix(provider));
  ShadowLooper.idleMainLooper();
  shadowOf(LocationHub.get(ctx).getLooperForTesting()).idle();
 }
 private boolean registeredOk(String provider) {
  return registrations.stream().anyMatch(a -> provider.equals(a.get("provider")) && "ok".equals(a.get("reason")));
 }
 /** After a stall the watchdog registers every source. */
 private void stall(LocationHub hub) {
  hub.checkWatchdogForTesting(SystemClock.elapsedRealtime() + 21_000);
 }
 @Test public void withoutGoogleRegistersOnlyGps() {
  acquire();
  assertEquals(registrations.toString(), 1, shadowOf(lm).getRequestLocationUpdateListeners().size());
  assertTrue(registeredOk("gps"));
  assertFalse(registeredOk("platform_fused"));
  assertTrue(registrations.stream().anyMatch(a -> "no_google_services".equals(a.get("reason"))));
 }
 @Test public void coarseOnlyFallsBackToPlatformFused() {
  shadowOf(ctx).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
  shadowOf(ctx).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION);
  acquire();
  assertEquals(registrations.toString(), 1, shadowOf(lm).getRequestLocationUpdateListeners().size());
  assertTrue(registeredOk("platform_fused"));
  assertTrue(registrations.stream().anyMatch(a -> "gps".equals(a.get("provider")) && "no_fine_permission".equals(a.get("reason"))));
 }
 @Test public void googleSourceIsUsedWhenAvailable() {
  LocationHub.googleFactory = (c,l,s) -> { googleSink = s; return new GoogleFusedSource() {
   public void start() {} public void stop() {}
  }; };
  acquire();
  assertEquals("Google fused is the only stream", 0, shadowOf(lm).getRequestLocationUpdateListeners().size());
  for (int i=0;i<3;i++) {
   googleSink.accept(fix("fused"));
   ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
  }
  assertEquals(List.of(LocationSource.GOOGLE_FUSED, LocationSource.GOOGLE_FUSED, LocationSource.GOOGLE_FUSED), received);
 }
 @Test public void lateGoogleFailureAddsThePlatformSources() {
  List<GoogleFusedSource> sources = new ArrayList<>();
  LocationHub.googleFactory = googleSources(sources);
  LocationHub hub = acquire();
  assertEquals(0, shadowOf(lm).getRequestLocationUpdateListeners().size());
  LocationHub.googleRegistrationFailed(sources.get(0), new IllegalStateException("api unavailable"));
  shadowOf(hub.getLooperForTesting()).idle();
  assertEquals(2, shadowOf(lm).getRequestLocationUpdateListeners().size());
  send("gps");
  assertEquals(List.of(LocationSource.GPS), received);
 }
 private final List<GoogleFusedSource> stopped = new ArrayList<>();
 /** Every registration gets a new Google source, as GoogleFusedSource.DEFAULT does. */
 private GoogleFusedSource.Factory googleSources(List<GoogleFusedSource> created) {
  return (c,l,s) -> {
   GoogleFusedSource src = new GoogleFusedSource() {
    public void start() {}
    public void stop() { stopped.add(this); }
   };
   created.add(src);
   return src;
  };
 }
 @Test public void staleGoogleFailureDoesNotCancelTheNewRegistration() {
  List<GoogleFusedSource> sources = new ArrayList<>();
  LocationHub.googleFactory = googleSources(sources);
  LocationHub hub = acquire();
  hub.release("test");
  acquire();
  assertEquals(2, sources.size());
  // Play services answers the first, already stopped request only now
  LocationHub.googleRegistrationFailed(sources.get(0), new IllegalStateException("api unavailable"));
  shadowOf(hub.getLooperForTesting()).idle();
  assertEquals("the current Google request stays the only stream", 0, shadowOf(lm).getRequestLocationUpdateListeners().size());
  assertFalse(stopped.contains(sources.get(1)));
  assertEquals(2, sources.size());
 }
 private long count(String reason) {
  return registrations.stream().filter(a -> reason.equals(a.get("reason"))).count();
 }
 @Test public void failedReRegistrationAfterStallIsRetriedWithBackoff() {
  LocationHub hub = acquire();
  assertEquals(1, shadowOf(lm).getRequestLocationUpdateListeners().size());
  shadowOf(lm).setLocationEnabled(false);
  stall(hub);
  assertEquals(0, shadowOf(lm).getRequestLocationUpdateListeners().size());
  assertEquals(1, count("location_off"));
  ShadowLooper looper = shadowOf(hub.getLooperForTesting());
  looper.idleFor(Duration.ofSeconds(4));
  assertEquals("no retry before the first delay", 1, count("location_off"));
  looper.idleFor(Duration.ofSeconds(1));
  assertEquals("first retry after 5 s", 2, count("location_off"));
  looper.idleFor(Duration.ofSeconds(9));
  assertEquals("the next one waits 10 s", 2, count("location_off"));
  looper.idleFor(Duration.ofSeconds(1));
  assertEquals(3, count("location_off"));
  shadowOf(lm).setLocationEnabled(true);
  looper.idleFor(Duration.ofSeconds(20));
  assertEquals("a retry registers every source again", 2, shadowOf(lm).getRequestLocationUpdateListeners().size());
  send("gps");
  assertEquals(List.of(LocationSource.GPS), received);
 }
 @Test public void retryStopsWhenTheLastConsumerLeaves() {
  shadowOf(lm).setLocationEnabled(false);
  LocationHub hub = acquire();
  assertEquals(1, count("location_off"));
  hub.release("test");
  shadowOf(lm).setLocationEnabled(true);
  shadowOf(hub.getLooperForTesting()).idleFor(Duration.ofMinutes(5));
  assertEquals(1, count("location_off"));
  assertEquals(0, shadowOf(lm).getRequestLocationUpdateListeners().size());
 }
 @Test public void watchdogAddsAllSourcesUntilTheLastConsumerLeaves() {
  LocationHub hub = acquire();
  assertEquals(1, shadowOf(lm).getRequestLocationUpdateListeners().size());
  stall(hub);
  assertEquals(2, shadowOf(lm).getRequestLocationUpdateListeners().size());
  hub.release("test");
  assertEquals(0, shadowOf(lm).getRequestLocationUpdateListeners().size());
  acquire();
  assertEquals(1, shadowOf(lm).getRequestLocationUpdateListeners().size());
 }
 @Test public void gpsWinsOverFused() {
  stall(acquire()); send("fused");
  for (int i=0;i<3;i++) {
   ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
   send("fused"); send("gps");
  }
  assertEquals(LocationSource.GPS, received.get(received.size()-1));
  int count = received.size(); send("fused");
  assertEquals(count, received.size());
 }
 @Test public void failingSourceDoesNotBlockOthers() {
  LocationHub.googleFactory = (c,l,s) -> new GoogleFusedSource() {
   public void start() { throw new SecurityException("denied"); }
   public void stop() {}
  };
  acquire(); send("gps");
  assertEquals(List.of(LocationSource.GPS), received);
  assertTrue(registrations.stream().anyMatch(a -> "google_fused".equals(a.get("provider")) && "failed".equals(a.get("reason"))));
 }
 @Test @Config(sdk=30) public void gpsOnlyDeviceStillWorks() {
  acquire();
  assertEquals(1, shadowOf(lm).getRequestLocationUpdateListeners().size());
  send("gps");
  assertEquals(List.of(LocationSource.GPS), received);
 }
 @Test public void gpsWithoutAccuracyIsNotDelivered() {
  acquire();
  Location l = fix("gps"); l.removeAccuracy();
  shadowOf(lm).simulateLocation(l);
  shadowOf(LocationHub.get(ctx).getLooperForTesting()).idle();
  assertTrue(received.isEmpty());
 }
 @Test public void oldFixIsNotDelivered() {
  acquire();
  Location l = fix("gps"); l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos()-3_000_000_000L);
  shadowOf(lm).simulateLocation(l);
  shadowOf(LocationHub.get(ctx).getLooperForTesting()).idle();
  assertTrue(received.isEmpty());
 }

 @Test public void delayedFallbackUsesCurrentClockForLiveness() {
  LocationHub.googleFactory = (c,l,s) -> { googleSink=s; return new GoogleFusedSource() { public void start() {} public void stop() {} }; };
  stall(acquire()); send("gps");
  ShadowSystemClock.advanceBy(Duration.ofMillis(2001));
  Location delayed=fix("fused"); delayed.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos()-1_001_000_000L);
  googleSink.accept(delayed);
  assertEquals(List.of(LocationSource.GPS, LocationSource.GOOGLE_FUSED), received);
 }
 @Test public void outOfOrderFixDoesNotMoveSourceTimestampBackwards() {
  acquire(); send("gps");
  ShadowSystemClock.advanceBy(Duration.ofMillis(1000)); send("gps");
  Location older=fix("gps"); older.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos()-500_000_000L);
  shadowOf(lm).simulateLocation(older);
  shadowOf(LocationHub.get(ctx).getLooperForTesting()).idle();
  assertEquals(2, received.size());
 }

}
