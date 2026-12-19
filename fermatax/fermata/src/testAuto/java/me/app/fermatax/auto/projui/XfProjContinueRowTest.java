package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import me.aap.fermata.xf.XfContinueSource;
import me.aap.fermata.xf.XfContinueSource.Entry;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, qualifiers = "w1280dp-h720dp")
public class XfProjContinueRowTest {
	private final List<String> calls = new ArrayList<>();
	private final List<Entry> entries = new ArrayList<>();
	private XfProjContinueRow row;
	private FrameLayout root;

	private final XfContinueSource source = new XfContinueSource() {
		@NonNull
		@Override
		public List<Entry> recent(int max) {
			return List.copyOf(entries.subList(0, Math.min(max, entries.size())));
		}

		@Override
		public void resume(@NonNull String id) {
			calls.add("resume:" + id);
		}
	};

	@Before
	public void setUp() {
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					String name = method.getName();
					if ("showYoutube".equals(name) || "openYoutubeHistory".equals(name)) calls.add(name);
					Class<?> r = method.getReturnType();
					if (r == boolean.class) return false;
					if (r == int.class) return 0;
					if (r == long.class) return 0L;
					return null;
				});
		Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
		row = new XfProjContinueRow(activity, host);
		root = new FrameLayout(activity);
		root.addView(row, new FrameLayout.LayoutParams(1200, ViewGroup.LayoutParams.WRAP_CONTENT));
		activity.setContentView(root);
		XfContinueSource.set(source);
		idle();
	}

	@After
	public void tearDown() {
		XfContinueSource.set(null);
	}

	private static void idle() {
		shadowOf(Looper.getMainLooper()).idle();
	}

	private ViewGroup cards() {
		return (ViewGroup) row.getChildAt(1);
	}

	@Test
	public void goneWhenNothingToContinue() {
		row.refresh();
		assertEquals(View.GONE, row.getVisibility());
		XfContinueSource.set(null);
		idle();
		assertEquals(View.GONE, row.getVisibility());
	}

	@Test
	public void listenerShowsCardsAndTapResumesOnYoutube() {
		entries.add(new Entry("a1", "First video", "", .5f, 125_000L));
		entries.add(new Entry("b2", "", "", 0f, 0L));
		XfContinueSource.notifyChanged();
		idle();

		assertEquals(View.VISIBLE, row.getVisibility());
		assertEquals(View.VISIBLE, cards().getChildAt(0).getVisibility());
		assertEquals(View.VISIBLE, cards().getChildAt(1).getVisibility());
		assertEquals(View.INVISIBLE, cards().getChildAt(2).getVisibility());
		assertTrue(texts(cards().getChildAt(0)).contains("First video"));
		assertTrue(texts(cards().getChildAt(0)).contains("Resume 2:05"));
		// 125 s at 50 %: the thumbnail's length badge says 4:10.
		assertTrue(texts(cards().getChildAt(0)).contains("4:10"));
		assertTrue(texts(cards().getChildAt(1)).contains("YouTube video"));
		assertTrue(texts(cards().getChildAt(1)).contains("Play from the start"));

		cards().getChildAt(0).performClick();
		assertEquals(List.of("showYoutube", "resume:a1"), calls);
		calls.clear();
		ViewGroup head = (ViewGroup) row.getChildAt(0);
		head.getChildAt(head.getChildCount() - 1).performClick();
		assertEquals(List.of("openYoutubeHistory"), calls);
	}

	@Test
	@Config(qualifiers = "w900dp-h480dp")
	public void shortScreensGetCompactCards() {
		entries.add(new Entry("a1", "First video", "", .5f, 125_000L));
		XfContinueSource.notifyChanged();
		idle();
		LinearLayout card = (LinearLayout) cards().getChildAt(0);
		assertEquals(LinearLayout.HORIZONTAL, card.getOrientation());
		assertTrue(texts(card).contains("Resume 2:05"));
		assertFalse(texts(card).contains("4:10"));
	}

	@Test
	public void detachedRowStopsListening() {
		root.removeView(row);
		entries.add(new Entry("a1", "First", "", .1f, 10_000L));
		XfContinueSource.notifyChanged();
		idle();
		assertEquals(View.GONE, row.getVisibility());
	}

	@Test
	public void registryGetSet() {
		assertSame(source, XfContinueSource.get());
		XfContinueSource.set(null);
		assertEquals(null, XfContinueSource.get());
	}

	@Test
	public void entryClampsAndTimeFormats() {
		Entry e = new Entry("x", "t", "", 3f, -4L);
		assertEquals(1f, e.fraction, 0f);
		assertEquals(0L, e.positionMs);
		assertEquals("0:09", XfProjContinueRow.time(9_999L));
		assertEquals("1:02:03", XfProjContinueRow.time(3_723_000L));
		assertEquals(-1L, XfProjContinueRow.durationOf(new Entry("x", "t", "", 0f, 9_000L)));
		assertEquals(1_450_000L, XfProjContinueRow.durationOf(new Entry("x", "t", "", 760f / 1450f, 760_000L)));
	}

	private static List<String> texts(View v) {
		List<String> out = new ArrayList<>();
		if (v instanceof TextView t) out.add(t.getText().toString());
		if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) out.addAll(texts(g.getChildAt(i)));
		return out;
	}
}
