package me.app.fermatax.auto.projui;

import static me.app.fermatax.auto.projui.XfProjDashboardViews.*;

import android.app.PendingIntent;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Chronometer;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import me.aap.fermata.xf.XfCallState;
import me.aap.fermata.xf.XfCallState.Snapshot;

/**
 * The call pill at the top centre. Motion (docs/review/animations.claude.md §4.6): it pops in (spring) when a call
 * appears, leaves with a short lift when it ends or its screen moves to the side, and a swipe hides it while the
 * call goes on, until the call's state changes (a new incoming call, or the call is answered).
 */
public final class XfProjCallCard extends LinearLayout implements XfCallState.Listener, XfProjNotifBanner.Swipe.Owner {
	private static final int STATUS = 0xffb6c1d1, LIVE = 0xff3ee6a0;
	private final TextView name, status, initials, endLabel;
	private final ImageView avatarGlyph;
	private final LinearLayout answer, end;
	private final Chronometer duration;
	private final XfProjHost host;
	private final XfProjNotifBanner.Swipe swipe;
	/** The call's screen was asked for / is on the side / is being moved there. */
	private boolean screenAsked, onSide, moving;
	private long movingSince;
	private Snapshot call;
	/** Shown or entering (not hidden or leaving); gen drops the end of a stale exit. */
	private boolean shown, answerFolding, detaching;
	private int gen;
	/** The call state the driver swiped away: the card stays hidden until the state changes. */
	private String swipedState;
	/** The call phase an action was just sent for: no second action until it changes (or the lock times out). */
	private String actionLock;
	/**
	 * The call phase whose screen could not be put on the side (Taycan 2026-12-11, a messenger's outgoing call:
	 * every update of its notification tried again, and each failure opened the side for 4 s and brought the
	 * previous app back over it). Not asked again until the phase changes.
	 */
	private String moveFailed;
	private static final long ACTION_LOCK_MS = 3000;
	private final Runnable unlockLater = () -> actionLock = null;

	public XfProjCallCard(Context c, XfProjHost host) {
		super(c);
		this.host = host;
		swipe = new XfProjNotifBanner.Swipe(this, this);
		setVisibility(GONE);
		setGravity(Gravity.CENTER_VERTICAL);
		int gap = dp(c, 8);
		setPadding(dp(c, 16), dp(c, 10), dp(c, 10), dp(c, 10));
		GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
				new int[]{0xff232c3a, CARD});
		background.setCornerRadius(dp(c, 26));
		background.setStroke(dp(c, 1), 0x22ffffff);
		setBackground(background);
		setForeground(XfProjNotifBanner.ripple(c, 26));
		setElevation(dp(c, 8));
		setFocusable(true);
		setOnClickListener(v -> {
			// The app that is calling (a messenger's call is not the phone app's); the phone app when unknown.
			Snapshot now = call;
			String pkg = (now != null && !now.pkg.isEmpty()) ? now.pkg : host.dialerApp();
			log("tapped, opening the call's app on the side");
			if (pkg != null && !pkg.isEmpty()) host.openSideApp(pkg, XfProjHost.SIDE_DEFAULT);
			else Toast.makeText(c, "No default phone app", Toast.LENGTH_SHORT).show();
		});

