package me.aap.fermata.addon.web.yt;

import android.content.Context;
import android.view.View;

import me.aap.fermata.addon.web.R;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.log.Log;
import me.aap.utils.ui.UiUtils;
import me.aap.utils.ui.menu.OverlayMenu;
import me.aap.utils.ui.menu.OverlayMenuItem;

/**
 * xFermaTube: YouTube grotuvo nustatymai programos ⋮ meniu (subtitrai, garso takelis).
 *
 * <p>Viso ekrano režime paties YouTube nustatymų meniu nepasiekiamas, todėl sąrašai imami per
 * grotuvo API (assets/xf-video-delay.js: ccList / ccSet / auList / auSet). Sąrašo eilutės pirmas
 * simbolis '*' reiškia pasirinktą, eilutė '>' – siūlomą subtitrų vertimą.</p>
 */
final class XfPlayerMenu {
	private static final int CC_OFF = -1;
	private static final int CC_TRANSLATE = -2;

	/** Meniu punkto duomenys: kuris sąrašas ir kuri jo eilutė. */
	record Choice(boolean captions, int index) {
	}

	static FutureSupplier<Void> populateCaptions(YoutubeWebView web, OverlayMenu.Builder menu,
			OverlayMenu.SelectionHandler handler, Context ctx) {
		menu.setSelectionHandler(handler);
		return web.xfCaptionTracks().timeout(2500).main()
				.onFailure(err -> Log.e(err, "Failed to load caption tracks"))
				.map(list -> {
					String[] lines = split(list);
					if (lines.length == 0) {
						menu.addItem(UiUtils.getArrayItemId(0), null,
										ctx.getString(R.string.xf_subtitles_none))
								.setData(new Choice(true, CC_OFF));
						return null;
					}

					boolean any = false;
					for (String line : lines) any |= selected(line);
					menu.addItem(UiUtils.getArrayItemId(0), null, ctx.getString(R.string.xf_subtitles_off))
							.setChecked(!any, true).setData(new Choice(true, CC_OFF));

					// Vertimai (jų būna 1–2) iškart po „Off“, tada takeliai: sąrašas gali būti ilgas.
					int id = 0, translation = 0, track = 0;
					for (String line : lines) {
						if (!line.startsWith(">")) continue;
						menu.addItem(UiUtils.getArrayItemId(++id), null,
										ctx.getString(R.string.xf_subtitles_translate, label(line)))
								.setChecked(selected(line), true)
								.setData(new Choice(true, CC_TRANSLATE - translation++));
					}
					for (String line : lines) {
						if (line.startsWith(">")) continue;
						menu.addItem(UiUtils.getArrayItemId(++id), null, label(line))
								.setChecked(selected(line), true).setData(new Choice(true, track++));
					}
					return null;
				});
	}

	static FutureSupplier<Void> populateAudio(YoutubeWebView web, OverlayMenu.Builder menu,
			OverlayMenu.SelectionHandler handler) {
		menu.setSelectionHandler(handler);
		return web.xfAudioTracks().timeout(2500).main()
				.onFailure(err -> Log.e(err, "Failed to load audio tracks"))
				.map(list -> {
					String[] lines = split(list);
					if (lines.length == 0) {
						menu.addItem(me.aap.fermata.R.id.auto, null, me.aap.fermata.R.string.auto)
								.setChecked(true, true);
						return null;
					}
					for (int i = 0; i < lines.length; i++) {
						menu.addItem(UiUtils.getArrayItemId(i), null, label(lines[i]))
								.setChecked(selected(lines[i]), true).setData(new Choice(false, i));
					}
					return null;
				});
	}

	/** Skyriaus meniu punktas: dir ±1 – kitas / ankstesnis, 0 – šuolis į sec. */
	record Chapter(int dir, double sec, String title) {
	}

