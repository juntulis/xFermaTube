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
    /** The last startGeminiLive's counts (where Gemini's windows were, looks, result), never text from the screen. */
    String lastGeminiTrace();
    /** The car is gone: Waze (the car's navigation, see IntentPolicy) is closed, true if it was. Nothing else. */
    boolean stopWaze();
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
}
