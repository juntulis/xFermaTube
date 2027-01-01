package me.app.fermatax.auto.projui;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Layout;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.function.LongConsumer;

import me.aap.fermata.xf.XfContinueSource;
import me.aap.fermata.xf.XfContinueSource.Entry;
import me.aap.fermata.xf.XfNotifState;

/**
 * Below the dashboard's sky (docs/design/dashboard-v5.html, .dock): what plays, the unfinished videos and Library;
 * a message that just came takes the unfinished videos' place. Sizes in design px ({@link XfDashGeo}).
 */
@SuppressLint("ViewConstructor")
final class XfProjDock extends ViewGroup {
	/** In the 720 px picture. */
	static final float TOP = 546, HEIGHT = 152;
	private static final float GAP = 18, RADIUS = 28, PLAY = 114, PLAY_ICON = 54, PROGRESS = 7;
	private static final float VIDEO = 236, LIBRARY = 132, LIBRARY_NARROW = 126, MESSAGE = 490, MESSAGE_REPLY = 530, MESSAGE_NARROW = 430;
	private static final int VIDEOS = 2;
	private static final int CARD = 0xdb1e2734, PRESSED = 0x24ffffff, WHITE = 0xffffffff;
	private static final int[] NO_COLOUR = {0xfff5ab86, 0xff331407};
	private static final long TICK_MS = 1000;
	/** How long a message stands here unless it is read before. */
	private static final long MESSAGE_MS = 10 * 60_000L;

	/** The cards' widths, 0 = not there. */
	record Plan(float player, float picture, int videos, float message, float library) {
	}

	private final XfProjHost host;
	private final Runnable openLibrary;
	private final LongConsumer filmEnds;
	private final Runnable tick = this::tick, messageEnds = this::showMessage;

	private float s, avail;
	private boolean narrow, tiny;
	private Plan plan = plan(0, false, false, 0, 0);

	private FrameLayout player, message;
	private View library;
	private LinearLayout playerRow;
	private Art picture;
	private TextView title, left, avatar, sender, text;
	private ImageView play, reply;
	private GradientDrawable playShape;
	private XfProjContinueRow.Bar bar;
	private final Video[] videos = new Video[VIDEOS];
	@Nullable private ValueAnimator shaping;

	/** Something is loaded in the player (else {@link #first} waits), and it plays now. */
	private boolean live, playing, visible, drawnPlaying;
	@Nullable private Entry first;
	private List<Entry> rest = List.of();
	private int[] colours = NO_COLOUR;
	@Nullable private XfNotifState.Message shown;

	/** @param filmEnds told when the video that plays ends (wall clock ms), 0 = nothing plays or it doesn't say */
	XfProjDock(Context c, XfProjHost host, Runnable openLibrary, LongConsumer filmEnds) {
		super(c);
		this.host = host;
		this.openLibrary = openLibrary;
		this.filmEnds = filmEnds;
		setClipChildren(false);
	}

	/**
	 * An app beside us: no unfinished videos, a message takes Library's place too.
	 *
	 * @param avail   between the margins
	 * @param message the message's card, 0 = there is none
	 */
	static Plan plan(float avail, boolean narrow, boolean tiny, float message, int videos) {
		if (tiny) return new Plan(avail, 0, 0, 0, 0);
		if (narrow) {
			float beside = avail - GAP - MESSAGE_NARROW;
			if (message > 0 && beside >= 390) return new Plan(beside, 0, 0, MESSAGE_NARROW, 0);
			float w = avail - GAP - LIBRARY_NARROW;
			return new Plan(w, w >= 640 ? 226 : 0, 0, 0, LIBRARY_NARROW);
		}
		float w = avail - GAP - LIBRARY;
		int n = 0;
		if (message > 0) {
			w -= GAP + message;
		} else {
			n = Math.max(0, Math.min(Math.min(videos, VIDEOS), (int) Math.floor((w - 690) / (GAP + VIDEO))));
			w -= n * (GAP + VIDEO);
		}
		return new Plan(w, w >= 600 ? 270 : 0, n, message, LIBRARY);
	}

	void setFrame(XfDashGeo g) {
		boolean anew = player == null || g.s() != s;
		if (anew) {
			s = g.s();
			build();
		} else if (g.avail() == avail && g.narrow() == narrow && g.tiny() == tiny) {
			return;
		}
		avail = g.avail();
		narrow = g.narrow();
		tiny = g.tiny();
		if (anew) refresh();
		else arrange();
	}

