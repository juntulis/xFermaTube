package me.aap.fermata.addon.web.yt;

import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_ERR;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_EVENT;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_ENDED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_FULLSCREEN_TAP;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PAUSED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_PLAYING;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_QUALITIES;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_READY;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_VIDEO_TOUCHED;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_PLAYBACK_INTENT;
import static me.aap.fermata.addon.web.yt.YoutubeJsInterface.JS_NAVIGATION;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.net.URI;
import java.net.URISyntaxException;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.addon.web.FermataChromeClient;
import me.aap.fermata.addon.web.FermataJsInterface;
import me.aap.fermata.addon.web.FermataWebClient;
import me.aap.fermata.addon.web.FermataWebView;
import me.aap.fermata.addon.web.WebBrowserAddon;
import me.aap.fermata.media.service.MediaSessionCallback;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.voice.VoiceSession;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.async.Promise;
import me.aap.utils.log.Log;
import me.aap.utils.pref.PreferenceStore;

/**
 * @author Andrey Pavlenko
 */
public class YoutubeWebView extends FermataWebView {
	private static final String HOME_URL = "https://m.youtube.com/";
	private static final int VOICE_RESULTS_MAX_ATTEMPTS = 12;
	private static final long VOICE_RESULTS_RETRY_MS = 350L;
	private static final int RELOAD_AUDIO_MAX_ATTEMPTS = 20;
	private static final long RELOAD_AUDIO_RETRY_MS = 300L;
	private final YoutubeReloadCoordinator reloadCoordinator = new YoutubeReloadCoordinator();
	private final YoutubeNavigationCoordinator navigation = new YoutubeNavigationCoordinator();
	private long sponsorGeneration;
	private String sponsorVideoId = "";
	private static final String PLAYBACK_SIGNAL_JS = YoutubeScripts.PLAYBACK_SIGNAL;
	private static final String AD_SKIP_JS = YoutubeScripts.AD_SKIP;
	private static final long MANUAL_FULLSCREEN_GESTURE_WINDOW_MS = 1_500L;
	private YoutubeJsInterface js;
	private YoutubeMediaEngine mediaEngine;
	private float tapX;
	private float tapY;
	private long tapTime;
	private boolean pendingVoiceSearch;
	private long pendingVoiceRequestId;
	private boolean voiceSearchCollecting;
	private int voiceSearchGeneration;
	private boolean initialPlaybackNavigationClaimed;
	private boolean clearHistoryOnNextPageCommit;
	private boolean fullscreenTapEnabled;
	private int reloadAudioGeneration, autoNextAudioGeneration;
	private boolean reloadAudioRestorePending;
	private boolean reloadAudioPageCommitted;
	private String reloadAudioVideoId = "";
	private double reloadAudioVolume = 1d;
	private boolean autoNextAudioRestorePending;
	private String autoNextAudioSourceId = "";
	private String autoNextAudioTargetId = "";
	private double autoNextAudioVolume = 1d;

	public YoutubeWebView(Context context) {
		super(context);
	}

	public YoutubeWebView(Context context, AttributeSet attrs) {
		super(context, attrs);
	}

	public YoutubeWebView(Context context, AttributeSet attrs, int defStyle) {
		super(context, attrs, defStyle);
	}

	@Override
	protected YoutubeWebView createReplacementView(Context context) {
		return new YoutubeWebView(context);
	}

	@Override
	protected FermataJsInterface createJsInterface() {
		MainActivityDelegate a = MainActivityDelegate.get(getContext());
		mediaEngine = new YoutubeMediaEngine(this, a);
		return js = new YoutubeJsInterface(this, mediaEngine);
	}

	@Override
	public void init(WebBrowserAddon addon, FermataWebClient webClient,
			FermataChromeClient chromeClient) {
		super.init(addon, webClient, chromeClient);
		YoutubeWebAudioBridge.install(this);
		navigation.open(getAddon());
		initialPlaybackNavigationClaimed = false;
		MainActivityDelegate activity = MainActivityDelegate.get(getContext());
		MediaSessionCallback callback = activity.getMediaSessionCallback();
		boolean preferredHost = getAddon().isPreferredPlaybackActivity(activity);
		getAddon().getRuntime().registerHost(this, mediaEngine, activity);
		if (preferredHost && (callback.getEngine() instanceof YoutubeSessionEngine stable) &&
				stable.belongsTo(getAddon()))
			initialPlaybackNavigationClaimed = stable.owns(mediaEngine);
		syncYoutubeTheme(isDarkTheme());
	}

	@Override
	protected void applyTheme(boolean dark) {
		super.applyTheme(dark);
		syncYoutubeTheme(dark);
	}

	public void syncYoutubeTheme(boolean dark) {
		try {
			android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
			String targetF6 = dark ? "400" : "401";
			String cookieVal = "PREF=f6=" + targetF6 + "; domain=.youtube.com; path=/";
			cm.setCookie("https://m.youtube.com", cookieVal);
			cm.setCookie("https://www.youtube.com", cookieVal);
			cm.flush();
		} catch (Throwable ignored) {}
		post(() -> evaluateJavascript(YoutubeScripts.themeSync(dark), null));
	}

	boolean consumeInitialPlaybackNavigationClaim() {
		boolean claimed = initialPlaybackNavigationClaimed;
		initialPlaybackNavigationClaimed = false;
		return claimed;
	}

	YoutubeMediaEngine getMediaEngine() {
		return mediaEngine;
	}

	@Override
	public YoutubeAddon getAddon() {
		return (YoutubeAddon) super.getAddon();
	}

	@Override
	public void onPreferenceChanged(PreferenceStore store, List<PreferenceStore.Pref<?>> prefs) {
		super.onPreferenceChanged(store, prefs);

		if (getAddon().autoHighestQualityChanged(prefs)) {
			if (getAddon().autoHighestQuality()) setHighestVideoQuality();
			else clearHighestVideoQuality();
		} else if (getAddon().xfMaxQualityChanged(prefs) && getAddon().autoHighestQuality()) {
			setHighestVideoQuality();
		}
		if (getAddon().xfMaxQualityChanged(prefs) && PROJ.equals(xfConnection())) evaluateJavascript(xfCapQualityJs(), null);
		if (getAddon().xfSyncBadgeChanged(prefs)) {
			evaluateJavascript("window.__xfBadge=" + getAddon().xfSyncBadge() +
					";window.__xfDelay&&window.__xfDelay.attach();", null);
		}
		if (getAddon().xfBadgePosChanged(prefs)) {
			evaluateJavascript("window.__xfBadgePos='" + getAddon().xfBadgePos(false) + "';", null);
		}
		if (getAddon().xfCamCorrChanged(prefs)) xfApplyCamCorr();
		if (getAddon().autoFullscreenChanged(prefs) && (mediaEngine != null))
			mediaEngine.onAutomaticEntryPreferenceChanged();

		if (YoutubeSponsorBlock.isPreferenceChanged(prefs)) {
			cancelSponsorBlock();
			injectSponsorBlock();
		}
		if (getAddon().skipAdChanged(prefs)) configureAdSkip();
	}

	@Override
	public void loadUrl(@NonNull String url) {
		// xFermaTube: no query in the log (video ids, positions, search terms).
		int query = url.indexOf('?');
		Log.d("Loading URL: " + ((query < 0) ? url : url.substring(0, query)));
		YoutubeWebAudioBridge.onDocumentNavigation(this, url);
		super.loadUrl(url);
	}

	boolean loadExplicitUrl(@NonNull String url) {
		if (mediaEngine != null && mediaEngine.routeExplicitSelection(url)) return true;
		return loadTargetUrl(url);
	}

	boolean loadTargetUrl(@NonNull String url) {
		if (!navigation.begin(true)) return false;
		armExplicitPlayback();
		loadUrl(url);
		return true;
	}

	void onMainFramePageStarted() {
		navigation.pageStarted();
	}

	long sessionGeneration() {
		return navigation.current();
	}

	@Override
	public void reload() {
		if (!BuildConfig.YT_AUDIO_RESTORE || (mediaEngine == null) ||
				!mediaEngine.isPlaybackActive()) {
			cancelReloadAudioRestore();
			super.reload();
			return;
		}

		int generation = ++reloadAudioGeneration;
		reloadAudioRestorePending = false;
		reloadAudioPageCommitted = false;
		reloadCoordinator.capture(this, generation);
	}

	int reloadAudioGeneration() {
		return reloadAudioGeneration;
	}

