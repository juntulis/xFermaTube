package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class XfProjMiniPlayerTest {
	private final List<String> calls = new ArrayList<>();
	private final List<Runnable> listeners = new ArrayList<>();
	private String title;
	private boolean playing;
	private long[] position;
	private XfProjMiniPlayer player;
	private FrameLayout root;

	@Before
	public void setUp() {
		XfProjHost host = (XfProjHost) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[]{XfProjHost.class}, (proxy, method, args) -> {
					switch (method.getName()) {
						case "nowPlayingTitle": return title;
						case "isPlaying": return playing;
						case "playbackPosition": return position;
						case "togglePlay": calls.add("toggle"); return null;
						case "seekBy": calls.add("seek:" + args[0]); return null;
						case "addPlaybackListener": listeners.add((Runnable) args[0]); return null;
						case "removePlaybackListener": listeners.remove((Runnable) args[0]); return null;
						default:
							Class<?> r = method.getReturnType();
							if (r == boolean.class) return false;
							if (r == int.class) return 0;
							if (r == long.class) return 0L;
							return null;
					}
				});
		Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
		player = new XfProjMiniPlayer(activity, host);
		root = new FrameLayout(activity);
		root.addView(player, new FrameLayout.LayoutParams(900, ViewGroup.LayoutParams.WRAP_CONTENT));
		activity.setContentView(root);
		shadowOf(Looper.getMainLooper()).idle();
	}

	private void fire() {
		for (Runnable l : new ArrayList<>(listeners)) l.run();
	}

	@Test
	public void goneWhenNothingPlays() {
		assertEquals(1, listeners.size());
		assertEquals(View.GONE, player.getVisibility());
	}

	@Test
	public void showsTitleStateAndProgress() {
		title = "Some video";
		playing = true;
		position = new long[]{65_000L, 600_000L};
		fire();

		assertEquals(View.VISIBLE, player.getVisibility());
		assertTrue(player.showsPause());
		List<String> t = texts(player);
		assertTrue(t.contains("Some video"));
		assertTrue(t.contains("YouTube"));
		assertTrue(t.contains("1:05"));
		assertTrue(t.contains("10:00"));
		assertTrue(player.animating());

		playing = false;
		position = null;
		fire();
		assertFalse(player.showsPause());
		assertFalse(player.animating());
		assertFalse(texts(player).contains("1:05"));
	}

	@Test
	public void buttonsDriveTheHost() {
		title = "Some video";
		fire();
		View play = byLabel(player, "Play"), back = byLabel(player, "Back 10 seconds"),
				fwd = byLabel(player, "Forward 10 seconds");
		assertNotNull(play);
		play.performClick();
		back.performClick();
		fwd.performClick();
		assertEquals(List.of("toggle", "seek:-10000", "seek:10000"), calls);
		float density = player.getResources().getDisplayMetrics().density;
		assertTrue(play.getLayoutParams().width >= Math.round(56 * density));
		assertTrue(back.getLayoutParams().width >= Math.round(48 * density));
	}

	@Test
	public void detachRemovesTheListener() {
		root.removeView(player);
		assertEquals(0, listeners.size());
	}

	private static View byLabel(View v, String label) {
		if (label.contentEquals(String.valueOf(v.getContentDescription()))) return v;
		if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) {
			View found = byLabel(g.getChildAt(i), label);
			if (found != null) return found;
		}
		return null;
	}

	private static List<String> texts(View v) {
		List<String> out = new ArrayList<>();
		if (v.getVisibility() != View.VISIBLE) return out;
		if (v instanceof TextView t) out.add(t.getText().toString());
		if (v instanceof ViewGroup g) for (int i = 0; i < g.getChildCount(); i++) out.addAll(texts(g.getChildAt(i)));
		return out;
	}
}
