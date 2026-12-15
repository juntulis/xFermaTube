package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.BORDER;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.FULL;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.GLASS;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.MUTED;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.ORANGE_SOFT;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.TEXT;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.WRAP;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.column;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.dotLabel;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.dp;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.eyebrow;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.gradient;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.pressable;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.shape;
import static me.app.fermatax.auto.projui.XfProjDashboardViews.text;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import me.aap.fermata.xf.XfContinueSource;
import me.aap.fermata.xf.XfContinueSource.Entry;

/**
 * xFermaTube Projection: the dashboard's "Continue watching" row (prototype idea 1,
 * docs/proto/dashboard-ideas.html): 2–3 glass cards of partly watched YouTube videos, each a 16:9
 * thumbnail with a play disc, the length and an orange progress strip, then the title and where it
 * resumes. On short screens (≤ 560 dp high) the cards turn into compact rows with a small thumbnail.
 * Gone when there is nothing to continue. A tap opens the video on our side at its saved position;
 * "See all" opens the YouTube history.
 */
public final class XfProjContinueRow extends LinearLayout {
	static final int MAX = 3;
	/** The prototype's .cwt placeholders t1–t3 (shown until, or instead of, the thumbnail). */
	private static final int[][] PLACEHOLDERS = {{0xff7c2d12, 0xffea580c}, {0xff134e4a, 0xff0e7490},
			{0xff3b0764, 0xffbe185d}};
	static final int PROGRESS = 0xffff6a3d;
	private final XfProjHost host;
	private final boolean compact;
	private final LinearLayout cards;
	private final List<Card> slots = new ArrayList<>(MAX);
	private final Runnable changed = this::refresh;
	private List<Entry> entries = List.of();
	private int shown = MAX;
	private final TextView label, all;
	private final View dot;
	/** The dashboard's palette (setNight): the night one until told. */
	private boolean night = true;

	public XfProjContinueRow(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		compact = c.getResources().getConfiguration().screenHeightDp <= 560;
		setOrientation(VERTICAL);

		// Header: the orange section label and "See all ›" (48 dp tall to tap; the row overlaps the slack).
		LinearLayout head = new LinearLayout(c);
		head.setGravity(Gravity.CENTER_VERTICAL);
		label = eyebrow(c, "Continue watching", ORANGE_SOFT);
		label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
		LinearLayout dotted = dotLabel(c, label, ORANGE_SOFT);
		dot = dotted.getChildAt(0);
		head.addView(dotted, new LayoutParams(0, WRAP, 1));
		all = text(c, "See all", 14, MUTED);
		all.setMinHeight(dp(c, 48));
		all.setPadding(dp(c, 12), 0, 0, 0);
		XfProjMiniPlayer.Glyph chevron = new XfProjMiniPlayer.Glyph(XfProjMiniPlayer.Glyph.CHEVRON, MUTED);
		int ch = dp(c, 16);
		chevron.setBounds(0, 0, ch, ch);
		all.setCompoundDrawables(null, null, chevron, null);
		all.setCompoundDrawablePadding(dp(c, 2));
		all.setContentDescription("See all watched videos");
		all.setFocusable(true);
		all.setOnClickListener(v -> host.openYoutubeHistory());
		pressable(all, 12);
		head.addView(all, WRAP, WRAP);
		addView(head, FULL, WRAP);

		cards = new LinearLayout(c);
		cards.setBaselineAligned(false);
		LayoutParams lp = new LayoutParams(FULL, WRAP);
		// 10 dp (8 compact) under an 18 dp label; the header is 48 dp for the "See all" target.
		lp.topMargin = dp(c, compact ? 8 - 15 : 10 - 15);
		addView(cards, lp);
		for (int i = 0; i < MAX; i++) {
			Card card = new Card(c, i);
			LayoutParams cp = new LayoutParams(0, WRAP, 1);
			if (i > 0) cp.leftMargin = dp(c, 10);
			cards.addView(card.view, cp);
			slots.add(card);
		}
		setVisibility(GONE);
	}

	/** Reloads the list from the source; GONE without one or when nothing is left to continue. */
	public void refresh() {
		XfContinueSource src = XfContinueSource.get();
		List<Entry> list;
		try {
			list = (src == null) ? List.of() : src.recent(MAX);
		} catch (RuntimeException unavailable) {
			list = List.of();
		}
		entries = list;
		bind();
	}

	private void bind() {
		int count = Math.min(entries.size(), shown);
		for (int i = 0; i < slots.size(); i++) {
			Card card = slots.get(i);
			if (i < count) {
				card.bind(entries.get(i));
				card.view.setVisibility(VISIBLE);
			} else {
				card.clear();
				// Slots stay the same width whatever the count: a lone card isn't stretched.
				card.view.setVisibility(i < shown ? INVISIBLE : GONE);
			}
		}
		setVisibility(count == 0 ? GONE : VISIBLE);
	}