	void captureReloadAudioState(String value) {
		try {
			JSONObject state = new JSONObject(YoutubeScripts.decodeJavascriptString(value));
			String videoId = state.optString("id", "");
			if (state.optBoolean("playing") && state.optBoolean("audible") &&
					mediaEngine.ownsPlayback(videoId)) {
				reloadAudioVideoId = videoId;
				reloadAudioVolume = Math.max(0.01d, Math.min(1d,
						state.optDouble("volume", 1d)));
				reloadAudioRestorePending = true;
			}
		} catch (Exception error) {
			Log.d(error, "Unable to capture YouTube audio state before reload");
		}
	}

	void reloadPage() {
		super.reload();
	}

	void resetToHome() {
		if (!navigation.begin(false)) return;
		cancelReloadAudioRestore();
		cancelAutoNextAudioRestore();
		leavePlaybackPresentation();
		clearHistoryOnNextPageCommit = true;
		getAddon().setLastYoutubeUrl(HOME_URL, navigation.current());
		stopLoading();
		loadUrl(HOME_URL);
	}

	void prepareVoiceSearch(long voiceRequestId) {
		voiceSearchGeneration++;
		pendingVoiceSearch = true;
		pendingVoiceRequestId = voiceRequestId;
		voiceSearchCollecting = false;
	}

	void collectVoiceSearchResults(String url) {
		if (!pendingVoiceSearch || voiceSearchCollecting || !isVoiceSearchResultsUrl(url)) return;
		voiceSearchCollecting = true;
		collectVoiceSearchResults(voiceSearchGeneration, 0);
	}

	private void collectVoiceSearchResults(int generation, int attempt) {
		if (!isCurrentVoiceSearch(generation)) return;
		if (!isVoiceSearchResultsUrl(getUrl())) {
			finishVoiceSearch(generation);
			return;
		}
		evaluateJavascript(YoutubeScripts.VOICE_RESULTS, value -> {
			if (!isCurrentVoiceSearch(generation)) return;
			try {
				JSONArray array = new JSONArray(YoutubeScripts.decodeJavascriptString(value));
				List<VoiceSession.Option> options = new ArrayList<>(Math.min(3, array.length()));
				for (int i = 0; i < array.length() && i < 3; i++) {
					JSONObject item = array.getJSONObject(i);
					String id = item.optString("id", "");
					String title = item.optString("title", "");
					if (id.isEmpty() || title.isEmpty()) continue;
					options.add(new VoiceSession.Option("youtube:video:" + id, title,
							item.optString("channel", ""), "youtube"));
				}
				if (!options.isEmpty()) {
					long requestId = pendingVoiceRequestId;
					finishVoiceSearch(generation);
					MainActivityDelegate.get(getContext()).beginVoiceSelectionOptions(
							requestId, options);
					return;
				}
			} catch (Exception err) {
				Log.d(err, "Failed to parse YouTube voice results");
			}
			if (attempt + 1 >= VOICE_RESULTS_MAX_ATTEMPTS) {
				long requestId = pendingVoiceRequestId;
				finishVoiceSearch(generation);
				if (requestId != 0L) {
					MainActivityDelegate.get(getContext()).completeVoiceTransaction(requestId);
				}
			} else {
				postDelayed(() -> collectVoiceSearchResults(generation, attempt + 1),
						VOICE_RESULTS_RETRY_MS);
			}
		});
	}

	private boolean isCurrentVoiceSearch(int generation) {
		return pendingVoiceSearch && voiceSearchCollecting &&
				(generation == voiceSearchGeneration);
	}

	private void finishVoiceSearch(int generation) {
		if (generation != voiceSearchGeneration) return;
		pendingVoiceSearch = false;
		pendingVoiceRequestId = 0L;
		voiceSearchCollecting = false;
	}

	static boolean isVoiceSearchResultsUrl(String url) {
		if ((url == null) || url.isBlank()) return false;
		URI uri;
		try {
			uri = new URI(url);
		} catch (URISyntaxException ex) {
			return false;
		}
		String host = uri.getHost();
		return "/results".equals(uri.getPath()) && (host != null) &&
				(host.equals("youtube.com") || host.endsWith(".youtube.com"));
	}

	void playVoiceVideo(String videoId) {
		loadExplicitUrl("https://www.youtube.com/watch?v=" + videoId);
	}

	void armExplicitPlayback() {
		if (js != null) js.armExplicitPlayback();
	}

	@Override
	public boolean onTouchEvent(MotionEvent event) {
		handlePlaybackTap(event);
		return super.onTouchEvent(event);
	}

	@Override
	public void goBack() {
		MediaSessionCallback cb = MainActivityDelegate.get(getContext()).getMediaSessionCallback();
		if ((cb.getEngine() instanceof YoutubeMediaEngine) ||
				(cb.getEngine() instanceof YoutubeSessionEngine)) {
			cb.onStop();
		}
		super.goBack();
	}

	@Override
	protected void onUserExitFullScreen() {
		if (js != null) js.onUserExitFullScreen();
	}

	boolean exitPlaybackFullScreenForBack() {
		MainActivityDelegate a = MainActivityDelegate.get(getContext());
		FermataChromeClient chrome = getWebChromeClient();
		boolean browserFullScreen = (chrome != null) && chrome.isFullScreen();

		return (js != null) && js.onPlayerBack(a.isVideoMode(), browserFullScreen);
	}

	void leavePlaybackPresentation() {
		if (js != null) js.onUserExitFullScreen();
		FermataChromeClient chrome = getWebChromeClient();
		if ((chrome != null) && chrome.isFullScreen()) chrome.exitFullScreen();
		setImmersiveVideoMode(false);
		MainActivityDelegate activity = MainActivityDelegate.get(getContext());
		if (activity.isVideoMode() && (activity.getMediaSessionCallback().getEngine() == mediaEngine))
			activity.setVideoMode(false, null);
	}

	YoutubeFullscreenCoordinator.Suspension suspendPlaybackPresentation() {
		return (js == null) ? null : js.suspendFullscreenForHostInterruption();
	}

	boolean resumePlaybackPresentation(
			YoutubeFullscreenCoordinator.Suspension suspension) {
		return (js != null) && js.resumeFullscreenAfterHostInterruption(suspension);
	}

	void discardPlaybackPresentationSuspension(
			YoutubeFullscreenCoordinator.Suspension suspension) {
		if (js != null) js.discardFullscreenHostInterruption(suspension);
	}

	boolean isPlaybackPresentationSuspensionCurrent(
			YoutubeFullscreenCoordinator.Suspension suspension) {
		return (js != null) && js.isFullscreenHostInterruptionCurrent(suspension);
	}

	boolean acceptsBrowserFullScreen(long request) {
		return (js != null) && js.acceptsBrowserFullScreen(request);
	}

	boolean enterManualFullScreen() {
		return (js != null) && js.enterManualAppFullScreen();
	}

	void setFullscreenTapEnabled(boolean enabled) {
		enabled = usesAutoPlaybackBehavior() && enabled;
		if (fullscreenTapEnabled == enabled) return;
		fullscreenTapEnabled = enabled;
		evaluateJavascript("window.__fermataFullscreenTapEnabled = " + enabled + ";", null);
	}

	void onBrowserFullScreenRejected() {
		// A WebView callback may arrive after the coordinator has already entered its
		// gesture-free fallback. Reject the stale custom view without tearing down the
		// presentation that currently owns the screen.
		if ((mediaEngine != null) && mediaEngine.isFallbackFullScreenActive()) {
			setImmersiveVideoMode(true);
			return;
		}
		setImmersiveVideoMode(false);
		evaluateJavascript("(function(){if(document.fullscreenElement&&document.exitFullscreen)" +
				"document.exitFullscreen();})()", null);
	}

	void onBrowserFullScreenChanged(boolean fullScreen) {
		if (js != null) js.onBrowserFullScreenChanged(fullScreen);
	}

