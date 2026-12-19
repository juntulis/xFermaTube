package me.aap.fermata.addon.web.yt;

import static me.aap.fermata.BuildConfig.AUTO;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.IdRes;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import android.support.v4.media.MediaMetadataCompat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import me.aap.fermata.FermataApplication;
import me.aap.fermata.addon.AddonCapability;
import me.aap.fermata.addon.AddonInfo;
import me.aap.fermata.addon.FermataAddon;
import me.aap.fermata.addon.MediaItemResolverAddon;
import me.aap.fermata.addon.external.ExternalPlaybackHandler;
import me.aap.fermata.addon.external.ExternalPlaybackRequest;
import me.aap.fermata.addon.external.ExternalPlaybackTargetKind;
import me.aap.fermata.addon.web.R;
import me.aap.fermata.addon.web.WebBrowserAddon;
import me.aap.fermata.media.engine.MediaEngine;
import me.aap.fermata.media.service.MediaSessionCallback;
import me.aap.fermata.media.lib.DefaultMediaLib;
import me.aap.fermata.media.lib.ExtRoot;
import me.aap.fermata.media.lib.MediaLib.Item;
import me.aap.fermata.media.lib.MediaLib.PlayableItem;
import me.aap.fermata.media.lib.MediaLib.Recent;
import me.aap.fermata.media.pref.FavoritesPrefs;
import me.aap.fermata.media.service.FermataMediaServiceConnection;
import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivity;
import me.aap.utils.ui.activity.ActivityDelegate;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.async.Completed;
import me.aap.utils.function.BooleanSupplier;
import me.aap.utils.function.IntSupplier;
import me.aap.utils.function.LongSupplier;
import me.aap.utils.function.Supplier;
import me.aap.utils.log.Log;
import me.aap.utils.misc.ChangeableCondition;
import me.aap.utils.pref.PreferenceSet;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.SharedPreferenceStore;
import me.aap.utils.ui.fragment.ActivityFragment;
import me.aap.utils.vfs.generic.GenericFileSystem;

/**
 * @author Andrey Pavlenko
 */
