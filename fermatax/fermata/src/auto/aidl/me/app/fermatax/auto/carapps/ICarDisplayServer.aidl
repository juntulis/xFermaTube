package me.app.fermatax.auto.carapps;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.os.ParcelFileDescriptor;
import android.view.MotionEvent;
import android.view.Surface;
import me.app.fermatax.auto.carapps.INavRedirectListener;
import me.app.fermatax.auto.carapps.IAssistantAppListener;

interface ICarDisplayServer {
    const int CAP_VD = 1;
    const int CAP_TRUSTED = 2;
    const int CAP_INJECT = 4;
    const int CAP_PANEL_POWER = 8;
    const int CAP_IME = 16;
    const int CAP_OWN_POWER_GROUP = 32;
    const int CAP_TASKS = 64;
    const int CAP_FOCUS = 128;
    const int CAP_SECOND_DISPLAY = 256;

    int capabilities();
    int attach(in Surface s, int w, int h, int dpi, IBinder client);
    void setSurface(in @nullable Surface s, int w, int h, int dpi);
    void inject(in MotionEvent e);
    oneway void injectKey(int keyCode);
    int launch(in ComponentName c, int intentFlags);
    oneway void launchOnPhone(in ComponentName c, int intentFlags);
    String closeTopApp(boolean force);
    void release();
    int serverVersion();
    void setPanelPower(boolean on);
    oneway void sleepPhone();
    /** Records everything the phone plays (the phone goes quiet meanwhile): 16-bit PCM in a pipe, null if refused. */
    @nullable ParcelFileDescriptor startAudioCapture(int sampleRate, int channels);
    void stopAudioCapture();
    /** Moves pkg's task from the phone's screen to this display (the dialer's call screen): its task id, -1 if none. */
    int moveTaskHere(String pkg);
    /** Opens a notification's content (pkg's conversation) on this display: its task id, -1 if it didn't show here. */
    int openHere(in PendingIntent content, String pkg);
    /**
     * Awake (the side pane shows) or asleep (hidden): asleep, the display is off, so its app stops drawing like on a
     * phone with its screen off (sound, e.g. navigation voice, goes on). A non-null surface wakes it again too.
     * Oneway: the pane calls it from the UI thread; calls stay in order with each other.
     */
    oneway void setDisplayAwake(boolean awake);
    /**
     * Starts an intent on this display, only what IntentPolicy allows (Waze navigation, the voice assistant):
     * 0 started, -1 no display, -2 refused, -3 am failed.
     */
    int startIntentHere(String action, @nullable String data, @nullable String pkg);
    /**
     * Starts Gemini on a small display nobody sees and taps its Live button: 1 Live tapped, 0 Gemini started but no
     * Live button found, -1 no display (or an error), -2 refused, -3 am failed, -4 no UiAutomation; 2 / 3 Live
     * tapped where Gemini came up instead (the side display / another one). Takes up to ~8 s.
     */
    int startGeminiLive();
    /** Closes what runs on the hidden assistant display and removes the display. Nothing to do if there is none. */
    void stopHiddenAssistant();
    /**
     * While enabled and a car display is attached: the assistant's Google Maps navigation (its marked links, or
     * google.navigation:/geo: while it runs) is closed and started in Waze on the side display instead; the listener
     * hears each one. Off again with false or on release.
     */
    void setNavRedirect(boolean enabled, @nullable INavRedirectListener listener);
    /**
     * The last Gemini start's counts (where its windows were, looks, result) and, once Google Maps was seen, the
     * navigation redirect's counts (opened, to Waze, failed, left in Maps). Never text from the screen, a place or
     * a link.
     */
    String lastGeminiTrace();
    /** The car is gone: Waze (the car's navigation, see IntentPolicy) is closed, true if it was. Nothing else. */
    boolean stopWaze();
    /**
     * The car's GPS for the phone (XfCarGps). true: our app (only it) may set a test GPS, as the phone's "mock
     * location app". false: the test GPS is taken off and that right too. Off by itself when the app dies or lets go.
     */
    boolean setMockLocation(boolean allow, IBinder client);
    /**
     * While enabled and a car display is attached: an app the voice assistant opens (a task that appears on the hidden
     * assistant display or the phone's screen after startGeminiLive, until ~60 s after the assistant ended) is moved
     * to this display, at most one per start; the listener hears its package. Off again with false or on release.
     */
    void setAssistantApps(boolean enabled, @nullable IAssistantAppListener listener);
    /**
     * 1 + the number of tasks showing on this display (visible, with an activity); 0 when unknown: no display, no
     * task list, or an older server without this method (its empty reply reads as 0). Never names an app.
     */
    int sideTasksShown();
    /**
     * Locked phone: Gemini's lock screen overlay (ASSIST, the screen woken first) and a tap on its microphone. 1 tapped,
     * 0 no overlay or microphone (or an older server), negative failed. stopHiddenAssistant closes the overlay.
     */
    int startGeminiOnLockScreen();
    /** Whether Gemini (its lock screen overlay) is on the phone's screen: 1, 0, -1 unknown (or an older server: 0). */
    int geminiOnLockScreen();
    /**
     * The phone's microphone for one A/V sync measurement (the app's own is silenced while the phone is locked):
     * a pipe of blocks as ShellMicCapture describes, null if refused (or an older server). Mono, 48000, 44100 or
     * 16000 Hz. Ends when the app closes the pipe, and by itself after 25 s.
     */
    @nullable ParcelFileDescriptor startMicCapture(int sampleRate);
    /**
     * Two apps side by side: a second display beside the attached one, in the same virtual device (so only where the
     * car display has its own power group, Android 16+). Its id, -1 if there is no car display, no virtual device,
     * or an older server. It sleeps and wakes with the first one and goes with it.
     */
    int attachSecond(in Surface s, int w, int h, int dpi);
    void setSecondSurface(in @nullable Surface s, int w, int h, int dpi);
    void injectSecond(in MotionEvent e);
    oneway void injectSecondKey(int keyCode);
    /** Like launch, on the second display. */
    int launchSecond(in ComponentName c, int intentFlags);
    /** Like sideTasksShown, for the second display. */
    int secondTasksShown();
    /** Closes the second display's apps (so they don't land on the phone's screen) and removes the display. */
    void releaseSecond();
    /**
     * A media key (the car's wheel) straight to another app's player: the one that plays now, else the one paused
     * last; its repeats and release follow the press. 1 sent, 0 no such player (or an older server), negative failed
     * or refused (see MediaKeyTarget). Our own app's sessions are never the target.
     */
    int mediaKeyToPlaying(int keyCode, int action, int repeat, long downTime, long eventTime);
    /**
     * The car went: stopWaze after ms (at most 5 min), by the server itself, as the app lets go of it long before
     * that. 0 or less takes it back; so does the car's sound or display starting again. True if it was taken.
     */
    boolean closeWazeLater(long ms);
    /**
     * The phone leaves the USB cable it is on and comes back, as if it was pulled and plugged in again: a car that
     * ignored it looks at it anew. By way of another USB mode, which lasts some seconds unless a car takes the phone;
     * reset: by a reset of the USB controller, where that does nothing. What was done, in words for the log; null:
     * refused (or an older server).
     */
    @nullable String replugUsb(boolean reset);
    /**
     * What Android's USB and debugging code logged between these times (System.currentTimeMillis), a line each and
     * without anything private; null: refused, failed (or an older server).
     */
    @nullable String usbTrail(long from, long to);
}