	private void handlePlaybackTap(MotionEvent event) {
		if (js == null) return;
		switch (event.getActionMasked()) {
			case MotionEvent.ACTION_DOWN -> {
				tapX = event.getX();
				tapY = event.getY();
				tapTime = event.getEventTime();
				return;
			}
			case MotionEvent.ACTION_UP -> {
				if (tapTime == 0L) return;
				float dx = Math.abs(event.getX() - tapX);
				float dy = Math.abs(event.getY() - tapY);
				int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
				long elapsed = event.getEventTime() - tapTime;
				tapTime = 0L;
				if ((elapsed > ViewConfiguration.getDoubleTapTimeout()) ||
						(dx > slop) || (dy > slop)) return;
			}
			case MotionEvent.ACTION_CANCEL -> {
				tapTime = 0L;
				return;
			}
			default -> {
				return;
			}
		}

		if (usesAutoPlaybackBehavior()) js.onPlaybackGesture(event.getEventTime());
		long permit = js.grantManualFullScreenEntry();
		if (permit != YoutubeFullscreenGate.NO_REQUEST) {
			postDelayed(() -> {
				if (js != null) js.expireManualFullScreenEntry(permit);
			}, MANUAL_FULLSCREEN_GESTURE_WINDOW_MS);
		}

		if (!usesAutoPlaybackBehavior()) return;
		MainActivityDelegate activity = MainActivityDelegate.get(getContext());
		if (activity.isVideoMode() && !activity.getBody().isBothMode() &&
				(activity.getMediaSessionCallback().getEngine() == mediaEngine)) {
			// JavaScript may report the same tap; the engine owns the debounce.
			js.getEngine().touched();
		}
	}

	boolean usesAutomotiveHost() {
		return runtimePolicy().automotivePresentation();
	}

	boolean usesAutoPlaybackBehavior() {
		return runtimePolicy().autoPlaybackBehavior();
	}

	private YoutubeRuntimePolicy runtimePolicy() {
		return YoutubeRuntimePolicy.resolve(BuildConfig.AUTO, getRuntimeHostMode());
	}

	@Override
	protected void pageLoaded(String uri) {
		if (!navigation.acceptsPage(uri, getUrl())) {
			Log.d("Ignoring stale YouTube page callback: " + uri);
			return;
		}
		long generation = navigation.current();
		getAddon().setLastYoutubeUrl(uri, generation);
		if (clearHistoryOnNextPageCommit) {
			clearHistoryOnNextPageCommit = false;
			post(() -> {
				clearHistory();
				notifyToolbarPageChanged();
			});
		}
		attachListeners((mediaEngine == null) ? 0L : mediaEngine.playbackGenerationSeed(), generation);
		if (mediaEngine != null) mediaEngine.onPageLoaded(uri);
		configureAdSkip();
		injectVideoDelay();
		addFocusHighlight();
		flushCookiesSoon();
		notifyToolbarPageChanged();
		evaluateJavascript("window.dispatchEvent(new Event('resize'));", null);
		if (reloadAudioRestorePending) {
			reloadAudioPageCommitted = true;
			restoreReloadAudio(0, reloadAudioGeneration);
		}
	}

	boolean acceptsPageCallback(String url) {
		return navigation.acceptsPage(url, getUrl());
	}

	void onSpaNavigation(String data) {
		YoutubeNavigationCoordinator.Navigation accepted = navigation.acceptSpa(data, getUrl());
		if (accepted == null) return;
		String url = accepted.url();
		getAddon().setLastYoutubeUrl(url, accepted.generation());
		if (mediaEngine != null) mediaEngine.onPageLoaded(url);
		collectVoiceSearchResults(url);
		notifyToolbarPageChanged();
	}

	private void notifyToolbarPageChanged() {
		MainActivityDelegate.getActivityDelegate(getContext()).onSuccess(activity -> {
			if (activity.getActiveFragment() instanceof YoutubeFragment youtube)
				youtube.onPageNavigationChanged();
		});
	}

	protected void submitForm() {
		if (!usesAutoPlaybackBehavior()) return;
		leavePlaybackPresentation();
		super.submitForm();
	}

	private void attachListeners(long seedGeneration, long sessionGeneration) {
		String scale = getAddon().getScale().prefName();
		evaluateJavascript(String.format(Locale.ROOT, """
				(function() {
				  const scale = '%s';
				  const state = window.__fermataVideoState || (window.__fermataVideoState = {});
				  if (state.observer) state.observer.disconnect();
				  state.lastUrl = location.href;
				  state.lastTitlePage = '';
				  state.lastEvent = 0;
				  state.lastSignal = '';
				  window.__fermataPlaybackGeneration = %d;
				  const sessionGeneration = %d;
				  window.__fermataFullscreenTapEnabled = %b;
				  function event(code, data) {
				    try { %s(code, data); } catch (err) {}
				  }
				  %s
				  function isVideoPage() {
				    return location.pathname === '/watch' || location.pathname.startsWith('/shorts/');
				  }
				  %s
				  function activeVideo() { return fermataActiveContentVideo(); }
				  function isActiveVideo(v) {
				    return !!v && isVideoPage() && v === activeVideo();
				  }
			  function emitState(code, v) {
			    if (!isActiveVideo(v)) return;
			    var signal = fermataVideoSignal(v);
			    if (!signal) return;
				    if ((state.lastEvent === code) && (state.lastSignal === signal)) return;
				    state.lastEvent = code;
				    state.lastSignal = signal;
				    event(code, signal);
				  }
				  function notifyState(v) {
				    if (!isActiveVideo(v)) return;
				    v.style.objectFit = scale;
				    if (!v.paused && !v.ended) emitState(%d, v);
				    else emitState(%d, v);
				    if (state.lastTitlePage !== location.href) {
				      state.lastTitlePage = location.href;
				      setTimeout(function() { retryTitle(location.href, 0); }, 250);
				    }
				  }
				  function retryTitle(page, attempt) {
				    if (location.href !== page) return;
				    var current = activeVideo();
				    if (current) notifyState(current);
				    if (attempt < 5)
				      setTimeout(function() { retryTitle(page, attempt + 1); }, 300);
				  }
				  function attachVideoListeners(v) {
				    if (!v || v.__fermataAttached) {
				      notifyState(v);
				      return;
				    }
				    v.__fermataAttached = true;
				    v.__fermataGeneration = window.__fermataPlaybackGeneration || 0;
				    v.style.objectFit = scale;
				    notifyState(v);
				    v.addEventListener('playing', function() { emitState(%d, v); });
				    v.addEventListener('pause', function() { emitState(%d, v); });
				    v.addEventListener('ended', function() {
				      var adState = window.__fermataAdState;
				      var adKey = (v.currentSrc || v.src || location.href) + ':' +
				        Math.floor((v.duration || 0) * 10);
				      if (isActiveVideo(v) && !(adState && adState.suppressEndedUntil > Date.now() &&
				          adState.suppressEndedKey === adKey)) {
				        event(%d, fermataVideoSignal(v));
				      }
				    });
				    v.addEventListener('click', function(e) {
				      if (!isActiveVideo(v)) return;
				      if (window.__fermataFullscreenTapEnabled === true) {
				        var signal = fermataVideoSignal(v);
				        if (!signal) return;
				        window.__fermataFullscreenTapEnabled = false;
				        e.preventDefault();
				        e.stopPropagation();
				        e.stopImmediatePropagation();
				        event(%d, signal);
				        return;
				      }
				      event(%d, null);
				      // xFermaTube: in immersive video mode the tap belongs to the app panel only.
				      // YouTube's hidden player would otherwise pause on a second tap within ~3 s.
				      if (%b && document.documentElement.classList.contains('fermata-yt-immersive'))
				        e.stopPropagation();
				    }, true);
				    v.addEventListener('touchend', function() {
				      if (isActiveVideo(v) && window.__fermataFullscreenTapEnabled !== true)
				        event(%d, null);
				    }, true);
				  }
				  function scan(root) {
				    if (!root) return;
				    if (root.tagName === 'VIDEO') attachVideoListeners(root);
				    if (root.querySelectorAll) root.querySelectorAll('video').forEach(attachVideoListeners);
				  }
				  function scanDocument() { scan(document); }
				  function scheduleScan(fullDocument) {
				    state.fullScanPending = state.fullScanPending || !!fullDocument;
				    if (state.scanPending) return;
				    state.scanPending = true;
				    requestAnimationFrame(function() {
				      state.scanPending = false;
				      if (state.fullScanPending) scanDocument();
				      state.fullScanPending = false;
				      notifyState(activeVideo());
				    });
				  }
				  function bindObserver() {
				    if (state.observer) state.observer.disconnect();
				    var player = document.querySelector('#movie_player, .html5-video-player');
				    var root = player || document.documentElement;
				    state.observedRoot = player || null;
				    state.observer = new MutationObserver(function(records) {
				      var nextPlayer = document.querySelector('#movie_player, .html5-video-player');
				      if (nextPlayer && nextPlayer !== state.observedRoot) bindObserver();
				      records.forEach(function(record) { record.addedNodes.forEach(scan); });
				      scheduleScan(false);
				    });
				    if (root) state.observer.observe(root, { childList: true, subtree: true });
				  }
				  scan(document);
				  bindObserver();
				  function checkUrlChange() {
				    if (state.lastUrl !== location.href) {
				      state.lastUrl = location.href;
				      state.lastTitlePage = '';
				      state.lastEvent = 0;
				      state.lastSignal = '';
				      var current = activeVideo();
				      if (current) current.__fermataGeneration =
				          Number(window.__fermataPlaybackGeneration || 0);
				      event(%d, JSON.stringify({
				        generation: sessionGeneration,
				        url: location.href
				      }));
				      scheduleScan(true);
				      setTimeout(function() { scheduleScan(true); }, 250);
				      retryTitle(location.href, 0);
				      setTimeout(function() { retryTitle(location.href, 0); }, 250);
				    }
				  }
				  if (!window.__fermataSpaNavHooked) {
				    window.__fermataSpaNavHooked = true;
				    ['popstate', 'yt-navigate-finish', 'yt-page-data-updated'].forEach(function(evt) {
				      window.addEventListener(evt, function() { setTimeout(checkUrlChange, 50); });
				    });
				    var origPush = history.pushState;
				    if (origPush) {
				      history.pushState = function() {
				        origPush.apply(this, arguments);
				        setTimeout(checkUrlChange, 50);
				      };
				    }
				    var origReplace = history.replaceState;
				    if (origReplace) {
				      history.replaceState = function() {
				        origReplace.apply(this, arguments);
				        setTimeout(checkUrlChange, 50);
				      };
				    }
				  }
				})();""", scale, Math.max(0L, seedGeneration),
				Math.max(0L, sessionGeneration), fullscreenTapEnabled,
				JS_EVENT, PLAYBACK_SIGNAL_JS, YoutubeSelectionRouting.clickScript(JS_PLAYBACK_INTENT),
				JS_VIDEO_PLAYING, JS_VIDEO_READY, JS_VIDEO_PLAYING,
				JS_VIDEO_PAUSED, JS_VIDEO_ENDED, JS_VIDEO_FULLSCREEN_TAP,
				JS_VIDEO_TOUCHED, me.aap.fermata.xf.XfConfig.YOUTUBE_ONLY, JS_VIDEO_TOUCHED,
				JS_NAVIGATION), null);
	}

