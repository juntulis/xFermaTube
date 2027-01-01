package me.aap.fermata.addon.web.yt;

import android.net.Uri;
import android.os.SystemClock;
import android.webkit.WebView;

import androidx.annotation.Nullable;
import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.addon.web.audio.WebAudioJsSource;
import me.aap.fermata.addon.web.audio.WebAudioProfile;
import me.aap.fermata.media.audio.AudioEffectsProfile;
import me.aap.fermata.media.audio.AudioEffectsProfileRepository;
import me.aap.fermata.xf.XfLog;
import me.aap.fermata.xf.XfPlayerSound;
import me.aap.utils.log.Log;
import me.aap.utils.pref.PreferenceStore;

/**
 * YouTube-only WebAudio graph owner. It passes bounded profile data, never media data, to JS.
 * xFermaTube: the other way, the page hands its sound over for the car (YoutubeCarSound).
 */
final class YoutubeWebAudioBridge implements PreferenceStore.Listener, AutoCloseable {
	private static final String MOBILE_ORIGIN = "https://m.youtube.com";
	private static final String DESKTOP_ORIGIN = "https://www.youtube.com";
	private static final Set<String> ORIGINS = Set.of(MOBILE_ORIGIN, DESKTOP_ORIGIN);
	private static final Map<YoutubeWebView, YoutubeWebAudioBridge> BRIDGES =
			Collections.synchronizedMap(new WeakHashMap<>());
	private final YoutubeWebView web;
	private final PreferenceStore store;
	private final AudioEffectsProfileRepository profiles;
	@Nullable
	private ScriptHandler script;
	private boolean installed;
	private boolean acceptingDocument;
	private long documentGeneration;
	private static final int MAX_PCM = 64 * 1024;
	private static final int MAX_NOTE = 256;
	/** The page can hand its sound over (the WebView passes binary messages). */
	private boolean tapSupported;
	/** The rate of the sound the page said it hands over; 0: it does not. Main thread. */
	private int tapRate;
	/** The page object whose tap is on: only it may hand sound over. */
	@Nullable
	private JavaScriptReplyProxy tapPage;
	/** Who writes to XfPlayerSound: not the bridge itself, which would keep its WebView alive there. */
	private Object tapWriter = new Object();
	/** Since when the page hands over sound nobody asked for (elapsedRealtime), 0: it does not. */
	private long tapStraySince;
	private long tapLogWindow;
	private int tapLogged;
	private final Runnable tapListener = this::dispatchTap;

	private YoutubeWebAudioBridge(YoutubeWebView web) {
		this.web = web;
		store = FermataApplication.get().getPreferenceStore();
		profiles = new AudioEffectsProfileRepository(store);
	}

	static void install(YoutubeWebView web) {
		bridge(web).install();
	}

	static void onDocumentNavigation(YoutubeWebView web, String url) {
		if ((url == null) || url.regionMatches(true, 0, "javascript:", 0, 11)) return;
		YoutubeWebAudioBridge bridge;
		synchronized (BRIDGES) {
			bridge = BRIDGES.get(web);
		}
		if (bridge != null) bridge.onNavigation(url);
	}

	static void close(YoutubeWebView web) {
		YoutubeWebAudioBridge bridge;
		synchronized (BRIDGES) {
			bridge = BRIDGES.remove(web);
		}
		if (bridge != null) bridge.close();
	}

	private static YoutubeWebAudioBridge bridge(YoutubeWebView web) {
		synchronized (BRIDGES) {
			return BRIDGES.computeIfAbsent(web, YoutubeWebAudioBridge::new);
		}
	}

	private void install() {
		if (installed || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
		installed = true;
		store.addBroadcastListener(this);
		if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
				!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) return;
		try {
			WebViewCompat.addWebMessageListener(web, YoutubeCarSound.PORT, ORIGINS, this::onMessage);
			tapSupported = true;
			XfPlayerSound.addListener(tapListener);
		} catch (RuntimeException error) {
			Log.w(error, "YouTube car sound port setup failed");
		}
	}

	private void onNavigation(String url) {
		invalidateDocument();
		if (!installed || !isHostedDocument(url) || !YoutubePlaybackHostPolicy.isPreferredHost(web)) return;
		long generation = ++documentGeneration;
		try {
			script = WebViewCompat.addDocumentStartJavaScript(web, shimSource(generation, currentProfile(), wantedTapRate()), ORIGINS);
			acceptingDocument = true;
		} catch (RuntimeException error) {
			Log.w(error, "YouTube WebAudio bridge document setup failed");
		}
	}

