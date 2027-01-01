package me.app.fermatax.auto.projui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

import me.aap.fermata.xf.XfLog;

/**
 * The root of the car window: nothing in it keeps the phone's screen on.
 * <p>
 * The car screen is a display of this app and has no power of its own: to Android it is in the phone's group. A window
 * on it that asks "keep the screen on" (the player does in full screen, the web view while a video plays) kept the
 * phone's own screen lit for the whole drive once it had been woken, and that was more than half of the phone's power
 * (the drive of 2026-12-25: about 2 W with the phone's screen off, 3 to 5.6 W with it on, 43 °C). The car picture
 * needs none of it: it goes on with the phone's screen off.
 */
public final class XfCarRoot extends FrameLayout {
	/** A request made while another change of the window waits does not come through here: looked for this often. */
	private static final long CHECK_MS = 10_000;
	private final Runnable check = this::check;
	private boolean said;

	public XfCarRoot(@NonNull Context ctx) {
		super(ctx);
	}

	/** The window's own flag, as the views' below: for the window's attributes before they are applied. */
	public static void release(@NonNull WindowManager.LayoutParams lp) {
		lp.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
	}

	/** A view below changed what it asks of the window. */
	@Override
	public void recomputeViewAttributes(View child) {
		releaseAll();
		super.recomputeViewAttributes(child);
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		check();
	}

	@Override
	protected void onDetachedFromWindow() {
		removeCallbacks(check);
		super.onDetachedFromWindow();
	}

	private void check() {
		removeCallbacks(check);
		releaseAll();
		postDelayed(check, CHECK_MS);
	}

	private void releaseAll() {
		if (!release(this) || said) return;
		said = true;
		XfLog.i("xfCar", "the car picture asked to keep the phone's screen on: not passed on, the phone may sleep");
	}

	private static boolean release(View v) {
		boolean found = v.getKeepScreenOn();
		if (found) v.setKeepScreenOn(false);
		if (v instanceof ViewGroup g) {
			for (int i = 0, n = g.getChildCount(); i < n; i++) found |= release(g.getChildAt(i));
		}
		return found;
	}
}
