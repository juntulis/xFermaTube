package me.aap.fermata.ui.fragment;

import static me.aap.fermata.media.pref.MediaPrefs.SUB_LANG;
import static me.aap.fermata.media.pref.MediaPrefs.SUB_SIZE;
import static me.aap.utils.ui.UiUtils.ID_NULL;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.FermataApplication;
import me.aap.fermata.R;
import me.aap.fermata.addon.AddonInfo;
import me.aap.fermata.addon.AddonManager;
import me.aap.fermata.addon.AddonRegistry;
import me.aap.fermata.addon.FermataAddon;
import me.aap.fermata.media.lib.MediaLib;
import me.aap.fermata.media.pref.MediaLibPrefs;
import me.aap.fermata.pref.DiagnosticsPreferences;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivityListener;
import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.fermata.ui.carapps.CarAppsFeature;
import me.aap.fermata.ui.glass.theme.GlassThemeColors;
import me.aap.fermata.util.Utils;
import me.aap.fermata.xf.XfCarPrefKeys;
import me.aap.fermata.xf.XfCarPrefsStore;
import me.aap.fermata.xf.XfConfig;
import me.aap.fermata.xf.XfSettingsMarks;
import me.aap.fermata.xf.XfSetupPage;
import me.aap.fermata.xf.XfSyncPrefs;
import me.aap.fermata.xf.XfSyncSettings;
import me.aap.utils.function.Consumer;
import me.aap.utils.function.IntSupplier;
import me.aap.utils.misc.ChangeableCondition;
import me.aap.utils.pref.ListChoice;
import me.aap.utils.pref.PrefCondition;
import me.aap.utils.pref.PreferenceSet;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.PreferenceStore.Pref;
import me.aap.utils.pref.PreferenceViewAdapter;
import me.aap.utils.ui.UiUtils;
import me.aap.utils.ui.view.DialogBuilder;
import me.aap.utils.ui.view.NavBarView;

/**
 * xFermaTube Settings (docs/design/phone-settings.html): one row a section, each opening its own page: Connect to the
 * car, Sound &amp; picture, YouTube, Car screen, Voice &amp; phone in the car, and App below them. The car setup status
 * card is on top only while something needs attention; otherwise it is the first row of Connect to the car. In the car
 * (Android Auto's "App settings") only what can be changed there is shown.
 *
 * @author Andrey Pavlenko
 */