	@Override
	public void onPreferenceChanged(PreferenceStore ignored, java.util.List<PreferenceStore.Pref<?>> changed) {
		if (AudioEffectsProfileRepository.containsProfilePreference(changed)) dispatchProfile();
	}

	@Override
	public void close() {
		if (!installed) return;
		installed = false;
		store.removeBroadcastListener(this);
		invalidateDocument();
		if (!tapSupported) return;
		tapSupported = false;
		XfPlayerSound.removeListener(tapListener);
		tapWriter = new Object();
		try {
			WebViewCompat.removeWebMessageListener(web, YoutubeCarSound.PORT);
		} catch (RuntimeException ignored) {
		}
	}

	private int wantedTapRate() {
		return tapSupported ? XfPlayerSound.wantedRate() : 0;
	}

	/** Any thread: the car started or stopped asking for the player's sound. */
	private void dispatchTap() {
		web.post(() -> {
			if (!installed || !acceptingDocument || !isCurrentHostedDocument() ||
					!YoutubePlaybackHostPolicy.isPreferredHost(web)) return;
			try {
				web.evaluateJavascript(YoutubeCarSound.setTapSource(documentGeneration, wantedTapRate()), null);
			} catch (RuntimeException ignored) {
				// A destroyed or replaced host must leave browser playback untouched.
			}
		});
	}

	/** Main thread: the page's sound (binary) or what its tap did (text). */
	private void onMessage(WebView source, WebMessageCompat message, Uri origin, boolean isMainFrame,
			JavaScriptReplyProxy reply) {
		if (!installed || !acceptingDocument || (source != web) || !isMainFrame ||
				!isAllowedOrigin(origin.toString())) return;
		if (message.getType() == WebMessageCompat.TYPE_ARRAY_BUFFER) {
			int rate = tapRate;
			if ((rate == 0) || (reply != tapPage)) return;
			if (rate != wantedTapRate()) {
				healStrayTap();
				return;
			}
			tapStraySince = 0;
			byte[] pcm = message.getArrayBuffer();
			if ((pcm.length == 0) || (pcm.length > MAX_PCM) || ((pcm.length & 3) != 0)) return;
			XfPlayerSound.write(tapWriter, pcm, pcm.length, rate);
			return;
		}
		String data = message.getData();
		if ((data == null) || (data.length() > MAX_NOTE)) return;
		try {
			JSONObject json = new JSONObject(data);
			if ((json.optInt("v", -1) != 1) || (json.optLong("g", -1L) != documentGeneration) ||
					!"tap".equals(json.optString("t", ""))) return;
			String state = YoutubeCarSound.known(json.optString("s", ""), "on", "off", "failed", "rate", "ready");
			if ("?".equals(state)) return;
			int rate = json.optInt("r", 0);
			if ((rate < 8_000) || (rate > 192_000)) rate = 0;
			if ("on".equals(state)) {
				tapRate = rate;
				tapPage = (rate == 0) ? null : reply;
			} else if ("off".equals(state) && (reply == tapPage)) {
				tapRate = 0;
				tapPage = null;
			}
			boolean missed = missedTapChange(state, rate, wantedTapRate());
			if (missed) dispatchTap();
			else if ("ready".equals(state)) return;
			// The page decides how often it says this: the log takes a few lines a minute.
			long now = SystemClock.elapsedRealtime();
			if (now - tapLogWindow > 60_000) {
				tapLogWindow = now;
				tapLogged = 0;
			}
			if (++tapLogged > 12) return;
			XfLog.i("xfSound", "YouTube sound for the car: " + state + " (" +
					YoutubeCarSound.known(json.optString("k", ""), "worklet", "script") + ", " + rate + " Hz)" +
					(missed ? ", the car wants " + wantedTapRate() + " Hz now: told the page again" : ""));
		} catch (JSONException ignored) {
		}
	}

