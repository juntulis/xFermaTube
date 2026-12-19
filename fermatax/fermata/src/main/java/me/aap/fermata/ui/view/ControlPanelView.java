package me.aap.fermata.ui.view;

import static android.media.AudioManager.ADJUST_LOWER;
import static android.media.AudioManager.ADJUST_RAISE;
import static android.util.TypedValue.COMPLEX_UNIT_PX;
import static me.aap.utils.ui.UiUtils.getTextAppearanceSize;
import static me.aap.utils.ui.UiUtils.isVisible;
import static me.aap.utils.ui.UiUtils.toIntPx;

import android.content.Context;
import android.content.res.TypedArray;
import android.os.Bundle;
import android.os.Parcelable;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.IdRes;
import androidx.annotation.Nullable;
import androidx.annotation.StyleRes;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.view.GestureDetectorCompat;

import java.util.List;

import me.aap.fermata.BuildConfig;
import me.aap.fermata.R;
import me.aap.fermata.media.engine.AudioStreamInfo;
import me.aap.fermata.media.engine.MediaEngine;
import me.aap.fermata.media.engine.SubtitleStreamInfo;
import me.aap.fermata.media.lib.ContentSubtitleSelectionItem;
import me.aap.fermata.media.lib.MediaLib.Item;
import me.aap.fermata.media.lib.MediaLib.PlayableItem;
import me.aap.fermata.media.pref.BrowsableItemPrefs;
import me.aap.fermata.media.pref.PlaybackControlPrefs;
import me.aap.fermata.media.service.FermataServiceUiBinder;
import me.aap.fermata.media.service.PlaybackSnapshot;
import me.aap.fermata.ui.activity.MainActivityDelegate;
import me.aap.fermata.ui.activity.MainActivityListener;
import me.aap.fermata.ui.activity.MainActivityPrefs;
import me.aap.fermata.ui.policy.PlaybackPresentationReducer.State;
import me.aap.fermata.ui.policy.PlaybackUiPolicy;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.pref.PreferenceStore;
import me.aap.utils.pref.PreferenceStore.Pref;
import me.aap.utils.ui.UiUtils;
import me.aap.utils.ui.menu.OverlayMenu;
import me.aap.utils.ui.menu.OverlayMenuItem;
import me.aap.utils.ui.view.GestureListener;

/**
 * @author Andrey Pavlenko
 */