public class SettingsFragment extends MainActivityFragment
		implements MainActivityListener, PreferenceStore.Listener {
	private PreferenceViewAdapter adapter;
	private final List<AddonPrefsBuilder> addonPrefsBuilders = new ArrayList<>();
	private MainActivityDelegate activityDelegate;
	private boolean viewActive;
	private long viewGeneration;
	@Nullable
	private PhoneAppsPrefsBuilder phoneAppsPrefsBuilder;
	@Nullable
	private PreferenceSet phoneAppsSet;
	/** Settings → Car setup (and the guided setup, the same page): the status card on top of the phone settings. */
	@Nullable
	private XfSetupPage xfSetup;
	@Nullable
	private PreferenceSet xfSetupSet;
	/** The section Car setup was opened from (its row in "Connect to the car"): where Back returns to. */
	@Nullable
	private PreferenceSet xfSetupBack;
	/** A page to open once the list is built (XfSetupPage.OPEN_*), from an intent or the startup check. */
	@Nullable
	private String xfPendingOpen;
	/** Settings → Car connection → Advanced, where the phone certificate is (XfSetupPage.OPEN_CERT). */
	@Nullable
	private PreferenceSet xfAdvancedSet;
	/** The car screen's settings (xf_projection): held here, the store keeps its listeners weakly. */
	@Nullable
	private XfCarPrefsStore xfCarStore;
	/** Pages built again each time they are shown, so they show what was changed elsewhere (a system page, the car). */
	private final Map<PreferenceSet, Consumer<PreferenceSet>> xfPages = new WeakHashMap<>();

	@Override
	public int getFragmentId() {
		return R.id.settings_fragment;
	}

	@Override
	public CharSequence getTitle() {
		if (adapter != null) {
			var set = adapter.getPreferenceSet();
			if (set.getParent() != null) {
				// The setup's row on the main page is empty when all is set: the page's title is the card's
				if ((set == xfSetupSet) && (xfSetup != null)) {
					var card = new me.aap.utils.pref.PreferenceView.Opts();
					xfSetup.statusCard(card);
					return card.ctitle.toString();
				}
				var o = set.get();
				return (o.ctitle != null) ? o.ctitle.toString() : getResources().getString(o.title);
			}
		}
		return getResources().getString(R.string.settings);
	}

	@Nullable
	@Override
	public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
													 @Nullable Bundle savedInstanceState) {
		return inflater.inflate(me.aap.utils.R.layout.pref_list_view, container, false);
	}

	@Override
	public void onSaveInstanceState(@NonNull Bundle outState) {
		if (adapter != null) outState.putInt("id", adapter.getPreferenceSet().getId());
	}

	@Override
	public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
		super.onViewCreated(view, state);
		viewActive = true;
		long generation = ++viewGeneration;
		MainActivityDelegate.getActivityDelegate(requireContext()).onSuccess(a -> {
			if (!viewActive || (generation != viewGeneration) || !isAdded() ||
					(getView() != view)) return;
			activityDelegate = a;
			adapter = createAdapter(a);
			a.addBroadcastListener(this);
			a.getPrefs().addBroadcastListener(this);

			RecyclerView listView = view.findViewById(me.aap.utils.R.id.prefs_list_view);
			listView.setHasFixedSize(true);
			listView.setLayoutManager(new LinearLayoutManager(getContext()));
			listView.setAdapter(adapter);

			if (a.getPrefs().isGlassTheme(a.isCarActivity())) {
				boolean isNight = a.getPrefs().isGlassNightMode();
				me.aap.fermata.ui.glass.settings.GlassSettingsDecorator.apply(listView, isNight);
			}

			if (state != null) {
				PreferenceSet p = adapter.getPreferenceSet().find(state.getInt("id", ID_NULL));
				if (p != null) adapter.setPreferenceSet(p);
			}
			xfApplyPendingOpen();
		});
	}

	/**
	 * xFermaTube: opens a page by name (XfSetupPage.OPEN_*): Check car setup, the guided setup, or Car sound and
	 * Waze. Kept until the list is built when the fragment is still starting.
	 */
	@Override
	public void setInput(Object input) {
		if (!(input instanceof String target)) return;
		xfPendingOpen = target;
		if (adapter != null) xfApplyPendingOpen();
	}

	private void xfApplyPendingOpen() {
		String target = xfPendingOpen;
		PreferenceViewAdapter ad = adapter;
		// Not ready: kept, the list being built applies it (onViewCreated)
		if ((target == null) || (ad == null) || !viewActive) return;
		xfPendingOpen = null;
		XfSetupPage page = xfSetup;
		PreferenceSet setup = xfSetupSet;
		PreferenceSet open;
		if (XfSetupPage.OPEN_CAR_SOUND.equals(target)) {
			open = (phoneAppsSet != null) ? phoneAppsSet : setup;
			if ((open == setup) && (page != null)) page.setGuided(false);
		} else if (XfSetupPage.OPEN_CERT.equals(target)) {
			open = xfAdvancedSet;
		} else if (XfSetupPage.OPEN_GUIDED.equals(target) || XfSetupPage.OPEN_CHECK.equals(target)) {
			open = setup;
			if (page != null) page.setGuided(XfSetupPage.OPEN_GUIDED.equals(target));
		} else {
			return;
		}
		if (open == null) return;
		discardSelection();
		ad.setPreferenceSet(open); // the setup page rebuilds itself from the live state as it comes on screen
	}

	@Override
	public void onDestroyView() {
		viewActive = false;
		viewGeneration++;
		cleanUp(activityDelegate);
		super.onDestroyView();
	}

	public void refreshAppearance() {
		View view = getView();
		if (view == null) return;
		MainActivityDelegate a = activityDelegate;
		if (a == null || !a.isGlassTheme()) return;
		boolean isNight = a.getPrefs().isGlassNightMode();
		RecyclerView listView = view.findViewById(me.aap.utils.R.id.prefs_list_view);
		if (listView != null) {
			me.aap.fermata.ui.glass.settings.GlassSettingsDecorator.apply(listView, isNight);
			RecyclerView.Adapter<?> aAdapter = listView.getAdapter();
			if (aAdapter != null) {
				aAdapter.notifyDataSetChanged();
			}
		}
	}

	private void cleanUp(MainActivityDelegate a) {
		viewActive = false;
		if (a != null) {
			a.removeBroadcastListener(this);
			a.getPrefs().removeBroadcastListener(this);
		}
		activityDelegate = null;
		for (AddonPrefsBuilder builder : addonPrefsBuilders) builder.close();
		addonPrefsBuilders.clear();
		if (adapter != null) adapter.onDestroy();
		adapter = null;
		if (phoneAppsPrefsBuilder != null) phoneAppsPrefsBuilder.close();
		phoneAppsPrefsBuilder = null;
		phoneAppsSet = null;
		xfAdvancedSet = null;
		xfCarStore = null;
		xfPages.clear();
		xfCloseSetup();
	}

	private void xfCloseSetup() {
		if (xfSetup != null) xfSetup.close();
		xfSetup = null;
		xfSetupSet = null;
		xfSetupBack = null;
	}

	@Override
	public void onResume() {
		super.onResume();
		xfRefreshShown();
		refreshAppearance();
	}

	@Override
	public void onHiddenChanged(boolean hidden) {
		super.onHiddenChanged(hidden);
		if (!hidden) {
			xfRefreshShown();
			refreshAppearance();
		}
	}

	/**
	 * Back from a system page, the sign-in or a dialog: the page shown is built again (or, for the main page, its
	 * summaries read again), so each row shows the new state.
	 */
	private void xfRefreshShown() {
		PreferenceViewAdapter ad = adapter;
		if ((ad == null) || !viewActive) return;
		PreferenceSet shown = ad.getPreferenceSet();
		if ((shown == xfSetupSet) && (xfSetup != null)) {
			xfSetup.refresh();
			return;
		}
		Consumer<PreferenceSet> builder = xfPages.get(shown);
		if (builder != null) shown.configure(builder);
		else ad.notifyDataSetChanged();
	}

	/** {@link #xfRefreshShown} later, on the main thread (after a dialog or a system call returns). */
	private Runnable xfRefreshLater(MainActivityDelegate a) {
		return () -> a.getHandler().post(() -> {
			xfRefreshShown();
			a.xfRefreshCertNotice();
		});
	}

	@Override
	public void onActivityEvent(MainActivityDelegate a, long e) {
		if (e == ACTIVITY_DESTROY) cleanUp(a);
		else if (e == me.aap.utils.ui.activity.ActivityListener.FRAGMENT_CONTENT_CHANGED) refreshAppearance();
	}

	@Override
	public void onPreferenceChanged(PreferenceStore store, List<Pref<?>> prefs) {
		MainActivityDelegate a = activityDelegate;
		if (!viewActive || (adapter == null) || (a == null)) return;
		if (MainActivityPrefs.hasTextIconSizePref(a, prefs)) adapter.setSize(a.getTextIconSize());
		if (MainActivityPrefs.hasThemePref(a, prefs)) refreshAppearance();
	}

	@Override
	public boolean isRootPage() {
		return (adapter == null) || (adapter.getPreferenceSet().getParent() == null);
	}

	@Override
	public boolean onBackPressed() {
		if (adapter == null) return false;
		PreferenceSet shown = adapter.getPreferenceSet();
		// Car setup opened from its row in "Connect to the car" goes back there
		PreferenceSet p = ((shown == xfSetupSet) && (xfSetupBack != null)) ? xfSetupBack : shown.getParent();
		if (p == null) return false;
		discardSelection();
		adapter.setPreferenceSet(p);
		return true;
	}

	public static void addDelayPrefs(PreferenceSet set, PreferenceStore store,
																	 Pref<IntSupplier> pref,
																	 @StringRes int title, ChangeableCondition visibility) {
		set.addIntPref(o -> {
			o.store = store;
			o.pref = pref;
			o.title = title;
			o.seekMin = -5000;
			o.seekMax = 5000;
			o.seekScale = 50;
			o.ems = 3;
			o.visibility = visibility;
		});
	}

	public static void addSubSizePrefs(PreferenceSet set, PreferenceStore store,
																		 ChangeableCondition visibility) {
		if (store instanceof MediaLib.PlayableItem p && !p.isVideo()) return;
		set.addFloatPref(o -> {
			o.store = store;
			o.pref = SUB_SIZE;
			o.title = R.string.subtitles_size;
			o.scale = 0.05f;
			o.seekMin = 10;
			o.seekMax = 40;
			o.visibility = visibility;
		});
	}

	public static void addAudioPrefs(PreferenceSet set, PreferenceStore store, boolean isCar) {
		addDelayPrefs(set, store, MediaLibPrefs.AUDIO_DELAY, R.string.audio_delay, null);

		if (BuildConfig.AUTO) {
			addDelayPrefs(set, store, MediaLibPrefs.AUDIO_DELAY_AA, R.string.audio_delay_aa, null);
		}

		if (!isCar) {
			set.addStringPref(o -> {
				Locale locale = Locale.getDefault();
				o.store = store;
				o.pref = MediaLibPrefs.AUDIO_LANG;
				o.title = R.string.preferred_audio_lang;
				o.stringHint = locale.getLanguage() + ' ' + locale.getISO3Language();
			});
			set.addStringPref(o -> {
				o.store = store;
				o.pref = MediaLibPrefs.AUDIO_KEY;
				o.title = R.string.preferred_audio_key;
				o.stringHint = "studio1 studio2 default";
			});
		}
	}

	public static void addSubtitlePrefs(Context ctx, PreferenceSet set, PreferenceStore store,
																			boolean isCar) {
		set.addBooleanPref(o -> {
			o.store = store;
			o.pref = MediaLibPrefs.SUB_ENABLED;
			o.title = R.string.display_subtitles;
		});

		var enabled = PrefCondition.create(store, MediaLibPrefs.SUB_ENABLED);
		addDelayPrefs(set, store, MediaLibPrefs.SUB_DELAY, R.string.subtitle_delay, enabled.copy());
		addSubSizePrefs(set, store, enabled.copy());

		if (!isCar) {
			set.addStringPref(o -> {
				o.store = store;
				o.pref = MediaLibPrefs.SUB_LANG;
				o.title = R.string.preferred_sub_lang;
				o.stringHint = SUB_LANG.getDefaultValue().get();
				o.visibility = enabled.copy();
			});
			set.addStringPref(o -> {
				o.store = store;
				o.pref = MediaLibPrefs.SUB_KEY;
				o.title = R.string.preferred_sub_key;
				o.stringHint = "full, forced";
				o.visibility = enabled.copy();
			});
		}
	}

	private PreferenceViewAdapter createAdapter(MainActivityDelegate a) {
		PreferenceSet set = new PreferenceSet();
		Context ctx = a.getContext();
		boolean phone = !a.isCarActivity();
		xfPages.clear();

		FermataAddon yt = FermataApplication.get().getAddonManager().getAddon(XfConfig.YOUTUBE_ADDON_CLASS);
		XfSyncSettings sync = (yt instanceof XfSyncSettings s) ? s : null;

		if (phone) {
			addXfPhoneSettings(a, set, ctx, sync);
		} else {
			if (xfSetupOffered(a)) addXfSetup(a, set, ctx, false, false);
			addXfCarSettings(a, set, ctx, sync);
		}

		// The phone's lists are chosen in the row or in a bottom sheet (ListChoice); the car screen keeps its menus
		class XfAdapter extends PreferenceViewAdapter implements ListChoice.Host {
			XfAdapter() {
				super(set);
			}

			@Override
			public void setPreferenceSet(PreferenceSet s) {
				// A page built from the live state is built again as it comes on screen (not while it is shown:
				// configure() itself shows it again)
				Consumer<PreferenceSet> builder = xfPages.get(s);
				if ((builder != null) && (getPreferenceSet() != s)) s.configure(builder);
				// Back from Car setup returns to the section it was opened from only while it is the page shown
				if (s != xfSetupSet) xfSetupBack = null;
				super.setPreferenceSet(s);
				XfSetupPage page = xfSetup;
				if ((page != null) && (xfSetupSet != null)) page.setOnScreen(s == xfSetupSet);
				a.fireBroadcastEvent(FRAGMENT_CONTENT_CHANGED);
			}

			@Nullable
			@Override
			public ListChoice.Style listChoiceStyle() {
				if (!phone || !a.getPrefs().isGlassTheme(false)) return null;
				boolean night = a.getPrefs().isGlassNightMode();
				// The colour of what is switched on, as the switches and the section titles of this page
				return ListChoice.Style.of(night, night ? 0xFF8FD3FF : 0xFFC2410C,
						GlassThemeColors.get(ctx, night).getTextPrimary());
			}
		}
		return new XfAdapter();
	}

	private static boolean xfSetupOffered(MainActivityDelegate a) {
		return XfConfig.YOUTUBE_ONLY && me.aap.fermata.xf.XfSetupProbe.offered(a.isCarActivity());
	}

	/** A page built now and again each time it is shown. */
	private PreferenceSet xfPage(PreferenceSet parent, int accent, Consumer<me.aap.utils.pref.PreferenceView.Opts> row,
			Consumer<PreferenceSet> builder) {
		PreferenceSet page = parent.subSet(row);
		XfSettingsMarks.setAccent(page, accent);
		page.configure(builder);
		xfPages.put(page, builder);
		return page;
	}

	/** A page built once (its rows are preferences that show their own value). */
	private static PreferenceSet xfStaticPage(PreferenceSet parent, int accent,
			Consumer<me.aap.utils.pref.PreferenceView.Opts> row, Consumer<PreferenceSet> builder) {
		PreferenceSet page = parent.subSet(row);
		XfSettingsMarks.setAccent(page, accent);
		page.configure(builder);
		return page;
	}

	// ---------------------------------------------------------------------------------------------------------------
	// The phone

	private void addXfPhoneSettings(MainActivityDelegate a, PreferenceSet set, Context ctx,
			@Nullable XfSyncSettings sync) {
		boolean carScreen = XfConfig.YOUTUBE_ONLY && me.aap.fermata.xf.XfCarMode.available(ctx);
		long generation = viewGeneration;
		BooleanSupplier active = () -> viewActive && !isHidden() &&
				(viewGeneration == generation) && (activityDelegate == a) && isAdded();

		// Car setup first, so a problem is seen before anything else; with nothing to do it is a row of
		// "Connect to the car" only
		if (xfSetupOffered(a)) addXfSetup(a, set, ctx, true, carScreen);

		// Connect to the car: the setup, then Android Auto or our own Projection (also the way back to the working
		// setup after a car test)
		if (carScreen) {
			XfSetupPage setup = xfSetup;
			xfSection(set, ctx, XfSettingsMarks.TEAL, R.string.xf_set_sec_connect, (setup != null) ?
					R.string.xf_set_sec_connect_sub : R.string.xf_set_sec_connect_sub_plain, R.drawable.ic_car_apps, true, p -> {
				if (setup != null) p.addButton(o -> {
					setup.statusCard(o);
					o.onClick = () -> xfOpenSetup(p);
				});
				addSectionHeader(p, ctx, R.string.xf_set_conn, XfSettingsMarks.TEAL);
				addConnectionPage(a, p);
			});
		}

		// Sound & picture
		xfSection(set, ctx, XfSettingsMarks.ORANGE, R.string.xf_set_sec_sound, (sync != null) ?
				R.string.xf_set_sec_sound_sub : R.string.xf_set_sec_sound_sub_plain, R.drawable.timer, true, p -> {
			if (sync != null) p.addButton(o -> {
				o.title = R.string.xf_set_sync;
				o.subtitle = R.string.xf_set_sync_sub;
				o.icon = R.drawable.ic_camera;
				o.onClick = () -> sync.xfOpenCamSync(a);
			});
			addDelayPage(a, p, sync, carScreen);
		});

		// YouTube
		xfSection(set, ctx, XfSettingsMarks.RED, R.string.xf_set_sec_youtube, (sync != null) ?
				R.string.xf_set_sec_youtube_sub : R.string.xf_set_sec_youtube_sub_plain, R.drawable.youtube, false, s -> {
			xfPage(s, XfSettingsMarks.RED, o -> {
				o.title = R.string.xf_set_account;
				o.icon = R.drawable.xf_ic_account;
				o.subtitle = me.aap.fermata.xf.XfAccount.signedIn() ? R.string.xf_account_signed_in :
						R.string.xf_account_signed_out;
			}, p -> addAccountPage(a, p));
			if (sync != null) {
				xfStaticPage(s, XfSettingsMarks.RED, o -> {
					o.title = R.string.xf_set_quality;
					o.icon = R.drawable.xf_ic_hd;
					o.csubtitle = sync.xfQualitySummary(ctx);
				}, p -> {
					sync.xfContributeQualitySettings(ctx, p);
					p.addButton(o -> {
						o.subtitle = R.string.xf_set_quality_note;
						o.hideChevron = true;
					});
				});
				xfStaticPage(s, XfSettingsMarks.RED, o -> {
					o.title = R.string.xf_set_yt_page;
					o.icon = R.drawable.xf_ic_block;
				}, p -> sync.xfContributePageSettings(ctx, p));
			} else {
				addYoutubeAddonPage(s);
			}
		});

		// Car screen: the car's own settings (xf_projection), set here instead of on the car screen
		XfCarPrefsStore car = null;
		if (carScreen) {
			car = xfCarStore = XfCarPrefsStore.create(ctx, edge -> {
				// One setting for the side: the phone's nav bar in Android Auto follows the car menu's edge
				if (BuildConfig.AUTO && (MainActivityPrefs.NAV_BAR_POS_AA != null)) {
					a.getPrefs().applyIntPref(MainActivityPrefs.NAV_BAR_POS_AA,
							(edge == 1) ? NavBarView.POSITION_RIGHT : NavBarView.POSITION_LEFT);
				}
			});
			XfCarPrefsStore store = car;
			xfSection(set, ctx, XfSettingsMarks.BLUE, R.string.xf_set_sec_car_screen, R.string.xf_set_sec_car_screen_sub,
					R.drawable.vertical_split, false, s -> {
				xfPage(s, XfSettingsMarks.BLUE, o -> {
					o.title = R.string.xf_set_dash;
					o.icon = R.drawable.vertical_split;
					o.csubtitle = dashSummary(ctx, store);
				}, p -> addDashPage(a, p, store));
				xfStaticPage(s, XfSettingsMarks.BLUE, o -> {
					o.title = R.string.xf_set_rail;
					o.icon = R.drawable.xf_ic_side;
					o.csubtitle = railSummary(ctx, store);
				}, p -> addRailPage(ctx, p, store));
				xfStaticPage(s, XfSettingsMarks.BLUE, o -> {
					o.title = R.string.xf_set_look;
					o.icon = R.drawable.xf_ic_palette;
					o.csubtitle = InterfacePrefsBuilder.xfLookSummary(a, store);
				}, p -> InterfacePrefsBuilder.addXfLook(a, p, store));
			});
		}

		// Voice & phone in the car
		PreferenceStore appStore = FermataApplication.get().getPreferenceStore();
		boolean helper = PhoneAppsPrefsBuilder.shouldAdd(BuildConfig.AUTO, CarAppsFeature.isSupported(),
				a.getRuntimeHostMode());
		if (carScreen || helper) {
			XfCarPrefsStore store = car;
			xfSection(set, ctx, XfSettingsMarks.VIOLET, R.string.xf_set_sec_voice, !helper ?
					R.string.xf_set_sec_voice_sub_car : carScreen ? R.string.xf_set_sec_voice_sub :
					R.string.xf_set_sec_voice_sub_helper, R.drawable.voice_microphone, false, s -> {
				if (carScreen) {
					xfStaticPage(s, XfSettingsMarks.VIOLET, o -> {
						o.title = R.string.xf_set_voice;
						o.icon = R.drawable.voice_microphone;
						o.csubtitle = voiceSummary(ctx, store);
					}, p -> addVoicePage(ctx, p, store));
					s.addButton(o -> {
						// The call card reads the dialer's call notification (who is calling, Answer / Hang up).
						boolean calls = MainActivityDelegate.xfHasNotificationAccess(ctx);
						// Back from the listener page and still off: a sideloaded app may be blocked there on Android 13+
						boolean restricted = me.aap.fermata.xf.XfSettingsLinks.restrictedSettingsHintDue(ctx) && !calls;
						o.title = R.string.xf_set_calls;
						o.icon = R.drawable.notification;
						o.subtitle = calls ? R.string.xf_link_calls_on : restricted ? R.string.xf_link_calls_restricted :
								R.string.xf_link_calls_off;
						o.onClick = () -> {
							if (restricted) me.aap.fermata.xf.XfSettingsLinks.openRestrictedSettings(ctx);
							else me.aap.fermata.xf.XfSettingsLinks.openNotificationAccess(ctx);
						};
					});
					// The dashboard's weather: a typed city (no location permission), or following the car, which needs
					// the approximate location "all the time" because the car screen runs while the phone shows
					// something else.
					s.addButton(o -> {
						o.title = R.string.xf_set_weather;
						o.icon = R.drawable.ic_glass_weather;
						o.csubtitle = me.aap.fermata.xf.XfWeatherSetup.summary(ctx);
						o.onClick = () -> me.aap.fermata.xf.XfWeatherSetup.choose(a, xfRefreshLater(a));
					});
				}
				// The phone's sound in the car and the split screen's Waze both come from the Phone Apps helper, which
				// only starts after its one-time setup on the phone.
				if (helper) {
					PhoneAppsPrefsBuilder b = phoneAppsPrefsBuilder = new PhoneAppsPrefsBuilder(a, appStore, active);
					phoneAppsSet = s.subSet(o -> {
						b.accept(o);
						o.title = R.string.xf_set_helper;
					});
					XfSettingsMarks.setAccent(phoneAppsSet, XfSettingsMarks.VIOLET);
					phoneAppsSet.configure(b::configure);
				}
			});
		}

		// App: a group of its own under the sections
		set.addView(o -> o.view = () -> {
			View gap = new View(ctx);
			gap.setMinimumHeight((int) UiUtils.toPx(ctx, 14));
			return gap;
		});
		xfSection(set, ctx, XfSettingsMarks.GRAY, R.string.xf_set_sec_app, R.string.xf_set_sec_app_sub,
				R.drawable.settings, false, s -> {
			// The install fix is a row of Car setup; without that card it is shown here, only when needed
			if ((xfSetupSet == null) && me.aap.fermata.xf.XfInstallFix.offered(ctx) &&
					me.aap.fermata.xf.XfInstallFix.available(ctx)) {
				s.addButton(o -> {
					o.title = R.string.xf_fix_title;
					o.subtitle = R.string.xf_fix_sub;
					o.icon = R.drawable.xf_ic_verified;
					o.onClick = () -> me.aap.fermata.xf.XfInstallFix.open(ctx);
				});
			}
			InterfacePrefsBuilder.addLanguage(a, s);
			xfStaticPage(s, XfSettingsMarks.GRAY, o -> {
				o.title = R.string.xf_updates;
				o.subtitle = a.getPrefs().getBooleanPref(MainActivityPrefs.XF_UPDATE_CHECK) ?
						R.string.xf_updates_sub_on : R.string.xf_updates_sub_off;
				o.icon = R.drawable.xf_ic_update;
			}, p -> {
				p.addBooleanPref(o -> {
					o.store = a.getPrefs();
					o.pref = MainActivityPrefs.XF_UPDATE_CHECK;
					o.title = R.string.xf_update_check;
					o.subtitle = R.string.xf_update_check_sub;
					o.icon = R.drawable.xf_ic_update;
				});
				p.addButton(o -> {
					o.title = R.string.xf_update_check_now;
					o.subtitle = R.string.xf_update_check_now_sub;
					o.icon = R.drawable.refresh;
					o.onClick = () -> me.aap.fermata.xf.XfUpdate.checkNow(a);
				});
			});
			xfPage(s, XfSettingsMarks.GRAY, o -> {
				o.title = R.string.xf_set_help;
				o.subtitle = R.string.xf_set_help_sub;
				o.icon = R.drawable.xf_ic_build;
			}, p -> addHelpPage(a, p));
			xfStaticPage(s, XfSettingsMarks.GRAY, o -> {
				o.title = R.string.xf_set_about;
				o.csubtitle = ctx.getString(R.string.xf_set_about_sub, XfConfig.RELEASE);
				o.icon = R.drawable.xf_ic_info;
			}, p -> addAbout(p, ctx));
		});
	}

	/**
	 * A section of the phone's main page: one row in the section's colour, with a line saying what is inside, that
	 * opens the section's page. A live page is built again each time it is shown ({@link #xfPage}).
	 */
	private PreferenceSet xfSection(PreferenceSet set, Context ctx, int accent, @StringRes int title,
			@StringRes int summary, int icon, boolean live, Consumer<PreferenceSet> builder) {
		Consumer<me.aap.utils.pref.PreferenceView.Opts> row = o -> {
			o.ctitle = XfSettingsMarks.accent(ctx.getString(title), accent);
			o.subtitle = summary;
			o.icon = icon;
		};
		return live ? xfPage(set, accent, row, builder) : xfStaticPage(set, accent, row, builder);
	}

	/**
	 * Car setup: the status card (phone) or the older row (car); the page is XfSetupPage. On the phone the card is a
	 * row of "Connect to the car" when there is such a section, and stays on top of the main page only while
	 * something needs attention.
	 */
	private void addXfSetup(MainActivityDelegate a, PreferenceSet set, Context ctx, boolean phone,
			boolean inConnect) {
		xfCloseSetup();
		long generation = viewGeneration;
		BooleanSupplier active = () -> viewActive && !isHidden() &&
				(viewGeneration == generation) && (activityDelegate == a) && isAdded();
		XfSetupPage page = new XfSetupPage(a, active, () -> {
			PreferenceViewAdapter ad = adapter;
			if ((ad != null) && (xfSetupSet != null) && (ad.getPreferenceSet() == xfSetupSet)) onBackPressed();
		});
		PreferenceSet sub;
		if (phone) {
			// The decorator of the glass look draws no card for a row with nothing in it; any other look keeps the card
			boolean hideWhenOk = inConnect && a.getPrefs().isGlassTheme(false);
			sub = set.subSet(hideWhenOk ? o -> xfTopCard(page, o) : page::statusCard);
		} else {
			addSectionHeader(set, ctx, R.string.xf_setup_title_guided);
			sub = set.subSet(page::entry);
		}
		sub.configure(page::configure);
		xfSetup = page;
		xfSetupSet = sub;
	}

	/** The status card on top of the main page: read again each time the page is shown, empty when all is set. */
	private static void xfTopCard(XfSetupPage page, me.aap.utils.pref.PreferenceView.Opts o) {
		page.statusCard(o);
		XfSettingsMarks.Mark m = XfSettingsMarks.of(o);
		if ((m == null) || (m.value > 0)) return;
		o.ctitle = null;
		o.csubtitle = null;
		o.icon = ID_NULL;
	}

	/** Opens Car setup from its row in a section; Back returns to that section. */
	private void xfOpenSetup(PreferenceSet from) {
		PreferenceViewAdapter ad = adapter;
		PreferenceSet setup = xfSetupSet;
		if ((ad == null) || (setup == null) || !viewActive) return;
		discardSelection();
		xfSetupBack = from;
		ad.setPreferenceSet(setup);
	}

	// Sound & picture → Delay

	private static String ms(Context ctx, int ms) {
		return ctx.getString(R.string.xf_set_delay_ms, ms);
	}

	private void addDelayPage(MainActivityDelegate a, PreferenceSet p, @Nullable XfSyncSettings sync,
			boolean projection) {
		Context ctx = a.getContext();
		SharedPreferences sp = XfSyncPrefs.prefs(ctx);
		addSectionHeader(p, ctx, R.string.xf_set_delay_header, XfSettingsMarks.ORANGE);
		// Android Auto: the YouTube page keeps these (its own storage, d_* is its copy), so they are shown, not set
		boolean any = false;
		for (String conn : new String[]{"usb", "wifi"}) {
			if (!sp.contains("d_" + conn)) continue;
			int value = sp.getInt("d_" + conn, 0);
			boolean usb = "usb".equals(conn);
			p.addButton(o -> {
				o.title = usb ? R.string.xf_set_delay_usb : R.string.xf_set_delay_wifi;
				o.icon = R.drawable.timer;
				o.csubtitle = ms(ctx, value) + " · " + ctx.getString(R.string.xf_set_delay_aa_sub);
				o.hideChevron = true;
			});
			any = true;
		}
		if (!any) p.addButton(o -> {
			o.subtitle = R.string.xf_set_delay_missing;
			o.hideChevron = true;
		});
		// Projection: set here with − / + (the same as the car screen's ⏱ chip)
		if (projection) p.addView(o -> {
			o.ctitle = XfSettingsMarks.row(ctx.getString(R.string.xf_set_delay_proj));
			o.view = () -> delayStepper(ctx);
		});
		if (sync != null) {
			p.addButton(o -> {
				o.title = R.string.xf_set_measure;
				o.subtitle = R.string.xf_set_measure_sub;
				o.icon = R.drawable.ic_camera;
				o.onClick = () -> sync.xfOpenCamSync(a);
			});
			addSectionHeader(p, ctx, R.string.xf_set_on_video, XfSettingsMarks.ORANGE);
			sync.xfContributeBadgeSettings(ctx, p);
		}
	}

	/** The Projection delay row: icon, title and summary, then − value +, 10 ms a tap. */
	private static View delayStepper(Context ctx) {
		LinearLayout row = new LinearLayout(ctx);
		row.setOrientation(LinearLayout.HORIZONTAL);
		row.setGravity(Gravity.CENTER_VERTICAL);

		ImageView icon = new ImageView(ctx);
		icon.setId(me.aap.utils.R.id.pref_icon);
		icon.setImageResource(R.drawable.ic_car_apps);
		int box = px(ctx, 36);
		row.addView(icon, new LinearLayout.LayoutParams(box, box));

		LinearLayout texts = new LinearLayout(ctx);
		texts.setOrientation(LinearLayout.VERTICAL);
		TextView title = new TextView(ctx);
		title.setId(me.aap.utils.R.id.pref_title);
		title.setText(R.string.xf_set_delay_proj);
		title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5F);
		TextView sub = new TextView(ctx);
		sub.setId(me.aap.utils.R.id.pref_subtitle);
		sub.setText(R.string.xf_set_delay_proj_sub);
		sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5F);
		texts.addView(title);
		texts.addView(sub);
		LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1F);
		tlp.setMarginStart(px(ctx, 14));
		tlp.setMarginEnd(px(ctx, 8));
		row.addView(texts, tlp);

		TextView value = new TextView(ctx);
		value.setText(ms(ctx, XfSyncPrefs.projectionDelayMs(ctx)));
		value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15F);
		value.setTypeface(Typeface.DEFAULT_BOLD);
		value.setGravity(Gravity.CENTER);
		value.setMinWidth(px(ctx, 72));
		TextView less = stepButton(ctx, "−", R.string.xf_set_delay_less);
		TextView more = stepButton(ctx, "+", R.string.xf_set_delay_more);
		less.setOnClickListener(v -> value.setText(ms(ctx, XfSyncPrefs.adjustProjectionDelay(ctx, -10))));
		more.setOnClickListener(v -> value.setText(ms(ctx, XfSyncPrefs.adjustProjectionDelay(ctx, 10))));
		int b = px(ctx, 40);
		row.addView(less, new LinearLayout.LayoutParams(b, b));
		row.addView(value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT));
		row.addView(more, new LinearLayout.LayoutParams(b, b));
		return row;
	}

	private static TextView stepButton(Context ctx, String text, @StringRes int description) {
		TextView t = new TextView(ctx);
		t.setText(text);
		t.setContentDescription(ctx.getString(description));
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20F);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		t.setGravity(Gravity.CENTER);
		t.setClickable(true);
		t.setFocusable(true);
		GradientDrawable bg = new GradientDrawable();
		bg.setShape(GradientDrawable.OVAL);
		bg.setColor(ColorUtils.setAlphaComponent(XfSettingsMarks.ORANGE, 0x26));
		bg.setStroke(px(ctx, 1), ColorUtils.setAlphaComponent(XfSettingsMarks.ORANGE, 0x80));
		t.setBackground(bg);
		return t;
	}

	private static int px(Context ctx, float dp) {
		return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
	}

	// YouTube

	private void addAccountPage(MainActivityDelegate a, PreferenceSet p) {
		// Cookies are shared with the car: signing in here signs in YouTube on the car screen
		boolean signedIn = me.aap.fermata.xf.XfAccount.signedIn();
		p.addButton(o -> {
			o.title = signedIn ? R.string.xf_account_switch : R.string.xf_account_sign_in;
			o.subtitle = signedIn ? R.string.xf_account_signed_in : R.string.xf_account_signed_out;
			o.icon = R.drawable.xf_ic_account;
			o.onClick = () -> me.aap.fermata.xf.XfAccount.signIn(a);
		});
		if (signedIn) p.addButton(o -> {
			o.title = R.string.xf_account_sign_out;
			o.subtitle = R.string.xf_account_sign_out_sub;
			o.icon = R.drawable.xf_ic_logout;
			o.onClick = () -> {
				me.aap.fermata.xf.XfAccount.signOut(a);
				xfRefreshLater(a).run();
			};
		});
	}

	/** The YouTube addon is not loaded yet (should not happen, YouTube opens first): its own settings page. */
	private void addYoutubeAddonPage(PreferenceSet set) {
		AddonManager amgr = FermataApplication.get().getAddonManager();
		PreferenceStore store = FermataApplication.get().getPreferenceStore();
		for (AddonInfo addon : AddonRegistry.get().getAll()) {
			if (!addon.hasSettings || !XfConfig.YOUTUBE_ADDON_CLASS.equals(addon.className)) continue;
			AddonPrefsBuilder b = new AddonPrefsBuilder(amgr, addon, store, this::getContext);
			addonPrefsBuilders.add(b);
			PreferenceSet sub = set.subSet(b);
			XfSettingsMarks.setAccent(sub, XfSettingsMarks.RED);
			sub.configure(b::configure);
		}
	}

	// Car screen

	private static String dashSummary(Context ctx, XfCarPrefsStore store) {
		String start = ctx.getString((store.getIntPref(XfCarPrefsStore.START) == 1) ? R.string.xf_set_start_split :
				R.string.xf_set_start_dashboard);
		return ctx.getString(R.string.xf_set_dash_sum, start, appLabel(ctx, store.sideApp()),
				store.getIntPref(XfCarPrefsStore.SPLIT));
	}

	/** The app's name, or its package when it is not installed. */
	private static String appLabel(Context ctx, String pkg) {
		try {
			PackageManager pm = ctx.getPackageManager();
			return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
		} catch (PackageManager.NameNotFoundException | RuntimeException ex) {
			return pkg;
		}
	}

	private static boolean installed(Context ctx, String pkg) {
		try {
			ctx.getPackageManager().getApplicationInfo(pkg, 0);
			return true;
		} catch (PackageManager.NameNotFoundException | RuntimeException ex) {
			return false;
		}
	}

	private void addDashPage(MainActivityDelegate a, PreferenceSet p, XfCarPrefsStore store) {
		Context ctx = a.getContext();
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.START;
			o.title = R.string.xf_set_start;
			o.icon = R.drawable.home;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			o.values = new int[]{R.string.xf_set_start_dashboard, R.string.xf_set_start_split};
		});
		p.addButton(o -> {
			String pkg = store.sideApp();
			o.title = R.string.xf_set_side_app;
			o.icon = R.drawable.ic_car_apps;
			o.csubtitle = installed(ctx, pkg) ? appLabel(ctx, pkg) :
					pkg + " · " + ctx.getString(R.string.xf_set_side_app_missing);
			o.onClick = () -> pickSideApp(a, store);
		});
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.SPLIT;
			o.title = R.string.xf_set_split_width;
			o.icon = R.drawable.vertical_split;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			int[] pct = XfCarPrefKeys.SPLIT_PERCENTS;
			o.stringValues = new String[pct.length];
			for (int i = 0; i < pct.length; i++) o.stringValues[i] = pct[i] + " %";
			o.valuesMap = pct;
		});
		p.addButton(o -> {
			o.subtitle = R.string.xf_set_dash_tiles_note;
			o.hideChevron = true;
		});
	}

	/** The side app: the phone's launcher apps (as the car's own list, without the car's built-in apps). */
	private void pickSideApp(MainActivityDelegate a, XfCarPrefsStore store) {
		Context ctx = a.getContext();
		PackageManager pm = ctx.getPackageManager();
		List<String[]> apps = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		seen.add(ctx.getPackageName());
		Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
		for (ResolveInfo r : pm.queryIntentActivities(main, 0)) {
			if (r.activityInfo == null) continue;
			String pkg = r.activityInfo.packageName;
			if (pkg.startsWith("com.google.android.apps.automotive.") || !seen.add(pkg)) continue;
			apps.add(new String[]{pkg, String.valueOf(r.loadLabel(pm))});
		}
		if (apps.isEmpty()) return;
		apps.sort((x, y) -> x[1].compareToIgnoreCase(y[1]));
		CharSequence[] labels = new CharSequence[apps.size()];
		int current = -1;
		String cur = store.sideApp();
		for (int i = 0; i < labels.length; i++) {
			labels[i] = apps.get(i)[1];
			if (apps.get(i)[0].equals(cur)) current = i;
		}
		DialogBuilder d = a.createDialogBuilder(ctx);
		d.setTitle(null, ctx.getString(R.string.xf_set_side_app));
		d.setSingleChoiceItems(labels, current, (dlg, which) -> {
			if (dlg != null) dlg.dismiss();
			if ((which < 0) || (which >= apps.size())) return;
			store.setSideApp(apps.get(which)[0]);
			xfRefreshLater(a).run();
		});
		d.setNegativeButton(android.R.string.cancel, null);
		d.show();
	}

	private static final int[] SIZE_NAMES = {R.string.xf_set_size_small, R.string.xf_set_size_medium,
			R.string.xf_set_size_large, R.string.xf_set_size_xlarge};
	private static final int[] PLACE_NAMES = {R.string.xf_set_place_top, R.string.xf_set_place_middle,
			R.string.xf_set_place_bottom};

	private static String idleText(Context ctx, int alpha) {
		return (alpha >= 100) ? ctx.getString(R.string.xf_set_idle_solid) : (alpha + " %");
	}

	/** "Left · Middle · Medium · 25 % idle". */
	private static String railSummary(Context ctx, XfCarPrefsStore store) {
		String edge = ctx.getString((store.getIntPref(XfCarPrefsStore.EDGE) == 1) ? R.string.xf_set_edge_right :
				R.string.xf_set_edge_left);
		int place = Math.max(0, Math.min(2, store.getIntPref(XfCarPrefsStore.PLACE)));
		int size = XfCarPrefKeys.nearest(XfCarPrefKeys.RAIL_SIZES, store.getIntPref(XfCarPrefsStore.SIZE));
		return ctx.getString(R.string.xf_set_rail_sum, edge, ctx.getString(PLACE_NAMES[place]),
				ctx.getString(SIZE_NAMES[size]), idleText(ctx, store.getIntPref(XfCarPrefsStore.IDLE)));
	}

	private static void addRailPage(Context ctx, PreferenceSet p, XfCarPrefsStore store) {
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.EDGE;
			o.title = R.string.xf_set_edge;
			o.icon = R.drawable.xf_ic_side;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			o.values = new int[]{R.string.xf_set_edge_left, R.string.xf_set_edge_right};
		});
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.PLACE;
			o.title = R.string.xf_set_place;
			o.icon = R.drawable.xf_ic_move;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			o.values = PLACE_NAMES;
		});
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.SIZE;
			o.title = R.string.xf_set_size;
			o.icon = R.drawable.xf_ic_fullscreen;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			o.values = SIZE_NAMES;
			o.valuesMap = XfCarPrefKeys.RAIL_SIZES;
		});
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.IDLE;
			o.title = R.string.xf_set_idle;
			o.icon = R.drawable.xf_ic_overlay;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			int[] alphas = XfCarPrefKeys.RAIL_ALPHAS;
			o.stringValues = new String[alphas.length];
			for (int i = 0; i < alphas.length; i++) o.stringValues[i] = idleText(ctx, alphas[i]);
			o.valuesMap = alphas;
		});
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.TIMEOUT;
			o.title = R.string.xf_set_timeout;
			o.icon = R.drawable.timer;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			int[] secs = XfCarPrefKeys.MENU_TIMEOUTS;
			o.stringValues = new String[secs.length];
			for (int i = 0; i < secs.length; i++) o.stringValues[i] = ctx.getString(R.string.xf_set_seconds, secs[i]);
			o.valuesMap = secs;
		});
		PreferenceSet items = p.subSet(o -> {
			o.title = R.string.xf_set_menu_items;
			o.subtitle = R.string.xf_set_menu_back_always;
			o.icon = R.drawable.view_grid;
		});
		XfSettingsMarks.setAccent(items, XfSettingsMarks.BLUE);
		items.configure(s -> addMenuItems(s, store));
	}

	/** The car menu's items, each a switch; Back is always there and the sync chip has its own place. */
	private static void addMenuItems(PreferenceSet s, XfCarPrefsStore store) {
		s.addButton(o -> {
			o.subtitle = R.string.xf_set_menu_back_always;
			o.hideChevron = true;
		});
		String[] ids = {"dashboard", "youtube", "web", "history", "bookmarks", "phone", "recent", "settings"};
		int[] names = {R.string.xf_set_item_dashboard, R.string.xf_set_item_youtube, R.string.xf_set_item_web,
				R.string.xf_set_item_history, R.string.xf_set_item_bookmarks, R.string.xf_set_item_phone,
				R.string.xf_set_item_recent, R.string.xf_set_item_settings};
		for (int i = 0; i < ids.length; i++) {
			Pref<me.aap.utils.function.BooleanSupplier> pref = XfCarPrefsStore.menuItem(ids[i]);
			int name = names[i];
			s.addBooleanPref(o -> {
				o.store = store;
				o.pref = pref;
				o.title = name;
				o.removeDefault = false;
			});
		}
	}

	// Car features

	private static String voiceSummary(Context ctx, XfCarPrefsStore store) {
		int i = store.getIntPref(XfCarPrefsStore.ASSISTANT_PREF);
		String name = assistantNames(ctx)[Math.max(0, Math.min(XfCarPrefKeys.ASSISTANTS.length - 1, i))];
		if (i != 0) return name;
		String nav = ctx.getString((store.getIntPref(XfCarPrefsStore.GEMINI_NAV) == 1) ? R.string.xf_set_nav_waze :
				R.string.xf_set_nav_maps);
		return name + " · " + ctx.getString(R.string.xf_set_voice_nav, nav);
	}

	private static String[] assistantNames(Context ctx) {
		return new String[]{"Gemini", "Claude", ctx.getString(R.string.xf_set_assistant_system),
				ctx.getString(R.string.xf_set_assistant_off)};
	}

	private static void addVoicePage(Context ctx, PreferenceSet p, XfCarPrefsStore store) {
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.ASSISTANT_PREF;
			o.title = R.string.xf_set_assistant;
			o.icon = R.drawable.voice_microphone;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			o.stringValues = assistantNames(ctx);
		});
		// Only Gemini opens navigation by itself
		p.addListPref(o -> {
			o.store = store;
			o.pref = XfCarPrefsStore.GEMINI_NAV;
			o.title = R.string.xf_set_gemini_nav;
			o.icon = R.drawable.ic_car_apps;
			o.subtitle = R.string.string_format;
			o.formatSubtitle = true;
			o.removeDefault = false;
			o.values = new int[]{R.string.xf_set_nav_maps, R.string.xf_set_nav_waze};
			o.visibility = new PrefCondition<>(store, XfCarPrefsStore.ASSISTANT_PREF,
					pref -> store.getIntPref(pref) == 0);
		});
	}

	// Connection

	@StringRes
	private static int xfCarModeText(Context ctx) {
		if (!me.aap.fermata.xf.XfCarMode.isProjection(ctx)) return R.string.xf_car_mode_aa;
		return (me.aap.fermata.xf.XfCarMode.isWireless(ctx) &&
				me.aap.fermata.xf.XfCarMode.missingWirelessPermissions(ctx).isEmpty())
				? R.string.xf_car_mode_proj_wireless :
				R.string.xf_car_mode_proj;
	}

	private void addConnectionPage(MainActivityDelegate a, PreferenceSet s) {
		Context ctx = a.getContext();
		boolean projection = me.aap.fermata.xf.XfCarMode.isProjection(ctx);
		Runnable refresh = xfRefreshLater(a);
		s.addButton(o -> {
			o.title = xfCarModeText(ctx);
			o.icon = R.drawable.ic_car_apps;
			o.hideChevron = true;
		});
		s.addButton(o -> {
			o.title = R.string.xf_car_mode_use_aa;
			o.subtitle = R.string.xf_car_mode_use_aa_sub;
			o.onClick = () -> me.aap.fermata.xf.XfCarMode.set(a, false, false, refresh);
		});
		// Both by cable and wireless; only the wireless part needs Bluetooth and Nearby devices
		s.addButton(o -> {
			o.title = R.string.xf_car_mode_use_proj;
			o.subtitle = R.string.xf_car_mode_use_proj_sub;
			o.onClick = () -> me.aap.fermata.xf.XfCarMode.set(a, true, true, refresh);
		});
		if (projection && me.aap.fermata.xf.XfCarMode.isWireless(ctx) &&
				!me.aap.fermata.xf.XfCarMode.missingWirelessPermissions(ctx).isEmpty()) {
			s.addButton(o -> {
				o.title = R.string.xf_setup_wireless_title;
				o.subtitle = R.string.xf_setup_wireless_off;
				o.onClick = () -> me.aap.fermata.xf.XfCarMode.askWirelessPermissions(a, refresh);
			});
		}
		Boolean aa = me.aap.fermata.xf.XfCarMode.isAndroidAutoOn(ctx);
		s.addButton(o -> {
			o.title = R.string.xf_car_mode_aa_app;
			o.subtitle = (aa == null) ? R.string.xf_car_mode_aa_app_missing :
					aa ? R.string.xf_car_mode_aa_app_on : R.string.xf_car_mode_aa_app_off;
			o.onClick = () -> me.aap.fermata.xf.XfCarMode.openAndroidAuto(ctx);
		});
		xfAdvancedSet = xfPage(s, XfSettingsMarks.TEAL, o -> {
			o.title = R.string.xf_set_advanced;
			o.subtitle = R.string.xf_set_advanced_sub;
			o.icon = R.drawable.xf_ic_build;
		}, p -> addAdvancedPage(a, p));
	}

	/** Touch calibration (Projection) and the phone certificate. */
	private void addAdvancedPage(MainActivityDelegate a, PreferenceSet s) {
		Context ctx = a.getContext();
		Runnable refresh = xfRefreshLater(a);
		if (me.aap.fermata.xf.XfCarMode.isProjection(ctx)) {
			s.addButton(o -> {
				o.title = R.string.xf_touch_cal;
				o.subtitle = R.string.xf_touch_cal_sub;
				o.onClick = () -> android.widget.Toast.makeText(ctx,
						me.aap.fermata.xf.XfCarMode.calibrateTouch(ctx) ? R.string.xf_touch_cal_started :
								R.string.xf_touch_cal_no_car, android.widget.Toast.LENGTH_LONG).show();
			});
			if (me.aap.fermata.xf.XfCarMode.hasTouchCalibration(ctx)) {
				s.addButton(o -> {
					o.title = R.string.xf_touch_cal_clear;
					o.onClick = () -> {
						me.aap.fermata.xf.XfCarMode.clearTouchCalibration(ctx);
						refresh.run();
					};
				});
			}
		}
		// Phone certificate: strict head units only accept one they trust; ours is self-signed.
		long now = System.currentTimeMillis();
		List<me.aap.fermata.xf.XfCarCert.Info> certs = me.aap.fermata.xf.XfCarCert.infos(ctx, now);
		s.addButton(o -> {
			o.title = R.string.xf_cert_title;
			o.ctitle = ctx.getString(R.string.xf_cert_title);
			if (certs.isEmpty()) {
				o.csubtitle = ctx.getString(R.string.xf_cert_none);
			} else {
				String valid = me.aap.fermata.xf.XfCarCert.validity(ctx, certs.get(0), now);
				o.csubtitle = ctx.getString(R.string.xf_cert_current, certs.get(0).name()) +
						(valid.isEmpty() ? "" : "\n" + valid);
			}
			o.hideChevron = true;
		});
		s.addButton(o -> {
			o.title = R.string.xf_cert_import;
			o.subtitle = R.string.xf_cert_import_sub;
			o.onClick = () -> me.aap.fermata.xf.XfCarCert.importFrom(a, refresh);
		});
		for (me.aap.fermata.xf.XfCarCert.Info cert : certs) {
			s.addButton(o -> {
				o.ctitle = ctx.getString(R.string.xf_cert_remove, cert.name());
				if (certs.size() > 1) o.csubtitle = me.aap.fermata.xf.XfCarCert.validity(ctx, cert, now);
				o.onClick = () -> {
					me.aap.fermata.xf.XfCarCert.remove(ctx, cert.name());
					refresh.run();
				};
			});
		}
	}

	// App

	/** Help &amp; diagnostics: the app log, the reports, the install check, detailed diagnostics. */
	private void addHelpPage(MainActivityDelegate a, PreferenceSet help) {
		Context ctx = a.getContext();
		help.addButton(o -> {
			o.title = R.string.xf_log;
			o.subtitle = R.string.xf_log_sub;
			o.icon = R.drawable.xf_ic_log;
			o.onClick = () -> me.aap.fermata.xf.XfLog.show(a);
		});
		help.addButton(o -> {
			o.title = R.string.xf_set_copy_report;
			o.subtitle = R.string.xf_setup_copy_sub;
			o.icon = R.drawable.xf_ic_log;
			o.onClick = () -> XfSetupPage.copyReport(ctx);
		});
		if (phoneAppsPrefsBuilder != null) phoneAppsPrefsBuilder.addHelpRows(help);
		help.addButton(o -> {
			o.title = R.string.xf_aa_check;
			o.subtitle = R.string.xf_aa_check_sub;
			o.icon = R.drawable.xf_ic_verified;
			o.onClick = () -> me.aap.fermata.xf.XfInstallReport.show(a);
		});
		// Car sound journal (PhoneAppsJournal) records only while this is on; it turns itself off after 48 h
		DiagnosticsPreferences diag = new DiagnosticsPreferences(ctx);
		diag.disableIfExpired(System.currentTimeMillis());
		help.addBooleanPref(o -> {
			o.store = diag.getStore();
			o.pref = DiagnosticsPreferences.DETAILED_ENABLED;
			o.title = R.string.detailed_diagnostics;
			o.icon = R.drawable.xf_ic_build;
			long remaining = diag.getRemainingMillis(System.currentTimeMillis());
			if (remaining > 0L) {
				long hours = Math.max(1L, (remaining + 3_599_999L) / 3_600_000L);
				o.csubtitle = ctx.getString(R.string.detailed_diagnostics_sub) + " " +
						hours + " " + ctx.getString(R.string.hours);
			} else {
				o.subtitle = R.string.detailed_diagnostics_sub;
			}
		});
		if (me.aap.fermata.xf.XfKeepDrawing.needed()) help.addButton(o -> {
			boolean on = me.aap.fermata.xf.XfKeepDrawing.allowed(ctx);
			o.title = R.string.xf_overlay_pref;
			o.subtitle = on ? R.string.xf_overlay_pref_on : R.string.xf_overlay_pref_off;
			o.icon = R.drawable.xf_ic_overlay;
			o.onClick = () -> me.aap.fermata.xf.XfKeepDrawing.open(ctx);
		});
	}

	private static void addAbout(PreferenceSet set, Context ctx) {
		set.addButton(o -> {
			o.title = R.string.app_version;
			o.csubtitle = "xFermaTube " + XfConfig.RELEASE + " (FermataX " +
					BuildConfig.VERSION_NAME + " / " + BuildConfig.VERSION_CODE + ")";
			o.icon = R.drawable.xf_ic_info;
		});
		set.addButton(o -> {
			o.title = R.string.support_kofi_title;
			o.subtitle = R.string.support_kofi_sub;
			o.icon = R.drawable.xf_ic_coffee;
			o.onClick = () -> Utils.openUrl(ctx, "https://ko-fi.com/namele55");
		});
	}

	// ---------------------------------------------------------------------------------------------------------------
	// The car ("App settings" on the car screen): what can be changed there, no phone-only pages

	private void addXfCarSettings(MainActivityDelegate a, PreferenceSet set, Context ctx,
			@Nullable XfSyncSettings sync) {
		if (sync != null) {
			addSectionHeader(set, ctx, R.string.xf_set_sec_sound, XfSettingsMarks.ORANGE);
			sync.xfContributeSyncSettings(ctx, set, a);
			addSectionHeader(set, ctx, R.string.xf_set_sec_youtube, XfSettingsMarks.RED);
			xfStaticPage(set, XfSettingsMarks.RED, o -> {
				o.title = R.string.xf_set_quality;
				o.icon = R.drawable.xf_ic_hd;
				o.csubtitle = sync.xfQualitySummary(ctx);
			}, p -> sync.xfContributeQualitySettings(ctx, p));
			xfStaticPage(set, XfSettingsMarks.RED, o -> {
				o.title = R.string.xf_set_yt_page;
				o.icon = R.drawable.xf_ic_block;
			}, p -> sync.xfContributePageSettings(ctx, p));
		} else {
			addSectionHeader(set, ctx, R.string.xf_set_sec_youtube, XfSettingsMarks.RED);
			addYoutubeAddonPage(set);
		}
		addSectionHeader(set, ctx, R.string.xf_set_sec_app, XfSettingsMarks.GRAY);
		xfStaticPage(set, XfSettingsMarks.GRAY, o -> {
			o.title = R.string.xf_appearance;
			o.subtitle = R.string.xf_appearance_sub;
			o.icon = R.drawable.xf_ic_palette;
		}, p -> InterfacePrefsBuilder.add(a, p));
		xfStaticPage(set, XfSettingsMarks.GRAY, o -> {
			o.title = R.string.xf_set_about;
			o.csubtitle = ctx.getString(R.string.xf_set_about_sub, XfConfig.RELEASE);
			o.icon = R.drawable.xf_ic_info;
		}, p -> addAbout(p, ctx));
	}

	// ---------------------------------------------------------------------------------------------------------------

	private static void addSectionHeader(PreferenceSet set, Context ctx, @StringRes int titleRes) {
		addSectionHeader(set, ctx, titleRes, 0);
	}

	/** A group's header; the accent (XfSettingsMarks) colours the icon tiles of the rows below it. */
	private static void addSectionHeader(PreferenceSet set, Context ctx, @StringRes int titleRes, int accent) {
		set.addView(o -> {
			if (accent != 0) o.ctitle = XfSettingsMarks.header(ctx.getString(titleRes), accent);
			o.view = () -> {
				TextView tv = new TextView(ctx);
				tv.setId(R.id.settings_section_header);
				tv.setTag(R.id.settings_section_header, Boolean.TRUE);
				int padStart = (int) UiUtils.toPx(ctx, 14);
				int padTop = (int) UiUtils.toPx(ctx, 18);
				int padBottom = (int) UiUtils.toPx(ctx, 6);
				tv.setPaddingRelative(padStart, padTop, padStart, padBottom);
				tv.setText(titleRes);
				tv.setTextSize(13f);
				tv.setAllCaps(true);
				tv.setTypeface(Typeface.DEFAULT_BOLD);
				tv.setLetterSpacing(0.06f);
				int color = resolveColor(ctx, android.R.attr.colorAccent, 0xff4f9cff);
				tv.setTextColor(ColorUtils.setAlphaComponent(color, 220));
				Runnable resetParent = () -> {
					ViewParent p = tv.getParent();
					if (p instanceof me.aap.utils.pref.PreferenceView pv) {
						pv.setTag(R.id.settings_section_header, Boolean.TRUE);
						pv.setBackground(null);
						pv.setPadding(0, 0, 0, 0);
						pv.setMinimumHeight(0);
						pv.setFocusable(false);
						pv.setClickable(false);
						ViewGroup.LayoutParams lp = pv.getLayoutParams();
						if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
							mlp.setMargins(0, 0, 0, 0);
							pv.setLayoutParams(mlp);
						}
					}
				};
				tv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
					@Override
					public void onViewAttachedToWindow(View v) {
						resetParent.run();
					}

					@Override
					public void onViewDetachedFromWindow(View v) {
					}
				});
				tv.post(resetParent);
				return tv;
			};
		});
	}

	private static int resolveColor(Context context, int attribute, int fallback) {
		TypedValue value = new TypedValue();
		if (!context.getTheme().resolveAttribute(attribute, value, true)) return fallback;
		return (value.resourceId == 0) ? value.data : ContextCompat.getColor(context, value.resourceId);
	}
}