	/**
	 * Whether the page acts on an old wish of the car. The rate is written into the document's script
	 * when it starts to load, and {@link #dispatchTap} does not reach a page that is still loading: the
	 * helper came up in between (car, 2026-12-23), the page went quiet on the phone and handed its
	 * sound to nobody, so the car had none either.
	 */
	static boolean missedTapChange(String state, int pageRate, int wantedRate) {
		return ("ready".equals(state) || "on".equals(state)) && (pageRate != wantedRate);
	}

	/** Main thread: sound nobody asked for. A block or two are on their way at every change; more is a missed one. */
	private void healStrayTap() {
		long now = SystemClock.elapsedRealtime();
		if (tapStraySince == 0) {
			tapStraySince = now;
		} else if (now - tapStraySince > 1_000) {
			tapStraySince = now;
			dispatchTap();
		}
	}

	private void dispatchProfile() {
		if (!installed || !acceptingDocument || !YoutubePlaybackHostPolicy.isPreferredHost(web)) return;
		long generation = documentGeneration;
		WebAudioProfile profile = currentProfile();
		web.post(() -> {
			if (!installed || !acceptingDocument || (generation != documentGeneration) ||
					!isCurrentHostedDocument() || !YoutubePlaybackHostPolicy.isPreferredHost(web)) return;
			try {
				web.evaluateJavascript(updateProfileSource(generation, profile), null);
			} catch (RuntimeException ignored) {
				// A destroyed or replaced host must leave browser playback untouched.
			}
		});
	}

	private void invalidateDocument() {
		long previousGeneration = documentGeneration;
		acceptingDocument = false;
		tapRate = 0;
		tapPage = null;
		tapStraySince = 0;
		documentGeneration++;
		if ((previousGeneration != 0L) && isCurrentHostedDocument()) {
			try {
				web.evaluateJavascript(teardownSource(previousGeneration), null);
			} catch (RuntimeException ignored) {
				// The page may already be gone; pagehide has the same neutralization boundary.
			}
		}
		ScriptHandler current = script;
		script = null;
		if (current != null) current.remove();
	}

	private WebAudioProfile currentProfile() {
		try {
			AudioEffectsProfile profile = profiles.load();
			return WebAudioProfile.from(profile);
		} catch (RuntimeException error) {
			return WebAudioProfile.unity();
		}
	}

	static boolean isAllowedOrigin(String origin) {
		return ORIGINS.contains(origin);
	}

	static boolean isHostedDocument(@Nullable String url) {
		if (url == null) return false;
		try {
			URI uri = new URI(url);
			int port = uri.getPort();
			if (!"https".equalsIgnoreCase(uri.getScheme()) || ((port != -1) && (port != 443))) return false;
			String host = uri.getHost();
			return (host != null) && ("m.youtube.com".equalsIgnoreCase(host) ||
					"www.youtube.com".equalsIgnoreCase(host));
		} catch (URISyntaxException ignored) {
			return false;
		}
	}

	private boolean isCurrentHostedDocument() {
		return isHostedDocument(web.getUrl());
	}

	static String updateProfileSource(long generation, WebAudioProfile profile) {
		return WebAudioJsSource.updateProfileSource("__fermataYoutubeWebAudioV1", generation, profile);
	}

	static String teardownSource(long generation) {
		return WebAudioJsSource.teardownSource("__fermataYoutubeWebAudioV1", generation);
	}

	static String shimSource(long generation, WebAudioProfile initialProfile) {
		return shimSource(generation, initialProfile, 0);
	}

