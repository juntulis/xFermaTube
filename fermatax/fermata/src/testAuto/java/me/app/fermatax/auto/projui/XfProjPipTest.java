package me.app.fermatax.auto.projui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/** The floating mini player: its numbers, its place, and what its taps and drags ask for. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class XfProjPipTest {
	private static final int W = 1600, H = 720;
	private final StringBuilder calls = new StringBuilder();
	private int inset;
	private SharedPreferences prefs;
	private FrameLayout root;
	private XfProjPip pip;
	private View page;

	@Before
	public void setUp() {
		Context ctx = RuntimeEnvironment.getApplication();
		prefs = ctx.getSharedPreferences("pip_test", Context.MODE_PRIVATE);
		prefs.edit().clear().commit();
		root = new FrameLayout(ctx);
		pip = new XfProjPip(ctx, prefs, new XfProjPip.Host() {
			@Override
			public void pipOpen() {
				calls.append("open;");
			}

			@Override
			public void pipClose() {
				calls.append("close;");
			}

			@Override
			public void pipToggle() {
				calls.append("toggle;");
			}

			@Override
			public void pipSnap(boolean left) {
				calls.append(left ? "left;" : "right;");
			}

			@Override
			public int pipLeftInset() {
				return inset;
			}
		});
		page = new View(ctx);
		pip.setContent(page);
		root.addView(pip, new FrameLayout.LayoutParams(1, 1));
		layout();
		// Not attached to a window here: placed by hand, as onAttachedToWindow would.
		pip.place();
		layout();
	}

	private void layout() {
		for (int i = 0; i < 3; i++) {
			ShadowLooper.idleMainLooper();
			root.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
					View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY));
			root.layout(0, 0, W, H);
		}
	}

	private void touch(int action, float rawX, float rawY) {
		long t = SystemClock.uptimeMillis();
		// Raw = the screen's; local = within the frame, which sits at its translation in a root at 0,0.
		MotionEvent raw = MotionEvent.obtain(t, t, action, rawX, rawY, 0);
		raw.offsetLocation(-pip.getTranslationX(), -pip.getTranslationY());
		pip.onTouchEvent(raw);
		raw.recycle();
		layout();
	}

	private void tap(float localX, float localY) {
		float x = pip.getTranslationX() + localX, y = pip.getTranslationY() + localY;
		touch(MotionEvent.ACTION_DOWN, x, y);
		touch(MotionEvent.ACTION_UP, x, y);
	}

	@Test
	public void numbers() {
		assertEquals(0.30f, XfProjPip.nextSize(0.22f), 1e-6);
		assertEquals(0.40f, XfProjPip.nextSize(0.30f), 1e-6);
		assertEquals(0.22f, XfProjPip.nextSize(0.40f), 1e-6);
		assertEquals(0.30f, XfProjPip.nextSize(0.25f), 1e-6);
		assertEquals(0.22f, XfProjPip.nextSize(0.55f), 1e-6);
		assertEquals(XfProjPip.MIN_W, XfProjPip.clampW(0.01f), 1e-6);
		assertEquals(XfProjPip.MAX_W, XfProjPip.clampW(3f), 1e-6);
		assertEquals(XfProjPip.SIZES[1], XfProjPip.clampW(Float.NaN), 1e-6);
		assertEquals(270, XfProjPip.heightFor(480, 1000));
		assertEquals(200, XfProjPip.heightFor(480, 200));
		assertEquals(16, XfProjPip.pos(0f, 16, 500));
		assertEquals(500, XfProjPip.pos(1f, 16, 500));
		assertEquals(16, XfProjPip.pos(0.7f, 16, 10)); // no room: the near edge
		assertEquals(0.5f, XfProjPip.frac(258, 16, 500), 1e-6);
		assertEquals(0f, XfProjPip.frac(-40, 16, 500), 1e-6);
		assertEquals(-1, XfProjPip.snapSide(10, 1600));
		assertEquals(1, XfProjPip.snapSide(1590, 1600));
		assertEquals(0, XfProjPip.snapSide(800, 1600));
		assertEquals(0, XfProjPip.snapSide(0, 0));
	}

	@Test
	public void startsAtTheBottomRightAndThePageIsScaledNotResized() {
		assertEquals(480, pip.getWidth());
		assertEquals(270, pip.getHeight());
		float m = pip.getResources().getDisplayMetrics().density * 16;
		assertEquals(W - m - 480, pip.getTranslationX(), 1f);
		assertEquals(H - m - 270, pip.getTranslationY(), 1f);
		// The page: laid out for the biggest frame, drawn at the frame's size.
		assertEquals(960, page.getWidth());
		assertEquals(540, page.getHeight());
		View slot = (View) page.getParent();
		assertEquals(0.5f, slot.getScaleX(), 1e-3);
		int pw = page.getWidth();
		tap(pip.getWidth() - 100, 20); // the size button: the next size
		assertEquals(640, pip.getWidth());
		assertEquals(pw, page.getWidth());
		assertEquals(0.40f, prefs.getFloat(XfProjPip.PREF_W, 0f), 1e-6);
	}

	@Test
	public void tapsAskTheHost() {
		tap(pip.getWidth() / 2f, pip.getHeight() / 2f);
		assertEquals("open;", calls.toString());
		calls.setLength(0);
		tap(20, pip.getHeight() - 20);
		assertEquals("toggle;", calls.toString());
		calls.setLength(0);
		tap(pip.getWidth() - 20, 20);
		assertEquals("close;", calls.toString());
		calls.setLength(0);
		// Paused: a tap on the picture plays, it does not open the page.
		pip.setPlaying(false);
		tap(pip.getWidth() / 2f, pip.getHeight() / 2f);
		assertEquals("toggle;", calls.toString());
	}

	@Test
	public void dragMovesKeepsOnScreenAndIsRemembered() {
		float x0 = pip.getTranslationX(), y0 = pip.getTranslationY();
		float px = x0 + 200, py = y0 + 150;
		touch(MotionEvent.ACTION_DOWN, px, py);
		touch(MotionEvent.ACTION_MOVE, px - 400, py - 300);
		assertEquals(x0 - 400, pip.getTranslationX(), 1.5f);
		assertEquals(y0 - 300, pip.getTranslationY(), 1.5f);
		touch(MotionEvent.ACTION_MOVE, px - 400, py - 5000); // far above the screen
		float m = pip.getResources().getDisplayMetrics().density * 16;
		assertEquals(m, pip.getTranslationY(), 1f);
		touch(MotionEvent.ACTION_UP, px - 400, py - 5000);
		assertEquals("", calls.toString()); // a drag is not a tap
		assertEquals(0f, prefs.getFloat(XfProjPip.PREF_Y, 1f), 1e-6);
		assertTrue(prefs.getFloat(XfProjPip.PREF_X, 1f) < 0.9f);
	}

	@Test
	public void dropOnAnEdgeAsksForThatHalfAndTheHintGoes() {
		float px = pip.getTranslationX() + 200, py = pip.getTranslationY() + 150;
		touch(MotionEvent.ACTION_DOWN, px, py);
		touch(MotionEvent.ACTION_MOVE, 5, py);
		assertEquals(2, root.getChildCount()); // the half-screen hint under the frame
		assertSame(pip, root.getChildAt(1));
		touch(MotionEvent.ACTION_UP, 5, py);
		assertEquals("left;", calls.toString());
		assertEquals(1, root.getChildCount());
	}

	@Test
	public void keepsClearOfTheSideMenu() {
		inset = 120;
		float px = pip.getTranslationX() + 200, py = pip.getTranslationY() + 150;
		touch(MotionEvent.ACTION_DOWN, px, py);
		touch(MotionEvent.ACTION_MOVE, 400, py);
		touch(MotionEvent.ACTION_MOVE, 300, py);
		float m = pip.getResources().getDisplayMetrics().density * 16;
		assertEquals(120 + m, pip.getTranslationX(), 1f);
		touch(MotionEvent.ACTION_UP, 300, py);
		assertEquals("", calls.toString());
	}

	@Test
	public void cornerPullResizesWithinLimits() {
		float right = pip.getTranslationX() + pip.getWidth(), bottom = pip.getTranslationY() + pip.getHeight();
		float px = pip.getTranslationX() + 10, py = pip.getTranslationY() + 10;
		touch(MotionEvent.ACTION_DOWN, px, py);
		touch(MotionEvent.ACTION_MOVE, px - 160, py - 90);
		assertEquals(640, pip.getWidth(), 2);
		assertEquals(right, pip.getTranslationX() + pip.getWidth(), 2f); // the far corner stays
		assertEquals(bottom, pip.getTranslationY() + pip.getHeight(), 2f);
		touch(MotionEvent.ACTION_MOVE, px + 5000, py + 5000);
		assertEquals(Math.round(W * XfProjPip.MIN_W), pip.getWidth(), 2);
		touch(MotionEvent.ACTION_UP, px + 5000, py + 5000);
		assertEquals("", calls.toString());
		assertEquals(XfProjPip.MIN_W, prefs.getFloat(XfProjPip.PREF_W, 0f), 0.01f);
		assertFalse(pip.getWidth() > W);
	}
}