	@Override
	protected void onMeasure(int w, int h) {
		// Narrow panes (the split's small side) get two cards.
		int slotsNow = MeasureSpec.getSize(w) < dp(getContext(), 560) ? 2 : MAX;
		if (slotsNow != shown) {
			shown = slotsNow;
			bind();
		}
		super.onMeasure(w, h);
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		XfContinueSource.addListener(changed);
		refresh();
	}

	@Override
	protected void onDetachedFromWindow() {
		XfContinueSource.removeListener(changed);
		for (Card card : slots) card.clear();
		super.onDetachedFromWindow();
	}

	private void open(Entry e) {
		XfContinueSource src = XfContinueSource.get();
		if (src == null) return;
		// Our side shows YouTube first (it may still need to come up), then the source opens the video.
		host.showYoutube();
		src.resume(e.id);
	}

	/** "Resume 12:34" or "Play from the start". */
	static String resumeLabel(Entry e) {
		return (e.positionMs < 5_000L) ? "Play from the start" : "Resume " + time(e.positionMs);
	}

	/** The video's length from the saved position and fraction, or -1 when unknown. */
	static long durationOf(Entry e) {
		if (e.fraction <= 0f || e.positionMs <= 0L) return -1L;
		return Math.round(e.positionMs / (double) e.fraction / 1000d) * 1000L;
	}