	/** [tapRate]: the rate the car wants the page's sound at right now, 0 when it does not. */
	static String shimSource(long generation, WebAudioProfile initialProfile, int tapRate) {
		return String.format(Locale.ROOT, """
			(function(){
			  'use strict';
			  if (window.top !== window || window.__fermataYoutubeWebAudioV1) return;
			  var generation = %d;
			  var profile = %s;
			  var tapRate = %d;
			%s
			  var ownership = new WeakMap(), encrypted = new WeakSet(), active = null, disposed = false;
			%s
			  profile = normalize(profile) || unity();
			  var resume = function(owner){
			    if (!owner || owner.resuming || owner.context.state !== 'suspended') return;
			    owner.resuming = true;
			    try {
			      var p = owner.context.resume();
			      if (p && p.then) p.then(function(){ owner.resuming = false; }, function(){ owner.resuming = false; });
			      else owner.resuming = false;
			    } catch(_) { owner.resuming = false; }
			  };
			  var candidate = function(){
			    var media = (typeof fermataActiveContentVideo === 'function') ? fermataActiveContentVideo() : null;
			    if (!media || !media.isConnected || media.paused || media.ended || media.readyState < 2 ||
			        media.mediaKeys != null || encrypted.has(media) || !isBlob(sourceOf(media))) return null;
			    return media;
			  };
			  var attach = function(media){
			    var prior = ownership.get(media);
			    if (prior) { active = prior; apply(prior); resume(prior); tapRoute(prior); return; }
			    try {
			      var Context = window.AudioContext || window.webkitAudioContext;
			      if (!Context) return;
			      // The car's rate (48 kHz as a rule): the tap hands the samples over as they are.
			      var context;
			      try { context = new Context({sampleRate: tapRate > 0 ? tapRate : 48000}); } catch(_) { context = new Context(); }
			      var nodes = buildAudioNodes(context);
			      var source = context.createMediaElementSource(media);
			      source.connect(nodes.preamp);
			      var owner = {
			        media: media, context: context, source: source,
			        preamp: nodes.preamp, filters: nodes.filters,
			        nen: nodes.nen, bu: nodes.bu, output: nodes.output,
			        resuming: false
			      };
			      ownership.set(media, owner);
			      active = owner;
			      owners.push(owner);
			      apply(owner);
			      resume(owner);
			      tapRoute(owner);
			    } catch(_) { if (active) neutral(active); }
			  };
			  var evaluate = function(){
			    if (disposed) return;
			    var media = candidate();
			    if (media && (ownership.get(media) || (profile.m && profile.e) || tapRate > 0)) { attach(media); return; }
			    if (active && active.media && active.media.mediaKeys != null) neutral(active);
			  };
			  var schedule = function(){ if (!disposed) Promise.resolve().then(evaluate); };
			  var onMedia = function(event){
			    if (disposed) return;
			    var media = event.target;
			    if (!media || media.tagName !== 'VIDEO') return;
			    if (event.type === 'encrypted' || event.type === 'webkitneedkey') {
			      encrypted.add(media);
			      if (active && active.media === media) neutral(active);
			    }
			    schedule();
			  };
			  var events = ['play','playing','timeupdate','loadeddata','canplay','loadstart','emptied','ended','error','encrypted','webkitneedkey'];
			  for (var e = 0; e < events.length; e++) document.addEventListener(events[e], onMedia, true);
			  var observer = new MutationObserver(schedule);
			  if (document.documentElement) observer.observe(document.documentElement, {childList:true, subtree:true, attributes:true, attributeFilter:['src','style','class','hidden']});
			  var teardown = function(messageGeneration){
			    if (messageGeneration !== generation || disposed) return false;
			    disposed = true;
			    for (var e = 0; e < events.length; e++) {
			      try { document.removeEventListener(events[e], onMedia, true); } catch (_) {}
			    }
			    observer.disconnect();
			    neutral(active);
			    tapAll();
			    return true;
			  };
			  addEventListener('pagehide', function(){ teardown(generation); }, {once:true});
			  window.__fermataYoutubeWebAudioV1 = Object.freeze({
			    version: VERSION,
			    status: function(){ return {r: active ? 'SUPPORTED_ACTIVE' : 'NO_MEDIA', m: profile.m, e: profile.e, p: profile.p, b: active ? active.filters[5].gain.value : null}; },
			    updateProfile: function(messageGeneration, value){
			      if (messageGeneration !== generation || disposed) return false;
			      var next = normalize(value);
			      if (!next) return false;
			      profile = next;
			      apply(active);
			      schedule();
			      return true;
			    },
			    setCarTap: function(messageGeneration, value){
			      if (messageGeneration !== generation || disposed) return false;
			      tapRate = (typeof value === 'number' && value > 0) ? value : 0;
			      tapAll();
			      schedule();
			      return true;
			    },
			    teardown: teardown
			  });
			  // Which rate this script was written with: the car may want another one by now.
			  try {
			    var port = window[TAP_PORT];
			    if (port) port.postMessage(JSON.stringify({v:1, g:generation, t:'tap', s:'ready', r:tapRate}));
			  } catch(_) {}
			})();
			""", generation, initialProfile.toJavascriptObject(), Math.max(0, tapRate),
				WebAudioJsSource.CORE_DSP_LOGIC, YoutubeCarSound.JS);
	}
}