	void syncPlaybackState() {
		evaluateJavascript(String.format(Locale.ROOT, """
				(function() {
				  var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');
				  if (!v) return;
				  if ((location.pathname !== '/watch') && !location.pathname.startsWith('/shorts/')) return;
				  var signal = (window.__fermataVideoSignal && window.__fermataVideoSignal(v)) || '';
				  if (!signal) return;
				  if (!v.paused && !v.ended) %s(%d, signal);
				  else %s(%d, signal);
				})();""", JS_EVENT, JS_VIDEO_PLAYING, JS_EVENT,
				JS_VIDEO_READY), null);
	}

	private void injectSponsorBlock() {
		String url = getUrl();
		me.aap.fermata.addon.web.yt.YoutubeItem item;
		try {
			item = me.aap.fermata.addon.web.yt.YoutubeItem.fromPageUrl(url, "", 0L);
		} catch (IllegalArgumentException ignored) {
			cancelSponsorBlock();
			return;
		}
		loadSponsorBlock(item);
	}

	void setPlaybackGeneration(long generation) {
		applyPlaybackGeneration(generation, false);
	}

	void rebindPlaybackGeneration(long generation) {
		applyPlaybackGeneration(generation, true);
	}

	void clearPlaybackGeneration() {
		applyPlaybackGeneration(0L, false);
	}

	private void applyPlaybackGeneration(long generation, boolean syncState) {
		String script = "window.__fermataPlaybackGeneration = " + Math.max(0L, generation) + ";" +
				"var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video'); if (v) v.__fermataGeneration = " +
				Math.max(0L, generation) + ";" +
				"var a = window.__fermataAdState; if (a && a.rebindGeneration) " +
				"a.rebindGeneration();";
		if (syncState) evaluateJavascript(script, ignored -> syncPlaybackState());
		else evaluateJavascript(script, null);
	}

	void onYoutubePlaybackPaused() {
	}

	void onYoutubePlaybackResumed() {
		if (reloadAudioPageCommitted)
			restoreReloadAudio(0, reloadAudioGeneration);
		if (autoNextAudioRestorePending)
			restoreAutoNextAudio(0, autoNextAudioGeneration);
		if (xfResumeVideoId != null) xfApplyResumeSeek();
	}

	// ---- xFermaTube Continue watching: the saved position, read and restored ----

	private static final long XF_RESUME_WINDOW_MS = 90_000L;
	private static final long XF_RESUME_RETRY_MS = 1_500L;
	private String xfResumeVideoId;
	private long xfResumeMillis;
	private long xfResumeUntil;
	private boolean xfResumePending;

	/**
	 * The page opened for a resume (watch URL with t=) should start at millis; if YouTube ignores t=,
	 * the first content playback of that video (after any ad) is moved there.
	 */
	void xfArmResumeSeek(String videoId, long millis) {
		removeCallbacks(xfResumeRetry);
		xfResumePending = false;
		if ((videoId == null) || (millis <= 0L)) {
			xfResumeVideoId = null;
			return;
		}
		xfResumeVideoId = videoId;
		xfResumeMillis = millis;
		xfResumeUntil = android.os.SystemClock.uptimeMillis() + XF_RESUME_WINDOW_MS;
	}

	private final Runnable xfResumeRetry = () -> {
		xfResumePending = false;
		xfApplyResumeSeek();
	};

	private void xfApplyResumeSeek() {
		String id = xfResumeVideoId;
		if ((id == null) || xfResumePending) return;
		if (android.os.SystemClock.uptimeMillis() > xfResumeUntil) {
			xfResumeVideoId = null;
			return;
		}
		xfResumePending = true;
		evaluateJavascript(xfResumeSeekScript(id, xfResumeMillis), value -> {
			if (!id.equals(xfResumeVideoId)) return;
			if ((value != null) && value.contains("done")) {
				xfResumeVideoId = null;
				xfResumePending = false;
			} else {
				// An ad, another video still on the page, or no media yet: try again shortly.
				postDelayed(xfResumeRetry, XF_RESUME_RETRY_MS);
			}
		});
	}

	/** "done" once the content video of id plays at (or after) millis − 5 s; else "ad", "other" or "wait". */
	static String xfResumeSeekScript(String videoId, long millis) {
		return "(function(id,t){" +
				"var pageId=(window.__fermataPageVideoId&&window.__fermataPageVideoId())||" +
				"new URL(location.href).searchParams.get('v')||'';" +
				// The player can still hold the previous video right after the URL changed.
				"var p=document.querySelector('#movie_player,.html5-video-player'),pid='';" +
				"try{if(p&&typeof p.getVideoData==='function'){var d=p.getVideoData();pid=(d&&d.video_id)||'';}}catch(e){}" +
				"if(pageId!==id||(pid&&pid!==id))return 'other';" +
				"var s=window.__fermataAdState;" +
				"if((s&&s.lastShowing)||(p&&p.classList.contains('ad-showing')))return 'ad';" +
				"var v=(window.__fermataActiveVideo&&window.__fermataActiveVideo())||document.querySelector('video');" +
				"if(!v||!(v.duration>0)||!isFinite(v.duration))return 'wait';" +
				"if(v.currentTime<t-5&&t<v.duration-1)v.currentTime=t;" +
				"return 'done';})(" + JSONObject.quote(videoId) + "," + (Math.max(0L, millis) / 1000d) + ")";
	}

	/**
	 * The content position and duration of videoId ({positionMs, durationMs}), or null during an ad,
	 * for live streams or when another video is on the page.
	 */
	void xfContentPosition(String videoId, java.util.function.Consumer<long[]> result) {
		evaluateJavascript(xfContentPositionScript(videoId), value -> result.accept(xfParsePosition(value)));
	}

	static String xfContentPositionScript(String videoId) {
		return "(function(id){" +
				"var pageId=(window.__fermataPageVideoId&&window.__fermataPageVideoId())||" +
				"new URL(location.href).searchParams.get('v')||'';" +
				// The player can still hold the previous video right after the URL changed.
				"var p=document.querySelector('#movie_player,.html5-video-player'),pid='';" +
				"try{if(p&&typeof p.getVideoData==='function'){var d=p.getVideoData();pid=(d&&d.video_id)||'';}}catch(e){}" +
				"if(pageId!==id||(pid&&pid!==id))return '';" +
				"var s=window.__fermataAdState;" +
				"if((s&&s.lastShowing)||(p&&p.classList.contains('ad-showing')))return '';" +
				"var v=(window.__fermataActiveVideo&&window.__fermataActiveVideo())||document.querySelector('video');" +
				"if(!v||!(v.duration>0)||!isFinite(v.duration))return '';" +
				"return Math.round(v.currentTime*1000)+','+Math.round(v.duration*1000);})(" +
				JSONObject.quote(videoId) + ")";
	}