	// ------------------------------------------------------------------ building

	/** The motion settings changed. */
	void rebuild() {
		if (player == null) return;
		build();
		refresh();
	}

	private int px(float design) {
		return Math.round(design * s);
	}

	private void build() {
		Context c = getContext();
		if (shaping != null) shaping.cancel();
		removeAllViews();

		player = card(this::openPlayer);
		playerRow = new LinearLayout(c);
		playerRow.setGravity(Gravity.CENTER_VERTICAL);
		playerRow.setPadding(0, 0, px(19), 0);
		player.addView(playerRow, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		picture = new Art(c, false, this::colour);
		playerRow.addView(picture, new LinearLayout.LayoutParams(px(270), LayoutParams.MATCH_PARENT));
		LinearLayout words = new LinearLayout(c);
		words.setOrientation(LinearLayout.VERTICAL);
		LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
		wp.setMargins(px(24), 0, px(24), 0);
		playerRow.addView(words, wp);
		title = label(32, 660, 94, 1.15f, WHITE, 2);
		title.setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED);
		words.addView(title);
		left = label(28, 640, 100, 1.3f, colours[0], 1);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
		lp.topMargin = px(5);
		words.addView(left, lp);
		play = new ImageView(c);
		playShape = new GradientDrawable();
		playShape.setCornerRadius(px(drawnPlaying ? 38 : PLAY / 2));
		play.setBackground(playShape);
		int inset = px((PLAY - PLAY_ICON) / 2);
		play.setPadding(inset, inset, inset, inset);
		play.setFocusable(true);
		play.setOnClickListener(v -> {
			if (live) host.togglePlay();
			else openPlayer();
		});
		feedback(play, px(38));
		playerRow.addView(play, new LinearLayout.LayoutParams(px(PLAY), px(PLAY)));
		bar = progress(player);

		for (int i = 0; i < VIDEOS; i++) videos[i] = new Video();

		message = card(this::openMessage);
		LinearLayout note = new LinearLayout(c);
		note.setGravity(Gravity.CENTER_VERTICAL);
		note.setPadding(px(22), 0, px(22), 0);
		message.addView(note, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		avatar = label(44, 700, 100, 1.2f, 0xff2b1d00, 1);
		avatar.setGravity(Gravity.CENTER);
		GradientDrawable face = new GradientDrawable();
		face.setColor(0xffffd166);
		face.setCornerRadius(px(30));
		avatar.setBackground(face);
		LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(px(88), px(88));
		ap.rightMargin = px(20);
		note.addView(avatar, ap);
		LinearLayout said = new LinearLayout(c);
		said.setOrientation(LinearLayout.VERTICAL);
		note.addView(said, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
		sender = label(32, 660, 100, 1.2f, WHITE, 1);
		said.addView(sender);
		text = label(28, 400, 100, 1.25f, 0xffe6ecf1, 2);
		said.addView(text);
		reply = new ImageView(c);
		reply.setImageDrawable(new XfProjDashboardViews.LineIcon(XfSkyIcons.REPLY, WHITE, 1.9f));
		reply.setContentDescription("Reply");
		reply.setFocusable(true);
		reply.setOnClickListener(v -> {
			if (shown != null) host.replyTo(shown);
		});
		int edge = px(11), around = px((PLAY - 42) / 2);
		GradientDrawable disc = new GradientDrawable();
		disc.setShape(GradientDrawable.OVAL);
		disc.setColor(0x1affffff);
		reply.setBackground(new InsetDrawable(disc, edge));
		// After the background: an InsetDrawable sets its insets as the view's padding.
		reply.setPadding(around, around, around, around);
		feedback(reply, px(PLAY / 2));
		reply.setForeground(new InsetDrawable(reply.getForeground(), edge));
		LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(px(PLAY), px(PLAY));
		rp.setMargins(px(6), 0, px(-12), 0);
		note.addView(reply, rp);

		FrameLayout lib = card(openLibrary);
		lib.setContentDescription("Apps");
		LinearLayout column = new LinearLayout(c);
		column.setOrientation(LinearLayout.VERTICAL);
		column.setGravity(Gravity.CENTER);
		lib.addView(column, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
		ImageView icon = new ImageView(c);
		icon.setImageDrawable(XfProjDashboard.apps());
		LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(px(46), px(46));
		ip.bottomMargin = px(8);
		column.addView(icon, ip);
		column.addView(label(26, 500, 100, 1.2f, WHITE, 1),
				new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
		((TextView) column.getChildAt(1)).setText("Apps");
		library = lib;
		paint();
	}

	private FrameLayout card(Runnable action) {
		FrameLayout card = new FrameLayout(getContext());
		GradientDrawable back = new GradientDrawable();
		back.setColor(CARD);
		back.setCornerRadius(px(RADIUS));
		card.setBackground(back);
		card.setClipToOutline(true);
		card.setFocusable(true);
		card.setOnClickListener(v -> action.run());
		feedback(card, px(RADIUS));
		addView(card);
		return card;
	}

	private XfProjContinueRow.Bar progress(FrameLayout card) {
		XfProjContinueRow.Bar b = new XfProjContinueRow.Bar(getContext());
		b.setRounded(false);
		card.addView(b, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(PROGRESS), Gravity.BOTTOM));
		return b;
	}

	private TextView label(float size, int weight, int width, float lineHeight, int colour, int lines) {
		TextView t = new TextView(getContext());
		t.setTypeface(XfFlex.face(getContext(), weight, width, Math.round(size)));
		t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * s);
		t.setIncludeFontPadding(false);
		t.setLineHeight(px(size * lineHeight));
		t.setTextColor(colour);
		if (lines == 1) t.setSingleLine();
		else t.setMaxLines(lines);
		t.setEllipsize(TextUtils.TruncateAt.END);
		return t;
	}

	/** How a touched card or button answers. radius: px. */
	static void feedback(View v, float radius) {
		GradientDrawable mask = new GradientDrawable();
		mask.setColor(WHITE);
		mask.setCornerRadius(radius);
		v.setForeground(new RippleDrawable(ColorStateList.valueOf(PRESSED), null, mask));
		XfMotion.press(v);
		XfFocusRing.setRadius(v, radius / v.getResources().getDisplayMetrics().density);
	}

	/** An unfinished video: its picture, the name on the shade at its foot. */
	private final class Video {
		final FrameLayout view;
		final Art art;
		final TextView name, time;
		final XfProjContinueRow.Bar progress;
		@Nullable Entry entry;

		Video() {
			Context c = getContext();
			view = card(() -> resume(entry));
			progress = progress(view);
			art = new Art(c, true, colours -> progress.setColors(0, colours[0]));
			view.addView(art, 0, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
			LinearLayout words = new LinearLayout(c);
			words.setOrientation(LinearLayout.VERTICAL);
			FrameLayout.LayoutParams wp = new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
			wp.setMargins(px(18), 0, px(14), px(17));
			view.addView(words, 1, wp);
			words.addView(name = label(26, 620, 92, 1.2f, WHITE, 1));
			words.addView(time = label(25, 400, 100, 1.25f, 0xffe2e8ee, 1));
		}

		void bind(@Nullable Entry e) {
			entry = e;
			if (e == null) {
				art.show(null);
				return;
			}
			String n = name(e), t = left(e);
			name.setText(n);
			time.setText(t);
			view.setContentDescription("Continue " + n + ", " + t);
			progress.setFraction(e.fraction);
			art.show(e.thumbUrl);
		}
	}

	// ------------------------------------------------------------------ layout

	@Override
	protected void onMeasure(int w, int h) {
		int high = px(HEIGHT);
		each((card, x, width) -> card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
				MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY)));
		setMeasuredDimension(MeasureSpec.getSize(w), high);
	}

	@Override
	protected void onLayout(boolean changed, int l, int t, int r, int b) {
		each((card, x, width) -> card.layout(x, 0, x + width, b - t));
	}

	private interface Place {
		void at(View card, int x, int width);
	}

	private void each(Place place) {
		if (player == null) return;
		float x = 0;
		x = put(place, player, x, plan.player);
		for (int i = 0; i < plan.videos; i++) x = put(place, videos[i].view, x, VIDEO);
		x = put(place, message, x, plan.message);
		put(place, library, x, plan.library);
	}

	private float put(Place place, View card, float x, float width) {
		if (width <= 0) return x;
		int from = px(x);
		place.at(card, from, px(x + width) - from);
		return x + width + GAP;
	}

	private static void show(View v, boolean on) {
		v.setVisibility(on ? VISIBLE : GONE);
	}

	/** Which cards are there, with what is known now. */
	private void arrange() {
		boolean pictured = picture.wanted();
		boolean answer = shown != null && shown.replyAction != null;
		plan = plan(avail, narrow, tiny, shown == null ? 0 : answer ? MESSAGE_REPLY : MESSAGE, rest.size());
		show(reply, answer);
		// Beside another app the words need its room.
		show(avatar, !(narrow && answer));
		for (int i = 0; i < VIDEOS; i++) {
			boolean on = i < plan.videos;
			show(videos[i].view, on);
			videos[i].bind(on ? rest.get(i) : null);
		}
		show(message, plan.message > 0);
		show(library, plan.library > 0);
		pictured &= plan.picture > 0;
		show(picture, pictured);
		if (pictured) picture.getLayoutParams().width = px(plan.picture);
		requestLayout();
	}

	// ------------------------------------------------------------------ what plays

	/** Everything again: what plays, the unfinished videos, the message. */
	void refresh() {
		if (player == null) return;
		String name = host.nowPlayingTitle();
		live = name != null && !name.isEmpty();
		playing = live && host.isPlaying();
		Entry now = null;
		List<Entry> others = new ArrayList<>();
		for (Entry e : recent()) {
			if (live ? e.title.equals(name) : now == null) {
				if (now == null) now = e;
			} else {
				others.add(e);
			}
		}
		first = now;
		rest = others;
		String pic = now != null && !now.thumbUrl.isEmpty() ? now.thumbUrl : live ? host.nowPlayingArt() : null;
		picture.show(pic);
		if (!picture.wanted()) colour(NO_COLOUR);
		title.setText(live ? name : now != null ? name(now) : "YouTube");
		if (playing != drawnPlaying) shape();
		play.setContentDescription(playing ? "Pause" : live || now != null ? "Play" : "Open YouTube");
		findMessage();
		arrange();
		paint();
		moved();
		tickLater();
	}

	private static List<Entry> recent() {
		XfContinueSource src = XfContinueSource.get();
		if (src == null) return List.of();
		try {
			return src.recent(VIDEOS + 2);
		} catch (RuntimeException unavailable) {
			return List.of();
		}
	}

	/** The play position moved on. */
	private void moved() {
		long to = -1;
		float part = 0;
		if (live) {
			long[] at = host.playbackPosition();
			if (at != null && at[1] > 0) {
				to = Math.max(0, at[1] - at[0]);
				part = at[0] / (float) at[1];
			}
		} else if (first != null) {
			part = first.fraction;
		}
		String t = to >= 0 ? left(to) : live ? (playing ? "Playing" : "Paused") : first != null ? left(first) : "Pick a video";
		if (!t.contentEquals(left.getText())) {
			left.setText(t);
			player.setContentDescription(title.getText() + ", " + t);
		}
		bar.setFraction(part);
		filmEnds.accept(playing && to > 0 ? System.currentTimeMillis() + to : 0);
	}

	private void tick() {
		moved();
		tickLater();
	}

	private void tickLater() {
		removeCallbacks(tick);
		if (visible && playing) postDelayed(tick, TICK_MS);
	}

	private static String name(Entry e) {
		return e.title.isEmpty() ? "YouTube video" : e.title;
	}

	private static String left(Entry e) {
		long all = XfProjContinueRow.durationOf(e);
		return all > 0 ? left(all - e.positionMs) : XfProjContinueRow.resumeLabel(e);
	}

	/** "7 min left", "1 h 5 min left". */
	static String left(long ms) {
		long min = Math.max(1, (ms + 59_999) / 60_000), h = min / 60;
		return (h == 0 ? min + " min" : min % 60 == 0 ? h + " h" : h + " h " + min % 60 + " min") + " left";
	}

	private void openPlayer() {
		if (live) host.showYoutube();
		else if (first != null) resume(first);
		else host.openYoutube();
	}

	private void resume(@Nullable Entry e) {
		XfContinueSource src = XfContinueSource.get();
		if (e == null || src == null) return;
		// Our side shows YouTube first (it may still need to come up), then the source opens the video.
		host.showYoutube();
		src.resume(e.id);
	}

	// ------------------------------------------------------------------ colours

	private void colour(int[] c) {
		if (c == colours) return;
		colours = c;
		paint();
	}

	private void paint() {
		playShape.setColor(colours[0]);
		play.setImageDrawable(new XfSkyIcons.Filled(playing ? XfSkyIcons.PAUSE : XfSkyIcons.PLAY, colours[1]));
		left.setTextColor(colours[0]);
		bar.setColors(0, colours[0]);
	}

	/** A square while it plays, round when it waits. */
	private void shape() {
		drawnPlaying = playing;
		float to = px(playing ? 38 : PLAY / 2);
		if (shaping != null) shaping.cancel();
		if (!visible || XfMotion.reduced(getContext())) {
			playShape.setCornerRadius(to);
			return;
		}
		GradientDrawable shape = playShape;
		shaping = ValueAnimator.ofFloat(px(playing ? PLAY / 2 : 38), to);
		shaping.setDuration(XfMotion.MEDIUM);
		shaping.setInterpolator(XfMotion.STANDARD);
		shaping.addUpdateListener(a -> shape.setCornerRadius((float) a.getAnimatedValue()));
		shaping.start();
	}

	/** {a light colour of the picture, a dark one to write on it with}. */
	static int[] colours(Bitmap picture) {
		int w = 16, h = 9;
		int[] px = new int[w * h];
		Bitmap small = Bitmap.createScaledBitmap(picture, w, h, true);
		small.getPixels(px, 0, w, 0, 0, w, h);
		float[] weight = new float[12], hue = new float[12], sat = new float[12], hsl = new float[3];
		for (int p : px) {
			ColorUtils.colorToHSL(p, hsl);
			float chroma = hsl[1] * (1 - Math.abs(2 * hsl[2] - 1));
			int bin = Math.min(11, (int) (hsl[0] / 30));
			weight[bin] += chroma;
			hue[bin] += chroma * hsl[0];
			sat[bin] += chroma * hsl[1];
		}
		int best = 0;
		for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
		// As good as grey.
		if (weight[best] < px.length * .03f) return NO_COLOUR;
		hsl[0] = hue[best] / weight[best];
		hsl[1] = Math.max(.5f, Math.min(.8f, sat[best] / weight[best]));
		hsl[2] = .7f;
		int light = ColorUtils.HSLToColor(hsl);
		while (ColorUtils.calculateLuminance(light) < .42 && hsl[2] < .94f) {
			hsl[2] += .02f;
			light = ColorUtils.HSLToColor(hsl);
		}
		return new int[]{light, ColorUtils.HSLToColor(new float[]{hsl[0], .65f, .10f})};
	}

	// ------------------------------------------------------------------ the message

	private void findMessage() {
		removeCallbacks(messageEnds);
		XfNotifState.Message found = null;
		long now = System.currentTimeMillis();
		for (XfNotifState.Message m : XfNotifState.get().unread()) {
			if (now - m.when >= MESSAGE_MS) break;
			found = m;
			break;
		}
		// Also the next one of the same conversation.
		boolean came = found != null && (shown == null || !shown.key.equals(found.key) || shown.when != found.when);
		shown = found;
		if (found == null) return;
		String from = found.title.trim();
		avatar.setText(from.isEmpty() ? "?" : new String(Character.toChars(Character.toUpperCase(from.codePointAt(0)))));
		sender.setText(from);
		show(sender, !from.isEmpty());
		text.setText(found.text.trim().replaceAll("\\s+", " "));
		message.setContentDescription("Message from " + from);
		postDelayed(messageEnds, Math.max(1000, found.when + MESSAGE_MS - now));
		if (!came || !visible) return;
		// It comes up from below: nothing else on the dashboard tells it came.
		message.setAlpha(0);
		message.setTranslationY(XfMotion.reduced(getContext()) ? 0 : px(56));
		message.animate().alpha(1).translationY(0).setDuration(XfMotion.dur(getContext(), XfMotion.LONG))
				.setInterpolator(XfMotion.EMPHASIZED_DECEL).start();
	}

	/** This message, which just came, is the one that stands here now. */
	boolean shows(XfNotifState.Message m) {
		if (player == null || plan(avail, narrow, tiny, MESSAGE_REPLY, 0).message <= 0) return false;
		List<XfNotifState.Message> unread = XfNotifState.get().unread();
		return !unread.isEmpty() && unread.get(0).key.equals(m.key) && System.currentTimeMillis() - m.when < MESSAGE_MS;
	}

	/** A message came, was read, or has stood here long enough. */
	void showMessage() {
		if (player == null) return;
		findMessage();
		arrange();
	}

	private void openMessage() {
		XfNotifState.Message m = shown;
		if (m != null) host.openMessage(m.pkg, m.contentIntent);
	}

	// ------------------------------------------------------------------ lifecycle

	@Override
	public void onVisibilityAggregated(boolean isVisible) {
		super.onVisibilityAggregated(isVisible);
		if (visible == isVisible) return;
		visible = isVisible;
		if (isVisible) refresh();
		else removeCallbacks(tick);
	}

	@Override
	protected void onDetachedFromWindow() {
		visible = false;
		removeCallbacks(tick);
		removeCallbacks(messageEnds);
		if (shaping != null) shaping.end();
		super.onDetachedFromWindow();
	}

	// ------------------------------------------------------------------ pictures

	private interface Colours {
		void are(int[] colours);
	}

	/** A video's picture, cropped to fill: fading out at its right, or (poster) with a shade over its foot. */
	@SuppressLint("AppCompatCustomView")
	private static final class Art extends ImageView {
		private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG), shade = new Paint();
		private final boolean poster;
		private final Colours colours;
		@Nullable private String url;
		@Nullable private Bitmap bitmap;
		@Nullable private Future<?> loading;

		Art(Context c, boolean poster, Colours colours) {
			super(c);
			this.poster = poster;
			this.colours = colours;
			colours.are(NO_COLOUR);
		}

		/** There is a picture to wait for. */
		boolean wanted() {
			return url != null;
		}

		void show(@Nullable String at) {
			if (at != null && !at.startsWith("https://")) at = null;
			if (at == null ? url == null : at.equals(url)) {
				// The same: tried again if it couldn't be had.
				if (at == null || bitmap != null || loading != null && !loading.isDone()) return;
			} else {
				cancel();
				bitmap = null;
				paint.setShader(null);
				url = at;
				invalidate();
			}
			loading = at == null ? null : XfProjContinueRow.Thumbs.load(at, this);
		}

		private void cancel() {
			if (loading != null) loading.cancel(true);
			loading = null;
			setTag(null);
		}

		@Override
		public void setImageBitmap(@Nullable Bitmap b) {
			bitmap = b;
			paint.setShader(null);
			if (b != null) colours.are(colours(b));
			invalidate();
		}

		@Override
		protected void onAttachedToWindow() {
			super.onAttachedToWindow();
			show(url);
		}

		@Override
		protected void onDetachedFromWindow() {
			cancel();
			super.onDetachedFromWindow();
		}

		@Override
		protected void onSizeChanged(int w, int h, int oldW, int oldH) {
			super.onSizeChanged(w, h, oldW, oldH);
			paint.setShader(null);
			shade.setShader(null);
		}

		@Override
		protected void onDraw(@NonNull Canvas canvas) {
			int w = getWidth(), h = getHeight();
			if (w == 0 || h == 0) return;
			float high = poster ? h * .76f : h;
			if (bitmap != null) {
				if (paint.getShader() == null) paint.setShader(shader(bitmap, w, high));
				canvas.drawRect(0, 0, w, high, paint);
			}
			if (!poster) return;
			if (shade.getShader() == null) shade.setShader(new LinearGradient(0, h * .14f, 0, h * .6f, 0x00121821, 0xf0121821, Shader.TileMode.CLAMP));
			canvas.drawRect(0, 0, w, h, shade);
		}

		private Shader shader(Bitmap b, float w, float h) {
			BitmapShader image = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
			float k = Math.max(w / b.getWidth(), h / b.getHeight());
			Matrix m = new Matrix();
			m.setScale(k, k);
			m.postTranslate((w - b.getWidth() * k) / 2, (h - b.getHeight() * k) / 2);
			image.setLocalMatrix(m);
			if (poster) return image;
			return new ComposeShader(image, new LinearGradient(0, 0, w, 0, new int[]{0xff000000, 0xff000000, 0},
					new float[]{0, .74f, 1}, Shader.TileMode.CLAMP), PorterDuff.Mode.DST_IN);
		}
	}
}