@Keep
@SuppressWarnings("unused")
public class YoutubeAddon extends WebBrowserAddon
		implements PreferenceStore.Listener, MediaItemResolverAddon, me.aap.fermata.xf.XfSyncSettings {
	@NonNull
	private static final AddonInfo info = FermataAddon.findAddonInfo(YoutubeAddon.class.getName());
	public static final int YT_DARK_MODE_DISABLED = 0;
	public static final int YT_DARK_MODE_ENABLED = 1;
	public static final int YT_DARK_MODE_AUTO = 2;
	private static final Pref<IntSupplier> YT_DARK_MODE = Pref.i("YT_DARK_MODE", YT_DARK_MODE_AUTO);
	private static final Pref<BooleanSupplier> YT_DESKTOP_VERSION = Pref.b("YT_DESKTOP_VERSION", false);
	private static final Pref<Supplier<String[]>> YT_BOOKMARKS = Pref.sa("YT_BOOKMARKS");
	private static final Pref<Supplier<String>> VIDEO_SCALE = Pref.s("VIDEO_SCALE", VideoScale.CONTAIN::prefName);
	private static final Pref<Supplier<String>> YT_LAST_URL = Pref.s("YT_LAST_URL", "https://m.youtube.com");
	private static final Pref<BooleanSupplier> YT_SESSION_COLD =
			Pref.b("YT_SESSION_COLD_V2", false);
	private static final Pref<LongSupplier> YT_SESSION_SOFT_LEFT_AT =
			Pref.l("YT_SESSION_SOFT_LEFT_AT_V2", 0L);
	private static final Pref<BooleanSupplier> YT_OPEN_ON_START = Pref.b("YT_OPEN_ON_START", false);
	private static final Pref<BooleanSupplier> YT_AUTO_HIGHEST_QUALITY =
			Pref.b("YT_AUTO_HIGHEST_QUALITY", false);
	private static final Pref<BooleanSupplier> YT_AUTO_FULLSCREEN =
			YoutubePlayerPreferences.AUTO_FULLSCREEN;
	// xFermata: „aukščiausios kokybės“ riba. Vėlinimo kadrai ne platesni nei 1280 px, todėl 1440p / 4K
	// tik eikvoja procesorių, bateriją ir duomenis. 0 = 720p, 1 = 1080p (numatyta), 2 = be ribos.
	private static final Pref<IntSupplier> XF_MAX_QUALITY = Pref.i("XF_YT_MAX_QUALITY", 1);
	private static final String[] XF_MAX_QUALITY_LEVELS = {"hd720", "hd1080", "highres"};
	// xFermata: ar rodyti ⏱ ženkliuką video kampe (vėlinimas ir auto veikia ir jį paslėpus).
	private static final Pref<BooleanSupplier> XF_SYNC_BADGE = Pref.b("XF_SYNC_BADGE", true);
	// xFermaTube: ⏱ vieta video plote atskirai YouTube ir Web naršyklei: 0–3 kampai (VK, VD, AK, AD),
	// 4 = kur nutempta pirštu (XF_BADGE_XY_*: „x,y“, 0..1 laisvo ploto dalys).
	private static final String[] XF_BADGE_CORNERS = {"0,0", "1,0", "0,1", "1,1"};
	private static final int XF_BADGE_DRAGGED = 4;
	private static final Pref<IntSupplier> XF_BADGE_POS_YT = Pref.i("XF_BADGE_POS_YT", 0);
	private static final Pref<IntSupplier> XF_BADGE_POS_WEB = Pref.i("XF_BADGE_POS_WEB", 0);
	private static final Pref<Supplier<String>> XF_BADGE_XY_YT = Pref.s("XF_BADGE_XY_YT", "0,0");
	private static final Pref<Supplier<String>> XF_BADGE_XY_WEB = Pref.s("XF_BADGE_XY_WEB", "0,0");
	// xFermaTube: the app's own sync signal during 🎤 (XfLinkProbe): 0 off, 1 inaudible, 2 audible
	private static final Pref<IntSupplier> XF_LINK_PROBE = Pref.i("XF_LINK_PROBE", 1);
	// xFermaTube: telefono kameros matavimo rezultatas automobilio WebView'ui („ms@laikas“, kad kiekvienas
	// matavimas būtų naujas pokytis). Automobilio WebView jį pritaiko vieną kartą ir išvalo.
	private static final Pref<Supplier<String>> XF_CAM_CORR = Pref.s("XF_CAM_CORR", "");
	// xFermaTube: kuriems ryšiams (usb, wifi) vienkartinis kameros vedlys jau atliktas; „never“ – nebeklausti.
	private static final Pref<Supplier<String>> XF_CAL_DONE = Pref.s("XF_CAL_DONE", "");
	private static final Pref<Supplier<String>> YT_ITEM_HISTORY = Pref.s("YT_ITEM_HISTORY", "");
	private static final Pref<Supplier<String>> YT_PINNED_ITEMS = Pref.s("YT_PINNED_ITEMS", "");
	private static final YoutubeRetentionPolicy ITEM_RETENTION =
			new YoutubeRetentionPolicy(10, Long.MAX_VALUE);
	private static final YoutubeSessionPolicy SESSION_POLICY = new YoutubeSessionPolicy(
			YoutubeSessionPolicy.DEFAULT_RETENTION_MILLIS);
	private final YoutubeNavigationGeneration navigationGeneration =
			new YoutubeNavigationGeneration();
	private final YoutubeRuntime runtime = new YoutubeRuntime(this);
	private final YoutubeContinueSource continueSource = new YoutubeContinueSource(this);

	@NonNull
	@Override
	public String getVoiceTarget() {
		return "youtube";
	}

	@NonNull
	@Override
	public ExternalPlaybackTargetKind getExternalPlaybackTargetKind() {
		return ExternalPlaybackTargetKind.YOUTUBE_ID;
	}

	@Override
	public int getExternalPlaybackPriority() {
		return 100;
	}

	@NonNull
	@Override
	public FutureSupplier<PlayableItem> createExternalPlaybackItem(DefaultMediaLib lib,
			ExternalPlaybackRequest request) {
		if (request.getTargetKind() != ExternalPlaybackTargetKind.YOUTUBE_ID)
			return ExternalPlaybackHandler.unavailable();
		YoutubeItem descriptor = externalDescriptor(request);
		updateYoutubeItem(descriptor);
		return Completed.completed(new YoutubeHistoryItem(this, lib, descriptor));
	}

	static YoutubeItem externalDescriptor(ExternalPlaybackRequest request) {
		String videoId = request.getTarget();
		return new YoutubeItem(videoId, "https://m.youtube.com/watch?v=" + videoId,
				request.getTitle(), request.getArtworkUri(), request.getDurationMillis(), 0L);
	}

	@Override
	public boolean resolveVoiceSelection(MainActivityDelegate activity, String stableId) {
		if (!(activity.getActiveFragment() instanceof YoutubeFragment fragment)) return false;
		return fragment.playVoiceSelection(stableId);
	}
	private static final Pref<BooleanSupplier> YT_SKIP_ADD = AUTO ? Pref.b("YT_SKIP_ADD", true) : null;
	private final YoutubePlaybackMetadata playbackMetadata = new YoutubePlaybackMetadata();
	private boolean ignorePrefChange;

	@Override
	public void install() {
		getSharedPreferences().edit()
				.remove("YT_SESSION_RESET_PENDING")
				.remove("YT_SESSION_LEFT_AT")
				.remove("YT_SESSION_COLD_V2")
				.remove("YT_RESUME_POS")
				.remove("YT_RESUME_VIDEO_ID")
				.apply();
		reconcilePinnedItems();
		me.aap.fermata.xf.XfContinueSource.set(continueSource);
		me.aap.fermata.xf.XfMicSync.setMic(XfMicRecorder::curve);   // the local player measures with the same recorder
		if (AUTO) xfKeepOpenOnCarOff();
		xfInstallCalibrationOffer();
	}

	// ---- xFermaTube: pirmo paleidimo vedlys (vienkartinis garso ir vaizdo suderinimas telefono kamera) ----
	// Kai automobilio ekrane atidaryta programa, o šiam ryšiui (laidas / belaidis) vedlys dar nedarytas,
	// telefone (kai programa atidaryta) pasiūlomas vedlys; automobilio ekrane – užuomina atidaryti telefoną.
	private final android.os.Handler xfMain = new android.os.Handler(android.os.Looper.getMainLooper());
	private long xfCalSnoozeEpoch = -1, xfCalHintEpoch = -1;
	private boolean xfCalShowing;
	private final Runnable xfCalOffer = this::xfMaybeOfferCalibration;

	private void xfInstallCalibrationOffer() {
		FermataApplication.get().registerActivityLifecycleCallbacks(
				new android.app.Application.ActivityLifecycleCallbacks() {
					@Override
					public void onActivityResumed(@NonNull android.app.Activity act) {
						if (act instanceof me.aap.fermata.ui.activity.MainActivity) {
							xfMain.removeCallbacks(xfCalOffer);
							xfMain.postDelayed(xfCalOffer, 1500);
						}
					}

					@Override
					public void onActivityCreated(@NonNull android.app.Activity act, android.os.Bundle b) {
					}

					@Override
					public void onActivityStarted(@NonNull android.app.Activity act) {
					}

					@Override
					public void onActivityPaused(@NonNull android.app.Activity act) {
					}

					@Override
					public void onActivityStopped(@NonNull android.app.Activity act) {
					}

					@Override
					public void onActivitySaveInstanceState(@NonNull android.app.Activity act,
							@NonNull android.os.Bundle b) {
					}

					@Override
					public void onActivityDestroyed(@NonNull android.app.Activity act) {
					}
				});
	}

	/** Automobilio WebView įkėlė puslapį (kviečiama pagrindinėje gijoje). */
	void xfCarWebReady() {
		xfMain.removeCallbacks(xfCalOffer);
		xfMain.postDelayed(xfCalOffer, 5000);
	}

	private static long xfConnectionEpoch() {
		try {
			return me.aap.fermata.auto.AutomotiveNavigationController.get().captureSourceToken(0).connectionEpoch();
		} catch (RuntimeException ex) {
			return -2;
		}
	}

	private void xfMaybeOfferCalibration() {
		if (xfCalShowing) return;
		YoutubeWebView car = YoutubeWebView.xfCarWeb();
		if (car == null) return;
		String conn = car.xfConnection();
		if ("phone".equals(conn) || xfCalDone(conn)) return;
		long epoch = xfConnectionEpoch();
		if (epoch == xfCalSnoozeEpoch) return;
		me.aap.fermata.ui.activity.MainActivity m = me.aap.fermata.ui.activity.MainActivity.getActiveInstance();
		MainActivityDelegate a = null;
		if ((m != null) && !m.isFinishing()) {
			try {
				a = MainActivityDelegate.get(m);
			} catch (RuntimeException ignored) {
			}
		}
		if ((a == null) || a.isCarActivity()) {
			if (epoch != xfCalHintEpoch) {
				xfCalHintEpoch = epoch;
				car.xfHint("One-time sound sync: park, then open xFermaTube on your phone (about a minute).");
			}
			return;
		}
		Log.i("xF: offering the one-time sync wizard for " + conn);
		XfCamSync.show(a, this, true);
	}

	void xfCalOpened() {
		xfCalShowing = true;
	}

	/** Vedlys uždarytas: later – nebeklausti per šį prisijungimą. */
	void xfCalClosed(boolean later) {
		xfCalShowing = false;
		if (later) xfCalSnoozeEpoch = xfConnectionEpoch();
	}

	boolean xfCalDone(String conn) {
		String v = getPreferenceStore().getStringPref(XF_CAL_DONE);
		if ((v == null) || v.isEmpty()) return false;
		for (String s : v.split(",")) {
			if (s.equals(conn) || s.equals("never")) return true;
		}
		return false;
	}

	void xfCalMark(String what) {
		if (xfCalDone(what) && !"never".equals(what)) return;
		String v = getPreferenceStore().getStringPref(XF_CAL_DONE);
		v = ((v == null) || v.isEmpty()) ? what : v + "," + what;
		try (PreferenceStore.Edit e = getPreferenceStore().editPreferenceStore()) {
			e.setStringPref(XF_CAL_DONE, v);
		}
	}

	// ---- xFermaTube: „Open on car“ visada išjungtas ----
	// Video groja tik automobilyje, telefone rodomi tik nustatymai ir prisijungimas, todėl telefono
	// paspaudimų perkėlimas į automobilį nereikalingas.
	private void xfKeepOpenOnCarOff() {
		me.aap.fermata.auto.OpenOnCarMode mode =
				me.aap.fermata.auto.AutomotiveNavigationController.get().getOpenOnCarMode();
		android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
		mode.addListener((available, enabled, revision) -> {
			if (enabled) h.post(() -> {
				if (mode.isEnabled()) mode.setEnabled(false);
			});
		});
	}

	@IdRes
	@Override
	public int getAddonId() {
		return me.aap.fermata.R.id.youtube_fragment;
	}

	@NonNull
	public AddonInfo getInfo() {
		return info;
	}

	@NonNull
	@Override
	public ActivityFragment createFragment() {
		return new YoutubeFragment();
	}

	@Override
	public Pref<IntSupplier> getForceDarkPref() {
		return YT_DARK_MODE;
	}

	@Override
	public Pref<BooleanSupplier> getDesktopVersionPref() {
		return YT_DESKTOP_VERSION;
	}

	@Override
	public Pref<Supplier<String[]>> getBookmarksPref() {
		return YT_BOOKMARKS;
	}

	boolean skipAd() {
		return AUTO && getPreferenceStore().getBooleanPref(YT_SKIP_ADD);
	}

	boolean skipAdChanged(List<Pref<?>> prefs) {
		return AUTO && prefs.contains(YT_SKIP_ADD);
	}

	/** xFermaTube: the sync rows, shown first in Settings so that the camera check is easy to find. */
	@Override
	public void xfContributeSyncSettings(Context ctx, PreferenceSet set, MainActivityDelegate a) {
		// Kameros testas tik telefone (kamerą reikia nukreipti į automobilio ekraną)
		if ((a != null) && !a.isCarActivity()) {
			set.addButton(o -> {
				o.title = R.string.xf_cam_sync;
				o.subtitle = R.string.xf_cam_sync_sub;
				o.icon = me.aap.fermata.R.drawable.ic_camera;
				o.onClick = () -> XfCamSync.show(a, this, false);
			});
		}
		set.addBooleanPref(o -> {
			o.store = getPreferenceStore();
			o.pref = XF_SYNC_BADGE;
			o.title = R.string.xf_sync_badge;
			o.subtitle = R.string.xf_sync_badge_sub;
			o.icon = me.aap.fermata.R.drawable.timer;
		});
		// Retai keičiami: ⏱ vieta ir signalas – atskirame puslapyje
		PreferenceSet more = set.subSet(o -> {
			o.title = me.aap.fermata.R.string.xf_more_sync;
			o.subtitle = me.aap.fermata.R.string.xf_more_sync_sub;
			o.icon = me.aap.fermata.R.drawable.xf_ic_tune;
		});
		xfAddBadgePlaceAndSignal(more);
	}

	@Override
	public void xfOpenCamSync(MainActivityDelegate a) {
		if ((a != null) && !a.isCarActivity()) XfCamSync.show(a, this, false);
	}

	@Override
	public void xfContributeBadgeSettings(Context ctx, PreferenceSet set) {
		set.addBooleanPref(o -> {
			o.store = getPreferenceStore();
			o.pref = XF_SYNC_BADGE;
			o.title = R.string.xf_sync_badge;
			o.subtitle = R.string.xf_sync_badge_sub;
			o.icon = me.aap.fermata.R.drawable.timer;
		});
		xfAddBadgePlaceAndSignal(set);
	}

	@Override
	public void xfContributeQualitySettings(Context ctx, PreferenceSet set) {
		xfRegisterListeners();
		set.addBooleanPref(o -> {
			o.store = getPreferenceStore();
			o.pref = YT_AUTO_HIGHEST_QUALITY;
			o.title = R.string.auto_highest_video_quality;
			o.icon = me.aap.fermata.R.drawable.xf_ic_hd;
		});
		// The limit applies only while the highest quality is picked (YoutubeWebView)
		var highest = me.aap.utils.pref.PrefCondition.create(getPreferenceStore(), YT_AUTO_HIGHEST_QUALITY);
		set.addListPref(o -> {
			o.store = getPreferenceStore();
			o.pref = XF_MAX_QUALITY;
			o.title = R.string.xf_max_quality;
			o.subtitle = R.string.xf_max_quality_sub;
			o.formatSubtitle = true;
			o.icon = R.drawable.video_quality;
			o.values = new int[]{R.string.xf_max_quality_720, R.string.xf_max_quality_1080,
					R.string.xf_max_quality_none};
			o.visibility = highest.copy();
		});
	}

	@Override
	public CharSequence xfQualitySummary(Context ctx) {
		if (!autoHighestQuality()) return ctx.getString(me.aap.fermata.R.string.xf_set_quality_auto);
		int i = getPreferenceStore().getIntPref(XF_MAX_QUALITY);
		int[] names = {R.string.xf_max_quality_720, R.string.xf_max_quality_1080, R.string.xf_max_quality_none};
		String limit = ctx.getString(names[((i < 0) || (i >= names.length)) ? 1 : i]);
		return ctx.getString(me.aap.fermata.R.string.xf_set_quality_highest, limit);
	}

	@Override
	public void xfContributePageSettings(Context ctx, PreferenceSet set) {
		PreferenceStore store = FermataApplication.get().getPreferenceStore();
		ChangeableCondition visibility = me.aap.utils.pref.PrefCondition.create(store, getInfo().enabledPref);
		super.contributeSettings(ctx, store, set, visibility);
		xfRegisterListeners();
		YoutubePlayerPreferences.contributeAutoFullscreenSetting(getPreferenceStore(), set, visibility);
		if (AUTO) {
			set.addBooleanPref(o -> {
				o.store = getPreferenceStore();
				o.pref = YT_SKIP_ADD;
				o.title = R.string.try_to_skip_ad;
				o.icon = me.aap.fermata.R.drawable.xf_ic_block;
				o.visibility = visibility.copy();
			});
		}
		YoutubeSponsorBlock.contributeSettings(getPreferenceStore(), set, visibility);
	}

	private void xfRegisterListeners() {
		getPreferenceStore().addBroadcastListener(this);
		MainActivityPrefs.get().addBroadcastListener(this);
		FermataApplication.get().getPreferenceStore().addBroadcastListener(this);
	}

	/** ⏱ place (YouTube, and Web when there is one) and the sync signal. */
	private void xfAddBadgePlaceAndSignal(PreferenceSet more) {
		xfAddBadgePosPref(more, XF_BADGE_POS_YT, R.string.xf_badge_pos_yt);
		if (me.aap.fermata.xf.XfConfig.WEB_PROTO)
			xfAddBadgePosPref(more, XF_BADGE_POS_WEB, R.string.xf_badge_pos_web);
		more.addListPref(o -> {
			o.store = getPreferenceStore();
			o.pref = XF_LINK_PROBE;
			o.title = R.string.xf_link_probe;
			o.subtitle = R.string.xf_link_probe_sub;
			o.formatSubtitle = true;
			o.icon = me.aap.fermata.R.drawable.xf_ic_equalizer;
			o.values = new int[]{R.string.xf_link_probe_off, R.string.xf_link_probe_hi,
					R.string.xf_link_probe_lo};
		});
	}

	/** XfLinkProbe mode (OFF, INAUDIBLE, AUDIBLE). */
	int xfLinkProbe() {
		int m = getPreferenceStore().getIntPref(XF_LINK_PROBE);
		return ((m >= XfLinkProbe.OFF) && (m <= XfLinkProbe.AUDIBLE)) ? m : XfLinkProbe.OFF;
	}

	private void xfAddBadgePosPref(PreferenceSet set, Pref<IntSupplier> pref, int title) {
		set.addListPref(o -> {
			o.store = getPreferenceStore();
			o.pref = pref;
			o.title = title;
			o.subtitle = R.string.xf_badge_pos_sub;
			o.icon = me.aap.fermata.R.drawable.xf_ic_move;
			o.formatSubtitle = true;
			o.values = new int[]{R.string.xf_badge_pos_tl, R.string.xf_badge_pos_tr,
					R.string.xf_badge_pos_bl, R.string.xf_badge_pos_br, R.string.xf_badge_pos_drag};
		});
	}

	/** ⏱ vieta puslapio skriptui: „x,y“, 0..1 laisvo video ploto dalys (0,0 – viršuje kairėje). */
	public String xfBadgePos(boolean web) {
		int i = getPreferenceStore().getIntPref(web ? XF_BADGE_POS_WEB : XF_BADGE_POS_YT);
		if ((i >= 0) && (i < XF_BADGE_CORNERS.length)) return XF_BADGE_CORNERS[i];
		String xy = xfCleanPos(getPreferenceStore().getStringPref(web ? XF_BADGE_XY_WEB : XF_BADGE_XY_YT));
		return (xy == null) ? XF_BADGE_CORNERS[0] : xy;
	}

	/** ⏱ nutemptas pirštu: vieta įsimenama, o nustatymas perjungiamas į „Where I dragged it“. */
	public void xfSetBadgePos(boolean web, String data) {
		String xy = xfCleanPos(data);
		if (xy == null) return;
		try (PreferenceStore.Edit e = getPreferenceStore().editPreferenceStore()) {
			e.setStringPref(web ? XF_BADGE_XY_WEB : XF_BADGE_XY_YT, xy);
			e.setIntPref(web ? XF_BADGE_POS_WEB : XF_BADGE_POS_YT, XF_BADGE_DRAGGED);
		}
	}

	boolean xfBadgePosChanged(List<Pref<?>> prefs) {
		return prefs.contains(XF_BADGE_POS_YT) || prefs.contains(XF_BADGE_XY_YT);
	}

	/** „x,y“ su skaičiais 0..1 (puslapis gali atsiųsti bet ką); null – netinkama. */
	static String xfCleanPos(String s) {
		if (s == null) return null;
		String[] p = s.split(",");
		if (p.length != 2) return null;
		try {
			float x = Float.parseFloat(p[0].trim()), y = Float.parseFloat(p[1].trim());
			if (!(x >= 0f && x <= 1f && y >= 0f && y <= 1f)) return null;
			return String.format(java.util.Locale.ROOT, "%.3f,%.3f", x, y);
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	@Override
	public void contributeSettings(Context ctx, PreferenceStore store, PreferenceSet set,
																 ChangeableCondition visibility) {
		super.contributeSettings(ctx, store, set, visibility);
		xfRegisterListeners();

		set.addBooleanPref(o -> {
			o.store = getPreferenceStore();
			o.pref = YT_AUTO_HIGHEST_QUALITY;
			o.title = R.string.auto_highest_video_quality;
			o.icon = me.aap.fermata.R.drawable.xf_ic_hd;
			o.visibility = visibility;
		});
		set.addListPref(o -> {
			o.store = getPreferenceStore();
			o.pref = XF_MAX_QUALITY;
			o.title = R.string.xf_max_quality;
			o.subtitle = R.string.xf_max_quality_sub;
			o.formatSubtitle = true;
			o.icon = R.drawable.video_quality;
			o.values = new int[]{R.string.xf_max_quality_720, R.string.xf_max_quality_1080,
					R.string.xf_max_quality_none};
			o.visibility = visibility;
		});
		YoutubePlayerPreferences.contributeAutoFullscreenSetting(getPreferenceStore(), set, visibility);
		if (AUTO) {
			set.addBooleanPref(o -> {
				o.store = getPreferenceStore();
				o.pref = YT_SKIP_ADD;
				o.title = R.string.try_to_skip_ad;
				o.icon = me.aap.fermata.R.drawable.xf_ic_block;
				o.visibility = visibility;
			});
		}

		YoutubeSponsorBlock.contributeSettings(getPreferenceStore(), set, visibility);
	}

	@Override
	public void onPreferenceChanged(PreferenceStore store, List<Pref<?>> prefs) {
		if (ignorePrefChange) return;
		ignorePrefChange = true;

		if (prefs.contains(getInfo().enabledPref)) {
			if (!store.getBooleanPref(getInfo().enabledPref)) {
				MainActivityPrefs ap = MainActivityPrefs.get();
				getPreferenceStore().applyBooleanPref(YT_OPEN_ON_START, false);
				if (getInfo().className.equals(ap.getShowAddonOnStartPref()))
					ap.setShowAddonOnStartPref(null);
			}
		} else if (prefs.contains(YT_OPEN_ON_START)) {
			MainActivityPrefs ap = MainActivityPrefs.get();
			if (store.getBooleanPref(YT_OPEN_ON_START)) {
				ap.setShowAddonOnStartPref(getInfo().className);
			} else if (getInfo().className.equals(ap.getShowAddonOnStartPref())) {
				ap.setShowAddonOnStartPref(null);
			}
		} else if (prefs.contains(MainActivityPrefs.SHOW_ADDON_ON_START)) {
			getPreferenceStore().applyBooleanPref(YT_OPEN_ON_START,
					getInfo().className.equals(MainActivityPrefs.get().getShowAddonOnStartPref()));
		}

		ignorePrefChange = false;
	}

	@Override
	public void uninstall() {
		if (me.aap.fermata.xf.XfContinueSource.get() == continueSource)
			me.aap.fermata.xf.XfContinueSource.set(null);
		stopOwnedPlayback();
		getPreferenceStore().removeBroadcastListener(this);
		MainActivityPrefs.get().removeBroadcastListener(this);
		FermataApplication.get().getPreferenceStore().removeBroadcastListener(this);
	}

	private void stopOwnedPlayback() {
		MainActivityDelegate activity = MainActivityDelegate.getActivityDelegate(
				FermataApplication.get()).peek();
		if (activity != null) {
			stopOwnedPlayback(activity.getMediaSessionCallback());
			return;
		}

		FermataMediaServiceConnection.connect(null).main().onSuccess(connection -> {
			MediaSessionCallback callback = connection.getMediaSessionCallback();
			if (callback != null) stopOwnedPlayback(callback);
			connection.disconnect();
		}).onFailure(error -> Log.d(error, "YouTube service unavailable during uninstall"));
	}

	private void stopOwnedPlayback(MediaSessionCallback callback) {
		MediaEngine engine = callback.getEngine();
		if ((engine instanceof YoutubeSessionEngine youtube) && youtube.belongsTo(this)) {
			callback.onStop();
		} else if ((engine instanceof YoutubeMediaEngine youtube) && youtube.belongsTo(this)) {
			callback.onStop();
		}
	}

	VideoScale getScale() {
		switch (getPreferenceStore().getStringPref(VIDEO_SCALE)) {
			case "fill":
				return VideoScale.FILL;
			case "contain":
				return VideoScale.CONTAIN;
			case "cover":
				return VideoScale.COVER;
			default:
				return VideoScale.NONE;
		}
	}

	void setScale(VideoScale scale) {
		getPreferenceStore().applyStringPref(VIDEO_SCALE, scale.prefName());
		YoutubeVideoScaleController.apply(currentPlaybackActivity(), scale);
	}

	String getLastYoutubeUrl() {
		return getPreferenceStore().getStringPref(YT_LAST_URL);
	}

	private void setLastYoutubeUrl(String url) {
		// xFermaTube: the phone opens Google sign-in pages; the car screen must not start on them
		try {
			String host = (url == null) ? null : android.net.Uri.parse(url).getHost();
			if ((host == null) || !(host.equals("youtube.com") || host.endsWith(".youtube.com"))) return;
		} catch (RuntimeException ex) {
			return;
		}
		getPreferenceStore().applyStringPref(YT_LAST_URL, url);
	}

	void setLastYoutubeUrl(String url, long generation) {
		if (isNavigationGenerationCurrent(generation)) setLastYoutubeUrl(url);
	}

	long beginNavigation(boolean explicitTarget) {
		long generation = navigationGeneration.next();
		if ((generation > 0L) && explicitTarget) clearSessionBoundary();
		return generation;
	}

	long beginNavigationRuntime() {
		return navigationGeneration.openRuntime();
	}

	boolean isNavigationGenerationCurrent(long generation) {
		return navigationGeneration.isCurrent(generation);
	}

	void markSessionInactive(long timestampMillis) {
		getSharedPreferences().edit().putLong(YT_SESSION_SOFT_LEFT_AT.getName(),
				Math.max(0L, timestampMillis)).apply();
	}

	SessionReturnAction consumeSessionReturn(long timestampMillis, boolean explicitTarget,
			boolean playbackActive, long generation) {
		if (!isNavigationGenerationCurrent(generation)) return SessionReturnAction.KEEP;
		SharedPreferences prefs = getSharedPreferences();
		YoutubeSessionPolicy.Action action = SESSION_POLICY.resolve(explicitTarget, playbackActive,
				prefs.getBoolean(YT_SESSION_COLD.getName(), false),
				prefs.getLong(YT_SESSION_SOFT_LEFT_AT.getName(), 0L), timestampMillis);
		clearSessionBoundary();
		return (action == YoutubeSessionPolicy.Action.RESET_HOME) ?
				SessionReturnAction.RESET_HOME : SessionReturnAction.KEEP;
	}

	SessionReturnAction consumeEntry(MainActivityDelegate activity, long timestampMillis,
			boolean explicitTarget, boolean playbackActive, long generation) {
		SessionReturnAction automotive = runtime.consumeEntry(activity, explicitTarget, playbackActive);
		return (automotive != null) ? automotive : consumeSessionReturn(timestampMillis,
				explicitTarget, playbackActive, generation);
	}

	@Override
	public void onAutomotiveShutdown() {
		navigationGeneration.closeRuntime();
		super.onAutomotiveShutdown();
	}

	@Override
	public void onAutomotiveSessionStarted() {
		// A retained WebView must be able to issue fresh explicit navigations in the new AA session.
		navigationGeneration.openRuntime();
		super.onAutomotiveSessionStarted();
	}

	private void clearSessionBoundary() {
		getSharedPreferences().edit()
				.remove(YT_SESSION_COLD.getName())
				.remove(YT_SESSION_SOFT_LEFT_AT.getName())
				.apply();
	}

	boolean autoHighestQuality() {
		return getPreferenceStore().getBooleanPref(YT_AUTO_HIGHEST_QUALITY);
	}

	/** xFermata: YouTube kokybės lygis, virš kurio „aukščiausia kokybė“ nekyla (hd720 / hd1080 / highres). */
	String xfMaxQuality() {
		int i = getPreferenceStore().getIntPref(XF_MAX_QUALITY);
		return XF_MAX_QUALITY_LEVELS[((i < 0) || (i >= XF_MAX_QUALITY_LEVELS.length)) ? 1 : i];
	}

	boolean xfMaxQualityChanged(List<Pref<?>> prefs) {
		return prefs.contains(XF_MAX_QUALITY);
	}

	public boolean xfSyncBadge() {
		return getPreferenceStore().getBooleanPref(XF_SYNC_BADGE);
	}

	boolean xfCamCorrChanged(List<Pref<?>> prefs) {
		return prefs.contains(XF_CAM_CORR);
	}

	/** Kameros korekcija ms (0 – nėra); paimta reikšmė išvaloma, kad nebūtų pritaikyta dar kartą. */
	synchronized int xfTakeCamCorr() {
		String v = getPreferenceStore().getStringPref(XF_CAM_CORR);
		if ((v == null) || v.isEmpty()) return 0;
		try (PreferenceStore.Edit e = getPreferenceStore().editPreferenceStore()) {
			e.setStringPref(XF_CAM_CORR, "");
		}
		try {
			int at = v.indexOf('@');
			return Integer.parseInt((at < 0) ? v : v.substring(0, at));
		} catch (NumberFormatException ex) {
			return 0;
		}
	}

	void xfPutCamCorr(int ms) {
		try (PreferenceStore.Edit e = getPreferenceStore().editPreferenceStore()) {
			e.setStringPref(XF_CAM_CORR, ms + "@" + System.currentTimeMillis());
		}
	}

	boolean xfSyncBadgeChanged(List<Pref<?>> prefs) {
		return prefs.contains(XF_SYNC_BADGE);
	}

	boolean getAutoFullscreen() {
		return YoutubePlayerPreferences.getAutoFullscreen(getPreferenceStore());
	}

	void setAutoFullscreen(boolean enabled) {
		YoutubePlayerPreferences.setAutoFullscreen(getPreferenceStore(), enabled);
	}

	boolean autoFullscreenChanged(List<Pref<?>> prefs) {
		return prefs.contains(YT_AUTO_FULLSCREEN);
	}

	YoutubePlaybackMetadata getPlaybackMetadata() {
		return playbackMetadata;
	}

	void rememberYoutubeItem(YoutubeItem item) {
		if (item == null) return;
		YoutubeItem played = item.playedAt(System.currentTimeMillis());
		storeYoutubeItem(played);
		YoutubeRecentSync.add(currentPlaybackActivity(), this, played);
	}

	void updateYoutubeItem(YoutubeItem item) {
		if (item == null) return;
		storeYoutubeItem(item);
	}

	private void storeYoutubeItem(YoutubeItem item) {
		YoutubeItemCodec.DecodeResult storedResult = decodePreference(YT_ITEM_HISTORY);
		if (storedResult.isUnsupported()) {
			Log.w("Keeping unsupported YouTube history format");
			return;
		}
		List<YoutubeItem> stored = new ArrayList<>(storedResult.items());
		YoutubeItem existing = findYoutubeItem(stored, item.videoId());
		YoutubeItem merged = mergeYoutubeItem(existing, item);
		stored.removeIf(candidate -> candidate.videoId().equals(merged.videoId()));
		stored.add(merged);
		List<YoutubeItem> retained = ITEM_RETENTION.retain(stored, System.currentTimeMillis());
		getPreferenceStore().applyStringPref(YT_ITEM_HISTORY,
				YoutubeItemCodec.encode(retained));
		updatePinnedItem(merged);
		updateCachedHistoryItem(merged);
		if (!merged.equals(existing)) me.aap.fermata.xf.XfContinueSource.notifyChanged();

		if (stored.size() == retained.size()) return;
		List<YoutubeItem> evicted = new ArrayList<>();
		for (YoutubeItem candidate : stored) {
			boolean keep = false;
			for (YoutubeItem keepItem : retained) {
				if (candidate.videoId().equals(keepItem.videoId())) {
					keep = true;
					break;
				}
			}
			if (!keep) evicted.add(candidate);
		}
		removeEvictedFromRecent(evicted);
	}

	private void updateCachedHistoryItem(YoutubeItem item) {
		MainActivityDelegate activity = currentPlaybackActivity();
		if (activity == null) return;
		Item cached = activity.getLib().getCachedItem(item.stableId());
		if (cached instanceof YoutubeHistoryItem history) history.updateDescriptor(item);
	}

	private void removeEvictedFromRecent(List<YoutubeItem> evicted) {
		if (evicted.isEmpty()) return;
		MainActivityDelegate activity = MainActivityDelegate.getActivityDelegate(
				FermataApplication.get()).peek();
		if (activity != null) {
			removeEvictedFromRecent((DefaultMediaLib) activity.getLib(), evicted);
			return;
		}

		FermataMediaServiceConnection.connect(null).main().onSuccess(connection -> {
			MediaSessionCallback callback = connection.getMediaSessionCallback();
			if (callback == null) {
				connection.disconnect();
				return;
			}
			removeEvictedFromRecent((DefaultMediaLib) callback.getMediaLib(), evicted)
					.onCompletion((result, error) -> {
						if (error != null) Log.w(error, "Failed to remove evicted YouTube Recent items");
						connection.disconnect();
					});
		}).onFailure(error -> Log.w(error, "Failed to connect for YouTube Recent cleanup"));
	}

	private FutureSupplier<Void> removeEvictedFromRecent(DefaultMediaLib lib,
																				 List<YoutubeItem> evicted) {
		List<YoutubeItem> current = getYoutubeItems();
		List<String> ids = getStillEvictedIds(current, evicted);
		if (ids.isEmpty()) return Completed.completedVoid();
		Set<String> idSet = Set.copyOf(ids);
		lib.removeCachedItems(item -> idSet.contains(item.getId()) ||
				((item instanceof PlayableItem playable) && idSet.contains(playable.getOrigId())));
		return ((Recent) lib.getRecent()).removeItemsById(ids);
	}

	static List<String> getStillEvictedIds(List<YoutubeItem> current,
			List<YoutubeItem> candidates) {
		List<String> ids = new ArrayList<>(candidates.size());
		for (YoutubeItem item : candidates) {
			if (findYoutubeItem(current, item.videoId()) == null) ids.add(item.stableId());
		}
		return List.copyOf(ids);
	}

	List<YoutubeItem> getYoutubeItems() {
		return decodePreference(YT_ITEM_HISTORY).items();
	}

	/**
	 * xFermaTube Continue watching: the playback position (and the duration, when known) of a video
	 * already in the history. Only the history entry changes (no Recent / pinned / cache updates),
	 * so the periodic writes stay cheap.
	 */
	void storePlaybackPosition(String videoId, long positionMillis, long durationMillis) {
		if ((videoId == null) || (positionMillis < 0L)) return;
		YoutubeItemCodec.DecodeResult storedResult = decodePreference(YT_ITEM_HISTORY);
		if (storedResult.isUnsupported()) return;
		List<YoutubeItem> stored = new ArrayList<>(storedResult.items());
		YoutubeItem existing = findYoutubeItem(stored, videoId);
		if (existing == null) return;
		YoutubeItem updated = existing.withPosition(positionMillis, durationMillis);
		if (updated.equals(existing)) return;
		stored.set(stored.indexOf(existing), updated);
		getPreferenceStore().applyStringPref(YT_ITEM_HISTORY, YoutubeItemCodec.encode(stored));
		me.aap.fermata.xf.XfContinueSource.notifyChanged();
	}

	private void updatePinnedItem(YoutubeItem item) {
		YoutubeItemCodec.DecodeResult result = decodePreference(YT_PINNED_ITEMS);
		if (result.isUnsupported()) return;
		List<YoutubeItem> pinned = new ArrayList<>(result.items());
		YoutubeItem existing = findYoutubeItem(pinned, item.videoId());
		if ((existing == null) && !isFavoriteId(item.stableId())) return;
		if (existing == null) {
			pinned.add(item);
			getPreferenceStore().applyStringPref(YT_PINNED_ITEMS, YoutubeItemCodec.encode(pinned));
			return;
		}
		pinned.remove(existing);
		pinned.add(mergeYoutubeItem(existing, item));
		getPreferenceStore().applyStringPref(YT_PINNED_ITEMS, YoutubeItemCodec.encode(pinned));
	}

	@Override
	public void onFavoriteChanged(PlayableItem item, boolean favorite) {
		String id = (item == null) ? "" : item.getOrigId();
		String prefix = "youtube:video:";
		if (!id.startsWith(prefix)) return;
		String videoId = id.substring(prefix.length());
		YoutubeItemCodec.DecodeResult result = decodePreference(YT_PINNED_ITEMS);
		if (result.isUnsupported()) return;
		List<YoutubeItem> pinned = new ArrayList<>(result.items());
		YoutubeItem current = findYoutubeItem(pinned, videoId);
		if (!favorite) {
			if (current == null) return;
			pinned.remove(current);
		} else {
			YoutubeItem descriptor = (item instanceof YoutubeDescriptorItem descriptorItem) ?
					descriptorItem.getYoutubeDescriptor() : findYoutubeItem(getYoutubeItems(), videoId);
			if (descriptor == null) return;
			if (current != null) pinned.remove(current);
			pinned.add(mergeYoutubeItem(current, descriptor));
		}
		getPreferenceStore().applyStringPref(YT_PINNED_ITEMS, YoutubeItemCodec.encode(pinned));
	}

	private void reconcilePinnedItems() {
		YoutubeItemCodec.DecodeResult pinnedResult = decodePreference(YT_PINNED_ITEMS);
		if (pinnedResult.isUnsupported()) return;
		YoutubeItemCodec.DecodeResult historyResult = decodePreference(YT_ITEM_HISTORY);
		if (historyResult.isUnsupported()) return;

		Set<String> favoriteIds = getFavoriteYoutubeIds();
		List<YoutubeItem> pinned = new ArrayList<>();
		boolean changed = false;
		for (YoutubeItem item : pinnedResult.items()) {
			if (favoriteIds.contains(item.stableId())) pinned.add(item);
			else changed = true;
		}
		for (String id : favoriteIds) {
			String videoId = id.substring("youtube:video:".length());
			if (findYoutubeItem(pinned, videoId) != null) continue;
			YoutubeItem descriptor = findYoutubeItem(historyResult.items(), videoId);
			if (descriptor != null) {
				pinned.add(descriptor);
				changed = true;
			}
		}
		if (changed) getPreferenceStore().applyStringPref(YT_PINNED_ITEMS,
				YoutubeItemCodec.encode(pinned));
	}

	private Set<String> getFavoriteYoutubeIds() {
		SharedPreferenceStore store = SharedPreferenceStore.create(
			FermataApplication.get().getSharedPreferences("favorites", Context.MODE_PRIVATE));
		String[] ids = store.getStringArrayPref(FavoritesPrefs.FAVORITES);
		Set<String> result = new HashSet<>();
		if (ids != null) {
			for (String id : ids) {
				if ((id != null) && id.startsWith("youtube:video:")) result.add(id);
			}
		}
		return result;
	}

	private boolean isFavoriteId(String id) {
		return getFavoriteYoutubeIds().contains(id);
	}

	private <T> YoutubeItemCodec.DecodeResult decodePreference(Pref<Supplier<String>> pref) {
		return YoutubeItemCodec.decodeResult(getPreferenceStore().getStringPref(pref));
	}

	@Nullable
	private static YoutubeItem findYoutubeItem(List<YoutubeItem> items, String videoId) {
		for (YoutubeItem item : items) if (item.videoId().equals(videoId)) return item;
		return null;
	}

	static YoutubeItem mergeYoutubeItem(@Nullable YoutubeItem existing, YoutubeItem update) {
		if (existing == null) return update;
		if (!existing.videoId().equals(update.videoId()))
			throw new IllegalArgumentException("YouTube item identity mismatch");
		String title = update.title().isEmpty() ? existing.title() : update.title();
		String thumbnail = update.thumbnailUrl().isEmpty() ? existing.thumbnailUrl() :
				update.thumbnailUrl();
		long duration = (update.durationMillis() > 0L) ? update.durationMillis() :
				existing.durationMillis();
		// The position is only written by storePlaybackPosition: a descriptor carried around by
		// playback (loaded with an older position) must not overwrite a newer one.
		return new YoutubeItem(update.videoId(), update.pageUrl(), title, thumbnail, duration,
				Math.max(existing.lastPlayedAtMillis(), update.lastPlayedAtMillis()),
				existing.positionMillis());
	}

	boolean autoHighestQualityChanged(List<Pref<?>> prefs) {
		return prefs.contains(YT_AUTO_HIGHEST_QUALITY);
	}

	boolean getSponsorBlockEnabled() {
		return YoutubeSponsorBlock.isEnabled(getPreferenceStore());
	}

	@Nullable
	@Override
	public FutureSupplier<? extends Item> getItem(DefaultMediaLib lib, @Nullable String scheme,
			String id) {
		if (!"youtube".equals(scheme) || (id == null) || !id.startsWith("youtube:video:"))
			return null;
		String videoId = id.substring("youtube:video:".length());
		YoutubeItemCodec.DecodeResult history = decodePreference(YT_ITEM_HISTORY);
		YoutubeItemCodec.DecodeResult pinned = decodePreference(YT_PINNED_ITEMS);
		YoutubeItem item = findYoutubeItem(history.items(), videoId);
		if (item == null) item = findYoutubeItem(pinned.items(), videoId);
		if (item != null) return Completed.completed(new YoutubeHistoryItem(this, lib, item));
		if (history.isUnsupported() || pinned.isUnsupported())
			return Completed.failed(new IllegalStateException("Unsupported YouTube item format"));
		return Completed.completedNull();
	}

	@Nullable
	private MediaEngine createHistoryEngine(@Nullable MediaEngine current,
										 MediaEngine.Listener listener,
										 YoutubeItem descriptor) {
		if (listener instanceof MediaSessionCallback callback)
			return runtime.sessionEngine(current, callback, descriptor);
		return null;
	}

	@Nullable
	PlayableItem createCanonicalPlaybackItem(YoutubeItem descriptor,
			@Nullable PlayableItem context) {
		DefaultMediaLib lib = ((context != null) &&
				(context.getLib() instanceof DefaultMediaLib currentLib)) ? currentLib : null;
		if (lib == null) {
			MainActivityDelegate activity = currentPlaybackActivity();
			if ((activity != null) && (activity.getLib() instanceof DefaultMediaLib currentLib))
				lib = currentLib;
		}
		if (lib == null) return null;

		Item cached = lib.getCachedItem(descriptor.stableId());
		if ((cached instanceof YoutubeHistoryItem history) && (history.addon == this)) {
			history.updateDescriptor(descriptor);
			return history;
		}
		return new YoutubeHistoryItem(this, lib, descriptor);
	}

	@Nullable
	MainActivityDelegate currentPlaybackActivity() {
		MainActivityDelegate automotive = activeAutomotiveActivity();
		if ((automotive != null) && isPreferredPlaybackActivity(automotive)) return automotive;

		MainActivity mobile = MainActivity.getActiveInstance();
		if (mobile != null) {
			MainActivityDelegate activity = mobile.getActivityDelegate().peek();
			if (activity != null && isPreferredPlaybackActivity(activity)) return activity;
		}

		try {
			var resolver = ActivityDelegate.getContextToDelegate();
			if (resolver == null) return null;
			ActivityDelegate activity = resolver.apply(FermataApplication.get());
			return (activity instanceof MainActivityDelegate main && isPreferredPlaybackActivity(main)) ? main : null;
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	YoutubeRuntime getRuntime() {
		return runtime;
	}

	boolean isPreferredPlaybackActivity(MainActivityDelegate activity) {
		return YoutubePlaybackHostPolicy.prefersHost(activity.isCarActivityNotMirror(),
				activity.getMediaSessionCallback().getVideoOutputCoordinator().getHost() ==
						me.aap.fermata.ui.policy.RuntimeHostMode.AA_PROJECTION);
	}

	boolean forwardPlaybackToPreferredHost(YoutubeWebView source,
			YoutubePlaybackMetadata.Signal signal,
			me.aap.fermata.auto.OpenOnCarMediaRouting.Selection selection) {
		YoutubeItem descriptor;
		try {
			descriptor = YoutubeItem.fromPageUrl(signal.pageUrl(), signal.title(),
					System.currentTimeMillis());
		} catch (IllegalArgumentException ignored) {
			return false;
		}
		if (!descriptor.videoId().equals(signal.videoId())) return false;
		return forwardPlaybackToPreferredHost(source, descriptor, selection);
	}

	boolean forwardPlaybackToPreferredHost(YoutubeWebView source, YoutubeItem descriptor,
			me.aap.fermata.auto.OpenOnCarMediaRouting.Selection selection) {

		if (!selection.forwardToCar()) return false;
		MainActivityDelegate activity = MainActivityDelegate.get(source.getContext());
		activity.getMediaServiceBinder().dispatchYoutubeSelection(selection, descriptor,
				() -> source.isAttachedToWindow());
		return true;
	}

	@Nullable
	private MainActivityDelegate activeAutomotiveActivity() {
		try {
			var resolver = ActivityDelegate.getContextToDelegate();
			if (resolver == null) return null;
			ActivityDelegate activity = resolver.apply(FermataApplication.get());
			if (activity instanceof MainActivityDelegate main && main.isCarActivityNotMirror() &&
					main.isHostResumed()) return main;
		} catch (RuntimeException ignored) {
		}
		return null;
	}


	static final class YoutubeHistoryItem extends YoutubeMediaEngine.YoutubePlayableItem
			implements YoutubeDescriptorItem {
		private final YoutubeAddon addon;
		private YoutubeItem descriptor;

		YoutubeHistoryItem(YoutubeAddon addon, DefaultMediaLib lib, YoutubeItem descriptor) {
			super(descriptor.stableId(), new ExtRoot("youtube", lib, AddonCapability.YOUTUBE),
					GenericFileSystem.getInstance().create(descriptor.pageUrl()));
			this.addon = addon;
			this.descriptor = descriptor;
		}

		@Override
		public YoutubeItem getYoutubeDescriptor() {
			return descriptor;
		}

		void updateDescriptor(YoutubeItem update) {
			if ((update == null) || !descriptor.videoId().equals(update.videoId())) return;
			YoutubeItem merged = mergeYoutubeItem(descriptor, update);
			if (merged.equals(descriptor)) return;
			descriptor = merged;
			reset();
			updateTitles();
		}

		@Override
		public String getName() {
			String title = descriptor.title();
			return title.isEmpty() ? getLib().getContext().getString(
					me.aap.fermata.R.string.addon_name_youtube) : title;
		}

		@Nullable
		@Override
		public MediaEngine getMediaEngine(@Nullable MediaEngine current, MediaEngine.Listener listener) {
			return addon.createHistoryEngine(current, listener, descriptor);
		}

		@Override
		protected FutureSupplier<MediaMetadataCompat> loadMeta() {
			MediaMetadataCompat.Builder builder = new MediaMetadataCompat.Builder()
					.putString(MediaMetadataCompat.METADATA_KEY_TITLE, getName())
					.putLong(MediaMetadataCompat.METADATA_KEY_DURATION, descriptor.durationMillis());
			if (!descriptor.thumbnailUrl().isEmpty()) {
				builder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI,
						descriptor.thumbnailUrl());
			}
			return Completed.completed(builder.build());
		}
	}

	enum VideoScale {
		FILL, CONTAIN, COVER, NONE;

		String prefName() {
			return name().toLowerCase();
		}
	}

	enum SessionReturnAction {
		KEEP,
		RESET_HOME
	}
}