	@androidx.annotation.Nullable
	static long[] xfParsePosition(@androidx.annotation.Nullable String value) {
		if (value == null) return null;
		String v = value.trim();
		if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
		int comma = v.indexOf(',');
		if (comma <= 0) return null;
		try {
			long pos = Long.parseLong(v.substring(0, comma));
			long dur = Long.parseLong(v.substring(comma + 1));
			return ((pos < 0L) || (dur <= 0L)) ? null : new long[]{Math.min(pos, dur), dur};
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	static String sponsorSeekScript(long generation, String videoId, long targetMillis) {
		return "(function(expectedGeneration, expectedVideoId, targetMillis) {" +
				"var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');" +
				"if (!v || v.paused || v.ended || " +
				"Number(v.__fermataGeneration || 0) !== expectedGeneration) return;" +
				"var url = new URL(location.href);" +
				"var pageId = (window.__fermataPageVideoId && window.__fermataPageVideoId());" +
				"if (pageId && pageId !== expectedVideoId) return;" +
				"v.currentTime = targetMillis / 1000;" +
				"}) (" + Math.max(0L, generation) + ", " + JSONObject.quote(videoId) + ", " +
				Math.max(0L, targetMillis) + ");";
	}

	void skipCurrentAd(long generation, String videoId) {
		evaluateJavascript("(function(expectedGeneration, expectedVideoId) {" +
				"var state = window.__fermataAdState;" +
				"var pageId = (window.__fermataPageVideoId && window.__fermataPageVideoId());" +
				"if (!state || !state.skipNow || " +
				"Number(window.__fermataPlaybackGeneration || 0) !== expectedGeneration || " +
				"(pageId && pageId !== expectedVideoId)) return;" +
				"state.skipNow();" +
				"})(" + Math.max(0L, generation) + ", " + JSONObject.quote(videoId) + ");", null);
	}

	void retryCurrentAd(long generation, String videoId) {
		evaluateJavascript("(function(expectedGeneration, expectedVideoId) {" +
				"var state = window.__fermataAdState;" +
				"var pageId = (window.__fermataPageVideoId && window.__fermataPageVideoId());" +
				"if (!state || !state.retryAd || " +
				"Number(window.__fermataPlaybackGeneration || 0) !== expectedGeneration || " +
				"(pageId && pageId !== expectedVideoId)) return;" +
				"state.retryAd();" +
				"})(" + Math.max(0L, generation) + ", " + JSONObject.quote(videoId) + ");", null);
	}

	void onYoutubePlaybackItemChanged(me.aap.fermata.addon.web.yt.YoutubeItem item) {
		if (item == null) return;
		loadSponsorBlock(item);
		if (autoNextAudioRestorePending && !item.videoId().equals(autoNextAudioSourceId)) {
			autoNextAudioTargetId = item.videoId();
			restoreAutoNextAudio(0, autoNextAudioGeneration);
		}
	}

	void onYoutubePlaybackOwnershipLost() {
		setFullscreenTapEnabled(false);
		cancelSponsorBlock();
		cancelReloadAudioRestore();
		cancelAutoNextAudioRestore();
	}

	private void restoreReloadAudio(int attempt, int generation) {
		if (!reloadAudioRestorePending || !reloadAudioPageCommitted ||
				(generation != reloadAudioGeneration)) return;
		String videoId = reloadAudioVideoId;
		if ((mediaEngine == null) || !mediaEngine.ownsPlayback(videoId)) {
			cancelReloadAudioRestore();
			return;
		}
		if (!mediaEngine.isPlaybackActive()) {
			retryReloadAudio(attempt, generation);
			return;
		}

		int volume = (int) Math.round(reloadAudioVolume * 100d);
		evaluateJavascript(audibleRestoreScript(videoId, volume), restored -> {
			if (!reloadAudioRestorePending || (generation != reloadAudioGeneration)) return;
			if ("true".equals(restored)) clearReloadAudioRestore(generation);
			else retryReloadAudio(attempt, generation);
		});
	}

	private void retryReloadAudio(int attempt, int generation) {
		if (attempt + 1 >= RELOAD_AUDIO_MAX_ATTEMPTS) {
			clearReloadAudioRestore(generation);
			return;
		}
		postDelayed(() -> restoreReloadAudio(attempt + 1, generation),
				RELOAD_AUDIO_RETRY_MS);
	}

	private void clearReloadAudioRestore(int generation) {
		if (generation != reloadAudioGeneration) return;
		reloadAudioRestorePending = false;
		reloadAudioPageCommitted = false;
		reloadAudioVideoId = "";
		reloadAudioVolume = 1d;
	}

	private void cancelReloadAudioRestore() {
		reloadAudioGeneration++;
		reloadCoordinator.cancel(this);
		clearReloadAudioRestore(reloadAudioGeneration);
	}

	void prepareAutoNextAudioRestore(YoutubePlaybackMetadata.Signal signal) {
		cancelAutoNextAudioRestore();
		if (!BuildConfig.YT_AUDIO_RESTORE) return;
		if ((signal == null) || !signal.isAudible() || signal.videoId().isEmpty()) return;
		autoNextAudioRestorePending = true;
		autoNextAudioSourceId = signal.videoId();
		autoNextAudioVolume = Math.max(0.01d, Math.min(1d, signal.volume()));
	}

	private void restoreAutoNextAudio(int attempt, int generation) {
		if (!autoNextAudioRestorePending || (generation != autoNextAudioGeneration)) return;
		String videoId = autoNextAudioTargetId;
		if (videoId.isEmpty() || (mediaEngine == null) || !mediaEngine.ownsPlayback(videoId) ||
				!mediaEngine.isPlaybackActive()) {
			retryAutoNextAudio(attempt, generation);
			return;
		}

		int volume = (int) Math.round(autoNextAudioVolume * 100d);
		evaluateJavascript(audibleRestoreScript(videoId, volume), restored -> {
			if (!autoNextAudioRestorePending || (generation != autoNextAudioGeneration)) return;
			if ("true".equals(restored)) clearAutoNextAudioRestore(generation);
			else retryAutoNextAudio(attempt, generation);
		});
	}

	private void retryAutoNextAudio(int attempt, int generation) {
		if (attempt + 1 >= RELOAD_AUDIO_MAX_ATTEMPTS) {
			clearAutoNextAudioRestore(generation);
			return;
		}
		postDelayed(() -> restoreAutoNextAudio(attempt + 1, generation),
				RELOAD_AUDIO_RETRY_MS);
	}

	private void clearAutoNextAudioRestore(int generation) {
		if (generation != autoNextAudioGeneration) return;
		autoNextAudioRestorePending = false;
		autoNextAudioSourceId = "";
		autoNextAudioTargetId = "";
		autoNextAudioVolume = 1d;
	}

	private void cancelAutoNextAudioRestore() {
		autoNextAudioGeneration++;
		clearAutoNextAudioRestore(autoNextAudioGeneration);
	}

	static String audibleRestoreScript(String videoId, int volume) {
		return "(function(expectedId,volume){" +
				"if(fermataPageVideoId()!==expectedId)return false;" +
				"var v=fermataActiveContentVideo();if(!v)return false;" +
				"var p=document.querySelector('#movie_player');" +
				"try{if(p&&typeof p.unMute==='function')p.unMute();" +
				"if(p&&typeof p.setVolume==='function')p.setVolume(volume);" +
				"v.muted=false;v.volume=Math.max(0.01,Math.min(1,volume/100));}catch(e){}" +
				"return !v.muted&&v.volume>0;})(" + JSONObject.quote(videoId) + "," +
				Math.max(1, Math.min(100, volume)) + ")";
	}

	private void loadSponsorBlock(me.aap.fermata.addon.web.yt.YoutubeItem item) {
		if ((item == null) || item.videoId().equals(sponsorVideoId)) return;
		cancelSponsorBlock();
		if (!getAddon().getSponsorBlockEnabled()) return;

		java.util.Set<SponsorBlockClient.Category> categories =
				YoutubeSponsorBlock.getCategories(getAddon().getPreferenceStore());
		if (categories.isEmpty()) return;
		org.json.JSONArray catArr = new org.json.JSONArray();
		for (SponsorBlockClient.Category c : categories) catArr.put(c.apiName());
		evaluateJavascript(YoutubeScripts.sponsorBlock(catArr.toString()), null);
		sponsorGeneration++;
		sponsorVideoId = item.videoId();
	}

	protected boolean requestFullScreen() {
		evaluateJavascript("""
				(function() {
				  var BUTTON = [
				    '.ytp-fullscreen-button',
				    'button.fullscreen-icon',
				    '[data-e2e*="fullscreen"]',
				    'button[aria-label*="oàn màn hình"]',
				    'button[aria-label*="ullscreen"]',
				    'button[title*="oàn màn hình"]',
				    'button[title*="ullscreen"]'
				  ].join(',');
				  var b = document.querySelector(BUTTON);
				  if (b) {
				    b.click();
				    return;
				  }
				  var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');
				  var target = (v && v.closest) ? (v.closest('#movie_player') || v.closest('.html5-video-player') || v) : v;
				  if (target && ('webkitRequestFullscreen' in target)) target.webkitRequestFullscreen();
				  else if (target && ('requestFullscreen' in target)) target.requestFullscreen();
				  else if (v && ('webkitRequestFullscreen' in v)) v.webkitRequestFullscreen();
				  else if (v && ('requestFullscreen' in v)) v.requestFullscreen();
				  else """ + JS_EVENT + "(" + JS_ERR + ", 'Method requestFullscreen not found in ' + target);" + """
				})();
				""", null);
		return true;
	}

	private void cancelSponsorBlock() {
		sponsorGeneration++;
		sponsorVideoId = "";
		evaluateJavascript("if (window.__fermataSponsorBlock && window.__fermataSponsorBlock.stop) { window.__fermataSponsorBlock.stop(); }", null);
	}

	// xFermaTube: atsijungus nuo Android Auto automobilio WebView likdavo gyvas (paslėptas, su JS laikmačiais ir
	// atmintimi), o po kiekvieno persijungimo atsirasdavo naujas. Naikinama tik kai automobilio veikla jau
	// sunaikinta ir WebView po 2 s vis dar neprijungtas (viso ekrano perkėlimai atjungia tik trumpam).
	private boolean xfDestroyed;
	private me.aap.fermata.ui.activity.FermataActivity xfCarHost;   // automobilio veikla (telefone null)

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		try {
			MainActivityDelegate a = MainActivityDelegate.get(getContext());
			xfCarHost = a.isCarActivity() ? a.getAppActivity() : null;
		} catch (RuntimeException ignored) {
		}
		if (xfCarHost != null) xfCarRef = new java.lang.ref.WeakReference<>(this);
	}

	// ---- xFermaTube: pirmo paleidimo vedlys (telefonas valdo automobilio WebView, tas pats procesas) ----
	private static java.lang.ref.WeakReference<YoutubeWebView> xfCarRef;

	/** Dabar automobilio ekrane rodomas WebView arba null. */
	@androidx.annotation.Nullable
	static YoutubeWebView xfCarWeb() {
		java.lang.ref.WeakReference<YoutubeWebView> r = xfCarRef;
		YoutubeWebView w = (r != null) ? r.get() : null;
		if ((w == null) || w.xfDestroyed || !w.isAttachedToWindow()) return null;
		me.aap.fermata.ui.activity.FermataActivity host = w.xfCarHost;
		return ((host == null) || host.isDestroyed()) ? null : w;
	}

	/**
	 * Vedliui: testo ir 🎤 būsena vienu skaičiumi. -1 – skriptas dar neįkeltas; kitaip
	 * balsų (paskutinių 🎤 matavimų) skaičius + 100, jei delsa dar keičiasi, + 1000, jei testas rodomas.
	 */
	void xfWizardState(android.webkit.ValueCallback<Integer> cb) {
		evaluateJavascript("(function(){var d=window.__xfDelay;if(!d||!d.autoInfo)return -1;var i=d.autoInfo();" +
				"return Math.min(99,i.votes.length)+(i.ramping?100:0)+(d.testOn&&d.testOn()?1000:0);})()", v -> {
			int n;
			try {
				n = Integer.parseInt(v);
			} catch (NumberFormatException | NullPointerException ex) {
				n = -1;
			}
			cb.onReceiveValue(n);
		});
	}

	/** Užuomina automobilio ekrane (veikia ir be video). */
	void xfHint(String text) {
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.hint&&window.__xfDelay.hint(" +
				org.json.JSONObject.quote(text) + ",20000)", null);
	}

	@Override
	protected void onDetachedFromWindow() {
		super.onDetachedFromWindow();
		if (xfCarHost != null) {
			new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::xfDestroyIfCarGone, 2000);
		}
	}