		FrameLayout avatar = new FrameLayout(c);
		GradientDrawable round = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{LIVE, 0xff1d6fd1});
		round.setShape(GradientDrawable.OVAL);
		avatar.setBackground(round);
		initials = text(c, "", 18, 0xffffffff);
		initials.setTypeface(Typeface.DEFAULT_BOLD);
		initials.setGravity(Gravity.CENTER);
		avatar.addView(initials, new FrameLayout.LayoutParams(FULL, FULL));
		avatarGlyph = glyph(c, "phone", 0xffffffff, 15);
		avatar.addView(avatarGlyph, new FrameLayout.LayoutParams(FULL, FULL));
		addView(avatar, dp(c, 54), dp(c, 54));

		LinearLayout labels = column(c);
		labels.setPadding(dp(c, 12), 0, gap, 0);
		addView(labels, new LayoutParams(0, WRAP, 1));
		name = text(c, "", 20, TEXT);
		name.setTypeface(Typeface.DEFAULT_BOLD);
		name.setSingleLine();
		labels.addView(name);
		LinearLayout line = new LinearLayout(c);
		line.setGravity(Gravity.CENTER_VERTICAL);
		labels.addView(line, FULL, WRAP);
		View dot = new View(c);
		GradientDrawable dotShape = new GradientDrawable();
		dotShape.setShape(GradientDrawable.OVAL);
		dotShape.setColor(LIVE);
		dot.setBackground(dotShape);
		LayoutParams dotLp = new LayoutParams(dp(c, 8), dp(c, 8));
		dotLp.rightMargin = dp(c, 7);
		line.addView(dot, dotLp);
		status = text(c, "", 15, STATUS);
		status.setSingleLine();
		line.addView(status, new LayoutParams(0, WRAP, 1));
		duration = new Chronometer(c);
		duration.setTextSize(15);
		duration.setTextColor(STATUS);
		duration.setFontFeatureSettings("tnum");
		line.addView(duration, WRAP, WRAP);

		answer = action(c, "Answer", 0xff1fbf75, 0xff04140c, 0f);
		end = action(c, "Hang up", 0xffef4444, 0xffffffff, 135f);
		endLabel = (TextView) end.getChildAt(1);
	}

	/** A pill button (64 dp, a driver's primary target): handset icon and label; hang-up turns the handset. */
	private LinearLayout action(Context c, String label, int color, int ink, float iconRotation) {
		LinearLayout v = new LinearLayout(c);
		v.setGravity(Gravity.CENTER);
		v.setPadding(dp(c, 18), 0, dp(c, 18), 0);
		v.setMinimumWidth(dp(c, 64));
		v.setFocusable(true);
		v.setBackground(shape(c, color, 32, 0));
		v.setForeground(XfProjNotifBanner.ripple(c, 32));
		ImageView icon = glyph(c, "phone", ink, 0);
		icon.setRotation(iconRotation);
		v.addView(icon, dp(c, 22), dp(c, 22));
		TextView t = text(c, label, 16, ink);
		t.setTypeface(Typeface.DEFAULT_BOLD);
		t.setSingleLine();
		LayoutParams tl = new LayoutParams(WRAP, WRAP);
		tl.leftMargin = dp(c, 8);
		v.addView(t, tl);
		XfMotion.press(v);
		LayoutParams lp = new LayoutParams(WRAP, dp(c, 64));
		lp.leftMargin = dp(c, 8);
		addView(v, lp);
		return v;
	}

	@Override
	protected void onAttachedToWindow() {
		super.onAttachedToWindow();
		XfCallState.get().addListener(this);
	}

	@Override
	protected void onDetachedFromWindow() {
		XfCallState.get().removeListener(this);
		// Not the call ending: a call swiped away stays hidden when the card comes back (addListener replays it).
		String swiped = swipedState;
		detaching = true;
		onCallChanged(null);
		detaching = false;
		swipedState = swiped;
		hideNow();
		super.onDetachedFromWindow();
	}

	@Override
	public void onCallChanged(Snapshot call) {
		duration.stop();
		this.call = call;
		if (call == null) {
			if (screenAsked) host.callScreenEnded();
			screenAsked = onSide = moving = false;
			swipedState = null;
			moveFailed = null;
			unlock();
			// No stale action while the card fades out; the texts stay until it is gone.
			unbind(answer);
			unbind(end);
			show(false);
			return;
		}
		// A new state (another call, or this one answered) brings a swiped-away card back and unlocks the actions.
		String state = state(call);
		if (swipedState != null && !swipedState.equals(state)) swipedState = null;
		if (actionLock != null && !actionLock.equals(state)) unlock();
		name.setText(call.name.isEmpty() ? "Unknown caller" : call.name);
		setAvatar(call.name);
		boolean ticking = !call.incoming && call.chronometer && call.whenMillis > 0;
		status.setVisibility(ticking ? GONE : VISIBLE);
		duration.setVisibility(ticking ? VISIBLE : GONE);
		if (ticking) {
			long elapsed = Math.max(0, System.currentTimeMillis() - call.whenMillis);
			duration.setBase(SystemClock.elapsedRealtime() - elapsed);
			duration.start();
		} else {
			status.setText(!call.text.isEmpty() ? call.text : call.incoming ? "Incoming call" : "Calling…");
		}
		bind(answer, call.answer);
		setAnswerShown(call.incoming);
		endLabel.setText(call.incoming ? "Decline" : "Hang up");
		bind(end, call.incoming ? call.decline : call.hangUp);
		// The user closed the side or opened another app there: the card is back.
		if (onSide && !call.pkg.equals(host.sideApp())) onSide = false;
		updateShown();
		// The call's own screen on the side, as on the phone; asked again on each change while it isn't there
		// (a ringing banner has no screen, answering opens it).
		// A move that never answered (the side's helper not running) is given up after 10 s.
		if (moving && SystemClock.elapsedRealtime() - movingSince > 10_000) moving = false;
		if (!onSide && !moving && !call.pkg.isEmpty() && !state.equals(moveFailed)) {
			screenAsked = moving = true;
			movingSince = SystemClock.elapsedRealtime();
			host.showCallScreen(call.pkg, call.contentIntent, here -> {
				moving = false;
				if (!isAttachedToWindow() || !screenAsked) return;
				onSide = here;
				if (!here) moveFailed = state;
				log(here ? "call screen on the side" : "call screen not movable to the side, the card stays");
				updateShown();
			});
		}
	}

	/**
	 * A call in one phase: its notification key (two calls from the same dialer differ) plus ringing or ongoing.
	 * What a swipe hides and what an action locks. Contact-name updates don't change it.
	 */
	private static String state(Snapshot call) {
		return call.key + '|' + call.pkg + '|' + call.incoming;
	}

	private void updateShown() {
		Snapshot c = call;
		show(c != null && !onSide && !state(c).equals(swipedState));
	}

	/** Animates only on a real change: pop-in from 28 dp above, or a 20 dp lift and fade, then GONE. */
	private void show(boolean want) {
		if (want == shown) return;
		shown = want;
		log(want ? "shown" : "hidden");
		int g = ++gen;
		if (!want) swipe.cancelGesture();
		if (want) {
			setTranslationX(0f);
			XfMotion.enter(this, -dp(getContext(), 28));
		} else if (detaching || getVisibility() != VISIBLE) {
			hideNow();
		} else {
			XfMotion.exit(this, -dp(getContext(), 20), () -> {
				if (g == gen) hideNow();
			});
		}
	}

	private void hideNow() {
		swipe.cancelGesture();
		animate().cancel();
		XfMotion.cancelSprings(this);
		setVisibility(GONE);
		setTranslationX(0f);
		setTranslationY(0f);
		setScaleX(1f);
		setScaleY(1f);
		setAlpha(1f);
		if (call == null) {
			name.setText("");
			status.setText("");
			initials.setText("");
		}
	}

	/** Answered: the Answer button folds away (alpha and scale, 140 ms), then leaves the row. */
	private void setAnswerShown(boolean want) {
		if (want) {
			if (answerFolding || answer.getVisibility() != VISIBLE) {
				answer.animate().cancel();
				answerFolding = false;
				answer.setScaleX(1f);
				answer.setScaleY(1f);
				answer.setAlpha(answer.isEnabled() ? 1f : 0.45f);
				answer.setVisibility(VISIBLE);
			}
			return;
		}
		if (answerFolding || answer.getVisibility() != VISIBLE) return;
		if (!shown || getVisibility() != VISIBLE || XfMotion.reduced(getContext())) {
			answer.setVisibility(GONE);
			return;
		}
		answerFolding = true;
		answer.jumpDrawablesToCurrentState(); // the press scale-back would fight the fold
		answer.animate().alpha(0f).scaleX(.7f).scaleY(.7f).setDuration(140).setInterpolator(XfMotion.EMPHASIZED_ACCEL)
				.withLayer().withEndAction(() -> {
					answerFolding = false;
					answer.setVisibility(GONE);
					answer.setScaleX(1f);
					answer.setScaleY(1f);
				}).start();
	}

	private void setAvatar(String n) {
		String i = initials(n);
		initials.setText(i);
		initials.setVisibility(i.isEmpty() ? GONE : VISIBLE);
		avatarGlyph.setVisibility(i.isEmpty() ? VISIBLE : GONE);
	}

	/** Up to two initials from the words that start with a letter ("" for a number or no name). */
	static String initials(String n) {
		StringBuilder b = new StringBuilder();
		int count = 0;
		for (String w : n.trim().split("\\s+")) {
			if (w.isEmpty()) continue;
			int cp = w.codePointAt(0);
			if (!Character.isLetter(cp)) continue;
			b.appendCodePoint(Character.toUpperCase(cp));
			if (++count == 2) break;
		}
		return b.toString();
	}

	private void bind(View button, PendingIntent action) {
		button.setOnClickListener(action == null ? null : v -> send(action));
		button.setEnabled(action != null);
		button.setAlpha(action == null ? 0.45f : 1f);
	}

	/**
	 * Answer / Decline / Hang up, once per call phase: a second tap before the dialer updates is dropped. The lock
	 * lifts when the phase changes, when the send fails, or after ACTION_LOCK_MS if the dialer never reacts.
	 */
	private void send(PendingIntent action) {
		Snapshot c = call;
		if (!shown || c == null || actionLock != null) return;
		String state = state(c);
		actionLock = state;
		postDelayed(unlockLater, ACTION_LOCK_MS);
		try {
			action.send();
			log(c.incoming ? "answer or decline sent" : "hang up sent");
		} catch (PendingIntent.CanceledException ex) {
			unlock();
			log("call action no longer available");
			Toast.makeText(getContext(), "Call action no longer available", Toast.LENGTH_SHORT).show();
		}
	}

	/** For the app log: what the card did, never who is calling. */
	private static void log(String what) {
		me.aap.fermata.xf.XfLog.i("XfCallCard", what);
	}

	private void unlock() {
		actionLock = null;
		removeCallbacks(unlockLater);
	}

	private static void unbind(View button) {
		button.setOnClickListener(null);
		button.setEnabled(false);
	}

	@Override
	public boolean dispatchTouchEvent(MotionEvent event) {
		return swipe.dispatch(event, super::dispatchTouchEvent);
	}

	@Override
	public boolean swipeable() {
		return shown;
	}

	@Override
	public void onDragStart() {
	}

	@Override
	public void onSnapBack() {
	}

	@Override
	public void onSwipeOut() {
		// Hidden for this call state; the call itself goes on.
		swipedState = (call == null) ? null : state(call);
		shown = false;
		gen++;
	}

	@Override
	public void onSwipedAway() {
		if (!shown) hideNow();
	}
}
