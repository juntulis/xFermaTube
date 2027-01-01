package me.app.fermatax.auto;

import static android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED;
import static android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING;
import static android.view.KeyEvent.KEYCODE_BACK;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Presentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.support.v4.media.session.PlaybackStateCompat;
import android.telecom.TelecomManager;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.webkit.WebView;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;

import com.google.android.gms.car.CarActivityHost;
import com.google.android.gms.car.CarInfoManager;
import com.google.android.gms.car.CarNotConnectedException;
import com.google.android.gms.car.CarNotSupportedException;
import com.google.android.gms.car.input.CarEditable;
import com.google.android.gms.car.input.InputManager;

import java.lang.reflect.Proxy;
import java.util.Locale;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.R;
import me.aap.fermata.addon.AddonInfo;
import me.aap.fermata.addon.AddonManager;
import me.aap.fermata.addon.external.ExternalPlaybackDelegateItem;
import me.aap.fermata.media.lib.MediaLib;
import me.aap.fermata.media.service.FermataServiceUiBinder;
import me.aap.fermata.media.service.PlaybackSnapshot;
import me.aap.fermata.media.service.PlaybackTimelineSnapshot;
import me.aap.fermata.projection.CarLinkState;
import me.aap.fermata.projection.ProjectionInfo;
import me.aap.fermata.projection.ProjectionLayout;
import me.aap.fermata.projection.ProjectionUi;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.view.TopBarPlaybackContext;
import me.aap.fermata.xf.XfNavigable;
import me.aap.fermata.xf.XfSyncPrefs;
import me.aap.utils.ui.fragment.ActivityFragment;
import me.app.fermatax.auto.carapps.XfSplitPane;
import me.app.fermatax.auto.projui.XfProjCallCard;
import me.app.fermatax.auto.projui.XfFocusRing;
import me.app.fermatax.auto.projui.XfMotion;
import me.app.fermatax.auto.projui.XfProjDashboard;
import me.app.fermatax.auto.projui.XfProjHost;
import me.app.fermatax.auto.projui.XfProjMenu;
import me.app.fermatax.auto.projui.XfProjPlan;
import me.app.fermatax.auto.projui.XfProjRail;
import me.app.fermatax.auto.projui.XfProjNotifBanner;
import me.app.fermatax.auto.projui.XfProjSettingsSheet;
import me.app.fermatax.auto.projui.XfSideDrop;

/**
 * xFermaTube Projection mode: the car UI on the projection's virtual display.
 * <p>
 * Android does not let an ordinary app start activities on its own private virtual display, so
 * the car UI is hosted the way Android Auto hosts it: {@link MainCarActivity} is a CarActivity (a
 * context wrapper driven through {@link CarActivityHost}), and this class is that host, with a
 * Presentation window on the projected display instead of Android Auto's car window.
 */
public class XfProjectionUi implements ProjectionUi, CarActivityHost, XfProjHost {
	private static final String TAG = "XfProjectionUi";
	private static final int DIVIDER_PX = 4;
	private static final String PREFS = "xf_projection";
	private static final String PREF_SPLIT_OPEN = "split_open";
	private static final String PREF_SPLIT_SWAPPED = "split_swapped";
	private static final String PREF_SPLIT_FULL = "split_full";
	// The same limits as the Car screen settings' slider (30–80 %).
	private static final float MIN_FRACTION = 0.30f;
	private static final float MAX_FRACTION = 0.80f;
	// The handle released further right than this closes the split.
	private static final float CLOSE_FRACTION = 0.88f;
	private CarWindow window;
	private FrameLayout content;
	private XfSplitPane split;
	private SplitRow row;
	private SharedPreferences prefs;
	private volatile boolean splitOpen = true;
	private float splitFraction = 0.5f;
	private boolean splitSwapped;
	/** With the split open: the side app has the whole screen, our side is hidden under it. */
	private boolean sideFull;
	/**
	 * Two phone apps side by side: with the split open, a second app's pane lies over our side (our page
	 * stays under it as it is, its sound goes on). Not kept between drives.
	 */
	private boolean twoApps;
	@Nullable private XfSplitPane secondPane;
	private FrameLayout ourSideView;
	private boolean lastTouchOnSideApp;
	private MainCarActivity activity;
	private LayoutInflater inflater;
	private ProjectionInfo info;
	private Intent intent;
	private Runnable onExit;
	private boolean stopped = true;
	private boolean focused;
	private boolean finishing;
	private boolean stopping;
	private boolean ownHeld;
	/** The whole car screen's frame: the edge menu, sheets and drag overlays go on top of it. */
	private FrameLayout overlay;
	/** Our side: the car UI with the dashboard over it while the dashboard is shown. */
	private XfProjDashboard dashboard;
	private XfProjMenu menu;
	/** The 2026-12 side menu; it or {@link #menu}, by the setting. */
	private XfProjRail rail;
	/** Back's key down was handled here (a layer closed, the side app, the dashboard): its key up is swallowed. */
	private boolean backHandled;
	/** History / Bookmarks waiting for their program to open. */
	private Runnable pendingAction;
	/**
	 * Perf: with the dashboard fully over our car UI, the car UI is made INVISIBLE (not drawn, its
	 * WebView not composited). Nothing is paused: audio goes on. A kill-switch if a page objects.
	 */
	private static final boolean HIDE_CONTENT_UNDER_DASHBOARD = true;
	/** Frames to wait for the dashboard to cover our side (its own entry animation). */
	private static final int COVER_FRAMES = 60;
	private int coverTries;
	private final Runnable coverCheck = this::coverCheck;
	@Nullable private XfFocusRing focusRing;
	@Nullable private View banner;
	@Nullable private View callCard;
	/** The car's voice assistant (its card over the call card). */
	@Nullable private me.app.fermatax.auto.assistant.XfAssistant assistant;
	@Nullable private ViewTreeObserver.OnGlobalLayoutListener bannerOffset;
	private float bannerTarget;

	public XfProjectionUi() {
	}

	// ------------------------------------------------------------------ ProjectionUi