	private void xfDestroyIfCarGone() {
		me.aap.fermata.ui.activity.FermataActivity host = xfCarHost;
		if (xfDestroyed || isAttachedToWindow() || (host == null) || !host.isDestroyed()) return;
		Log.i("xF: destroying detached car WebView of a destroyed car activity");
		destroy();
	}

	@Override
	public void destroy() {
		if (xfDestroyed) return;
		xfDestroyed = true;
		YoutubeWebAudioBridge.close(this);
		setFullscreenTapEnabled(false);
		if (mediaEngine != null) {
			getAddon().getRuntime().unregisterHost(this, mediaEngine);
			mediaEngine.onWebViewDestroyed();
		}
		cancelSponsorBlock();
		super.destroy();
	}

	// xFermata: vaizdo vėlinimas A/V sinchronizacijai Android Auto (assets/xf-video-delay.js).
	private static String videoDelayJs;

	private void injectVideoDelay() {
		if (videoDelayJs == null) {
			try (java.io.InputStream in = getContext().getAssets().open("xf-video-delay.js")) {
				java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
				byte[] buf = new byte[8192];
				for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
				videoDelayJs = out.toString("UTF-8");
			} catch (java.io.IOException ex) {
				Log.e(ex, "Failed to load xf-video-delay.js");
				return;
			}
		}
		// Ryšio tipas: delsa ir korekcija saugomos atskirai USB / belaidžiam AA / telefonui.
		String conn = xfConnection();
		evaluateJavascript("window.__xfConn='" + conn + "';window.__xfBadge=" +
				getAddon().xfSyncBadge() + ";window.__xfBadgePos='" + getAddon().xfBadgePos(false) + "';" +
				me.aap.fermata.addon.web.XfWebSync.projectionSeedJs(conn) +
				(PROJ.equals(conn) ? xfCapQualityJs() : "") + videoDelayJs, null);
		if (!"phone".equals(conn)) {
			xfCarRef = new java.lang.ref.WeakReference<>(this);
			getAddon().xfCarWebReady();
		}
	}

	/** „phone“ – ne automobilyje; „usb“ – AA per laidą; „wifi“ – belaidis AA. */
	String xfConnection() {
		return me.aap.fermata.addon.web.XfWebSync.connection(getContext());
	}

	private void configureAdSkip() {
		boolean skipAd = getAddon().skipAd();
		String adblockScripts = skipAd
				? (YoutubeScripts.ADBLOCK_CSS + YoutubeScripts.NETWORK_ADBLOCK)
				: "(function(){ var s = document.getElementById('fermata-adblock-css'); if (s) s.remove(); })();";
		String sbScript = "";
		if (getAddon().getSponsorBlockEnabled()) {
			java.util.Set<SponsorBlockClient.Category> categories =
					YoutubeSponsorBlock.getCategories(getAddon().getPreferenceStore());
			if (!categories.isEmpty()) {
				org.json.JSONArray catArr = new org.json.JSONArray();
				for (SponsorBlockClient.Category c : categories) catArr.put(c.apiName());
				sbScript = YoutubeScripts.sponsorBlock(catArr.toString());
			} else {
				cancelSponsorBlock();
			}
		} else {
			cancelSponsorBlock();
		}
		evaluateJavascript(YoutubeScripts.PREFER_H264 + adblockScripts + YoutubeScripts.NONSTOP +
				sbScript + PLAYBACK_SIGNAL_JS + AD_SKIP_JS +
				"window.__fermataAdState.configure(" + skipAd + ", " +
				YoutubeJsInterface.JS_AD_SIGNAL + ");", null);
	}