	static FutureSupplier<Void> populateChapters(YoutubeWebView web, OverlayMenu.Builder menu,
			OverlayMenu.SelectionHandler handler, Context ctx) {
		menu.setSelectionHandler(handler);
		return web.xfChapters().timeout(6000).main()
				.onFailure(err -> Log.e(err, "Failed to load chapters"))
				.map(list -> {
					String[] lines = split(list);
					if (lines.length == 0) {
						menu.addItem(UiUtils.getArrayItemId(0), null, ctx.getString(R.string.xf_chapters_none));
						return null;
					}
					// getArrayItemId turi tik 10 skirtingų ID, o skyrių būna daugiau: kiekvienai eilutei savas ID.
					// Automobilyje šie du tampa dideliais ⏮ ⏭ mygtukais antraštėje.
					menu.addItem(View.generateViewId(), icon(ctx, me.aap.fermata.R.drawable.next),
									ctx.getString(R.string.xf_chapter_next))
							.setData(new Chapter(1, 0, "")).setXfJump(true);
					menu.addItem(View.generateViewId(), icon(ctx, me.aap.fermata.R.drawable.prev),
									ctx.getString(R.string.xf_chapter_prev))
							.setData(new Chapter(-1, 0, "")).setXfJump(false);

					// Eilutė: [*]sekundės \t pavadinimas [\t dabartinis laikas – tik grojamam skyriui]
					java.util.List<Chapter> chapters = new java.util.ArrayList<>(lines.length);
					int cur = -1;
					double now = -1;
					for (String line : lines) {
						int tab = line.indexOf('\t');
						if (tab < 2) continue;
						double sec;
						try {
							sec = Double.parseDouble(line.substring(1, tab));
						} catch (NumberFormatException ex) {
							continue;
						}
						String title = line.substring(tab + 1);
						int tab2 = title.indexOf('\t');
						if (tab2 >= 0) {
							try {
								now = Double.parseDouble(title.substring(tab2 + 1));
							} catch (NumberFormatException ignore) {
							}
							title = title.substring(0, tab2);
						}
						if (selected(line)) cur = chapters.size();
						chapters.add(new Chapter(0, sec, title));
					}
					if (cur >= 0) menu.setXfBadge((cur + 1) + " / " + chapters.size());
					for (int i = 0, n = chapters.size(); i < n; i++) {
						Chapter c = chapters.get(i);
						float progress = -1F;
						if ((i == cur) && (now >= 0) && (i + 1 < n)) {
							double len = chapters.get(i + 1).sec() - c.sec();
							if (len > 0) progress = (float) Math.max(0, Math.min(1, (now - c.sec()) / len));
						}
						menu.addItem(View.generateViewId(), null, c.title()).setChecked(i == cur, true)
								.setXfChapter(time(c.sec()), progress).setData(c);
					}
					return null;
				});
	}

	private static android.graphics.drawable.Drawable icon(Context ctx, int res) {
		return androidx.core.content.res.ResourcesCompat.getDrawable(ctx.getResources(), res,
				ctx.getTheme());
	}

	private static String time(double sec) {
		long s = Math.round(Math.floor(sec)), h = s / 3600, m = (s / 60) % 60;
		return (h > 0) ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s % 60)
				: String.format(java.util.Locale.ROOT, "%d:%02d", m, s % 60);
	}

	static boolean select(YoutubeWebView web, OverlayMenuItem item) {
		if (item.getData() instanceof Chapter ch) {
			if (ch.dir() != 0) web.xfChapterJump(ch.dir());
			else web.xfChapterSeek(ch.sec(), ch.title());
			return true;
		}
		if (!(item.getData() instanceof Choice choice)) return false;
		if (choice.captions()) web.xfSetCaptionTrack(choice.index());
		else web.xfSetAudioTrack(choice.index());
		return true;
	}

	private static String[] split(String list) {
		return ((list == null) || list.isEmpty()) ? new String[0] : list.split("\n");
	}

	/** '*' yra pirmas simbolis, o vertimo eilutėje ('>') – antras. */
	private static boolean selected(String line) {
		int at = line.startsWith(">") ? 1 : 0;
		return (line.length() > at) && (line.charAt(at) == '*');
	}

	private static String label(String line) {
		int from = line.startsWith(">") ? 2 : 1;
		return (line.length() > from) ? line.substring(from) : "?";
	}

	private XfPlayerMenu() {
	}
}