	@Override
	public void start(@NonNull Context context, @NonNull Display display, @NonNull ProjectionInfo info,
			@NonNull Runnable onExit) {
		this.info = info;
		this.onExit = onExit;
		Context app = context.getApplicationContext();
		// (forgets the last session's reserve first: that one may have been another car's)
		me.aap.fermata.xf.XfReserveSync rs = me.aap.fermata.xf.XfReserveSync.get(app);
		rs.onReserve(-1);
		// The sync delay is this car's own from here on (before any page loads and takes it).
		XfSyncPrefs.setCar(app, info.getHeadUnitName());
		// The delay follows the car's sound reserve, which a new stream may change.
		me.aap.fermata.projection.CarSoundReserve.setListener(rs::onReserve);
		// The sync measurement's microphone on a locked phone: through the shell server, when it is up.
		me.aap.fermata.xf.XfCarMic.setSource(carMic = new me.aap.fermata.xf.XfCarMic.Source() {
			@Override
			public int rate() {
				return me.aap.fermata.projection.audio.CarMic.rate();
			}

			@Override
			public boolean open() {
				return me.aap.fermata.projection.audio.CarMic.open();
			}

			@Override
			public short[] read(long timeoutMs, long[] nano) {
				me.aap.fermata.projection.audio.CarMic.Chunk c = me.aap.fermata.projection.audio.CarMic.read(timeoutMs);
				if (c == null) return null;
				nano[0] = c.nano;
				return c.pcm;
			}

			@Override
			public void close() {
				me.aap.fermata.projection.audio.CarMic.close();
			}
		});
		me.aap.fermata.xf.XfShellMic.setOpener(shellMic =
				rate -> me.app.fermatax.auto.carapps.CarDisplayClient.get().startMicCapture(rate));
		me.app.fermatax.auto.carapps.XfCarGps.attach(app);
		CarWindow w = window = new CarWindow(app, display);
		// The split as the user left it, before the first layout.
		prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
		// The dashboard full screen at the start, unless the user chose to start with the side app.
		splitOpen = "split".equals(prefs.getString(PREF_START_MODE, "dashboard"));
		lastTouchOnSideApp = false;
		splitFraction = clampFraction(prefs.getFloat(PREF_SPLIT_FRACTION, 0.5f));
		splitSwapped = prefs.getBoolean(PREF_SPLIT_SWAPPED, false);
		sideFull = splitOpen && prefs.getBoolean(PREF_SPLIT_FULL, false);
		lastTouchOnSideApp = sideFull;
		ProjectionLayout l = info.getLayout();
		Context wc = w.getContext();
		content = new FrameLayout(wc);
		FrameLayout frame = overlay = new me.app.fermatax.auto.projui.XfCarRoot(wc);
		frame.setBackgroundColor(Color.BLACK);
		frame.setPadding(l.getPadLeft(), l.getPadTop(), l.getPadRight(), l.getPadBottom());
		FrameLayout ourSide = new FrameLayout(wc);
		ourSide.addView(content, matchParent());
		ourSide.addView(dashboard = new XfProjDashboard(wc, this), matchParent());
		ourSideView = ourSide;
		twoApps = false;
		// Split screen: our car UI on the left, another phone app (Waze) on the right.
		View divider = new View(wc);
		// As in the prototype: a slate line, a little lighter in the middle.
		divider.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{0xFF1E293B, 0xFF2A3A55, 0xFF1E293B}));
		me.app.fermatax.auto.carapps.CarGoneCleanup.install(); // Waze closes once the car is gone
		me.app.fermatax.auto.carapps.XfBatteryLog.install(wc); // drive and between-drive drain in the app log
		split = new XfSplitPane(wc, XfSplitPane.savedApp(app));
		split.setHost(this);
		frame.addView(row = new SplitRow(wc, ourSide, divider, split), matchParent());
		// A floating card at the top centre, like the phone's own call pill.
		float density = wc.getResources().getDisplayMetrics().density;
		FrameLayout.LayoutParams callLp = new FrameLayout.LayoutParams(Math.round(560 * density),
				ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
		callLp.topMargin = Math.round(10 * density);
		// New messages pop up over everything (a tap opens the conversation on the side); a call card above them.
		// Its cards size themselves (XfProjNotifBanner.Card.onMeasure): wrap them.
		frame.addView(banner = new XfProjNotifBanner(wc, this), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL));
		frame.addView(callCard = new XfProjCallCard(wc, this), callLp);
		// The assistant's pill ("Gemini is listening…", "Unlock the phone…") at the same place, above the call card.
		try {
			assistant = new me.app.fermatax.auto.assistant.XfAssistant(wc, this, frame);
		} catch (Throwable t) {
			Log.e(TAG, "assistant failed", t);
		}
		// With a call card shown, the message banners move down below it instead of under it.
		bannerTarget = 0f;
		frame.getViewTreeObserver().addOnGlobalLayoutListener(bannerOffset = this::offsetBanner);
		w.setContentView(frame);
		attachMenu(wc);
		// The rotary / D-pad focus ring: above every other overlay child.
		focusRing = new XfFocusRing(wc);
		focusRing.attachTo(frame);
		// The dashboard is shown at the start: our side under it need not be drawn.
		if (isDashboardShown()) scheduleCover();

		// Android Auto reports no connection here, and the player takes the car screen only when the
		// car is connected: without this YouTube stays muted, with no fullscreen and no player bar.
		me.aap.fermata.auto.AutomotiveConnectionState.get().ownProjectionChanged(true);
		ownHeld = true;
		intent = new Intent(app, MainCarActivity.class);
		MainCarActivity a = activity = new MainCarActivity();
		// The presentation's context: the projected display's metrics, and windows go on that display.
		a.setContext(w.getContext());
		a.attach(this);
		a.onCreate(null);
		w.show();
		stopped = false;
		a.onStart();
		a.onResume();
		a.onPostResume();
		me.aap.fermata.ui.policy.BackNavigationPolicy.setCarRootBack(rootBack);
		addPlaybackListener(pipPlayback);
		me.aap.fermata.xf.XfLog.i(TAG, "car UI started ("+ info.getWidth() + "x" + info.getHeight() + ", " +
				info.getDensityDpi() + "dpi, pad l" + l.getPadLeft() + " t" + l.getPadTop() + " r" + l.getPadRight() +
				" b" + l.getPadBottom() + ", split " + (splitOpen ? splitFraction : "closed") + ")");
	}

	@Nullable
	@Override
	public View decorView() {
		CarWindow w = window;
		return ((w == null) || (activity == null)) ? null : w.getWindow().getDecorView();
	}

	/** Home's (and the car's own hard keys') press in progress: its key up is swallowed too. */
	private int heldCarKey = -1;

	/**
	 * The car's hard keys. Voice keys: the assistant. Home and the car's Media key: the dashboard, layers
	 * closed. Navigation: Waze on the side; Phone: the dialer. The rest (Back, D-pad, media keys) go to the
	 * car window as usual; an arrow nothing took moves the focus, as a real window's input would. With a layer
	 * open and the focus still behind it, an arrow or OK first brings the focus into the layer.
	 */
	@Override
	public boolean onCarKey(@NonNull KeyEvent e) {
		if (activity == null) return false;
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		if ((as != null) && as.onCarKey(e)) return true;
		int code = e.getKeyCode();
		boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
		switch (code) {
			case KeyEvent.KEYCODE_HOME:
			case me.aap.fermata.projection.CarKeys.MEDIA:
			case me.aap.fermata.projection.CarKeys.NAVIGATION:
			case me.aap.fermata.projection.CarKeys.TEL:
			case KeyEvent.KEYCODE_CALL:
				if (down) {
					if (heldCarKey == code) return true; // repeat or long press of the same press
					heldCarKey = code;
					carHardKey(code);
				} else if (heldCarKey == code) {
					heldCarKey = -1;
				}
				return true;
			default:
		}
		if (me.app.fermatax.auto.carapps.MediaKeyTarget.isMediaKey(code) && mediaKeyToPhone(e)) return true;
		View d = decorView();
		if (d == null) return false;
		int dir = focusDirection(code);
		boolean ok = (code == KeyEvent.KEYCODE_DPAD_CENTER) || (code == KeyEvent.KEYCODE_ENTER)
				|| (code == KeyEvent.KEYCODE_NUMPAD_ENTER);
		FrameLayout o = overlay;
		if (((dir != 0) || ok) && (o != null)) {
			menusUsed();
			if ((d instanceof ViewGroup)
					&& me.app.fermatax.auto.projui.XfFocusScope.isBehind((ViewGroup) d, o)) {
				if (down) moveFocus((dir != 0) ? dir : View.FOCUS_DOWN);
				return true;
			}
		}
		boolean handled = d.dispatchKeyEvent(e);
		if (!handled && down) {
			// OK with nothing focused yet: shows where the focus is.
			if (ok && (d.findFocus() == null)) dir = View.FOCUS_DOWN;
			if (dir != 0) moveFocus(dir);
		}
		return true;
	}

	/** The wheel's media keys went to another phone app's player last (and stay there while ours is silent). */
	private boolean mediaKeysToPhone;
	/** The media keys whose press went to the phone and that are not released yet: repeats and release follow. */
	private final java.util.Set<Integer> mediaKeysDownToPhone = new java.util.HashSet<>();

	/**
	 * A media key while another phone app plays (YouTube Music on the side) and our player does not:
	 * the key goes to the phone, whose active player takes it. It stays so after that player is
	 * paused by the key (the next press resumes it), until our own player plays again.
	 */
	private boolean mediaKeyToPhone(KeyEvent e) {
		boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
		try {
			android.media.AudioManager am = phoneAudio();
			if (am == null) return false;
			int code = e.getKeyCode();
			boolean to;
			if (!down || (e.getRepeatCount() > 0)) {
				// A repeat or the release follows its own press; one without a press here stays with us.
				to = down ? mediaKeysDownToPhone.contains(code) : mediaKeysDownToPhone.remove(code);
			} else {
				if (ourPlayerPlays()) {
					to = mediaKeysToPhone = false;
				} else {
					to = mediaKeysToPhone |= am.isMusicActive();
					// Nothing plays anywhere and we have nothing to play: the phone's last player may resume.
					if (!to) to = !ourPlayerHasMedia();
				}
				if (to) mediaKeysDownToPhone.add(code);
				else mediaKeysDownToPhone.remove(code);
			}
			if (!to) return false;
			String how = phoneKeys(am).send(e);
			if (how != null) me.aap.fermata.xf.XfLog.i(TAG, "media key " + code + ": to the phone's player (" + how + ")");
			return true;
		} catch (RuntimeException ex) {
			Log.w(TAG, "media key to the phone failed", ex);
			return false;
		}
	}

	/** Our own player plays: the page's (YouTube) or the app's media session (whatever is on screen). */
	private boolean ourPlayerPlays() {
		try {
			PlaybackSnapshot s = currentPlayback(binder());
			if ((s != null) && (s.getState().getState() == STATE_PLAYING)) return true;
			s = youtubePlayback(page());
			return (s != null) && (s.getState().getState() == STATE_PLAYING);
		} catch (RuntimeException unavailable) {
			return false;
		}
	}

	/** Our own player has something it could play or resume (the app's media session or the YouTube page). */
	private boolean ourPlayerHasMedia() {
		try {
			return (currentPlayback(binder()) != null) || (youtubePlayback(page()) != null);
		} catch (RuntimeException unavailable) {
			return true; // unknown: the key stays ours, as before
		}
	}

	@Nullable
	private me.app.fermatax.auto.carapps.PhoneMediaKeys phoneKeys;

	private me.app.fermatax.auto.carapps.PhoneMediaKeys phoneKeys(android.media.AudioManager am) {
		if (phoneKeys == null) phoneKeys = new me.app.fermatax.auto.carapps.PhoneMediaKeys(FermataApplication.get(), am);
		return phoneKeys;
	}

	@Nullable
	private android.media.AudioManager phoneAudio() {
		MainCarActivity a = activity;
		if (a == null) return null;
		return (android.media.AudioManager) a.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
	}

	/**
	 * The car is gone while another phone app plays through it: that app is paused, as Android Auto
	 * does, rather than left playing from the phone's speaker.
	 */
	private void pausePhonePlayer() {
		try {
			android.media.AudioManager am = phoneAudio();
			if ((am == null) || ourPlayerPlays() || !am.isMusicActive()) return;
			String how = phoneKeys(am).click(KeyEvent.KEYCODE_MEDIA_PAUSE);
			me.aap.fermata.xf.XfLog.i(TAG, "the car is gone: the phone's player paused (" + how + ")");
		} catch (RuntimeException ex) {
			Log.w(TAG, "pausing the phone's player failed", ex);
		}
	}

	@Override
	public boolean onCarRotary(int steps) {
		if (activity == null) return false;
		int dir = (steps > 0) ? View.FOCUS_FORWARD : View.FOCUS_BACKWARD;
		for (int i = Math.min(Math.abs(steps), 8); i > 0; i--) {
			if (!moveFocus(dir)) break;
		}
		return true;
	}

	private void carHardKey(int code) {
		me.aap.fermata.xf.XfLog.i(TAG, "car key " + code);
		switch (code) {
			case me.aap.fermata.projection.CarKeys.NAVIGATION:
				openAppAt(me.app.fermatax.auto.assistant.AssistantChoice.WAZE_PKG, SIDE_DEFAULT);
				return;
			case me.aap.fermata.projection.CarKeys.TEL:
			case KeyEvent.KEYCODE_CALL:
				String dialer = dialerApp();
				if (dialer != null) openAppAt(dialer, SIDE_DEFAULT);
				return;
			default:
				// Home: every layer closed, then the dashboard.
				for (int i = 0; i < 4 && closeTopOverlay(); i++) {
				}
				showDashboard();
		}
	}

	private static int focusDirection(int keyCode) {
		switch (keyCode) {
			case KeyEvent.KEYCODE_DPAD_UP:
				return View.FOCUS_UP;
			case KeyEvent.KEYCODE_DPAD_DOWN:
				return View.FOCUS_DOWN;
			case KeyEvent.KEYCODE_DPAD_LEFT:
				return View.FOCUS_LEFT;
			case KeyEvent.KEYCODE_DPAD_RIGHT:
				return View.FOCUS_RIGHT;
			default:
				return 0;
		}
	}

	/** Focus to the next view in dir, inside the open layer if there is one ([XfFocusScope]). */
	private boolean moveFocus(int dir) {
		View d = decorView();
		FrameLayout o = overlay;
		if (!(d instanceof ViewGroup) || (o == null)) return false;
		if (!focusKeysSeen) {
			focusKeysSeen = true;
			me.aap.fermata.xf.XfLog.i(TAG, "the car's knob or arrows move the focus");
		}
		boolean moved = me.app.fermatax.auto.projui.XfFocusScope.move((ViewGroup) d, o, dir);
		menusUsed();
		return moved;
	}

	/** For the log: this session's car has a knob or arrows. */
	private boolean focusKeysSeen;

	/** The menus close by themselves when not used: keys are use too, not only touches. */
	private void menusUsed() {
		XfProjMenu m = menu;
		if (m != null) m.keyUsed();
		XfProjRail rl = rail;
		if (rl != null) rl.keyUsed();
	}

	@Override
	public void stop() {
		MainCarActivity a = activity;
		if (a == null) return;
		stopping = true;
		pausePhonePlayer();
		// As when Android Auto disconnects: stop playback on the car and close the automotive session.
		try {
			a.finish();
		} catch (Throwable t) {
			Log.e(TAG, "finish failed", t);
		}
		teardown();
	}

	// ------------------------------------------------------------------ the link to the car changes

	/** The link to the car is gone and this UI waits for the next one (a cable plugged in or pulled). */
	private boolean linkLost;
	/** Our player played when the link went: it plays again once the car hears it. */
	private boolean playOursAgain;
	/**
	 * The phone's sound, taken while no car hears it: other apps and our web pages pause by themselves, as for a
	 * call, and go on when it is given back.
	 */
	@Nullable private android.media.AudioFocusRequest gapSound;
	private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
	private final Runnable playAgain = this::playAgain;
	/** A call that goes on when the car is back: looked at again so often. */
	private static final long CALL_LOOK_MS = 3_000;
	private final android.media.AudioManager.OnAudioFocusChangeListener gapSoundLost = change -> {
		// Something was started on the phone meanwhile: that goes on, not what played before it.
		if (!linkLost || (change != android.media.AudioManager.AUDIOFOCUS_LOSS)) return;
		playOursAgain = false;
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		if (as != null) as.forgetPaused();
	};

	@Override
	public void onLinkLost() {
		if (linkLost || (activity == null)) return;
		linkLost = true;
		// Their releases never come over the next link.
		heldCarKey = -1;
		mediaKeysDownToPhone.clear();
		main.removeCallbacks(playAgain);
		if (pipPlays()) {
			playOursAgain = true;
			try {
				binder().pause();
			} catch (RuntimeException unavailable) {
				Log.w(TAG, "pause failed", unavailable);
			}
		}
		int sound = holdPhoneSound();
		// (after the sound is held: what the conversation paused would play at once when it ends)
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		if (as != null) as.linkLost();
		// The next link's stream has a sound reserve of its own.
		me.aap.fermata.xf.XfReserveSync.get(FermataApplication.get()).onReserve(-1);
		me.aap.fermata.xf.XfLog.i(TAG, "the link to the car changes: the car UI waits, our player " +
				(playOursAgain ? "played" : "did not play") + ", the phone's sound held " + sound);
	}

	@Override
	public void onLinkBack(@NonNull ProjectionInfo info) {
		this.info = info;
		if (!linkLost) return;
		linkLost = false;
		me.aap.fermata.xf.XfLog.i(TAG, "the car is back: the car UI goes on" + (playOursAgain ? ", our player too" : ""));
		givePhoneSoundBack(false);
		playAgain();
	}

	private void playAgain() {
		if (!playOursAgain || linkLost || (activity == null)) return;
		if (inCall()) {
			main.postDelayed(playAgain, CALL_LOOK_MS);
			return;
		}
		playOursAgain = false;
		if (!pipPlays()) resumePlay();
	}

	private boolean inCall() {
		android.media.AudioManager am = phoneAudio();
		int mode = (am == null) ? android.media.AudioManager.MODE_NORMAL : am.getMode();
		return (mode == android.media.AudioManager.MODE_RINGTONE) || (mode == android.media.AudioManager.MODE_IN_CALL)
				|| (mode == android.media.AudioManager.MODE_IN_COMMUNICATION);
	}

	private android.media.AudioFocusRequest soundRequest(int gain) {
		// (the same listener: Android takes both requests for one and the same asker's)
		return new android.media.AudioFocusRequest.Builder(gain)
				.setAudioAttributes(new android.media.AudioAttributes.Builder()
						.setUsage(android.media.AudioAttributes.USAGE_MEDIA)
						.setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
				.setOnAudioFocusChangeListener(gapSoundLost, main).build();
	}

	/** AudioManager's answer (1: granted), for the log; -1 when it could not be asked. */
	private int holdPhoneSound() {
		try {
			android.media.AudioManager am = phoneAudio();
			if (am == null) return -1;
			gapSound = soundRequest(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
			return am.requestAudioFocus(gapSound);
		} catch (RuntimeException ex) {
			Log.w(TAG, "holding the phone's sound failed", ex);
			return -1;
		}
	}

	/** For good: no car came back, so what it paused stays paused rather than play from the phone's speaker. */
	private void givePhoneSoundBack(boolean forGood) {
		android.media.AudioFocusRequest r = gapSound;
		gapSound = null;
		if (r == null) return;
		try {
			android.media.AudioManager am = phoneAudio();
			if (am == null) return;
			if (forGood) am.requestAudioFocus(r = soundRequest(android.media.AudioManager.AUDIOFOCUS_GAIN));
			am.abandonAudioFocusRequest(r);
		} catch (RuntimeException ex) {
			Log.w(TAG, "giving the phone's sound back failed", ex);
		}
	}

	/** Back with nowhere left on a page: this car UI's dashboard (BackNavigationPolicy hook). */
	private final Runnable rootBack = this::showDashboard;

	private me.aap.fermata.xf.XfCarMic.Source carMic;
	private me.aap.fermata.xf.XfShellMic.Opener shellMic;

	private void teardown() {
		// (only our own: the UI of a newer session may already have set its)
		me.aap.fermata.xf.XfShellMic.clearOpener(shellMic);
		me.aap.fermata.xf.XfCarMic.clearSource(carMic);
		me.app.fermatax.auto.carapps.XfCarGps.detach();
		shellMic = null;
		carMic = null;
		MainCarActivity a = activity;
		if (a == null) return;
		finishing = true;
		main.removeCallbacks(playAgain);
		playOursAgain = false;
		givePhoneSoundBack(true);
		me.aap.fermata.ui.policy.BackNavigationPolicy.clearCarRootBack(rootBack);
		try {
			if (focused) {
				focused = false;
				a.onWindowFocusChanged(false, false);
			}
			if (!stopped) {
				a.onPause();
				stopped = true;
				a.onStop();
			}
			a.onDestroy();
		} catch (Throwable t) {
			Log.e(TAG, "car UI teardown failed", t);
		}
		activity = null;
		exitPip();
		pipClosed = false;
		pipPosted = false;
		SplitRow r = row;
		row = null;
		if (r != null) r.stopMotion();
		FrameLayout c = content;
		content = null;
		if (c != null) {
			c.removeCallbacks(coverCheck);
			// Not left hidden under a dashboard that goes away with it.
			c.setVisibility(View.VISIBLE);
		}
		XfFocusRing fr = focusRing;
		focusRing = null;
		if (fr != null) {
			try {
				fr.detach();
			} catch (Throwable t) {
				Log.e(TAG, "focus ring detach failed", t);
			}
		}
		View b = banner;
		banner = null;
		callCard = null;
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		assistant = null;
		if (as != null) {
			try {
				as.dispose();
			} catch (Throwable t) {
				Log.e(TAG, "assistant dispose failed", t);
			}
		}
		if (b != null) b.animate().cancel();
		ViewTreeObserver.OnGlobalLayoutListener bl = bannerOffset;
		bannerOffset = null;
		FrameLayout of = overlay;
		if ((bl != null) && (of != null)) of.getViewTreeObserver().removeOnGlobalLayoutListener(bl);
		XfProjRail rl = rail;
		rail = null;
		// The classic Android Auto host has no side menu to keep clear of.
		me.aap.fermata.xf.XfCarFiles.setLeftInset(0);
		if (rl != null) {
			try {
				rl.detach();
			} catch (Throwable t) {
				Log.e(TAG, "side menu detach failed", t);
			}
		}
		XfProjMenu m = menu;
		menu = null;
		if (m != null) {
			try {
				m.detach();
			} catch (Throwable t) {
				Log.e(TAG, "menu detach failed", t);
			}
		}
		XfSideDrop.cancel();
		FrameLayout o = overlay;
		if (o != null) {
			o.removeCallbacks(pendingAction);
			o.removeCallbacks(playbackBindRetry);
			o.removeCallbacks(pipUpdate);
		}
		pendingAction = null;
		playbackListeners.clear();
		unbindPlayback();
		dashboard = null;
		overlay = null;
		// Also when the user left the car UI (finish): the car screen no longer shows our player
		if (ownHeld) {
			ownHeld = false;
			me.aap.fermata.auto.AutomotiveConnectionState.get().ownProjectionChanged(false);
		}
		XfSplitPane sp = split;
		split = null;
		XfSplitPane sp2 = secondPane;
		secondPane = null;
		ourSideView = null;
		twoApps = false;
		// The second one first: its display lives in the side display's device.
		for (XfSplitPane pane : new XfSplitPane[]{sp2, sp}) {
			if (pane == null) continue;
			try {
				pane.release();
			} catch (Throwable t) {
				Log.e(TAG, "split release failed", t);
			}
		}
		CarWindow w = window;
		window = null;
		if (w != null) {
			try {
				w.dismiss();
			} catch (Throwable ignore) {
			}
		}
	}

	// ------------------------------------------------------------------ split

	/** Whether the other phone app's side is shown. */
	@Override
	public boolean isSplitOpen() {
		return splitOpen;
	}

	/** Shows or hides the right side; main thread only. */
	void setSplitOpen(boolean open) {
		setSplit(open, splitFraction);
	}

	/** The left side's share of the width, kept within the limits; main thread only. */
	void setSplitFraction(float fraction) {
		setSplit(splitOpen, fraction);
	}

	private void setSplit(boolean open, float fraction) {
		setSplit(open, fraction, false);
	}

	/**
	 * fromDrag: a divider drag's release, whose own veils cover the change (no slide). Otherwise
	 * opening slides the pane in, closing slides it out and a new share is applied under the pane's veil.
	 */
	private void setSplit(boolean open, float fraction, boolean fromDrag) {
		float f = clampFraction(fraction);
		if ((open == splitOpen) && (f == splitFraction)) return;
		boolean opened = open != splitOpen;
		splitOpen = open;
		splitFraction = f;
		SharedPreferences p = prefs;
		if (p != null) p.edit().putBoolean(PREF_SPLIT_OPEN, open).putFloat(PREF_SPLIT_FRACTION, f).apply();
		// Closed: the next opening is a split again.
		if (!open && sideFull) {
			sideFull = false;
			if (p != null) p.edit().putBoolean(PREF_SPLIT_FULL, false).apply();
		}
		if (!open) setTwoApps(false);
		me.aap.fermata.xf.XfLog.i(TAG, open ? String.format(Locale.US, "split open %.2f", f) : "split closed");
		applyRailInset();
		pipChanged();
		SplitRow r = row;
		if (r == null) return;
		// A dragged divider is for now: an app's own width is set in Settings or the app list (2026-12-21).
		if (fromDrag) r.applyNow();
		else if (!opened) r.resize();
		else if (open) r.animateOpen();
		else r.animateClose();
	}

	/**
	 * The side app over the whole screen (our side hidden under it, its size and playback as they
	 * were), or back to the split; main thread only. Only with the split open.
	 */
	void setSideFull(boolean full) {
		full &= splitOpen;
		if (full == sideFull) return;
		if (full) {
			// one app over everything: the second one has no place (the mini player stays as it is meanwhile)
			pipHold++;
			try {
				setTwoApps(false);
			} finally {
				pipHold--;
			}
		}
		sideFull = full;
		if (full) lastTouchOnSideApp = true;
		SharedPreferences p = prefs;
		if (p != null) p.edit().putBoolean(PREF_SPLIT_FULL, full).apply();
		me.aap.fermata.xf.XfLog.i(TAG, full ? "side app: the whole screen" : "side app: back in the split");
		SplitRow r = row;
		if (r != null) r.resize();
		pipChanged();
	}

	boolean isTwoApps() {
		return twoApps;
	}

	/**
	 * A second phone app in place of our side (beside the side app), or our side back; main thread only.
	 * Only with the split open, and only where the helper can give a second display (Android 16+: the
	 * car's displays in their own virtual device). The first time, the second app is chosen from the list.
	 */
	void setTwoApps(boolean on) {
		on &= splitOpen;
		if (on == twoApps) return;
		FrameLayout host = ourSideView;
		if (on) {
			if (host == null) return;
			if (!me.app.fermatax.auto.carapps.CarDisplayClient.get().hasSecondDisplay()) {
				me.aap.fermata.xf.XfLog.i(TAG, "two apps: no second display on this phone (needs the helper's virtual device)");
				return;
			}
			if (sideFull) {
				pipHold++;
				try {
					setSideFull(false);
				} finally {
					pipHold--;
				}
			}
			XfSplitPane p = secondPane;
			if (p == null) {
				Context c = host.getContext();
				p = secondPane = new XfSplitPane(c, XfSplitPane.savedSecondApp(c), true);
				p.setOnSecondGone(() -> setTwoApps(false));
				host.addView(p, matchParent());
			}
			twoApps = true;
			p.setVisibility(View.VISIBLE);
			lastTouchOnSideApp = false;
			if (p.app().isEmpty()) {
				XfSplitPane first = p;
				p.post(() -> {
					if (twoApps && (secondPane == first) && first.app().isEmpty() && !first.isPickerOpen()) first.togglePicker();
				});
			}
			me.aap.fermata.xf.XfLog.i(TAG, "two apps side by side");
		} else {
			twoApps = false;
			XfSplitPane p = secondPane;
			if (p != null) {
				p.closePicker();
				p.setVisibility(View.GONE);
			}
			me.aap.fermata.xf.XfLog.i(TAG, "two apps: our side is back");
		}
		pipChanged();
	}

	/** The other app on the left and our car UI on the right; main thread only. */
	void setSplitSwapped(boolean swapped) {
		if (swapped == splitSwapped) return;
		splitSwapped = swapped;
		SharedPreferences p = prefs;
		if (p != null) p.edit().putBoolean(PREF_SPLIT_SWAPPED, swapped).apply();
		me.aap.fermata.xf.XfLog.i(TAG, swapped ? "split swapped: the app on the left" : "split: the app on the right");
		applyRailInset();
		SplitRow r = row;
		if (r != null) r.animateSwap();
	}

	private static float clampFraction(float f) {
		if (Float.isNaN(f)) return 0.5f;
		return Math.max(MIN_FRACTION, Math.min(MAX_FRACTION, f));
	}

	/**
	 * With the call card shown, the message banners sit 8 dp below it (240 ms); without it, back at the
	 * top. Only the banners' container moves (its cards' own motion is theirs).
	 */
	private void offsetBanner() {
		View b = banner;
		View cc = callCard;
		if ((b == null) || (cc == null)) return;
		float dp = b.getResources().getDisplayMetrics().density;
		float target = ((cc.getVisibility() == View.VISIBLE) && (cc.getHeight() > 0))
				? Math.max(0f, cc.getBottom() + 8 * dp - b.getTop()) : 0f;
		if (target == bannerTarget) return;
		bannerTarget = target;
		b.animate().cancel();
		if (XfMotion.reduced(b.getContext()) || !b.isShown()) {
			b.setTranslationY(target);
		} else {
			b.animate().translationY(target).setDuration(XfMotion.MEDIUM).setInterpolator(XfMotion.STANDARD).start();
		}
	}

	private static FrameLayout.LayoutParams matchParent() {
		return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
	}

	// ------------------------------------------------------------------ XfProjHost (edge menu, dashboard)

	/** The car UI's delegate once it has started, else null (the action is then dropped). */
	@Nullable
	private MainActivityDelegate delegate() {
		MainCarActivity a = activity;
		return (a == null) ? null : a.getActivityDelegate().peek();
	}

	private void hideDashboard() {
		setSideFull(false); // a page of ours is asked for: out from under the side app
		setTwoApps(false);
		FrameLayout c = content;
		if (c != null) {
			// Our car UI back before the dashboard goes (its first frame is then ready under it).
			c.removeCallbacks(coverCheck);
			boolean wasHidden = c.getVisibility() != View.VISIBLE;
			c.setVisibility(View.VISIBLE);
			// d9f186: a page hidden under the dashboard may keep the layout of an older width (the split
			// opened/closed meanwhile, a fullscreen video view kept its bounds): lay it out again.
			if (wasHidden) c.post(() -> relayout(c));
		}
		XfProjDashboard d = dashboard;
		if (d != null) d.setVisibility(View.GONE);
	}

	/** Lays out [v]'s subtree again and tells its pages their window was resized. */
	private static void relayout(View v) {
		v.forceLayout();
		v.requestLayout();
		v.invalidate();
		if (v instanceof android.webkit.WebView w) {
			w.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null);
		} else if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) relayout(g.getChildAt(i));
		}
	}

	/** Our car UI goes INVISIBLE once the dashboard fully covers it (after any entry animation). */
	private void scheduleCover() {
		FrameLayout c = content;
		if (!HIDE_CONTENT_UNDER_DASHBOARD || (c == null)) return;
		c.removeCallbacks(coverCheck);
		coverTries = 0;
		c.postOnAnimation(coverCheck);
	}

	private void coverCheck() {
		FrameLayout c = content;
		XfProjDashboard d = dashboard;
		if ((c == null) || (d == null) || (d.getVisibility() != View.VISIBLE)) return;
		boolean covers = d.isLaidOut() && (d.getWidth() >= c.getWidth()) && (d.getHeight() >= c.getHeight()) &&
				(d.getAlpha() >= 1f) && (d.getTranslationX() == 0f) && (d.getTranslationY() == 0f) &&
				(d.getScaleX() >= 1f) && (d.getScaleY() >= 1f);
		if (covers) c.setVisibility(View.INVISIBLE);
		else if (++coverTries < COVER_FRAMES) c.postOnAnimation(coverCheck);
	}

	@NonNull
	@Override
	public SharedPreferences prefs() {
		SharedPreferences p = prefs;
		return (p != null) ? p : FermataApplication.get().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
	}

	/**
	 * Back, the same everywhere (the rail, the menu's footer, the car's key): the topmost layer first
	 * (edge menu, settings sheet, app picker), then the pane touched last, then the dashboard.
	 */
	@Override
	public void backActive() {
		if (closeTopOverlay()) {
			me.aap.fermata.xf.XfLog.i(TAG, "back: top layer");
		} else if (sideBack()) {
			me.aap.fermata.xf.XfLog.i(TAG, "back: side app");
		} else if (panesBack()) {
			me.aap.fermata.xf.XfLog.i(TAG, "back: panes");
		} else {
			me.aap.fermata.xf.XfLog.i(TAG, "back: our side");
			backOurSide();
		}
	}

	/**
	 * Back while our side is not what shows: never a step back in a page hidden under a phone app.
	 * Two apps: the second app's list closes, else Back is the second app's own if it was touched
	 * last, and with nothing to take it there our side returns. Whole screen: back to the split.
	 * False when our side shows (Back is then its own).
	 */
	private boolean panesBack() {
		if (twoApps) {
			XfSplitPane p = secondPane;
			if ((p != null) && p.isPickerOpen()) {
				p.closePicker();
				if (p.app().isEmpty()) setTwoApps(false); // nothing was chosen: no second app
			} else if (lastTouchOnSideApp) {
				me.aap.fermata.xf.XfLog.i(TAG, "back: nothing to go back to on the side");
			} else if ((p == null) || !p.back()) {
				setTwoApps(false);
			}
			return true;
		}
		if (sideFull && splitOpen) {
			setSideFull(false);
			return true;
		}
		return false;
	}

	/** The same as {@link #backActive()}: one Back rule for every caller. */
	@Override
	public void back() {
		backActive();
	}

	/**
	 * Back to the side app if it was touched last and has an app to take it; false otherwise (its
	 * status or error screen), and Back goes to our side.
	 */
	private boolean sideBack() {
		XfSplitPane p = split;
		return splitOpen && lastTouchOnSideApp && (p != null) && p.back();
	}

	/** One step back on our side (the page's own back first); with nowhere left, the dashboard. */
	private void backOurSide() {
		if (isDashboardShown()) {
			dashboard.back();
			return;
		}
		MainActivityDelegate d = delegate();
		if (d == null) return;
		// The page's own back first (YouTube, Web); with nowhere left there, the dashboard.
		if (d.getActiveFragment() instanceof XfNavigable n) {
			if (!n.xfBack()) showDashboard();
		} else {
			d.onBackPressed();
		}
	}

	@Override
	public void showDashboard() {
		XfProjDashboard d = dashboard;
		if (d == null) return;
		setSideFull(false); // our side is asked for: out from under the side app
		setTwoApps(false);
		// The mini player's binder may have come (or changed) since the dashboard was last shown.
		playbackBindTries = 0;
		bindPlayback();
		d.refresh();
		d.setVisibility(View.VISIBLE);
		scheduleCover();
	}

	@Override
	public boolean isDashboardShown() {
		XfProjDashboard d = dashboard;
		return (d != null) && (d.getVisibility() == View.VISIBLE);
	}

	@Nullable
	private ActivityFragment page() {
		MainActivityDelegate d = isDashboardShown() ? null : delegate();
		ActivityFragment f = d == null ? null : d.getActiveFragment();
		return f != null && f.isAdded() && f.getView() != null ? f : null;
	}

	@Override
	public boolean backToDashboard() {
		try {
			ActivityFragment f = page();
			if (!(f instanceof XfNavigable) || !f.isRootPage()) return false;
			if (f.getFragmentId() != R.id.youtube_fragment) return true;
			MainActivityDelegate d = delegate();
			return d != null && !d.isVideoMode() && d.getMediaServiceBinder() != null &&
					!(d.getMediaServiceBinder().getCurrentItem() instanceof ExternalPlaybackDelegateItem);
		} catch (RuntimeException unavailable) {
			return false;
		}
	}

	@Nullable
	@Override
	public String ourSection() {
		try {
			ActivityFragment f = page();
			if (f == null) return null;
			int id = f.getFragmentId();
			return id == R.id.youtube_fragment ? "youtube" : id == R.id.web_browser_fragment ? "web" : null;
		} catch (RuntimeException unavailable) {
			return null;
		}
	}

	// The WebView subclasses and their resource IDs live in the optional web module.
	@Nullable
	private static WebView webView(View view) {
		if (view instanceof WebView web) return web;
		if (view instanceof ViewGroup group) {
			for (int i = 0; i < group.getChildCount(); i++) {
				WebView web = webView(group.getChildAt(i));
				if (web != null) return web;
			}
		}
		return null;
	}

	@Nullable
	private PlaybackSnapshot youtubePlayback(@Nullable ActivityFragment f) {
		if (!(f instanceof TopBarPlaybackContext context) || f.getFragmentId() != R.id.youtube_fragment) return null;
		MainActivityDelegate d = delegate();
		if (d == null || d.getMediaServiceBinder() == null) return null;
		PlaybackSnapshot s = d.getMediaServiceBinder().getPlaybackSnapshot();
		if (s == null || !context.usePlaybackTitle(s)) return null;
		int state = s.getState().getState();
		return state == STATE_PLAYING || state == STATE_PAUSED ? s : null;
	}

	@Nullable
	@Override
	public String nowPlayingTitle() {
		try {
			// The dashboard covers the page: what the media service plays (the mini player's title).
			if (isDashboardShown()) {
				PlaybackSnapshot s = currentPlayback(binder());
				return s == null ? null : cleanTitle(s.getDisplayTitle());
			}
			ActivityFragment f = page();
			if (f == null) return null;
			CharSequence title = null;
			if (f.getFragmentId() == R.id.youtube_fragment) {
				PlaybackSnapshot s = youtubePlayback(f);
				if (s == null) return null;
				title = s.getDisplayTitle();
			} else if (f.getFragmentId() != R.id.web_browser_fragment) return null;
			if (title == null || title.length() == 0) {
				WebView web = webView(f.getView());
				title = web == null ? null : web.getTitle();
			}
			return cleanTitle(title);
		} catch (RuntimeException unavailable) {
			return null;
		}
	}

	@Nullable
	@Override
	public String nowPlayingArt() {
		try {
			PlaybackSnapshot s = currentPlayback(binder());
			android.net.Uri art = (s == null) ? null :
					me.aap.fermata.ui.smarttop.SmartTopArtworkResolver.directArtworkUri(s.getMetadata());
			return (art == null) ? null : art.toString();
		} catch (RuntimeException unavailable) {
			return null;
		}
	}

	/** Trimmed, without YouTube's " - YouTube" page-title suffix; null if nothing is left. */
	@Nullable
	static String cleanTitle(@Nullable CharSequence title) {
		if (title == null) return null;
		String name = title.toString().trim().replaceFirst("(^|\\s+)-\\s+YouTube$", "").trim();
		return name.isEmpty() ? null : name;
	}

	@Override
	public boolean isPlaying() {
		try {
			PlaybackSnapshot s = isDashboardShown() ? currentPlayback(binder()) : youtubePlayback(page());
			return s != null && s.getState().getState() == STATE_PLAYING;
		} catch (RuntimeException unavailable) {
			return false;
		}
	}

	@Nullable
	@Override
	public String webSiteHost() {
		try {
			ActivityFragment f = page();
			if (f == null || f.getFragmentId() != R.id.web_browser_fragment) return null;
			WebView web = webView(f.getView());
			String url = web == null ? null : web.getUrl();
			String host = url == null ? null : Uri.parse(url).getHost();
			if (host != null && host.regionMatches(true, 0, "www.", 0, 4)) host = host.substring(4);
			return host == null || host.isEmpty() ? null : host;
		} catch (RuntimeException unavailable) {
			return null;
		}
	}

	@Override
	public void openYoutube() {
		MainActivityDelegate d = delegate();
		if (d == null) return;
		hideDashboard();
		// Already in YouTube: its home page.
		if (isActive(d, R.id.youtube_fragment) && (d.getActiveFragment() instanceof XfNavigable n)) n.xfHome();
		else d.showPrimaryRoot();
	}

	@Override
	public void openWeb() {
		MainActivityDelegate d = delegate();
		if (d == null) return;
		hideDashboard();
		if (isActive(d, R.id.web_browser_fragment)) return;
		showWeb(d);
	}

	@Override
	public void openFiles() {
		MainActivityDelegate d = delegate();
		if (d == null) return;
		hideDashboard();
		// The first time: Android asks on the phone to let the app see its videos.
		me.aap.fermata.xf.XfCarFiles.askVideos(d.getContext());
		if (isActive(d, R.id.folders_fragment)) return;
		d.showFragment(R.id.folders_fragment);
	}

	@Override
	public void showOurSide() {
		// The split (when open) already shows our side beside the app: only the dashboard covers it.
		FrameLayout o = overlay;
		Runnable pending = pendingAction;
		if ((o != null) && (pending != null)) o.removeCallbacks(pending);
		hideDashboard();
	}

	@Override
	public void showYoutube() {
		MainActivityDelegate d = delegate();
		if ((d != null) && isActive(d, R.id.youtube_fragment)) showOurSide();
		else openYoutube();
	}

	@Override
	public void openYoutubeHistory() {
		programAction(false);
	}

	@Override
	public void openWebBookmarks() {
		programAction(true);
	}

	/** History (YouTube) or Bookmarks (Web): in its program, opening the program first if needed. */
	private void programAction(boolean web) {
		MainActivityDelegate d = delegate();
		if (d == null) return;
		hideDashboard();
		int program = web ? R.id.web_browser_fragment : R.id.youtube_fragment;
		if (!isActive(d, program)) {
			if (web) showWeb(d);
			else d.showPrimaryRoot();
		}
		// The program's fragment needs a moment to come up after being opened (an addon enabled
		// just now loads first): tried a few times, given up if the user went elsewhere meanwhile.
		FrameLayout o = overlay;
		if (o == null) return;
		o.removeCallbacks(pendingAction);
		int[] tries = {0};
		pendingAction = new Runnable() {
			@Override
			public void run() {
				MainActivityDelegate dd = delegate();
				if ((dd == null) || isDashboardShown()) return;
				if (isActive(dd, program) && (dd.getActiveFragment() instanceof XfNavigable n)) {
					if (web) n.xfBookmarks();
					else n.xfHistory();
				} else if (++tries[0] < 8) {
					FrameLayout oo = overlay;
					if (oo != null) oo.postDelayed(this, 250);
				}
			}
		};
		o.postDelayed(pendingAction, isActive(d, program) ? 0 : 400);
	}

	private static boolean isActive(MainActivityDelegate d, int fragmentId) {
		ActivityFragment f = d.getActiveFragment();
		return (f != null) && (f.getFragmentId() == fragmentId);
	}

	private static void showWeb(MainActivityDelegate d) {
		AddonManager mgr = FermataApplication.get().getAddonManager();
		AddonInfo web = mgr.getAddonInfo(R.id.web_browser_fragment);
		if (web != null) mgr.ensureEnabled(web);
		// Not showFragment(): right after enabling, the addon isn't loaded yet.
		d.showFragmentWhenReady(R.id.web_browser_fragment);
	}

	/**
	 * The car's one Settings: a sheet over what shows now (the dashboard, a video, the web page...), which stays as
	 * it is under it; Back closes the sheet to it. The phone's Settings page is no longer opened in the car.
	 */
	@Override
	public void showSettings(@Nullable String tab) {
		FrameLayout o = overlay;
		if (o != null) XfProjSettingsSheet.show(o.getContext(), this, tab);
	}

	@Nullable
	@Override
	public String syncLabel() {
		// The projection's delay, as kept by the sync settings (the live audio path reads the same).
		return XfProjDashboard.delayLabel(XfSyncPrefs.projectionDelayMs(FermataApplication.get()));
	}

	@Override
	public int adjustSync(int deltaMs) {
		return XfSyncPrefs.adjustProjectionDelay(FermataApplication.get(), deltaMs);
	}

	@Nullable
	@Override
	public String syncProfile() {
		String t = CarLinkState.transport();
		if ("usb".equals(t)) return "USB";
		if ("wifi".equals(t)) return "Wi‑Fi";
		return null;
	}

	// ------------------------------------------------------------------ the floating mini player

	/** Our playing page in a small frame over the apps that cover our side, or null. */
	@Nullable private me.app.fermatax.auto.projui.XfProjPip pip;
	/** Closed by its own button: not shown again until our side has been on screen. */
	private boolean pipClosed;
	private boolean pipPosted;
	/** Above zero while one layout change is made of two steps: the frame is not taken down in between. */
	private int pipHold;
	/** The player's control bar, not drawn while the page is in the small frame. */
	@Nullable private View pipHiddenBar;
	private final Runnable pipUpdate = () -> {
		pipPosted = false;
		updatePip();
	};
	private final Runnable pipPlayback = this::schedulePip;
	private final me.app.fermatax.auto.projui.XfProjPip.Host pipHost = new me.app.fermatax.auto.projui.XfProjPip.Host() {
		@Override
		public void pipOpen() {
			showOurSide();
		}

		@Override
		public void pipClose() {
			try {
				FermataServiceUiBinder b = binder();
				if ((currentPlayback(b) != null) && b.isPlaying()) b.pause();
			} catch (RuntimeException unavailable) {
				Log.w(TAG, "pause failed", unavailable);
			}
			pipClosed = true;
			exitPip();
		}

		@Override
		public void pipToggle() {
			togglePlay();
			schedulePip();
		}

		@Override
		public void pipSnap(boolean left) {
			showOurSide(); // also from under the home screen
			moveOurSide(left ? SIDE_LEFT : SIDE_RIGHT);
			setOurShare(0.5f);
		}

		@Override
		public int pipLeftInset() {
			XfProjRail rl = rail;
			return (rl == null) ? 0 : rl.inset();
		}
	};

	/** Phone apps cover all of our side (one over the whole screen, or two side by side). */
	private boolean pipCovered() {
		return splitOpen && (sideFull || twoApps);
	}

	/** Our side shows again: the page goes back at once (no empty frame in between). */
	private void pipChanged() {
		if (pipHold > 0) return; // the second step tells
		if ((pip != null) && !pipCovered()) exitPip();
		schedulePip();
	}

	private void schedulePip() {
		FrameLayout o = overlay;
		if ((o == null) || pipPosted) return;
		// Nothing to show, hide or update.
		if ((pip == null) && !pipCovered()) {
			pipClosed = false;
			return;
		}
		pipPosted = true;
		o.post(pipUpdate);
	}

	/**
	 * The page that could go into the mini player, also under the home screen: YouTube. (The browser's
	 * pages do not report their playback to the app: not known whether one plays.)
	 */
	@Nullable
	private ActivityFragment pipPage() {
		MainActivityDelegate d = delegate();
		ActivityFragment f = (d == null) ? null : d.getActiveFragment();
		if ((f == null) || !f.isAdded() || (f.getView() == null)) return null;
		int id = f.getFragmentId();
		return (id == R.id.youtube_fragment) ? f : null;
	}

	private boolean pipPlays() {
		try {
			PlaybackSnapshot s = currentPlayback(binder());
			if (s == null) return false;
			int st = s.getState().getState();
			return (st == STATE_PLAYING) || (st == PlaybackStateCompat.STATE_BUFFERING);
		} catch (RuntimeException unavailable) {
			return false;
		}
	}

	private void updatePip() {
		if ((overlay == null) || (activity == null)) return;
		if (!pipCovered()) {
			pipClosed = false;
			exitPip();
			return;
		}
		me.app.fermatax.auto.projui.XfProjPip p = pip;
		if (p != null) {
			boolean has;
			try {
				ActivityFragment f = pipPage();
				has = (f != null) && (youtubePlayback(f) != null);
			} catch (RuntimeException unavailable) {
				has = false;
			}
			// Stopped, or the page is another one now: nothing its buttons could act on.
			if (!has) exitPip();
			// It stays while paused (another app took the sound): its play button gives the sound back.
			else {
				p.setPlaying(pipPlays());
				pipChrome(true); // a page loaded meanwhile draws its badge again
			}
			return;
		}
		if (pipClosed) return;
		try {
			ActivityFragment f = pipPage();
			if (f == null) return;
			PlaybackSnapshot s = youtubePlayback(f);
			if ((s == null) || (s.getState().getState() != STATE_PLAYING)) return;
		} catch (RuntimeException unavailable) {
			return;
		}
		enterPip();
	}

	private void enterPip() {
		FrameLayout o = overlay, c = content, side = ourSideView;
		SplitRow r = row;
		if ((o == null) || (c == null) || (side == null) || (r == null) || (c.getParent() != side)) return;
		if ((o.getWidth() <= 0) || (o.getHeight() <= 0)) return;
		me.app.fermatax.auto.projui.XfProjPip p;
		try {
			p = new me.app.fermatax.auto.projui.XfProjPip(o.getContext(), prefs(), pipHost);
			c.removeCallbacks(coverCheck);
			side.removeView(c);
			c.setVisibility(View.VISIBLE);
			p.setContent(c);
			// Above the apps, below the message banners, the call card and the menus.
			o.addView(p, o.indexOfChild(r) + 1, new FrameLayout.LayoutParams(1, 1));
		} catch (RuntimeException ex) {
			Log.e(TAG, "mini player failed", ex);
			if (c.getParent() instanceof ViewGroup g) g.removeView(c);
			side.addView(c, 0, matchParent());
			return;
		}
		pip = p;
		p.setPlaying(true);
		pipChrome(true);
		c.post(() -> relayout(c));
		me.aap.fermata.xf.XfLog.i(TAG, "mini player shown over the apps");
	}

	/** The style that hides the page's own sync badge and hints while it is in the small frame. */
	private static final String PIP_HIDE_JS = "(function(){var d=document,s=d.getElementById('xf-pip-style');"
			+ "if(s)return;s=d.createElement('style');s.id='xf-pip-style';"
			+ "s.textContent='#xf-delay-ui,#xf-hint{display:none!important}';"
			+ "(d.head||d.documentElement).appendChild(s);})()";
	private static final String PIP_SHOW_JS =
			"(function(){var s=document.getElementById('xf-pip-style');if(s)s.remove();})()";

	/**
	 * The small frame shows the picture only: the player's control bar and the page's sync badge are
	 * not drawn in it (its own pause button is enough), and come back with the page.
	 */
	private void pipChrome(boolean hide) {
		try {
			// The bar that was hidden is the one shown again, also when the car UI is going away.
			View old = pipHiddenBar;
			pipHiddenBar = null;
			if (old != null) old.setAlpha(1f);
			if (hide) {
				MainActivityDelegate d = delegate();
				View cp = (d == null) ? null : d.getControlPanel();
				if (cp != null) {
					cp.setAlpha(0f);
					pipHiddenBar = cp;
				}
			}
			FrameLayout c = content;
			if (c != null) pipChrome(c, hide ? PIP_HIDE_JS : PIP_SHOW_JS);
		} catch (RuntimeException ex) {
			Log.w(TAG, "mini player: page chrome", ex);
		}
	}

	private static void pipChrome(View v, String js) {
		if (v instanceof android.webkit.WebView w) {
			w.evaluateJavascript(js, null);
		} else if (v instanceof ViewGroup g) {
			for (int i = 0; i < g.getChildCount(); i++) pipChrome(g.getChildAt(i), js);
		}
	}

	/** Our page back in its own place; main thread only. */
	private void exitPip() {
		me.app.fermatax.auto.projui.XfProjPip p = pip;
		if (p == null) return;
		pip = null;
		FrameLayout c = content, side = ourSideView;
		try {
			pipChrome(false);
			p.release();
			if (p.getParent() instanceof ViewGroup g) g.removeView(p);
			if ((c != null) && (side != null)) {
				if (c.getParent() instanceof ViewGroup g) g.removeView(c);
				side.addView(c, 0, matchParent());
				c.post(() -> relayout(c));
				// Under the home screen it need not be drawn, as before.
				if (isDashboardShown()) scheduleCover();
			}
		} catch (RuntimeException ex) {
			Log.e(TAG, "mini player: putting the page back failed", ex);
		}
		me.aap.fermata.xf.XfLog.i(TAG, "mini player gone");
	}

	// ------------------------------------------------------------------ playback (the dashboard's mini player)

	private final java.util.concurrent.CopyOnWriteArraySet<Runnable> playbackListeners =
			new java.util.concurrent.CopyOnWriteArraySet<>();
	/** The binder playbackBridge listens to (the broadcaster keeps listeners weakly: this field holds it). */
	@Nullable private FermataServiceUiBinder playbackBinder;
	private int playbackBindTries;
	private final Runnable playbackBindRetry = this::bindPlayback;
	private final FermataServiceUiBinder.Listener playbackBridge = new FermataServiceUiBinder.Listener() {
		@Override
		public void onPlayableChanged(MediaLib.PlayableItem oldItem, MediaLib.PlayableItem newItem) {
			firePlayback();
		}

		@Override
		public void onPlaybackStateChanged(PlaybackStateCompat state) {
			firePlayback();
		}

		@Override
		public void onPlaybackMetadataChanged(PlaybackSnapshot snapshot) {
			firePlayback();
		}

		@Override
		public void onPlaybackStopped() {
			firePlayback();
		}

		@Override
		public void onPlaybackTimelineChanged(PlaybackTimelineSnapshot snapshot) {
			firePlayback();
		}
	};

	@Nullable
	private FermataServiceUiBinder binder() {
		MainActivityDelegate d = delegate();
		return d == null ? null : d.getMediaServiceBinder();
	}

	/** Listens to the car UI's media binder once there is one (the car UI starts after the dashboard). */
	private void bindPlayback() {
		FrameLayout o = overlay;
		if (o != null) o.removeCallbacks(playbackBindRetry);
		if (playbackListeners.isEmpty()) {
			unbindPlayback();
			return;
		}
		FermataServiceUiBinder b = binder();
		if (b != playbackBinder) {
			unbindPlayback();
			if (b != null) {
				b.addBroadcastListener(playbackBridge);
				playbackBinder = b;
				playbackBindTries = 0;
				firePlayback();
			}
		}
		// Not bound yet: try every 0.5 s for 20 s (the car UI may still be starting), then every 2 s while
		// someone listens.
		if (playbackBinder == null && o != null) {
			o.postDelayed(playbackBindRetry, ++playbackBindTries < 40 ? 500 : 2000);
		}
	}

	private void unbindPlayback() {
		FermataServiceUiBinder b = playbackBinder;
		playbackBinder = null;
		if (b != null) b.removeBroadcastListener(playbackBridge);
	}

	private void firePlayback() {
		for (Runnable r : playbackListeners) r.run();
	}

	/** What plays or pauses now, or null. */
	@Nullable
	private PlaybackSnapshot currentPlayback(@Nullable FermataServiceUiBinder b) {
		if (b == null) return null;
		PlaybackSnapshot s = b.getPlaybackSnapshot();
		if (s == null || s.getItem() == null || s.getState() == null) return null;
		int state = s.getState().getState();
		return state == STATE_PLAYING || state == STATE_PAUSED || state == PlaybackStateCompat.STATE_BUFFERING ? s : null;
	}

	@Override
	public void togglePlay() {
		try {
			FermataServiceUiBinder b = binder();
			if (currentPlayback(b) == null) return;
			if (b.isPlaying()) b.pause();
			else b.play();
		} catch (RuntimeException unavailable) {
			Log.w(TAG, "play/pause failed", unavailable);
		}
	}

	@Override
	public void resumePlay() {
		if (linkLost) {
			playOursAgain = true; // nobody would hear it now
			return;
		}
		try {
			FermataServiceUiBinder b = binder();
			if (currentPlayback(b) == null) return;
			b.play();
		} catch (RuntimeException unavailable) {
			Log.w(TAG, "play failed", unavailable);
		}
	}

	@Override
	public void seekBy(long deltaMs) {
		try {
			FermataServiceUiBinder b = binder();
			long[] pos = playbackPosition(b);
			if (pos == null) return;
			long to = Math.max(0L, pos[0] + deltaMs);
			if (pos[1] > 0L) to = Math.min(to, pos[1]);
			// The guarded seek (only if the same item still plays in the same session), as the car header does.
			if (b.seekToIfCurrent(b.captureControlSeekToken(), to)) return;
			PlaybackSnapshot s = currentPlayback(b);
			if (s != null && pos[1] > 0L && (s.getState().getActions() & PlaybackStateCompat.ACTION_SEEK_TO) != 0L) {
				b.seekTo(to);
			}
		} catch (RuntimeException unavailable) {
			Log.w(TAG, "seek failed", unavailable);
		}
	}

	@Nullable
	@Override
	public long[] playbackPosition() {
		try {
			return playbackPosition(binder());
		} catch (RuntimeException unavailable) {
			return null;
		}
	}

	@Nullable
	private long[] playbackPosition(@Nullable FermataServiceUiBinder b) {
		PlaybackSnapshot s = currentPlayback(b);
		if (s == null) return null;
		PlaybackStateCompat st = s.getState();
		long duration = 0L;
		android.support.v4.media.MediaMetadataCompat meta = s.getMetadata();
		if (meta != null) duration = Math.max(0L, meta.getLong(android.support.v4.media.MediaMetadataCompat.METADATA_KEY_DURATION));
		PlaybackTimelineSnapshot timeline = b.getPlaybackTimelineSnapshot();
		if (duration <= 0L && timeline != null && timeline.item() == s.getItem()) duration = timeline.durationMillis();
		return new long[]{livePosition(st.getState(), st.getPosition(), st.getLastPositionUpdateTime(),
				st.getPlaybackSpeed(), android.os.SystemClock.elapsedRealtime(), duration), duration};
	}

	/** The position now: the state's last position, moved on by the time since while playing; within [0, duration]. */
	static long livePosition(int state, long position, long updatedAt, float speed, long now, long duration) {
		long pos = Math.max(0L, position);
		if (state == STATE_PLAYING && updatedAt > 0L && now > updatedAt) {
			pos += (long) ((now - updatedAt) * (speed > 0f ? speed : 1f));
		}
		return duration > 0L ? Math.min(pos, duration) : pos;
	}

	@Override
	public void addPlaybackListener(@NonNull Runnable r) {
		if (playbackListeners.add(r)) {
			playbackBindTries = 0;
			bindPlayback();
		}
	}

	@Override
	public void removePlaybackListener(@NonNull Runnable r) {
		if (playbackListeners.remove(r) && playbackListeners.isEmpty()) bindPlayback();
	}

	@Override
	public void moveOurSide(int side) {
		setSideFull(false); // our side is asked for: it shows again
		setTwoApps(false);
		if (side == SIDE_LEFT) setSplitSwapped(false);
		else if (side == SIDE_RIGHT) setSplitSwapped(true);
		if (splitOpen) return;
		// The split was closed: it opens with the default side app (it may have changed in settings).
		XfSplitPane p = split;
		if (p != null) {
			String app = XfSplitPane.savedApp(p.getContext());
			if (!app.equals(p.app())) p.openApp(app);
		}
		setSplitOpen(true);
	}

	@Override
	public void openSideApp(@NonNull String pkg, int side) {
		XfSplitPane p = split;
		if (p == null) return;
		XfSplitPane s = secondPane;
		if (twoApps && (s != null) && pkg.equals(s.app()) && !pkg.equals(p.app())) {
			// Shown as the second app (Gemini's route needs it on the side display): the side app in its place,
			// never on both displays.
			if (side == SIDE_DEFAULT) side = splitSwapped ? SIDE_RIGHT : SIDE_LEFT;
			setTwoApps(false);
		}
		// The app on the left means our side on the right.
		if (side == SIDE_LEFT) setSplitSwapped(true);
		else if (side == SIDE_RIGHT) setSplitSwapped(false);
		p.openApp(pkg);
		if (!splitOpen) setSplitOpen(true);
		opened(pkg);
	}

	/** The call's screen on the side: its package, and what the side showed before the call. */
	@Nullable private String callScreen, beforeCallApp;
	private boolean beforeCallOpen, callLeftByUser;
	private int callRequest;

	@Override
	public void showCallScreen(@NonNull String pkg, @Nullable android.app.PendingIntent content,
			@NonNull java.util.function.Consumer<Boolean> shown) {
		XfSplitPane p = split;
		// The user closed the side or put another app there during this call: the card until it ends.
		if (pkg.equals(callScreen) && !splitOpen) callLeftByUser = true;
		if (p == null || pkg.isEmpty() || callLeftByUser) {
			shown.accept(false);
			return;
		}
		if (callScreen == null) {
			beforeCallApp = p.app();
			beforeCallOpen = splitOpen;
		}
		callScreen = pkg;
		int request = ++callRequest;
		// Opened without a tap: only the phone's own (system) call screen app's notification, not any app's
		// that merely calls itself a call.
		if (content != null && !isSystemApp(pkg)) content = null;
		p.showTask(pkg, content, here -> {
			// Neither moved nor opened from the call's notification: the side goes back, the card stays.
			// A replaced request (a newer one, or the user's own app) leaves the side as it is now.
			if (!here && request == callRequest) restoreAfterCall();
			shown.accept(here);
		});
		if (!splitOpen) setSplitOpen(true);
	}

	@Override
	public boolean dashboardShows(@NonNull me.aap.fermata.xf.XfNotifState.Message m) {
		XfProjDashboard d = dashboard;
		return (d != null) && d.shows(m);
	}

	@Override
	public void replyTo(@NonNull me.aap.fermata.xf.XfNotifState.Message m) {
		if (banner instanceof XfProjNotifBanner b) b.reply(m);
	}

	@Override
	public void openMessage(@NonNull String pkg, @Nullable android.app.PendingIntent content) {
		XfSplitPane p = split;
		if (p == null || pkg.isEmpty()) return;
		// A call's screen on the side stays: the message opens on the phone's own side only after the call.
		if (callScreen != null && callScreen.equals(p.app())) return;
		p.openContent(pkg, content);
		if (!splitOpen) setSplitOpen(true);
		addRecent(pkg);
	}

	private static boolean isSystemApp(String pkg) {
		try {
			android.content.pm.ApplicationInfo ai = FermataApplication.get().getPackageManager().getApplicationInfo(pkg, 0);
			return (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
		} catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
			return false;
		}
	}

	@Override
	public void callScreenEnded() {
		callRequest++;
		restoreAfterCall();
		callLeftByUser = false;
	}

	private void restoreAfterCall() {
		String pkg = callScreen;
		callScreen = null;
		XfSplitPane p = split;
		if (pkg == null || p == null) return;
		if (!pkg.equals(p.app())) { // the user opened something else meanwhile
			callLeftByUser = true;
			return;
		}
		if (beforeCallApp != null) p.openApp(beforeCallApp);
		if (!beforeCallOpen) setSplitOpen(false);
	}

	/** Newest first, at most 4, for the menu's recent apps. */
	private void addRecent(String pkg) {
		SharedPreferences p = prefs();
		StringBuilder sb = new StringBuilder(pkg);
		int n = 1;
		for (String s : p.getString(PREF_RECENT_APPS, "").split(",")) {
			if (n >= XfProjPlan.MAX_RECENT) break;
			s = s.trim();
			if (s.isEmpty() || s.equals(pkg)) continue;
			sb.append(',').append(s);
			n++;
		}
		p.edit().putString(PREF_RECENT_APPS, sb.toString()).apply();
	}

	@Nullable
	@Override
	public String sideApp() {
		XfSplitPane p = split;
		return (splitOpen && (p != null)) ? p.app() : null;
	}

	@Nullable
	@Override
	public String dialerApp() {
		try {
			TelecomManager tm = FermataApplication.get().getSystemService(TelecomManager.class);
			return (tm == null) ? null : tm.getDefaultDialerPackage();
		} catch (RuntimeException ex) {
			return null;
		}
	}

	@Override
	public boolean isSwapped() {
		return splitSwapped;
	}

	@Override
	public void closeSplit() {
		setSplitOpen(false);
	}

	@Override
	public void onSettingsChanged() {
		FrameLayout ov = overlay;
		if ((ov != null) && (XfProjRail.on(prefs()) != (rail != null))) {
			// The other menu was chosen.
			java.util.List<View> kids = new java.util.ArrayList<>();
			for (int i = 0; i < ov.getChildCount(); i++) kids.add(ov.getChildAt(i));
			if (rail != null) rail.detach();
			if (menu != null) menu.detach();
			rail = null;
			menu = null;
			attachMenu(ov.getContext());
			// What lay over the old menu (the settings being touched now) stays over the new one.
			boolean over = false;
			for (View k : kids) {
				if (k.getParent() != ov) over = true;
				else if (over) k.bringToFront();
			}
			menuIslandMoved();
		}
		XfProjMenu m = menu;
		if (m != null) m.applySettings();
		XfProjRail rl = rail;
		if (rl != null) rl.applySettings();
		applyRailInset();
		XfProjDashboard d = dashboard;
		if (d != null) d.refresh();
		setSplitFraction(prefs().getFloat(PREF_SPLIT_FRACTION, splitFraction));
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		if (as != null) as.applySettings();
	}

	@Nullable
	@Override
	public android.graphics.Rect menuIslandRect() {
		XfProjMenu m = menu;
		return (m == null) ? null : m.islandRect();
	}

	@Override
	public void menuIslandMoved() {
		XfProjDashboard d = dashboard;
		if (d != null) d.avoidIsland();
		// The side app's bar keeps clear of the island too (SplitRow.barTopClearOfIsland).
		View r = row;
		if (r != null) r.requestLayout();
	}

	private void attachMenu(Context wc) {
		if (XfProjRail.on(prefs)) {
			rail = new XfProjRail(wc, this);
			rail.attach();
		} else {
			menu = new XfProjMenu(wc, this);
			menu.attach();
		}
		// The "open the side" tab gives way to the side menu on its edge.
		SplitRow r = row;
		if (r != null) r.applyState();
		applyRailInset();
	}

	@Override
	public void railInsetChanged() {
		applyRailInset();
		SplitRow r = row;
		if (r != null) r.menuChanged();
	}

	/** The home screen keeps clear of the side menu while it is the window on the menu's (left) edge. */
	private void applyRailInset() {
		XfProjDashboard d = dashboard;
		XfProjRail rl = rail;
		boolean atEdge = !splitOpen || !splitSwapped;
		int px = ((rl != null) && atEdge) ? rl.inset() : 0;
		// The files pages keep clear of it too (they are upstream pages: told, not padded here).
		me.aap.fermata.xf.XfCarFiles.setLeftInset(px);
		if (d == null) return;
		// Padding, not a margin: its background still covers our page under it.
		if (d.getPaddingLeft() != px) d.setPadding(px, d.getPaddingTop(), d.getPaddingRight(), d.getPaddingBottom());
	}

	/**
	 * One rule for every path that opens a phone app (2026-12-21): its own place and width (SIDE_DEFAULT), or
	 * the side asked for. The side app is at the left when splitSwapped; our side (the dashboard, our page, or
	 * the second app over it) at the other side.
	 */
	@Override
	public void openAppAt(@NonNull String pkg, int side) {
		XfSplitPane p = split;
		if ((p == null) || pkg.isEmpty()) return;
		if (side == SIDE_DEFAULT) {
			String at = appPlace(pkg);
			if ("f".equals(at)) {
				openAppFull(pkg);
				return;
			}
			side = "l".equals(at) ? SIDE_LEFT : "r".equals(at) ? SIDE_RIGHT : SIDE_DEFAULT;
		}
		float share = appShare(pkg);
		XfSplitPane s = secondPane;
		boolean second = twoApps && (s != null);
		// Already shown: only its side and width.
		if (second && pkg.equals(s.app())) {
			if (side != SIDE_DEFAULT) setSplitSwapped(side == SIDE_RIGHT);
			if (share > 0f) setSplitFraction(share);
			opened(pkg);
			return;
		}
		if (splitOpen && pkg.equals(p.app())) {
			if (!sideFull) {
				if (side != SIDE_DEFAULT) setSplitSwapped(side == SIDE_LEFT);
				if (share > 0f) setSplitFraction(1f - share);
			}
			opened(pkg);
			return;
		}
		if (sideFull) setSideFull(false);
		boolean two = splitOpen && me.app.fermatax.auto.carapps.CarDisplayClient.get().hasSecondDisplay();
		// The side of the screen the side app is on now holds the asked side.
		boolean sideAppThere = (side != SIDE_DEFAULT) && ((side == SIDE_LEFT) == splitSwapped);
		if (two && second) {
			// Two apps: the new one replaces the one on its side (no side of its own: the second one).
			if (sideAppThere) {
				openSideApp(pkg, SIDE_DEFAULT);
				if (share > 0f) setSplitFraction(1f - share);
			} else {
				openSecond(s, pkg);
				if (share > 0f) setSplitFraction(share);
			}
			return;
		}
		if (two) {
			// The side app and our side: the new app takes our side's place (our page's video goes to the mini
			// player); when its side is the side app's, the side app moves over.
			boolean wasSwapped = splitSwapped;
			if (sideAppThere) setSplitSwapped(!splitSwapped);
			setTwoApps(true);
			XfSplitPane n = secondPane;
			if (twoApps && (n != null)) {
				openSecond(n, pkg);
				if (share > 0f) setSplitFraction(share);
				return;
			}
			setSplitSwapped(wasSwapped);
		}
		// The split closed, or no second app here: the side app, on its side (none: where the side app is).
		openSideApp(pkg, side);
		if (share > 0f) setSplitFraction(1f - share);
	}

	private void openSecond(@NonNull XfSplitPane s, @NonNull String pkg) {
		s.closePicker();
		s.openApp(pkg);
		opened(pkg);
		me.aap.fermata.xf.XfLog.i(TAG, "second app opened beside the side app");
	}

	/** pkg was opened or asked for again: it leads the recent apps; the phone app's missed-call dot is seen. */
	private void opened(@NonNull String pkg) {
		addRecent(pkg);
		if (pkg.equals(dialerApp())) me.aap.fermata.xf.XfCallState.get().clearMissed();
	}

	/**
	 * The side app closed with a second app beside it: that app stays where it is (now as the side app, its
	 * width kept) and the dashboard comes back in the closed one's place. False without a second app.
	 */
	private boolean secondTakesSide() {
		XfSplitPane p = split, s = secondPane;
		if (!splitOpen || !twoApps || (p == null) || (s == null) || s.app().isEmpty()) return false;
		String pkg = s.app();
		float share = splitFraction; // the second app's (our side's) share
		boolean onLeft = !splitSwapped;
		pipHold++;
		try {
			setTwoApps(false);
		} finally {
			pipHold--;
		}
		p.openApp(pkg);
		setSplitSwapped(onLeft);
		setSplitFraction(1f - share);
		showDashboard();
		me.aap.fermata.xf.XfLog.i(TAG, "side app closed: the second app stays, the dashboard is back");
		return true;
	}

	@Override
	public void sideAppClosed() {
		if (!secondTakesSide()) closeSplit();
	}

	@Override
	public void setOurShare(float share) {
		if (splitOpen && !sideFull) setSplitFraction(share);
	}

	@Override
	public void openAppFull(@NonNull String pkg) {
		openSideApp(pkg, SIDE_DEFAULT);
		setSideFull(true);
	}

	@Override
	public void startVoiceAssistant() {
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		if (as != null) as.voiceButton();
	}

	/** Back's first step: closes the topmost layer (the edge menu, the settings sheet, the side's app picker). */
	private boolean closeTopOverlay() {
		// The wait for an unlock: cancelled (a running Gemini ends only with End or the voice key).
		me.app.fermatax.auto.assistant.XfAssistant as = assistant;
		if ((as != null) && as.back()) return true;
		XfProjMenu m = menu;
		if ((m != null) && m.isShowing()) return m.onBackKey();
		XfProjRail rl = rail;
		if ((rl != null) && rl.isShowing()) return rl.onBackKey();
		FrameLayout o = overlay;
		if ((o != null) && XfProjSettingsSheet.onBackKey(o)) return true;
		if ((o != null) && me.app.fermatax.auto.projui.XfProjReplyComposer.onBackKey(o)) return true;
		XfSplitPane p = split;
		return splitOpen && (p != null) && p.closePicker();
	}

	@NonNull
	@Override
	public FrameLayout overlayRoot() {
		FrameLayout o = overlay;
		if (o == null) throw new IllegalStateException("projection UI not started");
		return o;
	}

	// ------------------------------------------------------------------ CarActivityHost

	@Override
	public void finish() {
		if (finishing || stopping) return;
		finishing = true;
		// The user left the car UI: close it after the current call, then let the projection know.
		android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
		h.post(() -> {
			teardown();
			Runnable r = onExit;
			if (r != null) r.run();
		});
	}

	@Override
	public boolean isFinishing() {
		return finishing;
	}

	@Override
	public boolean isStopped() {
		return stopped;
	}

	@Override
	public boolean hasWindowFocus() {
		return focused;
	}

	@Override
	public Window getWindow() {
		CarWindow w = window;
		return (w == null) ? null : w.getWindow();
	}

	@Override
	public LayoutInflater getLayoutInflater() {
		if (inflater == null) {
			// Views get the car activity as their context (its theme, its delegate), like on Android Auto.
			LayoutInflater li = LayoutInflater.from(window.getContext()).cloneInContext(activity);
			try {
				if (li.getFactory() == null) li.setFactory(activity);
			} catch (Throwable ignore) {
			}
			inflater = li;
		}
		return inflater;
	}

	@Override
	public void setContentView(int layoutResID) {
		FrameLayout c = content;
		if (c == null) return; // after the projection's end
		c.removeAllViews();
		getLayoutInflater().inflate(layoutResID, c, true);
	}

	@Override
	public void setContentView(View view) {
		setContentView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT));
	}

	@Override
	public void setContentView(View view, ViewGroup.LayoutParams params) {
		FrameLayout c = content;
		if (c == null) return; // after the projection's end
		c.removeAllViews();
		c.addView(view, params);
	}

	@Override
	public View findViewById(int id) {
		FrameLayout c = content;
		return (c == null) ? null : c.findViewById(id);
	}

	@Override
	public Intent getIntent() {
		return intent;
	}

	@Override
	public void setIntent(Intent intent) {
		this.intent = intent;
	}

	@Override
	public int getMaxFrameRate() {
		return (info == null) ? 30 : info.getFps();
	}

	@Override
	public int getPowerState() {
		return 0;
	}

	@Override
	public Object getNonConfigurationInstance() {
		return null;
	}

	@Override
	public void onSaveInstanceState(Bundle state) {
	}

	@Override
	public void onRestoreInstanceState(Bundle state) {
	}

	@Override
	public void setIgnoreConfigChanges(int changes) {
	}

	@Override
	public void enableWindowTransparency() {
	}

	@Override
	public Object getCarActivityService() {
		return null;
	}

	@Override
	public void startCarProjectionActivity(Intent intent) throws CarNotConnectedException {
		throw new CarNotConnectedException("Projection mode has no other car activities");
	}

	@Override
	public Object getCarManager(String name) throws CarNotSupportedException {
		if ("info".equals(name)) return carInfoManager();
		throw new CarNotSupportedException(name);
	}

	@Override
	public InputManager getInputManager() {
		// Text input uses the app's own car keyboard (CarKeyboardOverlay), not the car's.
		return NO_INPUT;
	}

	private CarInfoManager carInfoManager() {
		String name = (info == null) ? "" : info.getHeadUnitName();
		CarInfoManager.CarInfo carInfo = (CarInfoManager.CarInfo) Proxy.newProxyInstance(
				CarInfoManager.CarInfo.class.getClassLoader(), new Class<?>[]{CarInfoManager.CarInfo.class},
				(p, m, args) -> {
					Class<?> t = m.getReturnType();
					if (t == String.class) return name;
					if (t == int.class) return 0;
					if (t == boolean.class) return false;
					return null;
				});
		return (CarInfoManager) Proxy.newProxyInstance(CarInfoManager.class.getClassLoader(),
				new Class<?>[]{CarInfoManager.class},
				(p, m, args) -> "loadCarInfo".equals(m.getName()) ? carInfo : null);
	}

	private static final InputManager NO_INPUT = new InputManager() {
		@Override
		public boolean isCurrentCarEditable(CarEditable editable) {
			return false;
		}

		@Override
		public boolean isInputActive() {
			return false;
		}

		@Override
		public boolean isValid() {
			return false;
		}

		@Override
		public void startInput(CarEditable editable) {
		}

		@Override
		public void stopInput() {
		}
	};

	// ------------------------------------------------------------------ window

	/** Magnets for the divider: our side's share snaps to a third, a half or two thirds. */
	private static final float[] MAGNETS = {1f / 3f, 0.5f, 2f / 3f};
	/** How close to a magnet (a share of the width) the divider snaps to it. */
	private static final float MAGNET_RANGE = 0.016f;
	/** A release faster than this (dp/s) is a fling: projected 160 ms ahead onto the nearest magnet. */
	private static final float FLING_DPS = 600f;
	/** Past the limits the divider follows the finger at this rate (rubber band). */
	private static final float RUBBER_BAND = 0.25f;

	private static float clamp01(float v) {
		return Math.max(0f, Math.min(1f, v));
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}

	private static int alpha255(float a) {
		return Math.round(255 * clamp01(a));
	}

	/**
	 * Our car UI | divider | the other app (or the other way round, {@link #splitSwapped}), every
	 * visible side measured EXACTLY (the car UI's DrawerLayout requires it). {@link #splitFraction} is
	 * our car UI's share of the width; with the split closed it takes it all.
	 * <p>
	 * On top: a handle on the divider (drag to resize, tap for the side app's controls), a bar at the
	 * top of the app's side (its apps, swap the sides, close) or, with the split closed, a tab at the
	 * edge where the app was (tap or drag inwards to open).
	 * <p>
	 * Motion (docs/review/animations.claude.md §3, §4.1-4.3, §4.10): only translation, scale, alpha and
	 * drawn values are animated; the side app's SurfaceView (and so its VirtualDisplay) is resized at
	 * most once per action, under its veil, and nothing over it gets a hardware layer. A drag moves only
	 * a drawn veil and the handle; the layout changes once, on release.
	 */
	@SuppressLint("ViewConstructor")
	private final class SplitRow extends ViewGroup {
		private final View left;
		private final View divider;
		private final View right;
		private final DragVeil veil;
		private final Grip handle;
		private final Grip tab;
		private final PaneBar bar;
		/** Our side's window buttons. */
		private final PaneBar ourBar;
		private final float dp;
		/** Bumped by every split change: a replaced animation's end or first-frame step does nothing. */
		private int gen;
		/** The pane slides out: until then it keeps its old rect, so its surface keeps its size. */
		private boolean closing;
		private int lastAppL;
		private int lastAppR;
		private int lastDx;
		/** Where the divider is laid out now: a drag moves the handle relative to it. */
		private int layoutDx;
		private boolean tabDrag;
		private float dragF;
		/** The finger's share before the rubber band and the magnets. */
		private float dragRaw;
		private boolean dragCloses;
		private float dragSnap = Float.NaN;

		/** left: our car UI, right: the other app's side (unless swapped). */
		SplitRow(Context ctx, View left, View divider, View right) {
			super(ctx);
			this.left = left;
			this.divider = divider;
			this.right = right;
			// The car display's density.
			dp = ctx.getResources().getDisplayMetrics().density;
			veil = new DragVeil(ctx);
			handle = new Grip(ctx, false);
			tab = new Grip(ctx, true);
			bar = new PaneBar(ctx, false);
			ourBar = new PaneBar(ctx, true);
			// A tap on the handle shows the side app's controls; it never closes the side (no undo for that).
			handle.setContentDescription("Resize split");
			handle.setOnClickListener(v -> bar.toggle());
			tab.setContentDescription("Open side app");
			tab.setOnClickListener(v -> setSplitOpen(true));
			XfMotion.press(handle);
			XfMotion.press(tab);
			addView(left);
			addView(divider);
			addView(right);
			// Drawn last, so on top of both sides.
			addView(veil);
			addView(handle);
			addView(tab);
			addView(bar);
			addView(ourBar);
			applyState();
		}

		@Override
		public boolean dispatchTouchEvent(MotionEvent event) {
			if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
				// Only a touch inside one of the panes picks it: the split's own controls leave it as it was.
				float x = event.getX(), y = event.getY();
				if (!onControl(x, y)) {
					if (splitOpen && inside(right, x, y)) lastTouchOnSideApp = true;
					else if (inside(left, x, y)) lastTouchOnSideApp = false;
				}
			}
			return super.dispatchTouchEvent(event);
		}

		@Override
		public boolean onInterceptTouchEvent(MotionEvent e) {
			// A pane sliding out takes no touches: they would reach an app that is going away.
			if (!closing || (e.getActionMasked() != MotionEvent.ACTION_DOWN)) return false;
			float tx = right.getTranslationX();
			return (e.getX() >= right.getLeft() + tx) && (e.getX() < right.getRight() + tx);
		}

		/** Whether (x, y) is on v as drawn now: its translation and scale (mid-swap, mid-slide) included. */
		private boolean inside(View v, float x, float y) {
			if (v.getVisibility() != VISIBLE) return false;
			float sx = v.getScaleX(), sy = v.getScaleY();
			float l = v.getX() + v.getPivotX() * (1f - sx);
			float t = v.getY() + v.getPivotY() * (1f - sy);
			return (x >= l) && (x < l + v.getWidth() * sx) && (y >= t) && (y < t + v.getHeight() * sy);
		}

		private boolean onControl(float x, float y) {
			return inside(handle, x, y) || inside(tab, x, y) ||
					((bar.getVisibility() == VISIBLE) && bar.hits(x - bar.getX(), y - bar.getY())) ||
					((ourBar.getVisibility() == VISIBLE) && ourBar.hits(x - ourBar.getX(), y - ourBar.getY()));
		}

		// -------------------------------------------------------------- state and motion

		/** The split's state at once: visibility and one layout (the side app's display is resized at most once). */
		private void applyState() {
			boolean open = splitOpen;
			int pane = (open || closing) ? VISIBLE : GONE;
			divider.setVisibility(pane);
			right.setVisibility(pane);
			handle.setVisibility(pane);
			bar.setVisibility(pane);
			boolean full = open && sideFull;
			// Our window's buttons only beside the side app: alone, our pages keep their own look.
			ourBar.setVisibility((open && !full) ? VISIBLE : GONE);
			ourBar.collapse(true);
			if (full) {
				divider.setVisibility(GONE);
				handle.setVisibility(GONE);
			}
			// Hidden, not resized: our page and its video stay as they are under the app.
			left.setVisibility(full ? INVISIBLE : VISIBLE);
			bar.collapse(true);
			// With the side menu on the left edge, a tab there would lie under it: its pinned apps open the side.
			tab.setVisibility((open || ((rail != null) && splitSwapped)) ? GONE : VISIBLE);
			tab.invalidate();
			requestLayout();
		}

		private boolean mayAnimate() {
			return isAttachedToWindow() && isLaidOut() && (getWidth() > 0) && !XfMotion.reduced(getContext());
		}

		private void reset(View v) {
			v.animate().cancel();
			v.setTranslationX(0f);
			v.setTranslationY(0f);
			v.setScaleX(1f);
			v.setScaleY(1f);
			v.setAlpha(1f);
		}

		/** Ends every split animation where it is: the views are then exactly what applyState() shows. */
		private void settle() {
			gen++;
			closing = false;
			reset(left);
			reset(divider);
			reset(right);
			reset(handle);
			reset(tab);
			reset(bar);
			reset(ourBar);
		}

		/** The side menu folded or came back: the windows' buttons rest with it. */
		void menuChanged() {
			bar.menuChanged();
			ourBar.menuChanged();
		}

		/** For the projection's end: nothing left running. */
		void stopMotion() {
			// A drag in progress ends here: its later ACTION_CANCEL must not restart anything.
			handle.abortGesture();
			tab.abortGesture();
			handle.setSnapHit(false);
			settle();
			veil.stop();
			veil.hideNow();
			bar.collapse(true);
		}

		/** Runs r just before the first frame after the pending layout, unless another split change came first. */
		private void onFirstFrame(int g, Runnable r) {
			getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
				@Override
				public boolean onPreDraw() {
					ViewTreeObserver o = getViewTreeObserver();
					if (o.isAlive()) o.removeOnPreDrawListener(this);
					if (g == gen) r.run();
					return true;
				}
			});
		}

		/** Off its edge: the pane's translation that hides it. */
		private float paneOffset(int paneWidth) {
			float off = paneWidth + DIVIDER_PX;
			return splitSwapped ? -off : off;
		}

		private void popIn(View v, long delay, long ms) {
			v.setAlpha(0f);
			v.setScaleX(.6f);
			v.setScaleY(.6f);
			v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(delay).setDuration(ms)
					.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
		}

		/**
		 * §4.1 open: one layout under the pane's veil, then the pane slides in from its edge (300 ms), the
		 * divider grows from its centre, the handle and the bar pop in, and the veil lifts after the
		 * pane's first frame. Reopened while sliding out, it comes back from where it is.
		 */
		void animateOpen() {
			boolean sliding = closing && (right.getVisibility() == VISIBLE);
			float paneTx = right.getTranslationX();
			float dividerScale = divider.getScaleY();
			boolean animate = mayAnimate();
			settle();
			int g = gen;
			XfSplitPane p = split;
			if (p != null) p.showVeil();
			applyState();
			if (p != null) p.liftVeilAfterFirstFrame(210);
			if (!animate) return;
			onFirstFrame(g, () -> {
				right.setTranslationX(sliding ? paneTx : paneOffset(right.getWidth()));
				right.animate().translationX(0f).setStartDelay(0).setDuration(300)
						.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
				divider.setScaleY(sliding ? dividerScale : 0f);
				divider.setAlpha(sliding ? dividerScale : 0f);
				divider.animate().scaleY(1f).alpha(1f).setStartDelay(80).setDuration(220)
						.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
				popIn(handle, 150, 200);
				bar.setAlpha(0f);
				bar.setTranslationY(-30 * dp);
				bar.animate().alpha(1f).translationY(0f).setStartDelay(170).setDuration(220)
						.setInterpolator(XfMotion.EMPHASIZED_DECEL).withLayer().start();
			});
		}

		/**
		 * §4.1 close: our side takes the full width at once while the pane, at its old size, slides out over
		 * it (220 ms); only then does it go GONE (and its surface away). The edge tab slides in at +200 ms.
		 */
		void animateClose() {
			boolean animate = mayAnimate() && (right.getVisibility() == VISIBLE) && right.isLaidOut() &&
					(lastAppR > lastAppL);
			float paneTx = right.getTranslationX();
			float handleTx = handle.getTranslationX();
			settle();
			if (!animate) {
				applyState();
				return;
			}
			int g = gen;
			closing = true;
			applyState();
			right.setTranslationX(paneTx);
			right.animate().translationX(paneOffset(lastAppR - lastAppL)).setStartDelay(0).setDuration(220)
					.setInterpolator(XfMotion.EMPHASIZED_ACCEL).withEndAction(() -> {
						if (g != gen) return;
						closing = false;
						applyState();
						reset(right);
						reset(divider);
						reset(handle);
						reset(bar);
					}).start();
			divider.animate().scaleY(0f).alpha(0f).setStartDelay(0).setDuration(150)
					.setInterpolator(XfMotion.EMPHASIZED_ACCEL).start();
			handle.setTranslationX(handleTx);
			handle.animate().alpha(0f).scaleX(.6f).scaleY(.6f).setStartDelay(0).setDuration(120)
					.setInterpolator(XfMotion.EMPHASIZED_ACCEL).start();
			bar.animate().alpha(0f).translationY(-30 * dp).setStartDelay(0).setDuration(120)
					.setInterpolator(XfMotion.EMPHASIZED_ACCEL).withLayer().start();
			tab.setAlpha(0f);
			tab.setTranslationX((splitSwapped ? -36 : 36) * dp);
			tab.animate().alpha(1f).translationX(0f).setStartDelay(200).setDuration(220)
					.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
		}

		/**
		 * §4.2 swap: the sizes stay, so it is a pure translation (340 ms), the pane passing over our side
		 * (no dip: either side may show a video surface); the divider, the handle and the bar come back
		 * in the last 30 %. With the split closed the tab just changes edge.
		 */
		void animateSwap() {
			boolean animate = mayAnimate() && splitOpen && (right.getVisibility() == VISIBLE) && right.isLaidOut();
			boolean fadeTab = !splitOpen && mayAnimate();
			// On screen now (with any open or swap still running), before settle() resets the translations.
			float oldL = left.getX();
			float oldR = right.getX();
			settle();
			int g = gen;
			applyState();
			if (fadeTab) {
				tab.setAlpha(0f);
				tab.animate().alpha(1f).setStartDelay(0).setDuration(160).setInterpolator(XfMotion.STANDARD).start();
			}
			if (!animate) return;
			onFirstFrame(g, () -> {
				// Both sides can show a video surface (our player, the side app): translation only, never
				// a layer, scale or alpha. From where they are on screen, so a swap mid-way does not jump.
				right.setTranslationX(oldR - right.getLeft());
				right.animate().translationX(0f).setStartDelay(0).setDuration(340).setInterpolator(XfMotion.STANDARD).start();
				left.setTranslationX(oldL - left.getLeft());
				left.animate().translationX(0f).setStartDelay(0).setDuration(340).setInterpolator(XfMotion.STANDARD).start();
				divider.setAlpha(0f);
				divider.animate().alpha(1f).setStartDelay(240).setDuration(100).setInterpolator(XfMotion.STANDARD).start();
				bar.setAlpha(0f);
				bar.animate().alpha(1f).setStartDelay(250).setDuration(110).setInterpolator(XfMotion.STANDARD)
						.withLayer().start();
				popIn(handle, 250, 110);
			});
		}

		/** A new share while open (the settings): one layout under the pane's veil. */
		void resize() {
			settle();
			XfSplitPane p = split;
			if (p != null) p.showVeil();
			applyState();
			if (p != null) p.liftVeilAfterFirstFrame(0);
		}

		/** A drag's release: the state at once, its veils cover the change. */
		void applyNow() {
			settle();
			applyState();
		}

		// -------------------------------------------------------------- divider drag (§4.3)

		/** The divider's x with our side's share f, not rounded (the drag's drawing). */
		private float dxFor(float f) {
			float ourW = (getWidth() - DIVIDER_PX) * f;
			return splitSwapped ? (getWidth() - DIVIDER_PX - ourW) : ourW;
		}

		/** The divider's x as laid out with our side's share f. */
		private int dxAt(float f) {
			int w = getWidth();
			return dividerX(w, leftWidth(w, f));
		}

		void beginDrag(boolean fromTab) {
			tabDrag = fromTab;
			dragSnap = Float.NaN;
			dragCloses = false;
			dragF = splitFraction;
			dragRaw = fromTab ? 1f : splitFraction;
			bar.collapse(true);
			if (fromTab) {
				tab.animate().alpha(0f).setStartDelay(0).setDuration(XfMotion.dur(getContext(), 120)).start();
			} else {
				bar.animate().alpha(0f).setStartDelay(0).setDuration(XfMotion.dur(getContext(), 100)).withLayer().start();
			}
			veil.begin(fromTab ? (splitSwapped ? 0f : getWidth()) : layoutDx);
		}

		/** The finger at x: rubber band past the limits, magnets, the close zone; drawn only. */
		void dragTo(float x) {
			float raw = fractionAt(x);
			float f = raw;
			if (f < MIN_FRACTION) f = MIN_FRACTION - (MIN_FRACTION - f) * RUBBER_BAND;
			else if (f > MAX_FRACTION) f = MAX_FRACTION + (Math.min(f, 1f) - MAX_FRACTION) * RUBBER_BAND;
			float snap = Float.NaN;
			for (float m : MAGNETS) {
				if (Math.abs(f - m) < MAGNET_RANGE) {
					f = m;
					snap = m;
				}
			}
			if (Float.compare(snap, dragSnap) != 0) {
				dragSnap = snap;
				handle.setSnapHit(!Float.isNaN(snap));
			}
			dragF = f;
			dragRaw = raw;
			dragCloses = !tabDrag && (raw > CLOSE_FRACTION);
			float dx = dxFor(f);
			veil.setDx(dx, dragCloses);
			if (!tabDrag) handle.setTranslationX(dx - layoutDx);
		}

		/**
		 * The release: a fling goes to the magnet it is heading for; then ONE setSplit (one layout, one
		 * VirtualDisplay resize under the veils), and the drawn divider springs to its place.
		 */
		void endDrag(float velocityX, boolean cancel) {
			handle.setSnapHit(false);
			dragSnap = Float.NaN;
			if (dragCloses && !cancel) {
				veil.fadeOut(160);
				setSplitOpen(false);
				return;
			}
			if (!splitOpen && (cancel || (tabDrag && (dragRaw > CLOSE_FRACTION)))) {
				// The tab let go still in the close zone at its edge: stays closed.
				veil.fadeOut(120);
				tab.animate().alpha(1f).setStartDelay(0).setDuration(XfMotion.dur(getContext(), 160)).start();
				return;
			}
			float target = cancel ? splitFraction : clampFraction(dragF);
			float v = cancel ? 0f : velocityX;
			if (Math.abs(v) > FLING_DPS * dp) {
				float perMs = v / 1000f / Math.max(1, getWidth() - DIVIDER_PX) * (splitSwapped ? -1f : 1f);
				float projected = target + perMs * 160f;
				float best = MAGNETS[0];
				for (float m : MAGNETS) if (Math.abs(m - projected) < Math.abs(best - projected)) best = m;
				target = clampFraction(best);
			}
			float from = veil.dx;
			XfSplitPane p = split;
			boolean change = !cancel && (!splitOpen || (target != splitFraction));
			if (change && (p != null)) p.showVeil();
			if (!cancel) setSplit(true, target, true);
			if (change && (p != null)) p.liftVeilAfterFirstFrame(70);
			bar.setAlpha(0f);
			veil.springTo(from, dxAt(splitFraction), v);
		}

		// -------------------------------------------------------------- measure / layout

		private int leftWidth(int w, float fraction) {
			return Math.max(0, Math.min(w - DIVIDER_PX, Math.round((w - DIVIDER_PX) * fraction)));
		}

		/** Our car UI's share with the divider under a finger at x. */
		float fractionAt(float x) {
			int w = getWidth() - DIVIDER_PX;
			if (w <= 0) return splitFraction;
			float f = (x - DIVIDER_PX / 2f) / w;
			return splitSwapped ? (1f - f) : f;
		}

		/** Where the divider starts with our car UI ourW wide. */
		private int dividerX(int w, int ourW) {
			return splitSwapped ? (w - DIVIDER_PX - ourW) : ourW;
		}

		private int exactly(int size) {
			return MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
		}

		private int px(int dps) {
			return Math.max(1, Math.round(dps * dp));
		}

		@Override
		protected void onMeasure(int widthSpec, int heightSpec) {
			int w = MeasureSpec.getSize(widthSpec);
			int h = MeasureSpec.getSize(heightSpec);
			int hs = exactly(h);
			int gh = exactly(Math.min(h, px(128)));
			int appW;
			if (splitOpen) {
				int lw = leftWidth(w, splitFraction);
				appW = sideFull ? w : (w - lw - DIVIDER_PX);
				left.measure(exactly(lw), hs);
			} else {
				// Sliding out, the pane keeps its old size: its surface (and the app's display) is not resized.
				appW = closing ? Math.max(0, lastAppR - lastAppL) : 0;
				left.measure(exactly(w), hs);
			}
			if (splitOpen || closing) {
				right.measure(exactly(appW), hs);
				divider.measure(exactly(DIVIDER_PX), hs);
				// Hit areas ≥ 56 dp; the drawing stays slim.
				handle.measure(exactly(px(64)), gh);
				bar.measure(MeasureSpec.makeMeasureSpec(appW, MeasureSpec.AT_MOST),
						MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
				ourBar.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w - appW - DIVIDER_PX), MeasureSpec.AT_MOST),
						MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
			}
			tab.measure(exactly(px(56)), gh);
			veil.measure(exactly(w), hs);
			setMeasuredDimension(w, h);
		}

		@Override
		protected void onLayout(boolean changed, int l, int t, int r, int b) {
			int w = r - l;
			int h = b - t;
			veil.layout(0, 0, w, h);
			if (splitOpen) {
				int ourW = leftWidth(w, splitFraction);
				int dx = dividerX(w, ourW);
				// Moving a side keeps its size: the other app's display is not re-created.
				int appL = (splitSwapped || sideFull) ? 0 : (dx + DIVIDER_PX);
				int appR = (splitSwapped && !sideFull) ? dx : w;
				int ourL = splitSwapped ? (dx + DIVIDER_PX) : 0;
				left.layout(ourL, 0, ourL + ourW, h);
				layoutPane(appL, appR, dx, h);
				layoutBar(ourBar, ourL, ourL + ourW);
				lastAppL = appL;
				lastAppR = appR;
				lastDx = dx;
			} else {
				left.layout(0, 0, w, h);
				if (closing) layoutPane(lastAppL, lastAppR, lastDx, h);
			}
			layoutGrip(tab, splitSwapped ? 0 : (w - tab.getMeasuredWidth()), h);
		}

		private void layoutPane(int appL, int appR, int dx, int h) {
			layoutDx = dx;
			divider.layout(dx, 0, dx + DIVIDER_PX, h);
			right.layout(appL, 0, appR, h);
			layoutGrip(handle, dx + (DIVIDER_PX - handle.getMeasuredWidth()) / 2, h);
			layoutBar(bar, appL, appR);
		}

		/** A window's buttons: at the middle of its top. */
		private void layoutBar(PaneBar b, int l, int r) {
			int bx = l + (r - l - b.getMeasuredWidth()) / 2;
			int by = barTopClearOfIsland(bx, bx + b.getMeasuredWidth(), b.rowHeight());
			b.layout(bx, by, bx + b.getMeasuredWidth(), by + b.getMeasuredHeight());
		}

		/**
		 * The menu island floats at the top of its edge: over a side app on that edge it sat right on the
		 * side app's bar (choose app, swap, close), which then could not be reached. The bar moves down
		 * under the island when they would overlap.
		 */
		private int barTopClearOfIsland(int l, int r, int bh) {
			android.graphics.Rect isle = menuIslandRect();
			if (isle == null) return 0;
			int[] at = new int[2];
			getLocationInWindow(at);
			isle.offset(-at[0], -at[1]);
			return android.graphics.Rect.intersects(isle, new android.graphics.Rect(l, 0, r, bh))
					? isle.bottom + px(4) : 0;
		}

		private void layoutGrip(View g, int x, int h) {
			// The tab sits in the upper part: the menu rail is in the middle of an edge.
			int top = (g == tab) ? Math.max(0, h / 4 - g.getMeasuredHeight() / 2) : (h - g.getMeasuredHeight()) / 2;
			g.layout(x, top, x + g.getMeasuredWidth(), top + g.getMeasuredHeight());
		}

		/**
		 * §4.3: what a divider drag shows instead of resizing anything per frame. Both sides are covered
		 * by a card each (ours with the logo, the side app with its icon), split at the finger; past the
		 * close zone the app's card shrinks to a sliver with ×. Drawn only (onDraw, never a layout), and
		 * each side's pixels are drawn once, so the sides fade without an offscreen layer.
		 */
		@SuppressLint("ViewConstructor")
		private final class DragVeil extends View {
			private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
			private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
			private final Path path = new Path();
			private final RectF card = new RectF();
			private final RectF badgeRect = new RectF();
			private final Matrix matrix = new Matrix();
			private final Shader glow = new RadialGradient(0f, 0f, 1f, 0x20FF9F43, 0x00FF9F43, Shader.TileMode.CLAMP);
			private final Shader logo = new SweepGradient(0f, 0f,
					new int[]{0xFFFF9F43, 0xFFFF6A3D, 0xFF4F8DFF, 0xFFFF9F43}, null);
			private final FloatPropertyCompat<DragVeil> dxProperty = new FloatPropertyCompat<DragVeil>("dragDx") {
				@Override
				public float getValue(DragVeil v) {
					return v.dx;
				}

				@Override
				public void setValue(DragVeil v, float value) {
					v.springStep(value);
				}
			};
			/** The drawn divider's x (row coordinates). */
			float dx;
			private boolean closes;
			private float ourA;
			private float appA;
			private float springTarget;
			private boolean lifted;
			@Nullable private ValueAnimator fade;
			@Nullable private SpringAnimation spring;
			@Nullable private String iconFor;
			@Nullable private Drawable icon;
			@Nullable private String name;

			DragVeil(Context ctx) {
				super(ctx);
				setVisibility(INVISIBLE);
				setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
				label.setColor(0xFFCFD8E6);
				label.setTextAlign(Paint.Align.CENTER);
				label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
				label.setLetterSpacing(.04f);
				label.setTextSize(14 * ctx.getResources().getDisplayMetrics().scaledDensity);
			}

			@Override
			public boolean hasOverlappingRendering() {
				return false;
			}

			void begin(float startDx) {
				stop();
				loadApp();
				if (getVisibility() != VISIBLE) {
					ourA = 0f;
					appA = 0f;
					dx = startDx;
				}
				closes = false;
				setVisibility(VISIBLE);
				fade(1f, 120, 1f, 0, 120, null);
			}

			void setDx(float x, boolean closes) {
				dx = x;
				this.closes = closes;
				invalidate();
			}

			void stop() {
				ValueAnimator f = fade;
				fade = null;
				if (f != null) f.cancel();
				SpringAnimation s = spring;
				spring = null;
				if (s != null) s.cancel();
			}

			void hideNow() {
				ourA = 0f;
				appA = 0f;
				setVisibility(INVISIBLE);
			}

			void fadeOut(long ms) {
				SpringAnimation s = spring;
				spring = null;
				if (s != null) s.cancel();
				fade(0f, ms, 0f, 0, ms, this::hideNow);
			}

			/** The drawn divider springs from the finger to its laid-out place (overshoot is fine: a drawing). */
			void springTo(float from, float to, float velocity) {
				// The fade-in (a quick flick) goes on: lift() replaces it once settled.
				SpringAnimation old = spring;
				spring = null;
				if (old != null) old.cancel();
				springTarget = to;
				lifted = false;
				closes = false;
				if (XfMotion.reduced(getContext()) || ((Math.abs(from - to) < 1f) && (Math.abs(velocity) < 1f))) {
					springStep(to);
					handle.setTranslationX(0f);
					lift();
					return;
				}
				dx = from;
				SpringAnimation s = new SpringAnimation(this, dxProperty, to);
				s.getSpring().setStiffness(XfMotion.SPRING_SETTLE[0]).setDampingRatio(XfMotion.SPRING_SETTLE[1]);
				s.setStartValue(from);
				s.setStartVelocity(velocity);
				s.addEndListener((a, canceled, value, v) -> {
					if (canceled) return;
					handle.setTranslationX(0f);
					lift();
				});
				spring = s;
				s.start();
			}

			private void springStep(float x) {
				dx = x;
				invalidate();
				// Relative to where the handle is laid out after the release's one layout.
				handle.setTranslationX(x - springTarget);
				if (Math.abs(x - springTarget) < 6 * dp) lift();
			}

			/** Settled: our card fades to the live side (140 ms), the app's after its first frame (+70 ms, 160 ms). */
			private void lift() {
				if (lifted) return;
				lifted = true;
				fade(0f, 140, 0f, 70, 160, this::hideNow);
				Context c = getContext();
				bar.animate().alpha(1f).setStartDelay(XfMotion.delay(c, 120)).setDuration(XfMotion.dur(c, 160))
						.withLayer().start();
			}

			private void fade(float ourTo, long ourMs, float appTo, long appDelay, long appMs, @Nullable Runnable end) {
				ValueAnimator old = fade;
				fade = null;
				if (old != null) old.cancel();
				Context c = getContext();
				long om = XfMotion.dur(c, ourMs);
				long ad = XfMotion.delay(c, appDelay);
				long am = XfMotion.dur(c, appMs);
				long total = Math.max(om, ad + am);
				float our0 = ourA;
				float app0 = appA;
				ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
				a.setDuration(total);
				a.setInterpolator(new LinearInterpolator());
				a.addUpdateListener(x -> {
					float t = x.getAnimatedFraction() * total;
					ourA = lerp(our0, ourTo, clamp01(t / om));
					appA = lerp(app0, appTo, clamp01((t - ad) / am));
					invalidate();
				});
				if (end != null) {
					a.addListener(new AnimatorListenerAdapter() {
						private boolean cancelled;

						@Override
						public void onAnimationCancel(Animator animation) {
							cancelled = true;
						}

						@Override
						public void onAnimationEnd(Animator animation) {
							if (!cancelled) end.run();
						}
					});
				}
				fade = a;
				a.start();
			}

			/** The side app's icon and name, read once per app (not logged). */
			private void loadApp() {
				XfSplitPane p = split;
				String pkg = (p == null) ? null : p.app();
				if ((pkg == null) || pkg.equals(iconFor)) return;
				iconFor = pkg;
				icon = null;
				name = null;
				try {
					android.content.pm.PackageManager pm = getContext().getPackageManager();
					android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
					icon = ai.loadIcon(pm).mutate();
					name = ai.loadLabel(pm).toString();
				} catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignore) {
				}
			}

			@Override
			protected void onDraw(@NonNull Canvas c) {
				float w = getWidth();
				float h = getHeight();
				float oL, oR, aL, aR;
				if (closes) {
					float s = 72 * dp;
					if (splitSwapped) {
						aL = 0;
						aR = s;
						oL = s + DIVIDER_PX;
						oR = w;
					} else {
						oL = 0;
						oR = w - s - DIVIDER_PX;
						aL = w - s;
						aR = w;
					}
				} else if (splitSwapped) {
					aL = 0;
					aR = dx;
					oL = dx + DIVIDER_PX;
					oR = w;
				} else {
					oL = 0;
					oR = dx;
					aL = dx + DIVIDER_PX;
					aR = w;
				}
				// The gap between the cards: black under whichever side is more opaque.
				paint.setShader(null);
				paint.setStyle(Paint.Style.FILL);
				paint.setColor(Color.BLACK);
				paint.setAlpha(alpha255(Math.max(ourA, appA)));
				if (splitSwapped) c.drawRect(aR, 0, oL, h, paint);
				else c.drawRect(oR, 0, aL, h, paint);
				side(c, oL, oR, h, ourA, true);
				side(c, aL, aR, h, appA, false);
			}

			private void side(Canvas c, float l, float r, float h, float a, boolean ours) {
				if ((a <= 0f) || (r <= l)) return;
				float in = 6 * dp;
				float rad = 22 * dp;
				card.set(l + in, in, r - in, h - in);
				boolean hasCard = (card.width() > 0) && (card.height() > 0);
				// Black around the card, each pixel once (even-odd), so no layer is needed to fade it.
				path.rewind();
				path.setFillType(Path.FillType.EVEN_ODD);
				path.addRect(l, 0, r, h, Path.Direction.CW);
				if (hasCard) path.addRoundRect(card, rad, rad, Path.Direction.CW);
				paint.setShader(null);
				paint.setColor(Color.BLACK);
				paint.setAlpha(alpha255(a));
				c.drawPath(path, paint);
				if (!hasCard) return;
				paint.setColor(ours ? 0xFF12161D : (closes ? 0xFF2A1216 : 0xFF0D1A2C));
				paint.setAlpha(alpha255(a));
				c.drawRoundRect(card, rad, rad, paint);
				c.save();
				c.clipRect(card);
				if (ours) {
					// A faint orange glow from the top, as on the dashboard.
					matrix.setScale(card.width() * .6f, card.height() * .85f);
					matrix.postTranslate(card.left + card.width() * .3f, card.top);
					glow.setLocalMatrix(matrix);
					paint.setShader(glow);
					paint.setColor(Color.WHITE);
					paint.setAlpha(alpha255(a));
					c.drawRect(card, paint);
					paint.setShader(null);
					badge(c, a, "xFermata", true);
				} else if (closes) {
					float cx = card.centerX(), cy = card.centerY();
					paint.setColor(0x33FF5B5B);
					paint.setAlpha(alpha255(a * 0x33 / 255f));
					c.drawCircle(cx, cy, 26 * dp, paint);
					paint.setStyle(Paint.Style.STROKE);
					paint.setStrokeCap(Paint.Cap.ROUND);
					paint.setStrokeWidth(2.5f * dp);
					paint.setColor(0xFFFFB4B4);
					paint.setAlpha(alpha255(a));
					float k = 8 * dp;
					c.drawLine(cx - k, cy - k, cx + k, cy + k, paint);
					c.drawLine(cx + k, cy - k, cx - k, cy + k, paint);
					paint.setStyle(Paint.Style.FILL);
				} else {
					badge(c, a, name, false);
				}
				c.restore();
			}

			/** A 76 dp badge (our logo, or the app's icon) with its name under it, centred on the card. */
			private void badge(Canvas c, float a, @Nullable String text, boolean ours) {
				float b = 76 * dp;
				float gap = 10 * dp;
				float th = (text == null) ? 0f : (gap + label.getTextSize());
				float cx = card.centerX();
				float top = card.centerY() - (b + th) / 2f;
				badgeRect.set(cx - b / 2f, top, cx + b / 2f, top + b);
				if (ours) {
					matrix.setRotate(110f);
					matrix.postTranslate(cx, top + b / 2f);
					logo.setLocalMatrix(matrix);
					paint.setShader(logo);
					paint.setColor(Color.WHITE);
					paint.setAlpha(alpha255(a));
					c.drawRoundRect(badgeRect, 24 * dp, 24 * dp, paint);
					paint.setShader(null);
					paint.setColor(Color.WHITE);
					paint.setAlpha(alpha255(a));
					float cy = top + b / 2f;
					path.rewind();
					path.setFillType(Path.FillType.WINDING);
					path.moveTo(cx - 9 * dp, cy - 13 * dp);
					path.lineTo(cx + 14 * dp, cy);
					path.lineTo(cx - 9 * dp, cy + 13 * dp);
					path.close();
					c.drawPath(path, paint);
				} else if (icon != null) {
					Drawable d = icon;
					d.setBounds(Math.round(badgeRect.left), Math.round(badgeRect.top), Math.round(badgeRect.right),
							Math.round(badgeRect.bottom));
					d.setAlpha(alpha255(a));
					d.draw(c);
				} else {
					paint.setColor(0xFF1A73C9);
					paint.setAlpha(alpha255(a));
					c.drawRoundRect(badgeRect, 24 * dp, 24 * dp, paint);
				}
				if (text != null) {
					label.setAlpha(alpha255(a));
					c.drawText(text, cx, top + b + gap - label.ascent(), label);
				}
			}
		}

		/**
		 * A window's buttons at the middle of its top (the corners are the apps' own: Waze's sound button,
		 * the home screen's settings) (docs/design/m3-expressive.html, "Lango valdymas"):
		 * "Aa" (a phone app's size: a tap shows the four sizes under it, the one in use lit), swap the sides, the whole screen (again:
		 * back to the split), close. They rest with the side menu: while it is folded only a faint "…" is
		 * left, a tap on it brings the four back for 6 s; with the menu whole (or the old menu) the four
		 * are there. One for the side app's window and one for our side's. Drawn only; touches outside
		 * its buttons go to the window under it.
		 */
		@SuppressLint("ViewConstructor")
		private final class PaneBar extends View {
			private static final int MORE = 0, SIZE = 1, SWAP = 2, FULL = 3, CLOSE = 4, N = 5;
			/** Our side's window (the car UI, the home screen or the second phone app), not the side app's. */
			private final boolean ours;
			private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
			private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
			private final Path path = new Path();
			private final Runnable autoCollapse = () -> collapse(false);
			/** The four shown over a folded menu (after "…"). */
			private boolean open;
			/** The sizes shown under "Aa". */
			private boolean sizeOpen;
			private final Runnable closeSizes = () -> {
				sizeOpen = false;
				invalidate();
			};
			private int pressed = -1;

			PaneBar(Context ctx, boolean ours) {
				super(ctx);
				this.ours = ours;
				paint.setStrokeCap(Paint.Cap.ROUND);
				paint.setStrokeJoin(Paint.Join.ROUND);
				text.setTextAlign(Paint.Align.CENTER);
				text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
				describe();
			}

			@Override
			public boolean hasOverlappingRendering() {
				return false;
			}

			/** The side menu is folded: the buttons rest. */
			private boolean resting() {
				XfProjRail rl = rail;
				return (rl != null) && !rl.isExpanded();
			}

			private void describe() {
				String w = ours ? "Our window" : "Side app";
				setContentDescription((resting() && !open) ? w + " controls: show"
						: w + " controls: size, swap sides, whole screen, close");
			}

			/** The side menu folded or came back. */
			void menuChanged() {
				if (!resting()) collapse(true);
				describe();
				invalidate();
			}

			void toggle() {
				if (!resting()) return;
				if (open) collapse(false);
				else expand();
			}

			/** Back to rest (the argument is kept for the callers: nothing is animated). */
			void collapse(boolean instant) {
				removeCallbacks(autoCollapse);
				removeCallbacks(closeSizes);
				open = false;
				sizeOpen = false;
				pressed = -1;
				describe();
				invalidate();
			}

			private void expand() {
				removeCallbacks(autoCollapse);
				postDelayed(autoCollapse, 6000);
				open = true;
				describe();
				invalidate();
			}

			private int cell() {
				return px(52);
			}

			@Override
			protected void onMeasure(int widthSpec, int heightSpec) {
				// Tall enough for the sizes under "Aa" (nothing is drawn there, and no touch taken, until they show).
				int h = rowHeight() + XfSplitPane.SCALE_CHOICES.length * sizeRow() + px(8);
				setMeasuredDimension(resolveSize(N * cell() + px(8), widthSpec), resolveSize(h, heightSpec));
			}

			/** The buttons' row alone. */
			int rowHeight() {
				return cell() + px(16);
			}

			private int sizeRow() {
				return px(46);
			}

			private XfSplitPane sized() {
				return ours ? secondPane : split;
			}

			@Override
			protected void onDetachedFromWindow() {
				removeCallbacks(autoCollapse);
				removeCallbacks(closeSizes);
				super.onDetachedFromWindow();
			}

			/** Whether button a is drawn now. */
			private boolean shown(int a) {
				if (a == MORE) return resting();
				return !resting() || open; // (at rest only "…")
			}

			/** Whether button a does something now. */
			private boolean enabled(int a) {
				if (a == SIZE) return ours ? (twoApps && (secondPane != null)) : (split != null);
				if (a == SWAP) return !sideFull;
				return true;
			}

			/** Button a's centre x: the buttons shown now stand in a row around the middle, "…" first. */
			private float cellX(int a) {
				int n = 0, idx = 0;
				for (int i = 0; i < N; i++) {
					if (!shown(i)) continue;
					if (i < a) idx++;
					n++;
				}
				return getWidth() / 2f + cell() * (idx - (n - 1) / 2f);
			}

			private float cellY() {
				return px(8) + cell() / 2f;
			}

			private int at(float x, float y) {
				float half = cell() / 2f;
				if (sizeOpen && shown(SIZE) && (y >= rowHeight()) && (Math.abs(x - cellX(SIZE)) < px(46))) {
					// The sizes under "Aa": N + the row.
					int row = (int) ((y - rowHeight()) / sizeRow());
					return (row < XfSplitPane.SCALE_CHOICES.length) ? N + row : -1;
				}
				if (Math.abs(y - cellY()) > half + px(4)) return -1;
				for (int a = 0; a < N; a++) {
					if (shown(a) && (Math.abs(x - cellX(a)) < half)) return a;
				}
				return -1;
			}

			/** Whether a touch at (x, y) (this view's coordinates) is the bar's. */
			boolean hits(float x, float y) {
				return at(x, y) >= 0;
			}

			@SuppressLint("ClickableViewAccessibility")
			@Override
			public boolean onTouchEvent(MotionEvent e) {
				float x = e.getX(), y = e.getY();
				switch (e.getActionMasked()) {
					case MotionEvent.ACTION_DOWN:
						pressed = at(x, y);
						// Only its buttons' touches: the rest is the window's.
						if (pressed < 0) return false;
						removeCallbacks(autoCollapse);
						invalidate();
						break;
					case MotionEvent.ACTION_UP: {
						int p = pressed;
						pressed = -1;
						if (open) postDelayed(autoCollapse, 6000);
						if ((p >= N) && (p == at(x, y))) {
							XfSplitPane sp = sized();
							if (sp != null) sp.setAppScale(XfSplitPane.SCALE_CHOICES[p - N]);
							removeCallbacks(closeSizes);
							sizeOpen = false;
						} else if ((p >= 0) && (p < N) && (p == at(x, y)) && enabled(p)) {
							if (p == MORE) toggle();
							else act(p);
						}
						invalidate();
						break;
					}
					case MotionEvent.ACTION_CANCEL:
						pressed = -1;
						if (open) postDelayed(autoCollapse, 6000);
						invalidate();
						break;
				}
				return true;
			}

			private void act(int a) {
				if (a == SIZE) {
					// The sizes come out under the button; a tap on one sets it, 6 s without one puts them away.
					removeCallbacks(closeSizes);
					sizeOpen = !sizeOpen && (sized() != null);
					if (sizeOpen) postDelayed(closeSizes, 6000);
				} else if (a == SWAP) {
					setSplitSwapped(!splitSwapped);
				} else if (a == FULL) {
					// Ours over the whole screen: the side app goes (its tab or the menu brings it back).
					if (ours) setSplitOpen(false);
					else setSideFull(!sideFull);
				} else if (ours && twoApps) {
					// The second app closed: the dashboard is back in its place, the side app stays.
					showDashboard();
				} else if (ours) {
					// Our window closed: the side app has the whole screen.
					pipHold++; // one change for the mini player
					try {
						setTwoApps(false);
					} finally {
						pipHold--;
					}
					setSideFull(true);
				} else {
					// The side app closed beside a second app: that one stays, the dashboard comes back.
					if (secondTakesSide()) return;
					// The side app closed: our side has the whole screen; closed from the whole screen, the home screen.
					boolean last = sideFull;
					setSplitOpen(false);
					if (last) showDashboard();
				}
			}

			@Override
			protected void onDraw(Canvas c) {
				boolean rest = resting() && !open;
				float cy = cellY();
				for (int a = 0; a < N; a++) {
					if (!shown(a)) continue;
					float cx = cellX(a);
					boolean down = a == pressed;
					boolean lit = down || ((a == MORE) && open) || ((a == FULL) && !ours && sideFull)
							|| ((a == SIZE) && sizeOpen);
					float al = rest ? .4f : (enabled(a) ? 1f : .3f);
					paint.setStyle(Paint.Style.FILL);
					paint.setColor(lit ? 0xFF38BDF8 : 0xCC0B0D12);
					paint.setAlpha(Math.round(paint.getAlpha() * al));
					c.drawCircle(cx, cy, 22 * dp, paint);
					int fg = lit ? 0xFF04121F : 0xFFE2E8F0;
					paint.setColor(fg);
					paint.setAlpha(Math.round(255 * Math.max(al, .7f)));
					if (a == MORE) {
						for (int q = -1; q <= 1; q++) c.drawCircle(cx + q * 7 * dp, cy, 2.2f * dp, paint);
						continue;
					}
					if (a == SIZE) {
						text.setColor(fg);
						text.setAlpha(paint.getAlpha());
						text.setTextSize(17 * dp);
						c.drawText("Aa", cx, cy + text.getTextSize() * .36f, text);
						XfSplitPane sp = sizeOpen ? sized() : null;
						if (sp != null) {
							// The sizes, the one in use lit.
							int cur = sp.appScale();
							float rh = sizeRow(), hw = 42 * dp, hh = 20 * dp;
							for (int r = 0; r < XfSplitPane.SCALE_CHOICES.length; r++) {
								int v = XfSplitPane.SCALE_CHOICES[r];
								float ry = rowHeight() + rh * r + rh / 2f;
								boolean on = (v == cur) || (pressed == N + r);
								paint.setStyle(Paint.Style.FILL);
								paint.setColor(on ? 0xFF38BDF8 : 0xF00B0D12);
								c.drawRoundRect(cx - hw, ry - hh, cx + hw, ry + hh, hh, hh, paint);
								text.setColor(on ? 0xFF04121F : 0xFFE2E8F0);
								text.setTextSize(16 * dp);
								c.drawText(v + " %", cx, ry + text.getTextSize() * .36f, text);
							}
						}
						continue;
					}
					paint.setStyle(Paint.Style.STROKE);
					paint.setStrokeWidth(2.2f * dp);
					path.rewind();
					if (a == SWAP) {
						// Swap: an arrow to the right above one to the left
						float aw = 8 * dp, y1 = cy - 5 * dp, y2 = cy + 5 * dp, hd = 4 * dp;
						path.moveTo(cx - aw, y1);
						path.lineTo(cx + aw, y1);
						path.moveTo(cx + aw - hd, y1 - hd);
						path.lineTo(cx + aw, y1);
						path.lineTo(cx + aw - hd, y1 + hd);
						path.moveTo(cx + aw, y2);
						path.lineTo(cx - aw, y2);
						path.moveTo(cx - aw + hd, y2 - hd);
						path.lineTo(cx - aw, y2);
						path.lineTo(cx - aw + hd, y2 + hd);
					} else if (a == FULL) {
						// The whole screen: four corners, pointing out (or in, back to the split)
						boolean in = !ours && sideFull;
						float o = 8 * dp, n = 4 * dp, k2 = in ? -1f : 1f;
						for (int qx = -1; qx <= 1; qx += 2) {
							for (int qy = -1; qy <= 1; qy += 2) {
								float px0 = cx + qx * (in ? n : o), py0 = cy + qy * (in ? n : o);
								path.moveTo(px0 - qx * k2 * 5 * dp, py0);
								path.lineTo(px0, py0);
								path.lineTo(px0, py0 - qy * k2 * 5 * dp);
							}
						}
					} else {
						float aw = 6 * dp;
						path.moveTo(cx - aw, cy - aw);
						path.lineTo(cx + aw, cy + aw);
						path.moveTo(cx + aw, cy - aw);
						path.lineTo(cx - aw, cy + aw);
					}
					c.drawPath(path, paint);
				}
			}
		}

		/** The handle on the divider or, with the split closed, the "open" tab at the app's edge. */
		@SuppressLint("ViewConstructor")
		private final class Grip extends View {
			private final boolean isTab;
			private final int slop;
			private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
			private final Path chevron = new Path();
			private final RectF rect = new RectF();
			private float downX;
			private float downY;
			private boolean moved;
			private boolean dragging;
			private boolean snapHit;
			private float gripScale = 1f;
			@Nullable private VelocityTracker velocity;
			@Nullable private ValueAnimator pulse;

			Grip(Context ctx, boolean isTab) {
				super(ctx);
				this.isTab = isTab;
				slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
				paint.setStrokeCap(Paint.Cap.ROUND);
				paint.setStrokeJoin(Paint.Join.ROUND);
			}

			@SuppressLint("ClickableViewAccessibility")
			@Override
			public boolean onTouchEvent(MotionEvent e) {
				// Row coordinates: the handle itself follows the finger during a drag.
				float x = getLeft() + getTranslationX() + e.getX();
				switch (e.getActionMasked()) {
					case MotionEvent.ACTION_DOWN:
						getParent().requestDisallowInterceptTouchEvent(true);
						downX = x;
						downY = e.getY();
						moved = dragging = false;
						if (velocity != null) velocity.recycle();
						velocity = VelocityTracker.obtain();
						track(e);
						setPressed(true);
						invalidate();
						break;
					case MotionEvent.ACTION_MOVE: {
						// No gesture (aborted): the rest of it is ignored until the next DOWN.
						if (velocity == null) break;
						track(e);
						float dx = x - downX;
						if (Math.hypot(dx, e.getY() - downY) > slop) moved = true;
						// The tab is at an edge: only a drag inwards opens.
						float inwards = splitSwapped ? dx : -dx;
						if (!dragging && (isTab ? (inwards > slop) : (Math.abs(dx) > slop))) {
							dragging = true;
							// The press scale lets go as the drag begins; the grip stays lit while dragging.
							setPressed(false);
							beginDrag(isTab);
						}
						if (dragging) dragTo(x);
						break;
					}
					case MotionEvent.ACTION_UP: {
						track(e);
						float v = 0f;
						VelocityTracker vt = velocity;
						if (vt != null) {
							vt.computeCurrentVelocity(1000);
							v = vt.getXVelocity();
						}
						boolean drag = dragging;
						boolean tap = !moved;
						// The close zone and the magnet where the finger lifted, not at its last move (drawn only).
						if (drag) dragTo(x);
						end();
						if (drag) endDrag(v, false);
						else if (tap) performClick();
						break;
					}
					case MotionEvent.ACTION_CANCEL: {
						boolean drag = dragging;
						end();
						if (drag) endDrag(0f, true);
						break;
					}
				}
				return true;
			}

			private void track(MotionEvent e) {
				VelocityTracker vt = velocity;
				if (vt == null) return;
				MotionEvent m = MotionEvent.obtain(e);
				m.offsetLocation(getLeft() + getTranslationX(), getTop() + getTranslationY());
				vt.addMovement(m);
				m.recycle();
			}

			private void end() {
				dragging = false;
				setPressed(false);
				VelocityTracker vt = velocity;
				velocity = null;
				if (vt != null) vt.recycle();
				invalidate();
			}

			/**
			 * The projection ends (or the window detaches) mid-gesture: the gesture ends here, so a
			 * later ACTION_CANCEL does not call endDrag() and restart the spring or the bar.
			 */
			void abortGesture() {
				end();
				moved = true;
			}

			/** On a magnet: the grip turns lime and pulses once (180 ms). */
			void setSnapHit(boolean on) {
				if (snapHit == on) return;
				snapHit = on;
				ValueAnimator old = pulse;
				pulse = null;
				if (old != null) old.cancel();
				gripScale = 1f;
				if (on && !XfMotion.reduced(getContext())) {
					ValueAnimator a = ValueAnimator.ofFloat(1f, 1.18f, 1f);
					a.setDuration(180);
					a.setInterpolator(XfMotion.STANDARD);
					a.addUpdateListener(x -> {
						gripScale = (float) x.getAnimatedValue();
						invalidate();
					});
					pulse = a;
					a.start();
				}
				invalidate();
			}

			@Override
			protected void onDetachedFromWindow() {
				ValueAnimator a = pulse;
				pulse = null;
				if (a != null) a.cancel();
				abortGesture();
				super.onDetachedFromWindow();
			}

			@Override
			protected void onDraw(Canvas c) {
				float w = getWidth();
				float cy = getHeight() / 2f;
				boolean lit = isPressed() || dragging;
				paint.setStyle(Paint.Style.FILL);
				paint.setColor(0xCC0F172A);
				if (isTab) {
					c.save();
					// At the left edge: the same, mirrored
					if (splitSwapped) c.scale(-1f, 1f, w / 2f, cy);
					// Rounded on the left only: the right corners are past the view's edge.
					float r = 12 * dp;
					rect.set(w - 24 * dp, cy - 48 * dp, w + r, cy + 48 * dp);
					c.drawRoundRect(rect, r, r, paint);
					paint.setStyle(Paint.Style.STROKE);
					paint.setStrokeWidth(1f);
					paint.setColor(0x14FFFFFF);
					c.drawRoundRect(rect, r, r, paint);
					float cx = w - 12 * dp;
					chevron.rewind();
					chevron.moveTo(cx + 4 * dp, cy - 10 * dp);
					chevron.lineTo(cx - 4 * dp, cy);
					chevron.lineTo(cx + 4 * dp, cy + 10 * dp);
					paint.setStrokeWidth(3 * dp);
					paint.setColor(lit ? 0xFF38BDF8 : 0xFFE2E8F0);
					c.drawPath(chevron, paint);
					c.restore();
				} else {
					float cx = w / 2f;
					rect.set(cx - 10 * dp, cy - 48 * dp, cx + 10 * dp, cy + 48 * dp);
					c.drawRoundRect(rect, 10 * dp, 10 * dp, paint);
					paint.setStyle(Paint.Style.STROKE);
					paint.setStrokeWidth(1f);
					paint.setColor(0x12FFFFFF);
					c.drawRoundRect(rect, 10 * dp, 10 * dp, paint);
					paint.setStyle(Paint.Style.FILL);
					paint.setColor(snapHit ? 0xFFD8FBA2 : (lit ? 0xFF38BDF8 : 0xFF94A3B8));
					float half = 28 * dp * gripScale;
					c.drawRoundRect(cx - 3 * dp, cy - half, cx + 3 * dp, cy + half, 3 * dp, 3 * dp, paint);
				}
			}
		}
	}

	/** The car window on the projected display; keys and focus go to the car activity. */
	private final class CarWindow extends Presentation {
		CarWindow(Context outer, Display display) {
			super(outer, display);
		}

		@Override
		protected void onCreate(Bundle savedInstanceState) {
			super.onCreate(savedInstanceState);
			Window w = getWindow();
			w.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
			// The car screen draws its own colours: force dark turned dark backgrounds white.
			if (Build.VERSION.SDK_INT >= 29) w.getDecorView().setForceDarkAllowed(false);
		}

		/** The player asks for it in full screen; here it would keep the phone's screen on (XfCarRoot). */
		@Override
		public void onWindowAttributesChanged(@NonNull WindowManager.LayoutParams params) {
			me.app.fermatax.auto.projui.XfCarRoot.release(params);
			super.onWindowAttributesChanged(params);
		}

		@Override
		public void onWindowFocusChanged(boolean hasFocus) {
			super.onWindowFocusChanged(hasFocus);
			MainCarActivity a = activity;
			if ((a == null) || (focused == hasFocus)) return;
			focused = hasFocus;
			a.onWindowFocusChanged(hasFocus, false);
		}

		@Override
		public boolean onKeyDown(int keyCode, @NonNull KeyEvent event) {
			// The same Back as the rail's (backActive): the topmost layer, then the side app if it was
			// touched last; the dashboard has nowhere to go back to. Our car UI's own back stays the
			// activity's (its keyboard, menus and pages). The rest of a handled press is swallowed.
			if (keyCode == KEYCODE_BACK) {
				if (backHandled) return true;
				if (event.getRepeatCount() == 0) {
					boolean handled = true;
					if (closeTopOverlay()) {
						me.aap.fermata.xf.XfLog.i(TAG, "back key: top layer");
					} else if (sideBack()) {
						me.aap.fermata.xf.XfLog.i(TAG, "back key: side app");
					} else if (panesBack()) {
						me.aap.fermata.xf.XfLog.i(TAG, "back key: panes");
					} else {
						handled = isDashboardShown();
						if (handled) dashboard.back();
					}
					if (handled) {
						backHandled = true;
						return true;
					}
				}
			}
			MainCarActivity a = activity;
			if ((a != null) && a.onKeyDown(keyCode, event)) return true;
			if (keyCode == KEYCODE_BACK) {
				event.startTracking();
				return true;
			}
			return super.onKeyDown(keyCode, event);
		}

		@Override
		public boolean onKeyLongPress(int keyCode, @NonNull KeyEvent event) {
			MainCarActivity a = activity;
			return ((a != null) && a.onKeyLongPress(keyCode, event)) || super.onKeyLongPress(keyCode, event);
		}

		@Override
		public boolean onKeyUp(int keyCode, @NonNull KeyEvent event) {
			if ((keyCode == KEYCODE_BACK) && backHandled) {
				backHandled = false;
				return true;
			}
			MainCarActivity a = activity;
			if ((a != null) && a.onKeyUp(keyCode, event)) return true;
			// Back never dismisses the car window: the projection decides when it goes.
			return (keyCode == KEYCODE_BACK) || super.onKeyUp(keyCode, event);
		}

		@SuppressWarnings("deprecation")
		@Override
		public void onBackPressed() {
			if (closeTopOverlay() || sideBack() || panesBack()) return;
			if (isDashboardShown()) {
				dashboard.back();
				return;
			}
			MainCarActivity a = activity;
			if (a != null) a.onBackPressed();
		}
	}

	/** The message reply composer's keyboard and dictation: the car UI's own (XfProjCarReplyInput). */
	@Nullable
	@Override
	public me.app.fermatax.auto.projui.XfProjReplyComposer.Input replyInput() {
		MainCarActivity a = activity;
		return (a == null) ? null : new XfProjCarReplyInput(a);
	}
}