public class ControlPanelView extends ConstraintLayout
		implements MainActivityListener, PreferenceStore.Listener, OverlayMenu.SelectionHandler,
		GestureListener, FermataServiceUiBinder.Listener {
	private static final byte MASK_VISIBLE = 1;
	private final GestureDetectorCompat gestureDetector;
	private final ImageView showHideBars;
	private final PlayerFavoriteButtonController favoriteController;
	private final PlaybackTimerController playbackTimerController;
	private final PlaybackPresentationCoordinator presentationCoordinator;
	private final ControlPanelPresentationView presentationView;
	@StyleRes
	private final int textAppearance;
	private PlaybackControlPrefs prefs;
	private byte mask;
	private View gestureSource;
	private long scrollStamp;
	private long lastControlsShowTimestamp;
	private boolean preparationControlsVisible;
	private boolean textInputActive;
	/** xFermaTube: kontekstas be juostos dydžio (iš jo kuriama nauja juosta pakeitus dydį). */
	private final Context xfHostContext;
	private boolean xfRestoreVideo;

	public ControlPanelView(Context context, AttributeSet attrs) {
		// xFermaTube: automobilyje juostos dydis pagal ekraną ir nustatymą (žr. XfCarScale)
		super(me.aap.fermata.xf.XfCarScale.wrap(context), attrs, R.attr.appControlPanelStyle);
		xfHostContext = context;
		context = getContext();
		gestureDetector = new GestureDetectorCompat(context, this);
		inflate(context, R.layout.control_panel_view, this);

		TypedArray ta = context.obtainStyledAttributes(attrs, R.styleable.ControlPanelView,
				R.attr.appControlPanelStyle, R.style.AppTheme_ControlPanelStyle);
		textAppearance = ta.getResourceId(R.styleable.ControlPanelView_textAppearance, 0);
		setBackgroundColor(ta.getColor(R.styleable.ControlPanelView_android_colorBackground, 0));
		ta.recycle();
		playbackTimerController =
				new PlaybackTimerController(this, textAppearance, this::showTimerMenu);

		MainActivityDelegate a = getActivity();
		presentationCoordinator = new PlaybackPresentationCoordinator(
				new PlaybackPresentationCoordinator.Host() {
					@Override
					public void apply(State state) {
						applyPresentation(state);
					}

					@Override
					public void postDelayed(Runnable task, long delay) {
						getActivity().postDelayed(task, delay);
					}

					@Override
					public boolean holdControls() {
						return xfMenuOpen(getActivity());
					}
				});
		applyGlassStyling();
		presentationView = new ControlPanelPresentationView(this);
		a.addBroadcastListener(this, ACTIVITY_DESTROY | FRAGMENT_CHANGED);
		a.getPrefs().addBroadcastListener(this);

		ViewGroup g = findViewById(R.id.show_hide_bars);
		showHideBars = (ImageView) g.getChildAt(0);
		View seekTime = findViewById(R.id.seek_time);
		if (isAutoUi(a)) {
			bindBackControl(g);
		} else {
			disableBackControl(g);
			disableBackControl(seekTime);
			showHideBars.setVisibility(GONE);
			// xFermaTube: telefone Atgal plytelės nėra – lieka tuščia, be fono ir užrašo.
			findViewById(R.id.xf_back_label).setVisibility(GONE);
			g.setBackground(null);
			g.setMinimumWidth(0);
		}
		findViewById(R.id.xf_tool_chapters).setOnClickListener(
				v -> showXfToolMenu(MediaEngine.XF_TOOL_CHAPTERS));
		findViewById(R.id.xf_tool_cc).setOnClickListener(
				v -> showXfToolMenu(MediaEngine.XF_TOOL_SUBTITLES));
		findViewById(R.id.xf_tool_quality).setOnClickListener(
				v -> showXfToolMenu(MediaEngine.XF_TOOL_QUALITY));
		showHideBars.setClickable(false);
		showHideBars.setFocusable(false);
		g = findViewById(R.id.control_menu_button);
		g.setOnClickListener(this::showMenu);
		favoriteController = new PlayerFavoriteButtonController(a, findViewById(R.id.control_favorite));
		setShowHideBarsIcon(a);
		// xFermaTube: skyriaus pavadinimas piešiamas viršutiniame paddinge (žr. xfSetChapters).
		setClipToPadding(false);
		ControlPanelSeekView seek = findViewById(R.id.seek_bar);
		seek.setXfProgressListener(this::xfUpdateChapterTitle);
	}

	// ---- xFermaTube: video skyriai (pavadinimas virš juostos ir žymės ant jos) ----
	@Nullable
	private double[] xfChStarts;
	@Nullable
	private String[] xfChTitles;
	private int xfChIdx = -1;
	private int xfChGen;
	private boolean xfChRow;

	/** Pasiima skyrius iš variklio (YouTube puslapis juos laiko atmintyje kiekvienam video). */
	private void xfLoadChapters() {
		MainActivityDelegate a = getActivity();
		MediaEngine eng = a.getMediaServiceBinder().getCurrentEngine();
		int gen = ++xfChGen;
		if (!isAutoUi(a) || (eng == null) || ((eng.xfTools() & MediaEngine.XF_TOOL_CHAPTERS) == 0)) {
			xfSetChapters(null, null);
			return;
		}
		eng.xfChapterList().main().onCompletion((list, err) -> {
			if (gen != xfChGen) return;
			if (err != null) return; // neatsakė laiku – paliekam, kas buvo
			xfParseChapters(list);
		});
	}

	private void xfParseChapters(@Nullable String list) {
		if ((list == null) || list.isEmpty()) {
			xfSetChapters(null, null);
			return;
		}
		String[] lines = list.split("\n");
		double[] starts = new double[lines.length];
		String[] titles = new String[lines.length];
		int n = 0;
		for (String line : lines) {
			int tab = line.indexOf('\t');
			if (tab < 1) continue;
			try {
				starts[n] = Double.parseDouble(line.substring(0, tab).trim());
			} catch (NumberFormatException ex) {
				continue;
			}
			titles[n++] = line.substring(tab + 1).trim();
		}
		if (n < 2) {
			xfSetChapters(null, null);
			return;
		}
		xfSetChapters(java.util.Arrays.copyOf(starts, n), java.util.Arrays.copyOf(titles, n));
	}

	private void xfSetChapters(@Nullable double[] starts, @Nullable String[] titles) {
		if (java.util.Arrays.equals(starts, xfChStarts) && java.util.Arrays.equals(titles, xfChTitles))
			return;
		xfChStarts = starts;
		xfChTitles = titles;
		xfChIdx = -1;
		ControlPanelSeekView seek = findViewById(R.id.seek_bar);
		seek.setXfChapters(starts);
		boolean row = (starts != null);
		if (row != xfChRow) {
			xfChRow = row;
			int extra = row ? getResources().getDimensionPixelSize(R.dimen.xf_chapter_row_height) : 0;
			// Juosta paaukštėja per eilutės aukštį, visa kita nusileidžia (visi vaikai pririšti prie viršaus);
			// pavadinimo eilutė (marginTop -28dp XML'e) lieka atsiradusiame tarpe.
			setPadding(getPaddingLeft(), extra, getPaddingRight(), getPaddingBottom());
			computeSize();
			requestLayout();
		}
		xfUpdateChapterTitle();
		// ⏮ šoka į ankstesnį skyrių: su skyriais rodomas, net jei ankstesnio video nėra
		if (starts != null) findViewById(R.id.control_prev).setVisibility(VISIBLE);
	}

	/** xFermaTube: tik testams (XfTestHook) – parodo juostą kaip bakstelėjus į video. */
	public void xfTestShowControls() {
		MainActivityDelegate a = getActivity();
		if (isVideoModeActive(a))
			presentationCoordinator.showControls(getTouchDelay(), a.getMediaServiceBinder().isPlaying());
		else setVisibility(VISIBLE);
	}

	/** xFermaTube: video turi skyrius (⏮ / ⏭ šoka per juos). */
	public boolean xfHasChapters() {
		return xfChStarts != null;
	}

	private void xfUpdateChapterTitle() {
		TextView title = findViewById(R.id.xf_chapter_title);
		if (title == null) return;
		double[] starts = xfChStarts;
		String[] titles = xfChTitles;
		if ((starts == null) || (titles == null)) {
			if (title.getVisibility() != GONE) title.setVisibility(GONE);
			return;
		}
		ControlPanelSeekView seek = findViewById(R.id.seek_bar);
		double pos = seek.getProgress() + 0.5;
		int idx = 0;
		for (int i = 0; i < starts.length; i++) if (starts[i] <= pos) idx = i;
		if (title.getVisibility() != VISIBLE) title.setVisibility(VISIBLE);
		if (idx == xfChIdx) return;
		xfChIdx = idx;
		String num = (idx + 1) + " / " + starts.length;
		android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(num);
		sb.setSpan(new android.text.style.ForegroundColorSpan(xfAccent()), 0, num.length(), 0);
		sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, num.length(), 0);
		sb.append("   ").append(titles[idx]);
		title.setText(sb);
	}

	private int xfAccent() {
		MainActivityDelegate a = getActivity();
		return a.isGlassTheme() ? me.aap.fermata.ui.glass.theme.GlassThemeColors.get(getContext(),
				a.isGlassNightMode()).getActionText() : 0xFF33E1E1;
	}

	private void bindBackControl(View v) {
		v.setClickable(true);
		v.setOnClickListener(this::backOrShowHideBars);
		v.setOnTouchListener(this::backOrShowHideBarsTouch);
	}

	private static void disableBackControl(View v) {
		v.setClickable(false);
		v.setFocusable(false);
		v.setOnClickListener(null);
		v.setOnTouchListener(null);
	}

	@Nullable
	@Override
	protected Parcelable onSaveInstanceState() {
		Parcelable parentState = super.onSaveInstanceState();
		Bundle b = new Bundle();
		b.putByte("MASK", mask);
		b.putParcelable("PARENT", parentState);
		return b;
	}

	@Override
	protected void onRestoreInstanceState(Parcelable st) {
		if (st instanceof Bundle b) {
			super.onRestoreInstanceState(b.getParcelable("PARENT"));
			mask = b.getByte("MASK");
			if ((mask & MASK_VISIBLE) == 0) setPanelVisibility(GONE);
		}
	}

	/**
	 * xFermaTube: automobilyje pakeitus juostos dydį – nauja juosta nauju dydžiu toje pačioje vietoje
	 * (Android Auto ekrano perkurti negalima, o išeiti iš programos dėl to nereikia). Grotuvas
	 * nesustoja: nuo senos juostos atsijungia tik mygtukai ir įvykiai. Po to – bind() ir xfRestore().
	 *
	 * @return nauja juosta jau lange; null – senoji neturi tėvo (nieko nepakeista)
	 */
	@Nullable
	public ControlPanelView xfRebuild() {
		if (!(getParent() instanceof ViewGroup parent)) return null;
		MainActivityDelegate a = getActivity();
		FermataServiceUiBinder b = a.getMediaServiceBinder();
		ControlPanelView cp = new ControlPanelView(xfHostContext, null);
		ViewGroup.LayoutParams lp = getLayoutParams();
		if (lp instanceof LayoutParams clp) lp = new LayoutParams(clp); // ribos lieka, valdiklis naujas
		cp.mask = mask;
		cp.textInputActive = textInputActive;
		cp.xfRestoreVideo = isVideoModeActive(a);

		// Senoji juosta nebeklauso įvykių ir atiduoda mygtukus
		presentationCoordinator.cancel();
		presentationView.release();
		a.removeBroadcastListener(this);
		a.getPrefs().removeBroadcastListener(this);
		b.removeBroadcastListener(this);
		b.unbind();

		int idx = parent.indexOfChild(this);
		parent.removeView(this);
		cp.setId(getId());
		cp.setTranslationZ(getTranslationZ());
		cp.setPanelVisibility(GONE);
		parent.addView(cp, idx, lp);
		return cp;
	}

	/** xFermaTube: po xfRebuild() ir bind() – vėl rodo tai, ką rodė senoji juosta. */
	public void xfRestore() {
		MainActivityDelegate a = getActivity();
		if (xfRestoreVideo) {
			enableVideoMode(a.getBody().getVideoView());
			presentationCoordinator.showControls(getTouchDelay(), a.getMediaServiceBinder().isPlaying());
		} else if ((mask & MASK_VISIBLE) != 0) {
			setVisibility(VISIBLE);
		}
		xfLoadChapters();
	}

	public void bind(FermataServiceUiBinder b) {
		computeSize();
		prefs = b.getMediaSessionCallback().getPlaybackControlPrefs();
		b.addBroadcastListener(this);
		b.bindControlPanel(this);
		b.bindPrevButton(findViewById(R.id.control_prev));
		b.bindRwButton(findViewById(R.id.control_rw));
		b.bindPlayPauseButton(findViewById(R.id.control_play_pause));
		b.bindFfButton(findViewById(R.id.control_ff));
		b.bindNextButton(findViewById(R.id.control_next));
		b.bindProgressBar(findViewById(R.id.seek_bar));
		b.bindProgressTime(findViewById(R.id.seek_time));
		b.bindProgressTotal(findViewById(R.id.seek_total));
		b.bindLiveBadge(findViewById(R.id.live_badge));
		b.bound(getActivity().getRuntimeHostMode());
		favoriteController.refresh();
		updateXfTools();
		xfBindChapterButton(b, R.id.control_prev, false);
		xfBindChapterButton(b, R.id.control_next, true);
	}

	/** xFermaTube: kai video turi skyrius, ⏮⏭ šoka per skyrius, o ilgas paspaudimas – į kitą video. */
	private void xfBindChapterButton(FermataServiceUiBinder b, @IdRes int id, boolean next) {
		View v = findViewById(id);
		v.setOnClickListener(x -> {
			if (!xfChapterJump(next ? 1 : -1)) b.onPrevNextButtonClick(next);
		});
		v.setOnLongClickListener(x -> {
			if (xfChStarts == null) b.onPrevNextButtonLongClick(next);
			else if (next) b.skipToNext();
			else b.skipToPrevious();
			return true;
		});
	}

	private boolean xfChapterJump(int dir) {
		if (xfChStarts == null) return false;
		MediaEngine eng = getActivity().getMediaServiceBinder().getCurrentEngine();
		if ((eng == null) || !eng.xfChapterJump(dir)) return false;
		presentationCoordinator.refreshTimeout(getTouchDelay());
		return true;
	}

	/**
	 * xFermaTube: įrankių plytelės (Skyriai, CC, Kokybė) – tik automobilyje ir tik kai dabartinis
	 * variklis jas palaiko (MediaEngine.xfTools). Kitur juosta lieka kaip buvo.
	 */
	private void updateXfTools() {
		MainActivityDelegate a = getActivity();
		MediaEngine eng = a.getMediaServiceBinder().getCurrentEngine();
		int tools = (isAutoUi(a) && (eng != null)) ? eng.xfTools() : 0;
		setXfToolVisible(R.id.xf_tool_chapters, tools, MediaEngine.XF_TOOL_CHAPTERS);
		setXfToolVisible(R.id.xf_tool_cc, tools, MediaEngine.XF_TOOL_SUBTITLES);
		setXfToolVisible(R.id.xf_tool_quality, tools, MediaEngine.XF_TOOL_QUALITY);
	}

	private void setXfToolVisible(@IdRes int id, int tools, int tool) {
		View v = findViewById(id);
		int vis = ((tools & tool) != 0) ? VISIBLE : GONE;
		if (v.getVisibility() != vis) v.setVisibility(vis);
	}

	private void showXfToolMenu(int tool) {
		MainActivityDelegate a = getActivity();
		MediaEngine eng = a.getMediaServiceBinder().getCurrentEngine();
		if (eng == null) return;
		presentationCoordinator.refreshTimeout(getTouchDelay());
		int title = (tool == MediaEngine.XF_TOOL_CHAPTERS) ? R.string.xf_tool_chapters
				: (tool == MediaEngine.XF_TOOL_SUBTITLES) ? R.string.xf_tool_cc : R.string.xf_tool_quality;
		// Skyriai – kairėje (jų mygtukas juostos kairėje), kiti meniu – dešinėje
		xfStyleMenu(a, getContext().getString(title), tool == MediaEngine.XF_TOOL_CHAPTERS);
		getMenu(a).showFuture(b -> eng.xfBuildToolMenu(tool, b));
	}

	/** xFermaTube: automobilyje meniu – panelė dešinėje (dizainas „A“), kitur – įprastas. */
	private void xfStyleMenu(MainActivityDelegate a, CharSequence rootTitle) {
		xfStyleMenu(a, rootTitle, false);
	}

	private void xfStyleMenu(MainActivityDelegate a, CharSequence rootTitle, boolean left) {
		OverlayMenu m = getMenu(a);
		if (!(m instanceof me.aap.utils.ui.menu.OverlayMenuView v)) return;
		if (!isAutoUi(a)) {
			v.setXfCarStyle(0, null);
			return;
		}
		int accent = a.isGlassTheme()
				? me.aap.fermata.ui.glass.theme.GlassThemeColors.get(getContext(),
				a.isGlassNightMode()).getActionText() : 0xFF33E1E1;
		v.setXfCarStyle(accent, rootTitle, left);
	}

	/** xFermaTube: grotuvo juostos išvaizda automobilyje (dizainas „H“): Pauzė – žydras rėmelis, be užpildo. */
	private void applyCarPlayerStyle(MainActivityDelegate activity) {
		if (!isAutoUi(activity)) return;
		int accent = activity.isGlassTheme()
				? me.aap.fermata.ui.glass.theme.GlassThemeColors.get(getContext(),
				activity.isGlassNightMode()).getActionText() : 0xFF33E1E1;
		AdaptiveTransportButton play = findViewById(R.id.control_play_pause);
		play.setBackgroundTintList(null);
		play.setBaseBackground(playOutline(accent));
		androidx.core.widget.ImageViewCompat.setImageTintList(play, null);
		play.setColorFilter(accent);
	}

	private android.graphics.drawable.Drawable playOutline(int accent) {
		float d = getResources().getDisplayMetrics().density;
		android.graphics.drawable.GradientDrawable normal = new android.graphics.drawable.GradientDrawable();
		normal.setCornerRadius(10 * d);
		normal.setStroke(Math.round(2 * d), accent);
		android.graphics.drawable.GradientDrawable focused = new android.graphics.drawable.GradientDrawable();
		focused.setCornerRadius(10 * d);
		focused.setColor(0x26FFFFFF);
		focused.setStroke(Math.round(3 * d), 0xFFFFFFFF);
		android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
		states.addState(new int[]{android.R.attr.state_focused}, focused);
		states.addState(new int[0], normal);
		android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
		mask.setCornerRadius(10 * d);
		mask.setColor(0xFFFFFFFF);
		android.graphics.drawable.RippleDrawable ripple = new android.graphics.drawable.RippleDrawable(
				android.content.res.ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x40000000), states, mask);
		return ripple;
	}

	void computeSize() {
		MainActivityDelegate a = getActivity();
		setSize(a.getPrefs().getControlPanelSizePref(a));
	}

	@Override
	protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
		if (isAutoUi(getActivity())) xfLayoutRows(widthMeasureSpec);
		super.onMeasure(widthMeasureSpec, heightMeasureSpec);
	}

	@Override
	protected void onLayout(boolean changed, int l, int t, int r, int b) {
		super.onLayout(changed, l, t, r, b);
		if (isAutoUi(getActivity())) xfFitTransport();
	}

	// ---- xFermaTube: siaura juosta – ⏮⏪⏯⏩⏭ savo eilėje (žr. XfControlRows) ----
	private static final int[] XF_TILE_ROW = {R.id.show_hide_bars, R.id.xf_tools_left,
			R.id.xf_tools_right, R.id.control_menu_button};
	private static final int[] XF_TILES = {R.id.show_hide_bars, R.id.xf_tool_chapters,
			R.id.xf_tool_cc, R.id.xf_tool_quality, R.id.xf_more_tile};
	private static final int[] XF_TRANSPORT = {R.id.control_prev, R.id.control_rw,
			R.id.control_play_pause, R.id.control_ff, R.id.control_next};
	private static final int[] XF_TOGGLED = {R.id.xf_tool_chapters, R.id.xf_tool_cc,
			R.id.xf_tool_quality, R.id.control_favorite};
	private int xfRows = me.aap.fermata.xf.XfControlRows.ONE_ROW;
	private int xfRowsWidth = -1;
	private int xfRowsMask = -1;
	private boolean xfCompactApplied;
	private boolean xfHeightPosted;

	/** Kiek ⏮⏪⏯⏩⏭ eilė paaukština juostą (0 – viena eilė). */
	private int xfRowShift() {
		return (xfRows == me.aap.fermata.xf.XfControlRows.ONE_ROW) ? 0 : xfTransportRowHeight();
	}

	/** ⏮⏪⏯⏩⏭ eilės aukštis: įprastas, bet ne mažiau nei 48 tikrų dp (automobilio reikalavimas). */
	private int xfTransportRowHeight() {
		return Math.max(getResources().getDimensionPixelSize(R.dimen.control_panel_transport_height),
				xfMinTouchPx());
	}

	/** 48 tikrų dp juostos pikseliais (juostos kontekstas XfCarScale gali turėti kitą tankį). */
	private int xfMinTouchPx() {
		return Math.round(48 * xfHostContext.getResources().getDisplayMetrics().density);
	}

	/** Režimas tik dvejoms eilėms: ⏮⏪⏯⏩⏭ pilno dydžio, nepriklausomai nuo pločio dalies. */
	boolean xfTransportOwnRow() {
		return xfRows != me.aap.fermata.xf.XfControlRows.ONE_ROW;
	}

	int xfTransportOwnRowHeight() {
		return xfTransportRowHeight();
	}

	/** Tik testams (XfTestHook): 0 – viena eilė, 1 – dvi, 2 – dvi su sutrauktomis plytelėmis. */
	public int xfControlRows() {
		return xfRows;
	}

	private int xfPanelHeight() {
		int h = getResources().getDimensionPixelSize(R.dimen.control_panel_height);
		if (xfChRow) h += getResources().getDimensionPixelSize(R.dimen.xf_chapter_row_height);
		return h + xfRowShift();
	}

	/**
	 * Matuojant (prieš ConstraintLayout): ar ⏮⏪⏯⏩⏭ telpa tarp plytelių natūralaus dydžio. Netelpa –
	 * jie keliami į savo eilę po laiko juosta, plytelės nusileidžia žemiau. Vaikų parametrai keičiami
	 * prieš super.onMeasure (ConstraintLayout tada perskaito hierarchiją tame pačiame matavime), o
	 * pačios juostos aukštis – per post (matuojant tėvo nebeperskaičiuotų).
	 */
	private void xfLayoutRows(int widthMeasureSpec) {
		int w = MeasureSpec.getSize(widthMeasureSpec);
		if ((MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) && (w > 0)) {
			int mask = 0;
			for (int i = 0; i < XF_TOGGLED.length; i++) {
				View v = findViewById(XF_TOGGLED[i]);
				if ((v != null) && (v.getVisibility() != GONE)) mask |= 1 << i;
			}
			if ((w != xfRowsWidth) || (mask != xfRowsMask)) {
				xfRowsWidth = w;
				xfRowsMask = mask;
				int def = getResources().getDimensionPixelSize(R.dimen.control_panel_transport_height);
				// Vienoje eilėje mygtukas gali būti kiek siauresnis (kaip iki šiol), bet ne < 48 dp
				int minSlot = Math.max(Math.round(def * 7F / 8F), xfMinTouchPx());
				int rows = me.aap.fermata.xf.XfControlRows.decide(w, xfTilesWidth(false), xfTilesWidth(true),
						toIntPx(getContext(), 8), minSlot, XF_TRANSPORT.length, xfRows,
						toIntPx(getContext(), 24));
				if (rows != xfRows) {
					me.aap.fermata.xf.XfLog.i("xfCar", "player bar rows " + xfRows + " -> " + rows + ", width " + w);
					boolean wasOne = !xfTransportOwnRow();
					xfRows = rows;
					if (!xfTransportOwnRow()) {
						// Atgal į vieną eilę: gairės ir mygtukų dydis – kaip anksčiau (xfFitTransport, reflow)
						xfSetGuide(R.id.control_panel_transport_start, 0.25F);
						xfSetGuide(R.id.control_panel_transport_end, 0.75F);
						xfRestoreFocusOrder();
						ControlPanelSeekView seek = findViewById(R.id.seek_bar);
						if (seek != null) post(seek::reflowTransportGeometry);
					} else if (wasOne) {
						ControlPanelSeekView seek = findViewById(R.id.seek_bar);
						if (seek != null) post(seek::reflowTransportGeometry);
					}
				}
			}
		}
		xfApplyRows(xfRowsWidth);
	}

	/** Pritaiko režimą (kartojama kiekvieną matavimą: ConstraintSet.applyTo grąžina XML paraštes). */
	private void xfApplyRows(int w) {
		boolean own = xfTransportOwnRow();
		int shift = xfRowShift();
		int tileTop = getResources().getDimensionPixelSize(R.dimen.xf_tile_top) + shift;
		for (int id : XF_TILE_ROW) {
			View v = findViewById(id);
			if ((v != null) && (v.getLayoutParams() instanceof MarginLayoutParams lp) && (lp.topMargin != tileTop)) {
				lp.topMargin = tileTop;
				v.setLayoutParams(lp);
			}
		}
		boolean compact = (xfRows == me.aap.fermata.xf.XfControlRows.TWO_ROWS_COMPACT);
		if (compact != xfCompactApplied) {
			xfCompactApplied = compact;
			int pad = toIntPx(getContext(), compact ? 4 : 8);
			int min = compact ? xfMinTouchPx() : getResources().getDimensionPixelSize(R.dimen.xf_tile_min_width);
			for (int id : XF_TILES) {
				View v = findViewById(id);
				if (v == null) continue;
				v.setMinimumWidth(min);
				v.setPadding(pad, v.getPaddingTop(), pad, v.getPaddingBottom());
			}
		}
		if (own) {
			int h = xfTransportRowHeight();
			int top = getResources().getDimensionPixelSize(R.dimen.control_panel_seek_touch_height);
			for (int id : XF_TRANSPORT) {
				View v = findViewById(id);
				if ((v != null) && (v.getLayoutParams() instanceof MarginLayoutParams lp) &&
						((lp.height != h) || (lp.topMargin != top))) {
					lp.height = h;
					lp.topMargin = top;
					v.setLayoutParams(lp);
				}
			}
			if (w > 0) {
				// Visas plotis, kraštuose – tiek pat kaip plytelių (12 dp)
				float m = Math.min(0.2F, toIntPx(getContext(), 12) / (float) w);
				xfSetGuide(R.id.control_panel_transport_start, m);
				xfSetGuide(R.id.control_panel_transport_end, 1F - m);
			}
			xfTwoRowFocusOrder();
		}
		ViewGroup.LayoutParams lp = getLayoutParams();
		if ((lp != null) && (lp.height != xfPanelHeight()) && !xfHeightPosted) {
			xfHeightPosted = true;
			post(() -> {
				xfHeightPosted = false;
				ViewGroup.LayoutParams p = getLayoutParams();
				int want = xfPanelHeight();
				if ((p != null) && (p.height != want)) {
					p.height = want;
					setLayoutParams(p);
				}
			});
		}
	}

	/** Visų plytelių (Atgal, Skyriai | CC, Kokybė, ★, Daugiau) plotis su paraštėmis. */
	private int xfTilesWidth(boolean compact) {
		int sum = 0;
		for (int id : XF_TILE_ROW) sum += xfRowWidth(findViewById(id), compact);
		return sum;
	}

	private int xfRowWidth(@Nullable View v, boolean compact) {
		if ((v == null) || (v.getVisibility() == GONE)) return 0;
		int m = 0;
		if (v.getLayoutParams() instanceof MarginLayoutParams lp)
			m = lp.getMarginStart() + lp.getMarginEnd();
		int id = v.getId();
		for (int t : XF_TILES) {
			if ((t == id) && (v instanceof ViewGroup g)) return m + xfTileWidth(g, compact);
		}
		if ((v instanceof android.widget.LinearLayout l) &&
				(l.getOrientation() == android.widget.LinearLayout.HORIZONTAL)) {
			int s = 0;
			for (int i = 0, n = l.getChildCount(); i < n; i++) s += xfRowWidth(l.getChildAt(i), compact);
			return m + s;
		}
		return m + xfNaturalWidth(v);
	}

	/** Plytelė: plačiausias vaikas (ikona ar užrašas) + paraštės, ne mažiau nei minimalus plotis. */
	private int xfTileWidth(ViewGroup t, boolean compact) {
		int content = 0;
		for (int i = 0, n = t.getChildCount(); i < n; i++) {
			View c = t.getChildAt(i);
			if (c.getVisibility() == GONE) continue;
			int m = 0;
			if (c.getLayoutParams() instanceof MarginLayoutParams lp)
				m = lp.getMarginStart() + lp.getMarginEnd();
			content = Math.max(content, m + xfNaturalWidth(c));
		}
		int pad = toIntPx(getContext(), compact ? 4 : 8);
		int min = compact ? xfMinTouchPx() : getResources().getDimensionPixelSize(R.dimen.xf_tile_min_width);
		return Math.max(min, content + 2 * pad);
	}

	private static int xfNaturalWidth(View v) {
		ViewGroup.LayoutParams lp = v.getLayoutParams();
		if ((lp != null) && (lp.width > 0)) return lp.width;
		int spec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
		v.measure(spec, spec);
		return v.getMeasuredWidth();
	}

	/**
	 * Dvi eilės – rotary eina ratu: ⏮ ⏪ ⏯ ⏩ ⏭ → Atgal [Skyriai CC Kokybė ★] Daugiau → ⏮.
	 * Aukštyn / žemyn – tarp eilių (pagal vietą).
	 */
	private void xfTwoRowFocusOrder() {
		xfFocus(R.id.control_next, R.id.show_hide_bars);
		xfFocus(R.id.control_menu_button, R.id.control_prev);
	}

	/** Viena eilė – kaip ControlPanelSeekView.applyConstraints. */
	private void xfRestoreFocusOrder() {
		View seek = findViewById(R.id.seek_bar);
		boolean seekOn = (seek == null) || seek.isEnabled();
		View prev = findViewById(R.id.control_prev);
		View next = findViewById(R.id.control_next);
		View back = findViewById(R.id.show_hide_bars);
		View menu = findViewById(R.id.control_menu_button);
		prev.setNextFocusLeftId(seekOn ? R.id.control_next : R.id.show_hide_bars);
		next.setNextFocusRightId(R.id.control_prev);
		next.setNextFocusForwardId(NO_ID);
		back.setNextFocusLeftId(R.id.control_menu_button);
		menu.setNextFocusRightId(R.id.show_hide_bars);
		menu.setNextFocusForwardId(NO_ID);
	}

	/** a → b (dešinėn / pirmyn), b → a (kairėn). */
	private void xfFocus(@IdRes int a, @IdRes int b) {
		View va = findViewById(a);
		View vb = findViewById(b);
		if ((va == null) || (vb == null)) return;
		va.setNextFocusRightId(b);
		va.setNextFocusForwardId(b);
		vb.setNextFocusLeftId(a);
	}

	/**
	 * xFermaTube: ⏮ ⏪ ⏯ ⏩ ⏭ stovi tarp 25 % ir 75 % pločio. Padidinus juostą (XfCarScale) ar siaurame
	 * ekrane šoninės plytelės į tą tarpą įlįsdavo (CC ant ⏭) – tada grupė siaurinama, centre.
	 * Kai ir taip netelpa – ⏮⏪⏯⏩⏭ savo eilėje (xfLayoutRows), gairės jau nustatytos.
	 */
	private void xfFitTransport() {
		if (xfTransportOwnRow()) return;
		int w = getWidth();
		if (w <= 0) return;
		int gap = toIntPx(getContext(), 8);
		int leftEdge = 0, rightEdge = w;
		for (int id : new int[]{R.id.show_hide_bars, R.id.xf_tools_left}) {
			View v = findViewById(id);
			if ((v != null) && isVisible(v)) leftEdge = Math.max(leftEdge, v.getRight());
		}
		for (int id : new int[]{R.id.xf_tools_right, R.id.control_menu_button}) {
			View v = findViewById(id);
			if ((v != null) && isVisible(v)) rightEdge = Math.min(rightEdge, v.getLeft());
		}
		int inset = Math.max(leftEdge, w - rightEdge) + gap;
		float p = Math.max(0.25F, Math.min(0.4F, inset / (float) w));
		float start = p, end = 1F - p;
		// Padidinus juostą simetriškai nebetelpa (dešinėje plytelių daugiau): grupė užima visą
		// laisvą tarpą tarp plytelių, kitaip ⏮⏪⏯⏩⏭ didinant juostą net susitraukdavo
		int def = getResources().getDimensionPixelSize(R.dimen.control_panel_transport_height);
		if ((end - start) * w / 5F < def) {
			float s2 = (leftEdge + gap) / (float) w;
			float e2 = (rightEdge - gap) / (float) w;
			if (e2 - s2 > end - start) {
				start = s2;
				end = e2;
			}
		}
		boolean c = xfSetGuide(R.id.control_panel_transport_start, start);
		c |= xfSetGuide(R.id.control_panel_transport_end, end);
		if (c) {
			ControlPanelSeekView seek = findViewById(R.id.seek_bar);
			if (seek != null) post(seek::reflowTransportGeometry);
		}
	}

	private boolean xfSetGuide(@IdRes int id, float p) {
		View g = findViewById(id);
		if (!(g.getLayoutParams() instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams lp))
			return false;
		if (Math.abs(lp.guidePercent - p) < 0.002F) return false;
		lp.guidePercent = p;
		g.setLayoutParams(lp);
		return true;
	}

	private void setSize(float scale) {
		TextView seekTime = findViewById(R.id.seek_time);
		TextView seekTotal = findViewById(R.id.seek_total);
		float textSize = Math.min(getTextAppearanceSize(getContext(), textAppearance) * scale,
				toIntPx(getContext(), 14));
		int edgeActionSize = getResources().getDimensionPixelSize(
				R.dimen.control_panel_edge_action_size);
		int edgeActionPadding = getResources().getDimensionPixelSize(
				R.dimen.control_panel_edge_action_padding);
		int buttonSize = getResources().getDimensionPixelSize(R.dimen.control_panel_transport_height);
		ControlPanelSeekView seek = findViewById(R.id.seek_bar);
		MainActivityDelegate activity = getActivity();
		if (isAutoUi(activity)) {
			applyCarPlayerStyle(activity);
			seek.enlargeForCar();
			// xFermaTube: Atgal ir Daugiau – plytelės su užrašu, ikona mažesnė.
			edgeActionSize = toIntPx(getContext(), 32);
			edgeActionPadding = toIntPx(getContext(), 4);
		}
		setEdgeActionSize(R.id.show_hide_bars_icon, edgeActionSize, edgeActionPadding);
		setEdgeActionSize(R.id.control_menu_button_icon, edgeActionSize, edgeActionPadding);
		seTextAppearance(seekTime, textSize);
		seTextAppearance(seekTotal, textSize);
		setHeight(R.id.control_prev, buttonSize);
		setHeight(R.id.control_rw, buttonSize);
		setHeight(R.id.control_play_pause, buttonSize);
		setHeight(R.id.control_ff, buttonSize);
		setHeight(R.id.control_next, buttonSize);
		// + skyriaus eilutė ir ⏮⏪⏯⏩⏭ eilė siauroje juostoje (xfLayoutRows)
		getLayoutParams().height = xfPanelHeight();
	}

	private void seTextAppearance(TextView t, float size) {
		t.setTextAppearance(textAppearance);
		t.setTextSize(COMPLEX_UNIT_PX, size);
	}

	private void setSize(@IdRes int id, int size) {
		View v = findViewById(id);
		ViewGroup.LayoutParams lp = v.getLayoutParams();
		lp.width = lp.height = size;
		v.setLayoutParams(lp);
	}

	private void setEdgeActionSize(@IdRes int id, int size, int padding) {
		View v = findViewById(id);
		setSize(id, size);
		v.setPadding(padding, padding, padding, padding);
	}

	private void setHeight(@IdRes int id, int h) {
		View v = findViewById(id);
		ViewGroup.LayoutParams lp = v.getLayoutParams();
		lp.height = h;
		v.setLayoutParams(lp);
	}

	public boolean isActive() {
		return ((mask & MASK_VISIBLE) != 0) || isVideoModeActive(getActivity());
	}

	@Override
	public void setVisibility(int visibility) {
		MainActivityDelegate a = getActivity();

		if (visibility == VISIBLE) {
			mask |= MASK_VISIBLE;
			if (isVideoModeActive(a)) return;
			boolean showAudio = isAudioPanelSupported(a);
			presentationCoordinator.leaveVideo(showAudio);
			if (!showAudio) return;

			if (a.getPrefs().getHideBarsPref(a)) {
				a.setBarsHidden(true);
				setShowHideBarsIcon(a);
			}
		} else {
			mask &= ~MASK_VISIBLE;
			if (!presentationCoordinator.getState().videoMode()) {
				presentationCoordinator.leaveVideo(false);
				return;
			}
		}

		playbackTimerController.refresh(a);
	}

	public void enableVideoMode(@Nullable VideoView v) {
		MainActivityDelegate a = getActivity();

		View info = (v != null) ? v.getVideoInfoView() : null;
		if (info != null) info.setVisibility(GONE);
		presentationView.setVideoMode(true);
		updateXfTools();
		boolean split = a.getBody().isBothMode() && isSplitModeSupported(a);
		presentationCoordinator.enterVideo(presentationView.currentIdentity(a), split,
				a.getMediaServiceBinder().isPlaying());
	}

	private boolean isAudioPanelSupported(MainActivityDelegate a) {
		return PlaybackUiPolicy.shouldShowAudioPlayerBar(a);
	}

	/** Suppresses only the rendered panel while modal input owns the automotive surface. */
	public void onTextInputVisibilityChanged(boolean active) {
		if (textInputActive == active) return;
		textInputActive = active;
		updatePanelVisibility(presentationCoordinator.getState());
	}

	private boolean isSplitModeSupported(MainActivityDelegate a) {
		MediaEngine engine = a.getMediaServiceBinder().getCurrentEngine();
		return (engine != null) && engine.isSplitModeSupported();
	}

	public void disableVideoMode() {
		MainActivityDelegate a = getActivity();
		preparationControlsVisible = false;
		boolean showAudio = ((mask & MASK_VISIBLE) != 0) && isAudioPanelSupported(a);
		presentationCoordinator.leaveVideo(showAudio);
		presentationView.setVideoMode(false);
	}

	@Override
	public boolean onInterceptTouchEvent(MotionEvent e) {
		if (isAutoBackTouch(e)) return true;

		MainActivityDelegate a = getActivity();
		presentationCoordinator.refreshTimeout(getTouchDelay());
		return a.interceptTouchEvent(e, me -> {
			gestureSource = this;
			gestureDetector.onTouchEvent(me);
			return super.onTouchEvent(me);
		});
	}

	@Override
	public boolean onTouchEvent(MotionEvent e) {
		if (handleAutoBackTouchEvent(e)) return true;
		return super.onTouchEvent(e);
	}

	// xFermata: YouTube-only versijoje viso ekrano video valdomas tik mygtukais. Bakstelėjimas rodo
	// arba slepia valdiklį, o braukimai nieko nedaro: automobilyje netikslus prisilietimas anksčiau
	// perjungdavo video, sukdavo laiką ar keisdavo garsą.
	private static final boolean XF_SIMPLE_TOUCH = me.aap.fermata.xf.XfConfig.YOUTUBE_ONLY;

	@Override
	public boolean onSwipeLeft(MotionEvent e1, MotionEvent e2) {
		if (XF_SIMPLE_TOUCH) return true;
		getActivity().getMediaServiceBinder().onPrevNextButtonClick(true);
		return true;
	}

	@Override
	public boolean onSwipeRight(MotionEvent e1, MotionEvent e2) {
		if (XF_SIMPLE_TOUCH) return true;
		getActivity().getMediaServiceBinder().onPrevNextButtonClick(false);
		return true;
	}

	@Override
	public boolean onSwipeUp(MotionEvent e1, MotionEvent e2) {
		if (XF_SIMPLE_TOUCH) return true;
		getActivity().getMediaServiceBinder().onPrevNextFolderClick(false);
		return true;
	}

	@Override
	public boolean onSwipeDown(MotionEvent e1, MotionEvent e2) {
		if (XF_SIMPLE_TOUCH) return true;
		getActivity().getMediaServiceBinder().onPrevNextFolderClick(true);
		return true;
	}

	@Override
	public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
		if (XF_SIMPLE_TOUCH) return true;
		boolean horizontal = Math.abs(distanceX) >= Math.abs(distanceY);
		long time = System.currentTimeMillis();
		long diff;

		if (horizontal) {
			diff = time - scrollStamp;
			if (diff < 100) return true;
			scrollStamp = time;
		} else {
			diff = time + scrollStamp;
			if (diff < 100) return true;
			scrollStamp = -time;
		}

		if (diff > 500) return true;

		if (horizontal) {
			FermataServiceUiBinder b = getActivity().getMediaServiceBinder();

			switch (e2.getPointerCount()) {
				case 1 -> b.onRwFfButtonClick(distanceX < 0);
				case 2 -> b.onRwFfButtonLongClick(distanceX < 0);
				default -> b.onPrevNextButtonLongClick(distanceX < 0);
			}

			onVideoSeek();
		} else if (e2.getPointerCount() == 2) {
			if (!getActivity().getPrefs().getChangeBrightnessPref()) return true;
			MainActivityDelegate a = getActivity();
			int br = a.getBrightness();
			br = (distanceY > 0) ? Math.min(255, br + 10) : Math.max(0, br - 10);
			a.setBrightness(br);
		} else {
			MediaEngine eng = getActivity().getMediaServiceBinder().getCurrentEngine();
			return (eng != null) && eng.adjustVolume((distanceY > 0) ? ADJUST_RAISE : ADJUST_LOWER);
		}

		return true;
	}

	@Override
	public boolean onDoubleTap(MotionEvent e) {
		if (!(gestureSource instanceof VideoView)) return false;
		MainActivityDelegate a = getActivity();
		if (!a.getPrefs().isGlassTheme(a.isCarActivity())) {
			a.getMediaServiceBinder().onPlayPauseButtonClick();
			return true;
		}
		if (!isVideoControlsVisible()) {
			return onTouch((VideoView) gestureSource);
		}
		if (System.currentTimeMillis() - lastControlsShowTimestamp < 400) {
			return true;
		}
		// xFermata: dvigubas bakstelėjimas irgi nestabdo video (pauzė – tik mygtuku).
		if (XF_SIMPLE_TOUCH) return true;
		a.getMediaServiceBinder().onPlayPauseButtonClick();
		return true;
	}

	@Override
	public boolean onSingleTapUp(MotionEvent e) {
		if (!(gestureSource instanceof VideoView)) return false;
		MainActivityDelegate a = getActivity();
		if (!a.getPrefs().isGlassTheme(a.isCarActivity())) {
			return false;
		}
		if (!isVideoControlsVisible()) {
			return onTouch((VideoView) gestureSource);
		}
		return false;
	}

	@Override
	public boolean onSingleTapConfirmed(MotionEvent e) {
		if (!(gestureSource instanceof VideoView)) return false;
		MainActivityDelegate a = getActivity();
		if (!a.getPrefs().isGlassTheme(a.isCarActivity())) {
			return onTouch((VideoView) gestureSource);
		}
		if (System.currentTimeMillis() - lastControlsShowTimestamp < 500) {
			return true;
		}
		if (isVideoControlsVisible()) {
			// xFermata: bakstelėjimas, kai valdiklis matomas, jį paslepia (pauzė – tik mygtuku).
			if (XF_SIMPLE_TOUCH) return onTouch((VideoView) gestureSource);
			a.getMediaServiceBinder().onPlayPauseButtonClick();
			return true;
		}
		return onTouch((VideoView) gestureSource);
	}

	public long getLastControlsShowTimestamp() {
		return lastControlsShowTimestamp;
	}

	public boolean onTouch(@Nullable VideoView video) {
		MainActivityDelegate a = getActivity();
		View info = (video != null) ? video.getVideoInfoView() : null;
		if (info != null) info.setVisibility(GONE);

		if (VideoPresentationController.enterFullscreenFromSplit(a)) return true;

		int delay = getTouchDelay();
		if (delay == 0) return false;

		lastControlsShowTimestamp = System.currentTimeMillis();
		presentationCoordinator.toggleControls(delay, a.getMediaServiceBinder().isPlaying());
		return true;
	}

	public void onVideoViewTouch(VideoView view, MotionEvent e) {
		gestureSource = view;
		gestureDetector.onTouchEvent(e);
	}

	public void onVideoSeek() {
		MainActivityDelegate a = getActivity();
		VideoView vv = a.getMediaServiceBinder().getMediaSessionCallback().getVideoView();

		if (vv == null) {
			if (gestureSource instanceof VideoView) vv = (VideoView) gestureSource;
			else return;
		}

		View info = vv.getVideoInfoView();
		if (info != null) info.setVisibility(GONE);
		int delay = getSeekDelay();
		presentationView.updateVideoTitle(a);
		clearFocus();
		presentationCoordinator.showSeekControls(delay, a.getMediaServiceBinder().isPlaying());
	}

	public boolean isVideoSeekMode() {
		return presentationCoordinator.getState().seekMode();
	}

	public boolean isVideoControlsVisible() {
		return isVideoModeActive(getActivity()) && (getVisibility() == VISIBLE);
	}

	@Override
	public void onActivityEvent(MainActivityDelegate a, long e) {
		if (handleActivityDestroyEvent(a, e)) {
			presentationCoordinator.cancel();
			presentationView.release();
			a.getMediaServiceBinder().removeBroadcastListener(this);
			a.getMediaServiceBinder().unbind();
			a.getPrefs().removeBroadcastListener(this);
		} else if ((e == FRAGMENT_CHANGED) && !isVideoModeActive(a)) {
			boolean showAudio = ((mask & MASK_VISIBLE) != 0) && isAudioPanelSupported(a);
			presentationCoordinator.leaveVideo(showAudio);
		}
	}

	@Override
	public void onPlayableChanged(PlayableItem oldItem, PlayableItem newItem) {
		favoriteController.refresh();
		updateXfTools();
		xfSetChapters(null, null);
		xfLoadChapters();
	}

	@Override
	public void onPlaybackStateChanged(PlaybackStateCompat state) {
		favoriteController.refresh();
		updateXfTools();
		MainActivityDelegate activity = getActivity();
		presentationView.updateVideoTitle(activity);
		if (presentationCoordinator.getState().videoMode() &&
				!preparationControlsVisible) {
			presentationCoordinator.playingChanged(
					activity.getMediaServiceBinder().isPlaying(), getTouchDelay());
		}
	}

	@Override
	public void onPlaybackMetadataChanged(PlaybackSnapshot snapshot) {
		presentationView.updateVideoTitle(getActivity());
		updatePreparationControls(snapshot);
	}

	private void updatePreparationControls(PlaybackSnapshot snapshot) {
		if (!isVideoModeActive(getActivity())) return;
		boolean preparing = snapshot.getPreparationStatus().length() != 0;
		if (preparing == preparationControlsVisible) return;
		preparationControlsVisible = preparing;
		MainActivityDelegate activity = getActivity();
		if (preparing) presentationCoordinator.showControlsPersistent();
		else presentationCoordinator.showControls(getTouchDelay(),
				activity.getMediaServiceBinder().isPlaying());
	}

	@Override
	public void onPlaybackStopped() {
		favoriteController.refresh();
	}

	public void applyGlassStyling() {
		MainActivityDelegate a = getActivity();
		Context context = getContext();
		if (a.getPrefs().isGlassTheme(a.isCarActivity())) {
			boolean isNight = a.getPrefs().isGlassNightMode();
			me.aap.fermata.ui.glass.theme.GlassThemeColors gc =
					me.aap.fermata.ui.glass.theme.GlassThemeColors.get(context, isNight);
			setBackground(me.aap.fermata.ui.glass.theme.GlassDrawables.createGlassCardDrawable(context, 20f, isNight));
			me.aap.fermata.ui.glass.theme.GlassHardwareUtils.clipRound(this, me.aap.fermata.ui.glass.theme.GlassDimensions.dpToPx(context, 20f));
			View seek = findViewById(R.id.seek_bar);
			if (seek instanceof androidx.appcompat.widget.AppCompatSeekBar) {
				int cyan = gc.getActionText();
				((androidx.appcompat.widget.AppCompatSeekBar) seek).setProgressTintList(
						android.content.res.ColorStateList.valueOf(cyan));
				((androidx.appcompat.widget.AppCompatSeekBar) seek).setThumbTintList(
						android.content.res.ColorStateList.valueOf(isNight ? 0xFFFFFFFF : 0xFF15181A));
			}
			View play = findViewById(R.id.control_play_pause);
			if (play != null) {
				play.setBackground(me.aap.fermata.ui.glass.theme.GlassDrawables.createGlassPillDrawable(context, 999f, isNight));
				if (play instanceof android.widget.ImageView ivPlay) {
					ivPlay.setColorFilter(gc.getTextPrimary());
				}
			}
			styleControlPanelChildren(this, gc);
		} else if (BuildConfig.AUTO && a.isCarActivity()) {
			setBackgroundResource(R.drawable.aa_control_panel_bg);
		}
		applyCarPlayerStyle(a);
	}

	private static void styleControlPanelChildren(ViewGroup parent, me.aap.fermata.ui.glass.theme.GlassThemeColors gc) {
		for (int i = 0, count = parent.getChildCount(); i < count; i++) {
			View child = parent.getChildAt(i);
			if (child instanceof android.widget.TextView tv) {
				tv.setTextColor(gc.getTextSecondary());
			} else if (child instanceof android.widget.ImageView iv && iv.getId() != R.id.control_play_pause) {
				iv.setColorFilter(gc.getTextPrimary());
			} else if (child instanceof ViewGroup vg) {
				styleControlPanelChildren(vg, gc);
			}
		}
	}

	@Override
	public void onPreferenceChanged(PreferenceStore store, List<Pref<?>> prefs) {
		MainActivityDelegate a = getActivity();

		if (MainActivityPrefs.hasThemePref(a, prefs)) {
			applyGlassStyling();
		}

		if (MainActivityPrefs.hasControlPanelSizePref(a, prefs)) {
			setSize(a.getPrefs().getControlPanelSizePref(a));
		} else if (((mask & MASK_VISIBLE) != 0) && !isVideoModeActive(a) &&
				MainActivityPrefs.hasHideBarsPref(a, prefs)) {
			if (a.getPrefs().getHideBarsPref(a)) a.setBarsHidden(getVisibility() == VISIBLE);
			else if (a.isBarsHidden()) a.setBarsHidden(false);
			setShowHideBarsIcon(a);
		}
	}

	public View focusSearch() {
		View v = findViewById(R.id.seek_bar);
		return isVisible(v) ? v : findViewById(R.id.control_play_pause);
	}

	@Override
	public View focusSearch(View focused, int direction) {
		if (focused == null) return super.focusSearch(null, direction);

		if (direction == FOCUS_UP) {
			if (isLine1(focused)) {
				MainActivityDelegate a = getActivity();
				if (a.isVideoMode()) return a.getBody().getVideoView();
				View v = MediaItemListView.focusSearchLast(getContext(), focused);
				if (v != null) return v;
			} else {
				if (!isVisible(findViewById(R.id.seek_bar))) return findViewById(R.id.control_menu_button);
			}
		}

		return super.focusSearch(focused, direction);
	}

	private boolean isLine1(View v) {
		int id = v.getId();
		if (id == R.id.seek_bar) return true;
		// xFermaTube: dviejose eilėse Atgal ir Daugiau – apatinėje eilėje, aukštyn – į ⏮⏪⏯⏩⏭
		if (xfTransportOwnRow()) return false;
		return id == R.id.show_hide_bars || id == R.id.control_menu_button;
	}

	private void backOrShowHideBars(View v) {
		MainActivityDelegate a = getActivity();
		if (isAutoUi(a)) performAutoPlayerBack(a);
	}

	private boolean backOrShowHideBarsTouch(View v, MotionEvent e) {
		MainActivityDelegate a = getActivity();
		if (!isAutoUi(a)) return false;

		switch (e.getActionMasked()) {
			case MotionEvent.ACTION_DOWN -> {
				v.setPressed(true);
				return true;
			}
			case MotionEvent.ACTION_UP -> {
				v.setPressed(false);
				performAutoPlayerBack(a);
				return true;
			}
			case MotionEvent.ACTION_CANCEL -> {
				v.setPressed(false);
				return true;
			}
			default -> {
				return true;
			}
		}
	}

	private boolean handleAutoBackTouchEvent(MotionEvent e) {
		if (!isAutoBackTouch(e) && (e.getActionMasked() != MotionEvent.ACTION_CANCEL)) return false;

		View back = findViewById(R.id.show_hide_bars);
		switch (e.getActionMasked()) {
			case MotionEvent.ACTION_DOWN -> {
				back.setPressed(true);
				return true;
			}
			case MotionEvent.ACTION_UP -> {
				back.setPressed(false);
				performAutoPlayerBack(getActivity());
				return true;
			}
			case MotionEvent.ACTION_CANCEL -> {
				back.setPressed(false);
				return true;
			}
			default -> {
				return true;
			}
		}
	}

	private boolean isAutoBackTouch(MotionEvent e) {
		MainActivityDelegate a = getActivity();
		if (!isAutoUi(a)) return false;

		View back = findViewById(R.id.show_hide_bars);
		if (!isVisible(back)) return false;

		int slop = toIntPx(getContext(), 12);
		int edgeTouch = toIntPx(getContext(), 72);
		int left = Math.max(0, back.getLeft() - slop);
		int right = back.getRight() + slop;
		// xFermaTube: šalia Atgal stovi Skyrių plytelė – jos paspaudimas neturi tapti „Atgal“.
		View tools = findViewById(R.id.xf_tools_left);
		View chapters = findViewById(R.id.xf_tool_chapters);
		if (isVisible(tools) && isVisible(chapters)) right = Math.min(right, tools.getLeft());
		int top = Math.max(0, back.getTop() - slop);
		int bottom = Math.min(getHeight(), back.getBottom() + slop);

		if (tools != null) {
			// xFermaTube H juosta: Atgal visada kairėje – zona tik iki kairiojo krašto, kitaip esant
			// navigacijai dešinėje visa mygtukų eilė taptų „Atgal“
			left = Math.min(left, 0);
		} else if (a.getNavBar().isRight()) {
			left = Math.min(left, getWidth() - edgeTouch);
			right = Math.max(right, getWidth());
		} else {
			left = Math.min(left, 0);
			right = Math.max(right, edgeTouch);
		}

		float x = e.getX();
		float y = e.getY();
		return (x >= left) && (x <= right) && (y >= top) && (y <= bottom);
	}

	private void performAutoPlayerBack(MainActivityDelegate a) {
		presentationCoordinator.showControlsPersistent();
		a.onPlayerBackPressed();
	}

	private void applyPresentation(State state) {
		MainActivityDelegate a = getActivity();
		updatePanelVisibility(state);
		a.setBarsHidden(state.barsHidden());
		if (a.getPrefs().getSysBarsOnVideoTouchPref()) a.setFullScreen(state.barsHidden());
		if (!state.barsHidden()) presentationView.updateVideoTitle(a);
		setShowHideBarsIcon(a);
		playbackTimerController.refresh(a);
	}

	private void updatePanelVisibility(State state) {
		boolean visible = PlaybackUiPolicy.shouldRenderPlayerBar(
				state.controlsVisible(), textInputActive);
		setPanelVisibility(visible ? VISIBLE : GONE);
	}

	public void showMenu() {
		if (isActive()) showMenu(this);
	}

	private void showMenu(View v) {
		MainActivityDelegate a = getActivity();
		MediaEngine eng = a.getMediaServiceBinder().getCurrentEngine();
		PlayableItem i = (eng == null) ? null : eng.getSource();
		if (i == null) return;
		xfStyleMenu(a, getContext().getString(R.string.xf_tool_more));
		new MenuHandler(getMenu(a), i, eng).show();
	}

	private OverlayMenu getMenu(MainActivityDelegate a) {
		return a.findViewById(R.id.control_menu);
	}

	private void setShowHideBarsIcon(MainActivityDelegate a) {
		a.post(() -> {
			if (!isAutoUi(a)) {
				showHideBars.setVisibility(GONE);
				return;
			}
			showHideBars.setVisibility(VISIBLE);
			showHideBars.setImageResource(me.aap.utils.R.drawable.back);
		});
	}

	private static boolean isAutoUi(MainActivityDelegate a) {
		return a.getRuntimeHostMode().usesAutomotivePresentation();
	}

	private boolean isVideoModeActive(MainActivityDelegate activity) {
		return presentationCoordinator.getState().videoMode();
	}

	/** xFermaTube: automobilyje atidarytas grotuvo meniu (Skyriai, Quality, More…). */
	private boolean xfMenuOpen(MainActivityDelegate a) {
		if ((a == null) || !isAutoUi(a)) return false;
		OverlayMenu m = getMenu(a);
		return (m instanceof View v) && (v.getVisibility() == VISIBLE);
	}

	private void setPanelVisibility(int visibility) {
		boolean show = (visibility == VISIBLE) && (getVisibility() != VISIBLE);
		// Juosta pasislėpė (pvz. bakstelėjimas į video) – meniu užsidaro kartu, nekabo vienas
		if ((visibility != VISIBLE) && (getVisibility() == VISIBLE)) {
			MainActivityDelegate a = getActivity();
			if (xfMenuOpen(a)) getMenu(a).hide();
		}
		super.setVisibility(visibility);
		// xFermaTube: kaskart parodžius juostą – skyriai (YouTube video gali pasikeisti tame pačiame puslapyje).
		if (show) xfLoadChapters();
		presentationView.onPanelVisibilityChanged(visibility);
	}

	private MainActivityDelegate getActivity() {
		return MainActivityDelegate.get(getContext());
	}

	@Override
	public boolean menuItemSelected(OverlayMenuItem item) {
		return true;
	}

	private void showTimerMenu(MainActivityDelegate activity) {
		// Antraštė iš naujo: kitaip liktų paskutinio atidaryto meniu (pvz. „Quality“)
		xfStyleMenu(activity, getContext().getString(R.string.timer));
		OverlayMenu menu = getMenu(activity);
		menu.show(builder -> new PlaybackTimerMenu(menu, activity,
				() -> playbackTimerController.refresh(activity)).build(builder));
	}

	private final class MenuHandler extends MediaItemMenuHandler {
		private final MediaEngine engine;

		public MenuHandler(OverlayMenu menu, Item item, MediaEngine engine) {
			super(menu, item);
			this.engine = engine;
		}

		@Override
		protected boolean addVideoMenu() {
			return !engine.hasVideoMenu();
		}

		@Override
		protected boolean addAudioMenu() {
			PlayableItem pi = engine.getSource();
			return (pi != null) && pi.isVideo() && ((engine.getAudioStreamInfo().size() > 1) ||
					getActivity().getMediaSessionCallback().getEngineManager().isVlcPlayerSupported());
		}

		@Override
		protected void buildAudioMenu(OverlayMenu.Builder b) {
			if (engine.getAudioStreamInfo().size() > 1) {
				b.addItem(R.id.select_audio_stream, R.string.select_audio_stream)
						.setSubmenu(this::buildAudioStreamMenu);
			}
			super.buildAudioMenu(b);
		}

		private void buildAudioStreamMenu(OverlayMenu.Builder b) {
			MediaEngine eng = getActivity().getMediaSessionCallback().getEngine();
			if (eng == null) return;
			AudioStreamInfo ai = eng.getCurrentAudioStreamInfo();
			List<AudioStreamInfo> streams = eng.getAudioStreamInfo();
			b.setSelectionHandler(this::audioStreamSelected);

			for (int i = 0; i < streams.size(); i++) {
				AudioStreamInfo s = streams.get(i);
				b.addItem(UiUtils.getArrayItemId(i), s.toString()).setData(s).setChecked(s.equals(ai));
			}
		}

		private boolean audioStreamSelected(OverlayMenuItem i) {
			MediaEngine eng = getActivity().getMediaSessionCallback().getEngine();
			if (eng != null) {
				AudioStreamInfo ai = i.getData();
				PlayableItem pi = (PlayableItem) getItem();

				if (ai.equals(eng.getCurrentAudioStreamInfo())) {
					pi.getPrefs().setAudioIdPref(null);
					eng.setCurrentAudioStream(null);
				} else {
					eng.setCurrentAudioStream(ai);
					pi.getPrefs().setAudioIdPref(ai.getId());
				}
			}
			return true;
		}

		@Override
		protected boolean addSubtitlesMenu() {
			return engine.isSubtitlesSupported() &&
					!(engine.getSource() instanceof ContentSubtitleSelectionItem);
		}

		@Override
		protected void buildSubtitlesMenu(OverlayMenu.Builder b) {
			b.addItem(R.id.select_subtitles, R.string.select_subtitles)
					.setFutureSubmenu(this::buildSubtitleStreamMenu);
			super.buildSubtitlesMenu(b);
		}

		private FutureSupplier<Void> buildSubtitleStreamMenu(OverlayMenu.Builder b) {
			b.setSelectionHandler(this::subtitleStreamSelected);
			OverlayMenuItem loading = b.addItem(View.generateViewId(), R.string.loading);
			if (loading instanceof View view) {
				view.setEnabled(false);
				view.setFocusable(false);
			}
			return engine.getSubtitleStreamInfo().main().map(streams -> {
				loading.setVisible(false);
				SubtitleStreamInfo si = engine.getCurrentSubtitleStreamInfo();
				for (int i = 0; i < streams.size(); i++) {
					SubtitleStreamInfo s = streams.get(i);
					b.addItem(UiUtils.getArrayItemId(i), s.toString()).setData(s).setChecked(s.equals(si));
				}
				return (Void) null;
			}).ifFail(error -> {
				String subtitles = getContext().getString(R.string.subtitles);
				loading.setTitle(getContext().getString(R.string.err_failed_to_download, subtitles));
				return (Void) null;
			});
		}

		private boolean subtitleStreamSelected(OverlayMenuItem i) {
			if (getActivity().getMediaSessionCallback().getEngine() != engine) return true;

			SubtitleStreamInfo si = i.getData();
			PlayableItem pi = (PlayableItem) getItem();

			if (si.equals(engine.getCurrentSubtitleStreamInfo())) {
				pi.getPrefs().setSubIdPref(null);
				engine.setCurrentSubtitleStream(null);
			} else {
				pi.getPrefs().setSubIdPref(si.getId());
				engine.setCurrentSubtitleStream(si);
			}

			return true;
		}

		@Override
		protected void buildPlayableMenu(MainActivityDelegate a, OverlayMenu.Builder b,
																		 PlayableItem pi,
																		 boolean initRepeat) {
			super.buildPlayableMenu(a, b, pi, false);

			BrowsableItemPrefs p = pi.getParent().getPrefs();
			MediaEngine eng = a.getMediaSessionCallback().getEngine();
			if (eng == null) return;

			boolean stream = (pi.isStream());
			eng.contributeToMenu(b);

			if (!stream && !pi.isExternal()) {
				if (pi.isRepeatItemEnabled() || p.getRepeatPref()) {
					b.addItem(R.id.repeat, R.drawable.repeat_filled, R.string.repeat).setSubmenu(s -> {
						buildRepeatMenu(s);
						s.addItem(R.id.repeat_disable_all, R.string.repeat_disable);
					});
				} else {
					b.addItem(R.id.repeat_enable, R.drawable.repeat, R.string.repeat)
							.setSubmenu(this::buildRepeatMenu);
				}

				if (p.getShufflePref()) {
					b.addItem(R.id.shuffle_disable, R.drawable.shuffle_filled, R.string.shuffle_disable);
				} else {
					b.addItem(R.id.shuffle_enable, R.drawable.shuffle, R.string.shuffle);
				}
			}

			if (!stream) {
				// Variklis gali nurodyti vietą (YouTube – Audio grupėje); nerado – sąrašo gale
				b.addItem(R.id.speed, R.drawable.speed, R.string.speed, eng.xfSpeedMenuAnchor(), true)
						.setSubmenu(s -> new PlaybackSpeedMenu(a).build(s, getItem()));
			}

			b.addItem(R.id.timer, R.drawable.timer, R.string.timer)
					.setSubmenu(s -> new PlaybackTimerMenu(ControlPanelView.this.getMenu(a), a,
							() -> playbackTimerController.refresh(a)).build(s));
			// xFermaTube: juostos dydis automobilyje – keičiasi iškart (žr. xfRebuild)
			if (BuildConfig.AUTO && a.isCarActivityNotMirror()) {
				b.addItem(R.id.xf_controls_size, R.drawable.xf_ic_fullscreen, R.string.xf_controls_size)
						.setSubmenu(s -> new XfControlsSizeMenu(a).build(s));
			}
			eng.contributeToMenuEnd(b);
		}

		private void buildRepeatMenu(OverlayMenu.Builder b) {
			b.setSelectionHandler(this);
			b.addItem(R.id.repeat_track, R.string.current_track);
			b.addItem(R.id.repeat_folder, R.string.current_folder);
		}

		@Override
		public boolean menuItemSelected(OverlayMenuItem i) {
			int id = i.getItemId();
			PlayableItem pi;
			MediaEngine eng;

			if (id == R.id.repeat_track || id == R.id.repeat_folder ||
					id == R.id.repeat_disable_all) {
				pi = (PlayableItem) getItem();
				pi.setRepeatItemEnabled(id == R.id.repeat_track);
				pi.getParent().getPrefs().setRepeatPref(id == R.id.repeat_folder);
				return true;
			} else if (id == R.id.shuffle_enable || id == R.id.shuffle_disable) {
				pi = (PlayableItem) getItem();
				pi.getParent().getPrefs().setShufflePref(id == R.id.shuffle_enable);
				return true;
			}

			return super.menuItemSelected(i);
		}
	}

	private int getTouchDelay() {
		int delay = (prefs == null) ? 8000 : prefs.getVideoControlTouchDelayPref() * 1000;
		return (delay == 0) ? 8000 : delay;
	}

	private int getSeekDelay() {
		return (prefs == null) ? 3000 : prefs.getVideoControlSeekDelayPref() * 1000;
	}

}