	void setImmersiveVideoMode(boolean enabled) {
		evaluateJavascript(String.format(Locale.ROOT, """
				(function(enabled) {
				  const id = 'fermata-yt-immersive-style';
				  let style = document.getElementById(id);
				  if (enabled) {
				    if (!style) {
				      style = document.createElement('style');
				      style.id = id;
				      style.textContent = `
				        html.fermata-yt-immersive,
				        html.fermata-yt-immersive body {
				          background: #000 !important;
				          overflow: hidden !important;
				        }
				        html.fermata-yt-immersive body *:not(video) {
				          visibility: hidden !important;
				        }
				        html.fermata-yt-immersive video {
				          visibility: visible !important;
				          position: fixed !important;
				          inset: 0 !important;
				          width: 100vw !important;
				          height: 100vh !important;
				          max-width: none !important;
				          max-height: none !important;
				          object-fit: contain !important;
				          background: #000 !important;
				          z-index: 2147483647 !important;
				        }`;
				      document.documentElement.appendChild(style);
				    }
				    document.documentElement.classList.add('fermata-yt-immersive');
				  } else {
				    document.documentElement.classList.remove('fermata-yt-immersive');
				  }
		})(%s);""", enabled ? "true" : "false"), ignored -> {
			YoutubePlaybackDiagnostics.log(this, enabled ? "after_immersive_enable" : "after_immersive_disable");
			postDelayed(() -> YoutubePlaybackDiagnostics.log(this, enabled ? "settled_immersive_enable" : "settled_immersive_disable"), 500L);
		});
	}

	void play() {
		evaluateJavascript("var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video'); if (v != null) v.play();", null);
	}

	/** Starts a user/media-session requested play audibly without overriding later mute changes. */
	void playAudible() {
		evaluateJavascript(
				"(function(){var v=(window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');if(!v)return false;" +
				"var p=document.querySelector('#movie_player');" +
				"try{if(p&&typeof p.unMute==='function')p.unMute();" +
				"if(v.volume<=0){v.volume=1;if(p&&typeof p.setVolume==='function')p.setVolume(100);}" +
				"v.muted=false;var started=v.play();" +
				"if(started&&started.catch)started.catch(function(){});return true;}catch(e){return false;}})()",
				null);
	}

	/** Quiets only the exact generation rejected by the native playback ownership gate. */
	void silenceRejectedPlayback(String signal) {
		YoutubePlaybackMetadata.Signal parsed = YoutubePlaybackMetadata.parse(signal, getUrl());
		if (parsed.videoId().isEmpty()) return;
		evaluateJavascript(
				"(function(expectedId,expectedGeneration){" +
				"var pageId = (window.__fermataPageVideoId && window.__fermataPageVideoId());" +
				"if((pageId && pageId!==expectedId)||" +
				"Number(window.__fermataPlaybackGeneration||0)!==expectedGeneration)return false;" +
				"var v=(window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');if(!v)return false;" +
				"window.__fermataPauseOk=true;try{v.pause();}finally{window.__fermataPauseOk=false;}" +
				"v.muted=true;return true;})(" +
				JSONObject.quote(parsed.videoId()) + "," + Math.max(0L, parsed.generation()) + ")", null);
	}

	void pause() {
		evaluateJavascript("window.__fermataPauseOk=true;try{var v=(window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');if(v!=null)v.pause();}finally{window.__fermataPauseOk=false;}", null);
	}

	void stop() {
		evaluateJavascript("window.__fermataPauseOk=true;try{var v=(window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');if(v!=null){v.currentTime=0;v.pause();}}finally{window.__fermataPauseOk=false;}", null);
	}

	void prev() {
		prevNext(false);
	}

	void next() {
		prevNext(true);
	}

	private void prevNext(boolean next) {
		evaluateJavascript(YoutubeScripts.prevNext(next), null);
	}

	FutureSupplier<Long> getDuration() {
		return getMilliseconds("duration");
	}

	FutureSupplier<Long> getContentDuration() {
		Promise<Long> promise = new Promise<>();
		evaluateJavascript("(function(){" +
				"var matches = window.__fermataPageVideoId ? (window.__fermataPageVideoId() !== '') : true;" +
				"if(!matches)return 0;" +
				"var state=window.__fermataAdState;" +
				"var player=document.querySelector('#movie_player,.html5-video-player');" +
				"var showing=!!((state&&state.lastShowing)||" +
				"(player&&player.classList.contains('ad-showing')));" +
				"if(showing)return state?Number(state.contentDuration||0):0;" +
				"var v=(window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video');if(!v)return 0;" +
				"var duration=Number(v.duration||0);" +
				"if(state&&duration>0){state.contentDuration=duration;" +
				"state.contentSource=v.currentSrc||v.src||'';}return duration;})()", value -> {
			try {
				promise.complete((long) (Double.parseDouble(value) * 1000d));
			} catch (NumberFormatException error) {
				Log.d(error);
				promise.complete(0L);
			}
		});
		return promise;
	}

	FutureSupplier<Long> getPosition() {
		return getMilliseconds("currentTime");
	}

	FutureSupplier<String> getVideoQualities() {
		Promise<String> p = js.getResultPromise();
		evaluateJavascript("window.__xfList=0", null); // xFermaTube: pavėlavęs subtitrų sąrašas nebegalioja
		evaluateJavascript(YoutubeScripts.videoQualities(JS_EVENT, JS_VIDEO_QUALITIES,
				getContext().getString(me.aap.fermata.R.string.auto)), null);
		return p;
	}

	void setVideoQuality(int idx) {
		evaluateJavascript(YoutubeScripts.setVideoQuality(idx), null);
	}

	// ---- xFermaTube: YouTube grotuvo nustatymai ⋮ meniu (assets/xf-video-delay.js) ----

	private static final int XF_STATE_LOOP = 1;
	private static final int XF_STATE_HAS_DRC = 2;
	private static final int XF_STATE_DRC = 4;
	private int xfPlayerState;

	/** Subtitrų takeliai eilutėmis ('*' = pasirinktas, '>' = siūlomas vertimas į telefono kalbą). */
	FutureSupplier<String> xfCaptionTracks() {
		JSONArray langs = new JSONArray();
		android.os.LocaleList locales = android.os.LocaleList.getDefault();
		for (int i = 0; i < locales.size(); i++) {
			String lang = locales.get(i).getLanguage();
			if (!lang.isEmpty()) langs.put(lang);
		}
		// Telefonas dažnai paliktas angliškas: pasiūlyk ir SIM (ar tinklo) šalies kalbą.
		String country = xfSimCountry();
		if (!country.isEmpty()) {
			String lang = android.icu.util.ULocale.addLikelySubtags(
					new android.icu.util.ULocale("und", country)).getLanguage();
			if (!lang.isEmpty() && !"und".equals(lang)) langs.put(lang);
		}
		return xfPlayerList("ccList(" + langs + ",d)");
	}

	private String xfSimCountry() {
		try {
			android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
					getContext().getApplicationContext().getSystemService(android.content.Context.TELEPHONY_SERVICE);
			if (tm == null) return "";
			String c = tm.getSimCountryIso();
			if ((c == null) || c.isEmpty()) c = tm.getNetworkCountryIso();
			return (c == null) ? "" : c.toUpperCase(java.util.Locale.ROOT);
		} catch (RuntimeException err) {
			return "";
		}
	}

	FutureSupplier<String> xfAudioTracks() {
		return xfPlayerList("auList(d)");
	}

	/** Skyriai eilutėmis „[*| ]sekundės\tpavadinimas“ ('*' = dabar grojamas). */
	FutureSupplier<String> xfChapters() {
		return xfPlayerList("chList(d)");
	}

	/**
	 * Skyriai grotuvo juostai (pavadinimas ir žymės): atskiras kanalas, kad nesipjautų su meniu
	 * sąrašais (xfPlayerList). Eilutės „sekundės\tpavadinimas“, tuščia – skyrių nėra.
	 */
	FutureSupplier<String> xfPanelChapters() {
		// Kiekviena užklausa su savo numeriu: pasikeitus video, kol ankstesnio skyriai dar kraunami,
		// senas atsakymas neturi tapti naujo video rezultatu (atsakymo pirma eilutė „#numeris“).
		Promise<String> old = xfPanelChapterPromise;
		int seq = ++xfPanelChapterSeq;
		Promise<String> np = xfPanelChapterPromise = new Promise<>();
		if ((old != null) && !old.isDone()) old.complete("");
		evaluateJavascript("(function(){var x=window.__xfDelay;if(x&&x.chPanel)x.chPanel(" + seq + ");else " +
				JS_EVENT + "(" + FermataJsInterface.JS_XF_CHAPTERS + ",'#" + seq + "');})()", null);
		return np;
	}