	/** m:ss, or h:mm:ss from an hour. */
	static String time(long ms) {
		long s = Math.max(0L, ms) / 1000L;
		long h = s / 3600L, m = (s / 60L) % 60L, sec = s % 60L;
		return (h > 0) ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) :
				String.format(Locale.ROOT, "%d:%02d", m, sec);
	}

	/** The dashboard's palette changed: by day dark text on almost white cards, at night the glass ones. */
	void setNight(boolean night) {
		if (night == this.night) return;
		this.night = night;
		Context c = getContext();
		int soft = night ? MUTED : XfProjDashboardViews.LIGHT_MUTED;
		int accent = night ? ORANGE_SOFT : XfProjDashboardViews.LIGHT_SYNC_LABEL;
		label.setTextColor(accent);
		if (dot != label && dot.getBackground() instanceof android.graphics.drawable.GradientDrawable) {
			((android.graphics.drawable.GradientDrawable) dot.getBackground()).setColor(accent);
		}
		all.setTextColor(soft);
		XfProjMiniPlayer.Glyph chevron = new XfProjMiniPlayer.Glyph(XfProjMiniPlayer.Glyph.CHEVRON, soft);
		int ch = dp(c, 16);
		chevron.setBounds(0, 0, ch, ch);
		all.setCompoundDrawables(null, null, chevron, null);
		for (Card card : slots) card.paint();
	}

	private final class Card {
		final LinearLayout view;
		final FrameLayout art;
		final ImageView thumb;
		final Bar bar;
		final TextView title, sub;
		@Nullable
		final TextView length;
		@Nullable
		Entry entry;
		@Nullable
		Future<?> loading;
		@Nullable
		String thumbUrl;

		/** The row's palette on this card. */
		void paint() {
			view.setBackground(shape(view.getContext(), night ? GLASS : XfProjDashboardViews.LIGHT_CARD, 16,
					night ? BORDER : XfProjDashboardViews.LIGHT_LINE));
			title.setTextColor(night ? TEXT : XfProjDashboardViews.LIGHT_TEXT);
			sub.setTextColor(night ? ORANGE_SOFT : XfProjDashboardViews.LIGHT_SYNC_LABEL);
		}

		Card(Context c, int index) {
			// .cwc: glass, 1 dp line, 16 dp corners; compact (.short): a row with a 92 dp thumbnail.
			view = new LinearLayout(c);
			view.setOrientation(compact ? HORIZONTAL : VERTICAL);
			if (compact) view.setGravity(Gravity.CENTER_VERTICAL);
			view.setBaselineAligned(false);
			view.setBackground(shape(c, night ? GLASS : XfProjDashboardViews.LIGHT_CARD, 16,
					night ? BORDER : XfProjDashboardViews.LIGHT_LINE));
			view.setClipToOutline(true);
			view.setFocusable(true);
			view.setMinimumHeight(dp(c, 48));
			pressable(view, 16);
			view.setOnClickListener(v -> {
				Entry e = entry;
				if (e != null) open(e);
			});

			art = new Ratio(c);
			int[] colors = PLACEHOLDERS[index % PLACEHOLDERS.length];
			art.setBackground(gradient(c, compact ? 10 : 0, colors));
			art.setClipToOutline(true);
			if (compact) {
				LayoutParams ap = new LayoutParams(dp(c, 92), WRAP);
				ap.setMargins(dp(c, 6), dp(c, 6), 0, dp(c, 6));
				view.addView(art, ap);
			} else {
				view.addView(art, FULL, WRAP);
			}
			thumb = new ImageView(c);
			thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
			art.addView(thumb, FULL, FULL);
			if (compact) {
				length = null;
			} else {
				// .pl: a 34 dp dark disc with a 16 dp play glyph.
				ImageView play = new ImageView(c);
				play.setImageDrawable(new XfProjMiniPlayer.Glyph(XfProjMiniPlayer.Glyph.PLAY, 0xffffffff));
				int pp = dp(c, 9);
				play.setPadding(pp, pp, pp, pp);
				play.setBackground(shape(c, 0x7307090d, 17, 0));
				int disc = dp(c, 34);
				art.addView(play, new FrameLayout.LayoutParams(disc, disc, Gravity.CENTER));
				// .dur: 11.5 sp bold on 70 % black, 6 dp from the right, 9 dp up (above the strip).
				length = text(c, "", 0, 0xffffffff);
				length.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
				length.setTypeface(Typeface.DEFAULT_BOLD);
				length.setFontFeatureSettings("tnum");
				length.setPadding(dp(c, 5), dp(c, 1), dp(c, 5), dp(c, 1));
				length.setBackground(shape(c, 0xb3000000, 5, 0));
				FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.END);
				lp.rightMargin = dp(c, 6);
				lp.bottomMargin = dp(c, 9);
				art.addView(length, lp);
			}
			// .pg: a 4 dp strip on the thumbnail's bottom edge, square ends.
			bar = new Bar(c);
			bar.setColors(0x40ffffff, PROGRESS);
			bar.setRounded(false);
			art.addView(bar, new FrameLayout.LayoutParams(FULL, dp(c, 4), Gravity.BOTTOM));

			// .cwm: 7/10/9 dp padding (6/8 compact), a 14.5 sp title and a 12.5 sp orange "Resume m:ss".
			LinearLayout info = column(c);
			if (compact) info.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
			else info.setPadding(dp(c, 10), dp(c, 7), dp(c, 10), dp(c, 9));
			view.addView(info, compact ? new LayoutParams(0, WRAP, 1) : new LayoutParams(FULL, WRAP));
			title = text(c, "", 0, night ? TEXT : XfProjDashboardViews.LIGHT_TEXT);
			title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
			title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
			title.setSingleLine();
			info.addView(title, FULL, WRAP);
			sub = text(c, "", 0, night ? ORANGE_SOFT : XfProjDashboardViews.LIGHT_SYNC_LABEL);
			sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
			sub.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
			sub.setFontFeatureSettings("tnum");
			sub.setSingleLine();
			LayoutParams sp = new LayoutParams(FULL, WRAP);
			sp.topMargin = dp(c, 1);
			info.addView(sub, sp);
		}

		void bind(Entry e) {
			entry = e;
			String name = e.title.isEmpty() ? "YouTube video" : e.title;
			title.setText(name);
			sub.setText(resumeLabel(e));
			view.setContentDescription("Continue watching " + name);
			// No position known: no strip (an empty one reads as 0 %).
			bar.setVisibility(e.fraction > 0f ? VISIBLE : GONE);
			bar.setFraction(e.fraction);
			if (length != null) {
				long dur = durationOf(e);
				length.setVisibility(dur > 0L ? VISIBLE : GONE);
				length.setText(dur > 0L ? time(dur) : "");
			}
			if (!e.thumbUrl.equals(thumbUrl)) {
				cancel();
				thumbUrl = e.thumbUrl;
				thumb.setImageDrawable(null);
				loading = Thumbs.load(e.thumbUrl, thumb);
			}
		}

		void clear() {
			cancel();
			entry = null;
			thumbUrl = null;
			thumb.setImageDrawable(null);
		}

		private void cancel() {
			Future<?> f = loading;
			loading = null;
			if (f != null) f.cancel(true);
		}
	}

	/** A 16:9 frame for the thumbnail. */
	private static final class Ratio extends FrameLayout {
		Ratio(Context c) {
			super(c);
		}

		@Override
		protected void onMeasure(int w, int h) {
			int width = MeasureSpec.getSize(w);
			super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY));
		}
	}

	/**
	 * A progress track, vertically centred in the view: a track colour, a fill and optionally the
	 * mini player's round knob at the fill's end (the view is then as tall as the knob).
	 */
	static final class Bar extends View {
		private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		private final RectF box = new RectF();
		private float fraction;
		private int track = 0x40ffffff, fill = PROGRESS;
		private boolean rounded = true;
		private float trackHeight, knob;

		Bar(Context c) {
			super(c);
		}

		void setColors(int track, int fill) {
			this.track = track;
			this.fill = fill;
			invalidate();
		}

		void setRounded(boolean rounded) {
			this.rounded = rounded;
			invalidate();
		}

		/** A thinner track than the view (px, 0 = the view's height) and a knob of this radius (px). */
		void setTrack(float heightPx, float knobRadiusPx) {
			trackHeight = heightPx;
			knob = knobRadiusPx;
			if (knob > 0f) setLayerType(LAYER_TYPE_SOFTWARE, null);
			invalidate();
		}

		void setFraction(float f) {
			float v = Float.isNaN(f) ? 0f : Math.max(0f, Math.min(1f, f));
			if (v == fraction) return;
			fraction = v;
			invalidate();
		}

		float fraction() {
			return fraction;
		}

		@Override
		protected void onDraw(@NonNull Canvas canvas) {
			float w = getWidth(), h = getHeight();
			float th = (trackHeight > 0f) ? Math.min(trackHeight, h) : h;
			float top = (h - th) / 2f, r = rounded ? th / 2f : 0f;
			// The knob's centre stays inside the view.
			float left = knob, right = w - knob, span = right - left;
			paint.clearShadowLayer();
			paint.setColor(track);
			box.set(left, top, right, top + th);
			canvas.drawRoundRect(box, r, r, paint);
			float end = left + span * fraction;
			if (fraction > 0f) {
				paint.setColor(fill);
				box.set(left, top, Math.max(left + (rounded ? th : 0f), end), top + th);
				canvas.drawRoundRect(box, r, r, paint);
			}
			if (knob > 0f) {
				paint.setColor(0xffffffff);
				paint.setShadowLayer(knob * .45f, 0f, knob * .3f, 0x66000000);
				canvas.drawCircle(end, h / 2f, knob * .8f, paint);
				paint.clearShadowLayer();
			}
		}
	}

	/**
	 * Thumbnails: fetched off the main thread over https only, no cookies or caches shared with the
	 * WebView, decoded down to card size and kept in a small in-memory LRU. The ImageView's tag says
	 * which URL it waits for, so a late result for a rebound card is dropped.
	 */
	static final class Thumbs {
		private static final int MAX_BYTES = 6 * 1024 * 1024, MAX_DOWNLOAD = 2 * 1024 * 1024, TARGET_W = 480;
		/** Decoded size cap (pixels), whatever the image's shape. */
		private static final long MAX_PIXELS = 480L * 480L;
		private static final LruCache<String, Bitmap> cache = new LruCache<>(MAX_BYTES) {
			@Override
			protected int sizeOf(String key, Bitmap value) {
				return value.getByteCount();
			}
		};
		private static final ExecutorService io = Executors.newFixedThreadPool(2, r -> {
			Thread t = new Thread(r, "xf-thumbs");
			t.setDaemon(true);
			return t;
		});
		private static final Handler main = new Handler(Looper.getMainLooper());

		private Thumbs() {
		}

		@Nullable
		static Future<?> load(@NonNull String url, @NonNull ImageView into) {
			into.setTag(url);
			Bitmap hit = cache.get(url);
			if (hit != null) {
				into.setImageBitmap(hit);
				return null;
			}
			if (!url.startsWith("https://")) return null;
			return io.submit(() -> {
				Bitmap bmp = fetch(url);
				if (bmp == null || Thread.currentThread().isInterrupted()) return;
				cache.put(url, bmp);
				main.post(() -> {
					if (url.equals(into.getTag()) && into.isAttachedToWindow()) into.setImageBitmap(bmp);
				});
			});
		}

		@Nullable
		private static Bitmap fetch(String url) {
			HttpURLConnection conn = null;
			try {
				conn = (HttpURLConnection) new URL(url).openConnection();
				conn.setConnectTimeout(8000);
				conn.setReadTimeout(8000);
				conn.setUseCaches(false);
				conn.setInstanceFollowRedirects(true);
				if (conn.getResponseCode() != 200) return null;
				byte[] data;
				try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
					byte[] buf = new byte[16 * 1024];
					int n;
					while ((n = in.read(buf)) > 0) {
						if (Thread.currentThread().isInterrupted()) return null;
						out.write(buf, 0, n);
						if (out.size() > MAX_DOWNLOAD) return null;
					}
					data = out.toByteArray();
				}
				BitmapFactory.Options bounds = new BitmapFactory.Options();
				bounds.inJustDecodeBounds = true;
				BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
				if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
				BitmapFactory.Options opts = new BitmapFactory.Options();
				opts.inSampleSize = 1;
				while ((bounds.outWidth / (opts.inSampleSize * 2) >= TARGET_W) ||
						((long) (bounds.outWidth / opts.inSampleSize) * (bounds.outHeight / opts.inSampleSize) > MAX_PIXELS))
					opts.inSampleSize *= 2;
				return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
			} catch (Exception | OutOfMemoryError failed) {
				return null;
			} finally {
				if (conn != null) conn.disconnect();
			}
		}
	}
}