	void onXfPanelChapters(String data) {
		if (data == null) data = "";
		int seq = -1;
		if (data.startsWith("#")) {
			int nl = data.indexOf('\n');
			try {
				seq = Integer.parseInt(data.substring(1, (nl < 0) ? data.length() : nl));
			} catch (NumberFormatException ignore) {
			}
			data = (nl < 0) ? "" : data.substring(nl + 1);
		}
		if (seq != xfPanelChapterSeq) return; // atsakymas į senesnę užklausą
		Promise<String> p = xfPanelChapterPromise;
		xfPanelChapterPromise = null;
		if (p != null) p.complete(data);
	}

	private Promise<String> xfPanelChapterPromise;
	private int xfPanelChapterSeq;

	/** dir: +1 – kitas skyrius, -1 – ankstesnis. */
	void xfChapterJump(int dir) {
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.chJump&&window.__xfDelay.chJump(" +
				dir + ")", null);
	}

	void xfChapterSeek(double sec, String title) {
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.chSeek&&window.__xfDelay.chSeek(" +
				sec + "," + JSONObject.quote(title) + ")", null);
	}

	private FutureSupplier<String> xfPlayerList(String call) {
		Promise<String> p = js.getResultPromise();
		// Subtitrų sąrašas gali atsakyti pavėluotai (laukia takelių): atsakymas galioja tik tada,
		// kai po jo neprašyta kito sąrašo, kitaip jis užpildytų svetimą meniu.
		int id = ++xfListRequest;
		evaluateJavascript("(function(){window.__xfList=" + id + ";var d=function(r){" +
				"if(window.__xfList!==" + id + ")return;" + JS_EVENT + "(" + JS_VIDEO_QUALITIES +
				",r||'');};var x=window.__xfDelay;if(x&&x.ccList)x." + call + ";else d('');})()", null);
		return p;
	}

	private int xfListRequest;

	void xfSetCaptionTrack(int index) {
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.ccSet&&window.__xfDelay.ccSet(" +
				index + ")", null);
	}

	void xfSetAudioTrack(int index) {
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.auSet&&window.__xfDelay.auSet(" +
				index + ")", null);
	}

	/** Atnaujina kartojimo ir „Stable volume“ būseną; kviečiama parodant valdymo juostą. */
	void xfRefreshPlayerState() {
		evaluateJavascript("(window.__xfDelay&&window.__xfDelay.playerState)?" +
				"window.__xfDelay.playerState():0", value -> {
			try {
				xfPlayerState = Integer.parseInt(value);
			} catch (NumberFormatException | NullPointerException ex) {
				xfPlayerState = 0;
			}
		});
		evaluateJavascript("!!(window.__xfDelay&&window.__xfDelay.testOn&&window.__xfDelay.testOn())",
				value -> xfTestOn = "true".equals(value));
	}

	// ---- xFermaTube: sinchronizacijos testas (blyksnis + pyptelėjimas) ir kameros korekcija ----
	private boolean xfTestOn;

	boolean xfSyncTestOn() {
		return xfTestOn;
	}

	void xfSetSyncTest(boolean on) {
		xfTestOn = on;
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.syncTest&&window.__xfDelay.syncTest(" +
				on + ")", null);
	}

	/** Telefono kameros matavimas: taikoma tik automobilio WebView (telefone vėlinimas nenaudojamas). */
	private void xfApplyCamCorr() {
		if ("phone".equals(xfConnection())) return;
		int ms = getAddon().xfTakeCamCorr();
		if (ms == 0) return;
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.camCorr&&window.__xfDelay.camCorr(" + ms + ")", null);
	}

	boolean xfLoop() {
		return (xfPlayerState & XF_STATE_LOOP) != 0;
	}

	boolean xfHasStableVolume() {
		return (xfPlayerState & XF_STATE_HAS_DRC) != 0;
	}

	boolean xfStableVolume() {
		return (xfPlayerState & XF_STATE_DRC) != 0;
	}

	void xfSetLoop(boolean on) {
		xfPlayerState = on ? (xfPlayerState | XF_STATE_LOOP) : (xfPlayerState & ~XF_STATE_LOOP);
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.setLoop&&window.__xfDelay.setLoop(" +
				on + ")", null);
	}

	void xfSetStableVolume(boolean on) {
		xfPlayerState = on ? (xfPlayerState | XF_STATE_DRC) : (xfPlayerState & ~XF_STATE_DRC);
		evaluateJavascript("window.__xfDelay&&window.__xfDelay.setDrc&&window.__xfDelay.setDrc(" +
				on + ")", null);
	}

	private static final String PROJ = me.aap.fermata.xf.XfSyncPrefs.PROJ;

	/** Projection: YouTube's own "auto" stays under the limit of the settings too (assets/xf-video-delay.js capQuality). */
	private String xfCapQualityJs() {
		return "window.__xfCapQ='" + getAddon().xfMaxQuality() + "';";
	}

	void setHighestVideoQuality() {
		evaluateJavascript("window.__xfMaxQ='" + getAddon().xfMaxQuality() + "';" +
				YoutubeScripts.SET_HIGHEST_VIDEO_QUALITY, null);
	}

	void clearHighestVideoQuality() {
		evaluateJavascript(
				"(function() {\n" +
				YoutubeScripts.CLEAR_HIGHEST_VIDEO_QUALITY +
				"  clearFermataQ();\n" +
				"})();", null);
	}

	private FutureSupplier<Long> getMilliseconds(String value) {
		Promise<Long> p = new Promise<>();
		evaluateJavascript(
				"(function(){var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video'); return (v != null) ? v." + value +
						" : 0})();",
				v -> {
					try {
						p.complete((long) (Double.parseDouble(v) * 1000));
					} catch (NumberFormatException ex) {
						Log.d(ex);
						p.complete(0L);
					}
				});
		return p;
	}

	void setPosition(long position) {
		double pos = position / 1000f;
		evaluateJavascript("var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video'); if (v != null) v.currentTime = " +
				pos + ";", null);
	}

	FutureSupplier<Float> getSpeed() {
		Promise<Float> p = new Promise<>();
		evaluateJavascript(
				"(function(){var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video'); return (v != null) ? v.playbackRate : 1})();",
				v -> {
					try {
						p.complete(Float.parseFloat(v));
					} catch (NumberFormatException ex) {
						Log.d(ex);
						p.complete(1f);
					}
				});
		return p;
	}

	// YouTube kiekvieną naują video (ir autoplay) paleidžia 1x – pasirinktas greitis dingdavo. Puslapis
	// atsimena norimą greitį ir uždeda jį kiekvienam naujam video: įkeliant ir per 4 s po įkėlimo, jei
	// YouTube jį vėl pakeičia. Vėliau pakeistas greitis (pvz. YouTube meniu telefone) tampa nauju norimu.
	// Tiesioginėms transliacijoms (duration = Infinity) nepritaikoma.
	private static final String SPEED_JS = "(function(r){window.__xfRate=r;" +
			"if(!window.__xfRateHook){window.__xfRateHook=1;var t0=0;" +
			"var fix=function(e){var v=e.target;if(!(v instanceof HTMLMediaElement))return;" +
			"if(e.type==='loadstart')t0=Date.now();" +
			"var w=window.__xfRate;if(!w||v.playbackRate===w||v.duration===Infinity)return;" +
			"if(e.type==='ratechange'&&Date.now()-t0>4000){window.__xfRate=v.playbackRate;return;}" +
			"v.playbackRate=w;};" +
			"['loadstart','loadedmetadata','playing','ratechange'].forEach(function(n){document.addEventListener(n,fix,true);});}" +
			"var v=(window.__fermataActiveVideo&&window.__fermataActiveVideo())||document.querySelector('video');" +
			"if(v!=null)v.playbackRate=r;})(";

	void setSpeed(float speed) {
		evaluateJavascript(SPEED_JS + speed + ");", null);
	}

	FutureSupplier<String> getVideoTitle() {
		Promise<String> p = new Promise<>();
		evaluateJavascript("(function(){return (window.__fermataVideoTitle && window.__fermataVideoTitle()) || document.title || '';})()",
				value -> p.complete(YoutubeScripts.decodeJavascriptString(value)));
		return p;
	}

	void setScale(YoutubeAddon.VideoScale scale) {
		getAddon().setScale(scale);
		String p = scale.prefName();
		evaluateJavascript("var v = (window.__fermataActiveVideo && window.__fermataActiveVideo()) || document.querySelector('video'); if (v) v.style.objectFit = '" + p + "';", null);
	}
}
